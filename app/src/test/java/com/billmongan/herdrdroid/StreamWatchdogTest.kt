package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** dispatch-recovery-1229: pure transitions and timing. The wrapper is in StreamWatchdogWrapperTest. */
internal class StreamWatchdogTest {
    private fun pane(agent: String = "claude", session: String? = "s1", status: Status = Status.WORKING) = Pane(
        id = "p1", tabId = "t1", workspaceId = "w1", agent = agent, status = status,
        title = "t", cwd = "/", sessionId = session, terminalId = "term-p1",
    )
    private fun belief(status: Status = Status.WORKING, at: Long = 0L) = StreamWatchdog.Belief(pane(status = status), at)
    private fun track(failures: Int = 0, at: Long = 0L) = QuietTurn(failures, at)

    @Test fun quietThresholdGatesEveryCheck() {
        assertTrue(!StreamWatchdog.due(belief(at = 0L), StreamWatchdog.QUIET_MS - 1))
        assertTrue(StreamWatchdog.due(belief(at = 0L), StreamWatchdog.QUIET_MS))
    }

    @Test fun constantsStayPut() {
        assertEquals(90_000L, StreamWatchdog.QUIET_MS)
        assertEquals(90_000L, StreamWatchdog.RECHECK_MS)
        assertEquals(3, StreamWatchdog.STALE_READS)
    }

    @Test fun recheckSpacingAppliesToFailedReadsToo() {
        assertTrue(StreamWatchdog.shouldRecheck(null, 1_000L))
        assertFalse(StreamWatchdog.shouldRecheck(track(at = 1_000L), 1_000L + StreamWatchdog.RECHECK_MS - 1))
        assertTrue(StreamWatchdog.shouldRecheck(track(at = 1_000L), 1_000L + StreamWatchdog.RECHECK_MS))
        // A failed read does not bypass the throttle and read again immediately.
        assertFalse(StreamWatchdog.shouldRecheck(track(failures = 2, at = 1_000L), 1_001L))
    }

    @Test fun trackAccumulatesFailuresAndResets() {
        val now = 5_000L
        assertEquals(1, StreamWatchdog.nextTrack(track(), StreamWatchdog.Fresh.Failed, StreamWatchdog.Verdict.KeepWatching, now)!!.failures)
        assertEquals(now, StreamWatchdog.nextTrack(track(), StreamWatchdog.Fresh.Failed, StreamWatchdog.Verdict.KeepWatching, now)!!.lastCheckedAt)
        assertEquals(0, StreamWatchdog.nextTrack(track(failures = 2), StreamWatchdog.Fresh.Seen(pane()), StreamWatchdog.Verdict.LongLiveWork, now)!!.failures)
        assertNull(StreamWatchdog.nextTrack(track(), StreamWatchdog.Fresh.Seen(pane()), StreamWatchdog.Verdict.TurnDone, now))
        assertNull(StreamWatchdog.nextTrack(track(failures = 2), StreamWatchdog.Fresh.Failed, StreamWatchdog.Verdict.StaleReconnect, now))
        assertNotNull(StreamWatchdog.nextTrack(track(failures = 2), StreamWatchdog.Fresh.Absent, StreamWatchdog.Verdict.KeepWatching, now))
    }

    @Test fun longLiveWorkNeverReconnects() {
        val b = belief()
        repeat(10) {
            assertEquals(StreamWatchdog.Verdict.LongLiveWork, StreamWatchdog.decide(b, StreamWatchdog.Fresh.Seen(pane()), listed = true, failures = 0))
        }
    }

    @Test fun finishedTurnReconcilesWithoutReconnect() {
        val b = belief()
        assertEquals(StreamWatchdog.Verdict.TurnDone, StreamWatchdog.decide(b, StreamWatchdog.Fresh.Seen(pane(status = Status.DONE)), listed = true, failures = 0))
        assertEquals(StreamWatchdog.Verdict.TurnDone, StreamWatchdog.decide(b, StreamWatchdog.Fresh.Seen(pane(status = Status.IDLE)), listed = true, failures = 0))
        assertEquals(StreamWatchdog.Verdict.TurnDone, StreamWatchdog.decide(b, StreamWatchdog.Fresh.Seen(pane(status = Status.NEEDS_YOU)), listed = true, failures = 0))
    }

    @Test fun changedOccupantIsTurnDone() {
        val b = belief()
        assertEquals(StreamWatchdog.Verdict.TurnDone, StreamWatchdog.decide(b, StreamWatchdog.Fresh.Seen(pane(agent = "codex")), listed = true, failures = 0))
        assertEquals(StreamWatchdog.Verdict.TurnDone, StreamWatchdog.decide(b, StreamWatchdog.Fresh.Seen(pane(session = "s2")), listed = true, failures = 0))
    }

    @Test fun failedReadsConfirmStaleOnThird() {
        val b = belief()
        assertEquals(StreamWatchdog.Verdict.KeepWatching, StreamWatchdog.decide(b, StreamWatchdog.Fresh.Failed, listed = true, failures = 0))
        assertEquals(StreamWatchdog.Verdict.KeepWatching, StreamWatchdog.decide(b, StreamWatchdog.Fresh.Failed, listed = true, failures = 1))
        assertEquals(StreamWatchdog.Verdict.StaleReconnect, StreamWatchdog.decide(b, StreamWatchdog.Fresh.Failed, listed = true, failures = 2))
    }

    @Test fun scrolledButListedPaneKeepsWatchingWithoutAFailure() {
        val b = belief()
        val verdict = StreamWatchdog.decide(b, StreamWatchdog.Fresh.Absent, listed = true, failures = 2)
        assertEquals(StreamWatchdog.Verdict.KeepWatching, verdict)
        assertEquals(0, StreamWatchdog.nextTrack(track(failures = 2), StreamWatchdog.Fresh.Absent, verdict, 9_000L)!!.failures)
    }

    @Test fun closedPaneIsTurnDone() {
        assertEquals(StreamWatchdog.Verdict.TurnDone, StreamWatchdog.decide(belief(), StreamWatchdog.Fresh.Absent, listed = false, failures = 2))
    }

    @Test fun absentListingFailureKeepsTheWatchAndTheStreak() {
        val old = track(failures = 2, at = 1_000L)
        val verdict = StreamWatchdog.decide(belief(), StreamWatchdog.Fresh.Absent, listed = null, failures = old.failures)
        assertEquals(StreamWatchdog.Verdict.KeepWatching, verdict)
        val next = StreamWatchdog.nextTrack(old, StreamWatchdog.Fresh.Absent, verdict, 9_000L, listedFailure = true)!!
        assertEquals(2, next.failures)
        assertEquals(9_000L, next.lastCheckedAt)
    }

    @Test fun aFailedListingIsNotAPresentOrAbsentPane() {
        assertEquals(StreamWatchdog.Verdict.KeepWatching, StreamWatchdog.decide(belief(), StreamWatchdog.Fresh.Absent, null, 0))
        assertEquals(StreamWatchdog.Verdict.KeepWatching, StreamWatchdog.decide(belief(), StreamWatchdog.Fresh.Absent, true, 0))
        assertEquals(StreamWatchdog.Verdict.TurnDone, StreamWatchdog.decide(belief(), StreamWatchdog.Fresh.Absent, false, 0))
    }
}
