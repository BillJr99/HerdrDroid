package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S2 status slice: the pure parser for one `tmp_pane.py status` reply. Fixtures use the exact
 * shape `tmp_view` emits (`label`, `tab`, `owner`, `card`, `live`); malformed replies give null
 * (unknown registry), bad rows are dropped, and nothing is invented.
 */
class TmpPaneStatusTest {
    private fun status(rows: String) = """{"ok":true,"tmp":[$rows]}"""

    private val two = status("""
      {"label":"pi-tmp1","tab":"w2:t101","owner":"claude","card":"-","live":true},
      {"label":"omp-tmp2","tab":"w2:t102","owner":"bill","card":"c1","live":false}
    """)

    @Test fun parsesActualStatusRows() {
        val entries = parseTmpStatus(two)
        assertEquals(
            listOf(
                TmpPaneEntry("pi-tmp1", "w2:t101", "claude", "-", true),
                TmpPaneEntry("omp-tmp2", "w2:t102", "bill", "c1", false),
            ),
            entries,
        )
        assertTrue(TmpPane.canCloseTmpPane(entries!!, "pi-tmp1", "w2:t101"))
    }

    @Test fun emptyRegistryIsAnEmptyListNotNull() {
        assertEquals(emptyList<TmpPaneEntry>(), parseTmpStatus(status("")))
        assertEquals(emptyList<TmpPaneEntry>(), parseTmpStatus("""{"ok":true,"tmp":[]}"""))
    }

    @Test fun malformedRepliesAreRefusedWholesale() {
        assertNull(parseTmpStatus(""))
        assertNull(parseTmpStatus("not json"))
        assertNull(parseTmpStatus("""{"ok":true,"tmp":[]} trailing"""))
        assertNull(parseTmpStatus("""{"ok":false,"phase":"error","why":"boom","tmp":[]}"""))
        assertNull(parseTmpStatus("""{"tmp":[]}""")) // no ok
        assertNull(parseTmpStatus("""{"ok":true}""")) // no tmp array
        assertNull(parseTmpStatus("""{"ok":true,"tmp":{}}"""))
        assertNull(parseTmpStatus("""["not","an","object"]"""))
        assertNull(parseTmpStatus("x".repeat(TMP_STATUS_OUTPUT_LIMIT + 1)))
    }

    @Test fun badRowsAreDroppedNeverInvented() {
        val reply = status("""
          {"label":"pi-tmp1","tab":"w2:t101","owner":"claude","card":"-","live":true},
          {"label":"pi","tab":"w2:t4","owner":"bill","card":"-","live":true},
          {"label":"codex-tmp3","tab":"","owner":"bill","card":"-","live":true},
          {"label":"codex-tmp4","tab":"w2:t104","live":"yes"},
          {"label":7,"tab":"w2:t105","owner":"bill","card":"-","live":true},
          "notanobject",
          {"label":"grok-tmp5","tab":"w2:t106"}
        """)
        val entries = parseTmpStatus(reply)
        assertEquals(
            listOf(
                TmpPaneEntry("pi-tmp1", "w2:t101", "claude", "-", true),
                TmpPaneEntry("codex-tmp4", "w2:t104", "-", "-", false),
                TmpPaneEntry("grok-tmp5", "w2:t106", "-", "-", false),
            ),
            entries,
        )
    }

    @Test fun malformedOwnerAndCardAreDashedNotCoerced() {
        // owner/card must be JSON strings; numbers, booleans and objects read as "-", never stringified.
        val reply = status("""
          {"label":"pi-tmp1","tab":"w2:t101","owner":42,"card":true,"live":true},
          {"label":"codex-tmp2","tab":"w2:t102","owner":{"x":1},"card":[1,2],"live":true},
          {"label":"grok-tmp3","tab":"w2:t103","owner":null,"card":null,"live":true}
        """)
        assertEquals(
            listOf(
                TmpPaneEntry("pi-tmp1", "w2:t101", "-", "-", true),
                TmpPaneEntry("codex-tmp2", "w2:t102", "-", "-", true),
                TmpPaneEntry("grok-tmp3", "w2:t103", "-", "-", true),
            ),
            parseTmpStatus(reply),
        )
    }

    @Test fun unknownFieldsAreIgnored() {
        val reply = """{"ok":true,"extra":1,"tmp":[{"label":"pi-tmp9","tab":"w2:t9","owner":"bill","card":"-","live":true,"nope":1}]}"""
        assertEquals(listOf(TmpPaneEntry("pi-tmp9", "w2:t9", "bill", "-", true)), parseTmpStatus(reply))
    }
}
