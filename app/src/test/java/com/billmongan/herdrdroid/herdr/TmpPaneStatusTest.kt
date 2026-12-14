package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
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

    // ---- transport (fake wire only; no real pane operations) -------------------------------------

    private class FakeWire(var reply: ExecResult) : Herdr.Commands {
        override var connection: Any? = Any()
        var command: String? = null
        var writeCount = 0
        var stdin: ByteArray? = null
        var pinned: Any? = null
        var markedAsWrite: Boolean? = null
        /** Simulate the reply being lost after the write went out. */
        var loseReplyAfterWrite = false

        override suspend fun bulk(command: String): ExecResult = error("bulk not used by tmpStatus")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult =
            error("immediate not used by tmpStatus")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            writeCount += 1
            this.command = command
            stdin = input
            pinned = expectedConnection
            markedAsWrite = kotlin.coroutines.coroutineContext[com.billmongan.herdrdroid.ssh.WriteCommand] != null
            if (loseReplyAfterWrite) throw kotlinx.coroutines.CancellationException("the reply was lost after the write went out")
            return reply
        }
    }

    private fun fakeHerdrEntries() = listOf(
        TmpPaneEntry("pi-tmp1", "w2:t101", "claude", "-", true),
        TmpPaneEntry("omp-tmp2", "w2:t102", "bill", "c1", true),
    )

    private fun fakeHerdr(wire: FakeWire): Herdr {
        val ssh = HerdrSsh("[IP_ADDRESS]", 1, "fake", Credentials(null, null), null, { null })
        return Herdr(ssh, "/fixture/herdr", Backend.TUI, null, wire)
    }

    @Test fun tmpStatusSendsPinnedStatusCommandWithScriptOnStdin() = runBlocking {
        val wire = FakeWire(ExecResult(0, two, ""))
        val herdr = fakeHerdr(wire)
        val script = "print('tmp_pane status')".toByteArray()
        val entries = herdr.tmpStatus(wire.connection!!, script, label = "pi-tmp1")
        assertEquals("HERDR_BIN_PATH='/fixture/herdr' \"\$([ -x /usr/bin/python3 ] && echo /usr/bin/python3 || echo python3)\" -I -B - status --label 'pi-tmp1'", wire.command)
        assertTrue(script.contentEquals(wire.stdin!!))
        assertTrue(wire.pinned === wire.connection)
        assertEquals(
            listOf(
                TmpPaneEntry("pi-tmp1", "w2:t101", "claude", "-", true),
                TmpPaneEntry("omp-tmp2", "w2:t102", "bill", "c1", false),
            ),
            entries,
        )
    }

    @Test fun tmpCloseSendsPinnedCloseCommandAndReportsClosed() = runBlocking {
        val wire = FakeWire(ExecResult(0, """{"ok":true,"state":"closed","label":"pi-tmp1","tab":"w2:t101"}""", ""))
        val herdr = fakeHerdr(wire)
        val script = "print('tmp_pane close')".toByteArray()
        val result = herdr.tmpClose(fakeHerdrEntries(), "pi-tmp1", "w2:t101", wire.connection!!, script)
        assertEquals(TmpCloseResult.CLOSED, result)
        assertEquals("HERDR_BIN_PATH='/fixture/herdr' \"\$([ -x /usr/bin/python3 ] && echo /usr/bin/python3 || echo python3)\" -I -B - close --tab 'w2:t101' --label 'pi-tmp1'", wire.command)
        assertTrue(script.contentEquals(wire.stdin!!))
        assertTrue(wire.pinned === wire.connection)
        assertEquals("the close ran under WriteCommand.MARK", true, wire.markedAsWrite)
    }

    @Test fun tmpCloseRefusesUnregisteredWithoutSending() = runBlocking {
        val wire = FakeWire(ExecResult(0, """{"ok":true,"state":"closed","label":"pi-tmp1","tab":"w2:t101"}""", ""))
        val herdr = fakeHerdr(wire)
        // Same label, wrong tab id: never sent.
        assertEquals(TmpCloseResult.REFUSED, herdr.tmpClose(fakeHerdrEntries(), "pi-tmp1", "w2:t999", wire.connection!!, ByteArray(0)))
        assertNull(wire.command)
        // A base label and an empty registry are likewise refused unsent.
        assertEquals(TmpCloseResult.REFUSED, herdr.tmpClose(fakeHerdrEntries(), "pi", "w2:t101", wire.connection!!, ByteArray(0)))
        assertEquals(TmpCloseResult.REFUSED, herdr.tmpClose(emptyList(), "pi-tmp1", "w2:t101", wire.connection!!, ByteArray(0)))
        assertNull(wire.command)
    }

    @Test fun tmpCloseLostReplyPropagatesAndIsNeverRetried() = runBlocking {
        val wire = FakeWire(ExecResult(0, "", "")).apply { loseReplyAfterWrite = true }
        var cancelled = false
        try {
            fakeHerdr(wire).tmpClose(fakeHerdrEntries(), "pi-tmp1", "w2:t101", wire.connection!!, ByteArray(0))
        } catch (e: kotlinx.coroutines.CancellationException) {
            cancelled = true
        }
        assertTrue("cancellation must propagate, not be swallowed as a result", cancelled)
        assertEquals("the write went out before the loss", true, wire.markedAsWrite)
        assertEquals("exactly one close went out; a lost reply is reconciled by status, never retried here", 1, wire.writeCount)
    }

    @Test fun tmpCloseNeverClaimsClosedOnFailure() = runBlocking {
        val conn = Any()
        val entries = fakeHerdrEntries()
        // Nonzero exit (refused or failed on the server): never closed, never retried here.
        assertEquals(TmpCloseResult.FAILED, fakeHerdr(FakeWire(ExecResult(5, "", "boom"))).tmpClose(entries, "pi-tmp1", "w2:t101", conn, ByteArray(0)))
        // Malformed reply: never closed.
        assertEquals(TmpCloseResult.FAILED, fakeHerdr(FakeWire(ExecResult(0, "not json", ""))).tmpClose(entries, "pi-tmp1", "w2:t101", conn, ByteArray(0)))
        // An echo for another tab: never closed.
        val other = """{"ok":true,"state":"closed","label":"pi-tmp1","tab":"w2:t999"}"""
        assertEquals(TmpCloseResult.FAILED, fakeHerdr(FakeWire(ExecResult(0, other, ""))).tmpClose(entries, "pi-tmp1", "w2:t101", conn, ByteArray(0)))
        // Genuine server refusal: exit 5 with ok:false/phase:refused (tmp_pane.py Fail code 5).
        val refused = """{"ok":false,"phase":"refused","why":"not registered; leave it to its owner"}"""
        assertEquals(TmpCloseResult.REFUSED, fakeHerdr(FakeWire(ExecResult(5, refused, ""))).tmpClose(entries, "pi-tmp1", "w2:t101", conn, ByteArray(0)))
        // A success-shaped reply on a nonzero exit is never closed.
        val closed = """{"ok":true,"state":"closed","label":"pi-tmp1","tab":"w2:t101"}"""
        assertEquals(TmpCloseResult.FAILED, fakeHerdr(FakeWire(ExecResult(5, closed, ""))).tmpClose(entries, "pi-tmp1", "w2:t101", conn, ByteArray(0)))
        // A refused-shaped reply on any other nonzero exit (e.g. lock busy, exit 4) is not a refusal.
        assertEquals(TmpCloseResult.FAILED, fakeHerdr(FakeWire(ExecResult(4, refused, ""))).tmpClose(entries, "pi-tmp1", "w2:t101", conn, ByteArray(0)))
        // Exit 5 without an explicit ok:false is not a refusal either.
        val noOk = """{"phase":"refused","why":"not registered"}"""
        assertEquals(TmpCloseResult.FAILED, fakeHerdr(FakeWire(ExecResult(5, noOk, ""))).tmpClose(entries, "pi-tmp1", "w2:t101", conn, ByteArray(0)))
        // A tab already gone on the server: already closed.
        val gone = """{"ok":true,"state":"already closed","label":"pi-tmp1","tab":"w2:t101"}"""
        assertEquals(TmpCloseResult.ALREADY_CLOSED, fakeHerdr(FakeWire(ExecResult(0, gone, ""))).tmpClose(entries, "pi-tmp1", "w2:t101", conn, ByteArray(0)))
    }

    /** The coordinator wiring: a fake PaneClose port over the fake wire, no real panes. */
    private class TmpCloseHarness(
        var panes: List<Pane>,
        val entries: List<TmpPaneEntry>?,
        val throwOnClose: Boolean = false,
    ) : PaneClose.Port {
        var connection: Any = Any()
        var genericCloses = 0
        var tmpCloses = 0
        var tmpEntryReads = 0
        var statusGoneReads = 0

        override suspend fun panes(connection: Any): List<Pane> {
            if (connection !== this.connection) throw com.billmongan.herdrdroid.ssh.ConnectionChanged()
            return panes
        }
        override suspend fun closeTab(tabId: String, connection: Any) {
            if (connection !== this.connection) throw com.billmongan.herdrdroid.ssh.ConnectionChanged()
            genericCloses += 1
            panes = panes.filter { it.tabId != tabId }
        }
        override suspend fun tmpEntries(connection: Any): List<TmpPaneEntry>? {
            tmpEntryReads += 1
            if (connection !== this.connection) throw com.billmongan.herdrdroid.ssh.ConnectionChanged()
            return entries
        }
        override suspend fun closeTmp(tabId: String, label: String, connection: Any) {
            tmpCloses += 1
            if (connection !== this.connection) throw com.billmongan.herdrdroid.ssh.ConnectionChanged()
            if (throwOnClose) {
                // The write went out (and closed the tab on the server); the reply was then lost.
                panes = panes.filter { it.tabId != tabId }
                throw RuntimeException("post-write loss")
            }
            panes = panes.filter { it.tabId != tabId }
        }
        override suspend fun tmpStatusGone(label: String, tabId: String, connection: Any): Boolean {
            statusGoneReads += 1
            if (connection !== this.connection) throw com.billmongan.herdrdroid.ssh.ConnectionChanged()
            return panes.none { it.tabId == tabId }
        }
    }

    private fun tmpPane(id: String, tabId: String, label: String) =
        Pane(id, tabId, "w2", "pi", Status.IDLE, label, "/fixture", tabLabel = label)

    @Test fun guardedIntentClosesOnlyARegisteredTmpTab() = runBlocking {
        val closer = PaneClose(PaneDispatch(), WriteGate())
        val pane = tmpPane("p1", "w2:t101", "pi-tmp1")
        val entries = listOf(TmpPaneEntry("pi-tmp1", "w2:t101", "claude", "-", true))

        val ok = TmpCloseHarness(listOf(pane), entries)
        val pending = closer.confirmTmp("remote", pane, ok.connection, ok.panes)
        assertEquals(PaneClose.Outcome.CLOSED, closer.runGuarded(pending, ok).outcome)
        assertEquals(1, ok.tmpCloses)
        assertEquals(0, ok.genericCloses)
        assertEquals(0, ok.statusGoneReads)

        // Same label, unregistered tab id: refused before anything is sent, no fallback.
        val unregistered = TmpCloseHarness(listOf(pane), emptyList())
        val p2 = closer.confirmTmp("remote", pane, unregistered.connection, unregistered.panes)
        assertEquals(PaneClose.Outcome.CHANGED, closer.run(p2, unregistered).outcome)
        assertEquals(0, unregistered.tmpCloses)
        assertEquals(0, unregistered.genericCloses)

        // Unknown registry (null snapshot): changed, never the generic route.
        val unknown = TmpCloseHarness(listOf(pane), null)
        val p3 = closer.confirmTmp("remote", pane, unknown.connection, unknown.panes)
        assertEquals(PaneClose.Outcome.CHANGED, closer.run(p3, unknown).outcome)
        assertEquals(0, unknown.tmpCloses)
        assertEquals(0, unknown.genericCloses)
    }

    @Test fun guardedAmbiguousOutcomeReconcilesByOneStatusRead() = runBlocking {
        val gate = WriteGate()
        val closer = PaneClose(PaneDispatch(), gate)
        val pane = tmpPane("p1", "w2:t101", "pi-tmp1")
        val entries = listOf(TmpPaneEntry("pi-tmp1", "w2:t101", "claude", "-", true))

        // The guarded write went out, closed the tab on the server, and its reply was then lost
        // (a plain transport exception, not TmpCloseAmbiguous): one pinned status read proves
        // the exact tab id is gone from the live panes, so the close is reported closed.
        // Exactly one guarded write, zero generic closes, no retry.
        val gone = TmpCloseHarness(listOf(pane), entries, throwOnClose = true)
        val pending = closer.confirmTmp("remote", pane, gone.connection, gone.panes)
        assertEquals("status proved the exact tab gone", PaneClose.Outcome.CLOSED, closer.runGuarded(pending, gone).outcome)
        assertEquals(1, gone.tmpCloses)
        assertEquals(0, gone.genericCloses)
        assertEquals(1, gone.statusGoneReads)

        // The write was lost before it landed: the tab is still live, so the outcome stays
        // unknown (FAILED) and is never retried or closed generically.
        val stillLiveBase = TmpCloseHarness(listOf(pane), entries)
        val stillLive = object : PaneClose.Port by stillLiveBase {
            override suspend fun tmpStatusGone(label: String, tabId: String, connection: Any): Boolean {
                stillLiveBase.statusGoneReads += 1
                return false
            }
            override suspend fun closeTmp(tabId: String, label: String, connection: Any) {
                stillLiveBase.tmpCloses += 1
                throw RuntimeException("lost before landing")
            }
        }
        val p2 = closer.confirmTmp("remote", pane, stillLiveBase.connection, listOf(pane))
        assertEquals(PaneClose.Outcome.FAILED, closer.runGuarded(p2, stillLive).outcome)
        assertEquals(1, stillLiveBase.tmpCloses)
        assertEquals(0, stillLiveBase.genericCloses)
        assertEquals(1, stillLiveBase.statusGoneReads)
        assertFalse("the gate reopens for a deliberate, status-led try again", gate.isClosing("remote" to "p1"))
    }

    @Test fun guardedReconciliationNeedsTheTabGoneNotJustItsRow() = runBlocking {
        // The registry row alone proves nothing: a tab that is still live in the panes read is
        // not gone, even when its row has vanished from the registry.
        val closer = PaneClose(PaneDispatch(), WriteGate())
        val pane = tmpPane("p1", "w2:t101", "pi-tmp1")
        val stuck = TmpCloseHarness(listOf(pane), emptyList(), throwOnClose = true)
        val pending = closer.confirmTmp("remote", pane, stuck.connection, stuck.panes)
        // The registry has no row for pi-tmp1, so the guarded close refuses first and sends nothing.
        assertEquals(PaneClose.Outcome.CHANGED, closer.runGuarded(pending, stuck).outcome)
        assertEquals(0, stuck.tmpCloses)
        assertEquals(0, stuck.genericCloses)
        assertEquals(0, stuck.statusGoneReads)
    }

    @Test fun genericIntentOnATempLookingTabStaysGeneric() = runBlocking {
        // The plain confirm keeps its prior behavior on every tab, temporary-looking labels
        // included: no registry read, no guarded close, the generic route runs.
        val closer = PaneClose(PaneDispatch(), WriteGate())
        val pane = tmpPane("p1", "w2:t101", "pi-tmp1")
        val harness = TmpCloseHarness(listOf(pane), null)
        val pending = closer.confirm("remote", pane, harness.connection, harness.panes)
        assertEquals(PaneClose.Outcome.CLOSED, closer.run(pending, harness).outcome)
        assertEquals(1, harness.genericCloses)
        assertEquals(0, harness.tmpCloses)
        assertEquals("the generic intent never reads the registry", 0, harness.tmpEntryReads)
        assertEquals(0, harness.statusGoneReads)
    }

    @Test fun genericCloseOnBaseTabsIsUnchanged() = runBlocking {
        val closer = PaneClose(PaneDispatch(), WriteGate())
        val base = Pane("p9", "w2:t9", "w2", "claude", Status.IDLE, "Claude", "/fixture", tabLabel = "claude")
        val harness = TmpCloseHarness(listOf(base), null)
        val pending = closer.confirm("remote", base, harness.connection, harness.panes)
        assertEquals(PaneClose.Outcome.CLOSED, closer.run(pending, harness).outcome)
        assertEquals(1, harness.genericCloses)
        assertEquals(0, harness.tmpCloses)
        assertEquals("a base tab never reads the registry", 0, harness.tmpEntryReads)
    }

    @Test fun tmpStatusDistinguishesUnknownFromEmpty() = runBlocking {
        val conn = Any()
        // Nonzero exit: unknown registry (null), never an empty list.
        assertNull(fakeHerdr(FakeWire(ExecResult(5, "", "boom"))).tmpStatus(conn, ByteArray(0)))
        // Clean but malformed reply: also unknown.
        assertNull(fakeHerdr(FakeWire(ExecResult(0, "not json", ""))).tmpStatus(conn, ByteArray(0)))
        // Clean empty registry: an empty list.
        assertEquals(emptyList<TmpPaneEntry>(), fakeHerdr(FakeWire(ExecResult(0, status(""), ""))).tmpStatus(conn, ByteArray(0)))
    }
}
