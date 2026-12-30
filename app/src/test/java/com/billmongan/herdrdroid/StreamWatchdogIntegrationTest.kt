package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** dispatch-recovery-1229: which panes a quiet scan picks, and what the stream records. */
internal class StreamWatchdogIntegrationTest {
    private fun pane(id: String, status: Status = Status.WORKING) = Pane(
        id = id, tabId = "t$id", workspaceId = "w", agent = "claude", status = status,
        title = "t", cwd = "/", sessionId = "s$id", terminalId = "term-$id",
    )

    @Test fun workingPanesWithOldOutputAreCandidatesInListOrder() {
        val panes = listOf(pane("p1"), pane("p2"), pane("p3"))
        val at = mapOf("p1" to 1_000L, "p3" to 2_000L)
        assertEquals(
            listOf(QuietTurnCandidate("p1", 1_000L), QuietTurnCandidate("p3", 2_000L)),
            quietTurnCandidates(panes, { at[it] }, now = 2_000L + StreamWatchdog.QUIET_MS),
        )
    }

    @Test fun aPaneWithNoRecordedOutputIsNeverACandidate() {
        assertEquals(
            emptyList<QuietTurnCandidate>(),
            quietTurnCandidates(listOf(pane("p1")), { null }, now = 1_000_000L),
        )
    }

    @Test fun freshOutputIsNotACandidateYet() {
        val panes = listOf(pane("p1"))
        assertEquals(
            emptyList<QuietTurnCandidate>(),
            quietTurnCandidates(panes, { 9_000L }, now = 9_000L + StreamWatchdog.QUIET_MS - 1),
        )
        assertEquals(
            listOf(QuietTurnCandidate("p1", 9_000L)),
            quietTurnCandidates(panes, { 9_000L }, now = 9_000L + StreamWatchdog.QUIET_MS),
        )
    }

    @Test fun aPaneThatIsNotWorkingIsNeverACandidate() {
        val panes = listOf(pane("p1", Status.DONE), pane("p2", Status.NEEDS_YOU))
        assertEquals(
            emptyList<QuietTurnCandidate>(),
            quietTurnCandidates(panes, { 0L }, now = 1_000_000L),
        )
    }

    @Test fun aNewTurnOrStreamDoesNotInheritConsecutiveFailures() {
        val r = PaneReader()
        val key = "s" to "p1"
        val failed = QuietTurn(2, 42L)
        r.streamWatches[key] = failed
        r.noteOutput("s", "p1", 43L)
        assertNull(r.streamWatches[key])
        r.streamWatches[key] = failed
        r.stop()
        assertNull(r.streamWatches[key])
        r.streamWatches[key] = failed
        r.forget()
        assertNull(r.streamWatches[key])
    }

    @Test fun theReaderRecordsAndDropsOutputTimes() {
        val r = PaneReader()
        assertNull(r.outputAt("s", "p1"))
        r.noteOutput("s", "p1", 5_000L)
        r.noteOutput("s", "p2", 6_000L)
        assertEquals(5_000L, r.outputAt("s", "p1"))
        r.dropOutput("s", "p1")
        assertNull(r.outputAt("s", "p1"))
        assertEquals(6_000L, r.outputAt("s", "p2"))
        r.stop()
        assertNull(r.outputAt("s", "p2"))
    }
}
