package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextUse2212Test {
    private val now = 1_800_000_000_000L
    private val gen = 1_800_000_000L - 60

    private fun snap(rows: String, g: Any? = gen) = """{"generated_at":$g,"panes":[$rows]}"""

    private val report = snap("""
      {"pane":"claude","pct":42.5,"window":1000000,"used":425000},
      {"pane":"codex","pct":74.6,"window":475000,"used":354350},
      {"pane":"agy","pct":null,"window":null,"used":null},
      {"pane":"big","pct":115.5,"window":200000},
      {"pane":"neg","pct":-3,"window":200000},
      {"window":200000,"pct":50.0},
      {"pane":"","pct":50.0,"window":200000},
      {"pane":"str","pct":"50","window":200000},
      {"pane":"edge0","pct":0,"window":128000},
      {"pane":"edge100","pct":100,"window":128000},
      {"pane":"nowin","pct":10.0,"window":null},
      {"pane":"missingwin","pct":10.0},
      {"pane":"badwin","pct":10.0,"window":"1M"},
      {"pane":"zerowin","pct":10.0,"window":0},
      {"pane":"nopct","pct":null,"window":200000}
    """)

    @Test fun parsesValidRowsAndDropsUnknownOnes() {
        val r = parseContextUse(report, now)
        assertEquals(setOf("claude", "codex", "edge0", "edge100"), r.keys)
        assertEquals(42.5, r.getValue("claude").percent, 0.0)
        assertEquals(1_000_000L, r.getValue("claude").window)
        assertEquals(gen * 1000, r.getValue("claude").at)
        assertNull(r["agy"]); assertNull(r["big"]); assertNull(r["neg"]); assertNull(r["str"])
    }

    @Test fun percentKnownWindowUnknownIsHidden() {
        val r = parseContextUse(report, now)
        for (k in listOf("nowin", "missingwin", "badwin", "zerowin", "nopct")) assertNull(k, r[k])
    }

    @Test fun unknownPaneIsAbsent() {
        assertNull(parseContextUse(report, now)["grok"])
        assertEquals(4, parseContextUse(report, now).size)
    }

    @Test fun missingFileMeansNothing() {
        assertTrue(parseContextUse("", now).isEmpty())
        assertTrue(parseContextUse("  \n", now).isEmpty())
    }

    @Test fun staleOrBadTimestampIsUnknown() {
        val row = """{"pane":"a","pct":5,"window":200000}"""
        assertEquals(1, parseContextUse(snap(row, 1_800_000_000L - 2 * 3600), now).size)
        assertTrue(parseContextUse(snap(row, 1_800_000_000L - 2 * 3600 - 1), now).isEmpty())
        assertEquals(1, parseContextUse(snap(row, 1_800_000_000L + 300), now).size)
        assertTrue(parseContextUse(snap(row, 1_800_000_000L + 301), now).isEmpty())
        assertTrue(parseContextUse(snap(row, "null"), now).isEmpty())
        assertTrue(parseContextUse(snap(row, "\"1800000000\""), now).isEmpty())
        assertTrue(parseContextUse("""{"panes":[$row]}""", now).isEmpty())
    }

    @Test fun wrongShapeGivesNothing() {
        assertTrue(parseContextUse("""{"generated_at":$gen}""", now).isEmpty())
        assertTrue(parseContextUse("""{"generated_at":$gen,"panes":{}}""", now).isEmpty())
        assertTrue(parseContextUse("""[{"pane":"a","pct":5,"window":200000}]""", now).isEmpty())
    }

    @Test fun commandIsAReadOnlyCatOfTheNeutralPath() {
        assertTrue(CONTEXT_COMMAND.contains(".local/state/herdrdroid/context-use.json"))
        assertTrue(CONTEXT_COMMAND.contains("cat"))
    }

    @Test fun windowNames() {
        assertEquals("1M", contextWindowText(1_000_000L))
        assertEquals("1.01M", contextWindowText(1_007_997L))
        assertEquals("1.5M", contextWindowText(1_500_000L))
        assertEquals("475K", contextWindowText(475_000L))
        assertEquals("202K", contextWindowText(202_000L))
        assertEquals("128K", contextWindowText(128_000L))
        assertEquals("900", contextWindowText(900L))
    }

    @Test fun badOutputGivesNothing() {
        assertTrue(parseContextUse("", 0L).isEmpty())
        assertTrue(parseContextUse("not json", 0L).isEmpty())
        assertTrue(parseContextUse("{\"pane\":\"x\",\"pct\":5}", 0L).isEmpty())
        assertTrue(parseContextUse(snap("") + " trailing", now).isEmpty())
        assertTrue(parseContextUse("x".repeat(CONTEXT_OUTPUT_LIMIT + 1), 0L).isEmpty())
    }

    @Test fun bandsFollowTheHandoffAndResetThresholds() {
        assertEquals(ContextBand.OK, contextBand(0.0))
        assertEquals(ContextBand.OK, contextBand(69.9))
        assertEquals(ContextBand.HANDOFF, contextBand(70.0))
        assertEquals(ContextBand.HANDOFF, contextBand(84.9))
        assertEquals(ContextBand.RESET, contextBand(85.0))
        assertEquals(ContextBand.RESET, contextBand(100.0))
    }

    @Test fun wedgeSweepIsProportionalAndClamped() {
        assertEquals(0f, contextSweep(0.0), 0.001f)
        assertEquals(90f, contextSweep(25.0), 0.001f)
        assertEquals(180f, contextSweep(50.0), 0.001f)
        assertEquals(360f, contextSweep(100.0), 0.001f)
        assertEquals(360f, contextSweep(140.0), 0.001f)
        assertEquals(0f, contextSweep(-5.0), 0.001f)
    }

    @Test fun labelsAndDescriptions() {
        assertEquals("context 42%", contextLabel(42.4))
        assertEquals("context 75%", contextLabel(74.6))
        assertTrue(contextDescription(42.0).contains("42 percent"))
        assertTrue(contextDescription(75.0).contains("handoff"))
        assertTrue(contextDescription(90.0).contains("full"))
        assertEquals("Context window 23 percent of 1M in use", contextDescription(23.1, 1_000_000L))
        assertEquals("Context window 23 percent in use", contextDescription(23.1, null))
    }

    @Test fun oldReadingsAreUnknown() {
        val r = ContextReading(40.0, 1_000L)
        assertNotNull(contextFresh(r, 1_000L + CONTEXT_STALE_MILLIS))
        assertNull(contextFresh(r, 1_001L + CONTEXT_STALE_MILLIS))
        assertNull(contextFresh(null, 0L))
    }
}
