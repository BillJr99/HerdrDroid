package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.17 drawer last activity (the user, 2026-12-10): each drawer row says when its pane last
 * changed ("active 4m ago", "idle 2h"). The tracker is client-side per server session with an
 * injected clock: the first poll only takes the baseline (unknown, nothing shown), and a
 * later status or screen-hash change stamps the time. The formatter is pinned at every unit
 * boundary here with a fake clock; no device or server is involved.
 */
class LastActivity2217Test {

    private fun pane(id: String, status: Status) =
        Pane(id, "tab-$id", "w1", "claude", status, "", "/fixture", terminalId = "t-$id")

    @Test fun firstPollIsUnknownUntilSomethingChanges() {
        var now = 100_000L
        val tracker = LastActivityTracker { now }
        assertNull(tracker.lastActivity("s1", pane("p1", Status.WORKING), "h1"))
        now = 160_000L
        assertNull(tracker.lastActivity("s1", pane("p1", Status.WORKING), "h1"))
    }

    @Test fun aStatusChangeStampsTheChangeTimeOnce() {
        var now = 100_000L
        val tracker = LastActivityTracker { now }
        tracker.lastActivity("s1", pane("p1", Status.WORKING), "h1")
        now = 240_000L
        assertEquals(240_000L, tracker.lastActivity("s1", pane("p1", Status.IDLE), "h1"))
        now = 600_000L
        assertEquals(240_000L, tracker.lastActivity("s1", pane("p1", Status.IDLE), "h1"))
    }

    @Test fun aScreenHashChangeStampsEvenWithoutAStatusChange() {
        var now = 0L
        val tracker = LastActivityTracker { now }
        tracker.lastActivity("s1", pane("p1", Status.WORKING), "aaa")
        now = 90_000L
        assertEquals(90_000L, tracker.lastActivity("s1", pane("p1", Status.WORKING), "bbb"))
    }

    @Test fun panesAndServersAreTrackedIndependently() {
        var now = 0L
        val tracker = LastActivityTracker { now }
        tracker.lastActivity("s1", pane("p1", Status.IDLE), null)
        tracker.lastActivity("s2", pane("p1", Status.IDLE), null)
        now = 50_000L
        tracker.lastActivity("s1", pane("p1", Status.WORKING), null)
        assertEquals(50_000L, tracker.lastActivity("s1", pane("p1", Status.WORKING), null))
        assertNull(tracker.lastActivity("s2", pane("p1", Status.IDLE), null))
        assertTrue(tracker.observeAll("s2", listOf(pane("p1", Status.WORKING)), emptyMap()))
    }

    @Test fun reproH1_observingOneServerKeepsAnotherServersStamps() {
        var now = 0L
        val tracker = LastActivityTracker { now }
        tracker.lastActivity("s1", pane("p1", Status.IDLE), null)
        now = 50_000L
        tracker.lastActivity("s1", pane("p1", Status.WORKING), null)
        tracker.observeAll("s2", listOf(pane("p1", Status.WORKING)), emptyMap())
        assertEquals(50_000L, tracker.at("s1", "p1"))
    }

    @Test fun reproH2_aPollWithoutScreenHashKeepsTheEarlierHash() {
        var now = 0L
        val tracker = LastActivityTracker { now }
        tracker.lastActivity("s1", pane("p1", Status.WORKING), "h1")
        now = 70_000L
        assertNull(tracker.lastActivity("s1", pane("p1", Status.WORKING), null))
    }

    @Test fun paneDroppedFromOneServerIsForgottenWhileOtherServersStay() {
        var now = 0L
        val tracker = LastActivityTracker { now }
        tracker.lastActivity("s1", pane("p1", Status.IDLE), null)
        tracker.lastActivity("s2", pane("p1", Status.IDLE), null)
        now = 40_000L
        tracker.lastActivity("s1", pane("p1", Status.WORKING), null)
        tracker.lastActivity("s2", pane("p1", Status.WORKING), null)
        tracker.observeAll("s1", emptyList(), emptyMap())
        assertNull(tracker.at("s1", "p1"))
        assertEquals(40_000L, tracker.at("s2", "p1"))
    }

    @Test fun partialPollKeepsUnlistedPanes() {
        var now = 0L
        val tracker = LastActivityTracker { now }
        tracker.lastActivity("s1", pane("p1", Status.IDLE), null)
        now = 30_000L
        tracker.lastActivity("s1", pane("p1", Status.WORKING), null)
        tracker.observeAll("s1", emptyList(), emptyMap(), complete = false)
        assertEquals(30_000L, tracker.at("s1", "p1"))
        tracker.observeAll("s1", emptyList(), emptyMap())
        assertNull(tracker.at("s1", "p1"))
    }

    @Test fun statusChangeWithNoScreenHashStillStamps() {
        var now = 0L
        val tracker = LastActivityTracker { now }
        tracker.lastActivity("s1", pane("p1", Status.WORKING), "h1")
        now = 80_000L
        assertEquals(80_000L, tracker.lastActivity("s1", pane("p1", Status.IDLE), null))
    }

    @Test fun textAgesAdvanceWithInjectedNow() {
        assertEquals("idle 0s ago", lastActivityText(Status.IDLE, 0L, 0L))
        assertEquals("idle 15s ago", lastActivityText(Status.IDLE, 0L, 15_000L))
        assertEquals("idle 1m ago", lastActivityText(Status.IDLE, 0L, 90_000L))
    }

    @Test fun formatterCoversSecondsMinutesHoursDaysAndUnknown() {
        val at = 1_000_000L
        assertNull(lastActivityText(Status.WORKING, null, at))
        assertEquals("active 0s ago", lastActivityText(Status.WORKING, at, at))
        assertEquals("active 45s ago", lastActivityText(Status.WORKING, at, at + 45_000L))
        assertEquals("active 1m ago", lastActivityText(Status.WORKING, at, at + 60_000L))
        assertEquals("active 4m ago", lastActivityText(Status.WORKING, at, at + 4 * 60_000L))
        assertEquals("idle 59m ago", lastActivityText(Status.IDLE, at, at + 59 * 60_000L))
        assertEquals("idle 1h ago", lastActivityText(Status.IDLE, at, at + 3_600_000L))
        assertEquals("idle 2h ago", lastActivityText(Status.DONE, at, at + 2 * 3_600_000L))
        assertEquals("idle 23h ago", lastActivityText(Status.IDLE, at, at + 23 * 3_600_000L))
        assertEquals("idle 1d ago", lastActivityText(Status.IDLE, at, at + 86_400_000L))
        assertEquals("idle 3d ago", lastActivityText(Status.IDLE, at, at + 3 * 86_400_000L))
        // A clock that went backwards never shows a negative age.
        assertEquals("idle 0s ago", lastActivityText(Status.IDLE, at, at - 5_000L))
    }

    @Test fun partialPollsKeepStampsUntilACompletePollPrunesClosedPanesPerServer() {
        var now = 0L
        val tracker = LastActivityTracker { now }
        tracker.lastActivity("s1", pane("p1", Status.IDLE), null)
        tracker.lastActivity("s2", pane("p1", Status.IDLE), null)
        now = 45_000L
        tracker.lastActivity("s1", pane("p1", Status.WORKING), null)
        tracker.lastActivity("s2", pane("p1", Status.WORKING), null)
        // Multiple partial polls on s1 keep s1|p1 intact.
        tracker.observeAll("s1", emptyList(), emptyMap(), complete = false)
        tracker.observeAll("s1", emptyList(), emptyMap(), complete = false)
        assertEquals(45_000L, tracker.at("s1", "p1"))
        // A complete poll on s1 prunes s1|p1 without touching s2|p1.
        tracker.observeAll("s1", emptyList(), emptyMap(), complete = true)
        assertNull(tracker.at("s1", "p1"))
        assertEquals(45_000L, tracker.at("s2", "p1"))
    }

    @Test fun reopenedPaneIdAfterCompletePollStartsFreshStamp() {
        var now = 10_000L
        val tracker = LastActivityTracker { now }
        tracker.lastActivity("s1", pane("p1", Status.IDLE), null)
        tracker.lastActivity("s1", pane("p1", Status.WORKING), null)
        assertEquals(10_000L, tracker.at("s1", "p1"))
        now = 60_000L
        tracker.observeAll("s1", emptyList(), emptyMap(), complete = true)
        assertNull(tracker.at("s1", "p1"))
        // Reopening the same pane id starts at baseline (null), not the pruned stamp, then stamps on next change.
        now = 90_000L
        tracker.observeAll("s1", listOf(pane("p1", Status.IDLE)), emptyMap(), complete = true)
        assertNull(tracker.at("s1", "p1"))
        now = 120_000L
        tracker.observeAll("s1", listOf(pane("p1", Status.WORKING)), emptyMap(), complete = true)
        assertEquals(120_000L, tracker.at("s1", "p1"))
    }

    @Test fun firstScreenHashAfterStatusOnlyBaselineDoesNotStampUntilHashChanges() {
        var now = 10_000L
        val tracker = LastActivityTracker { now }
        // Status-only baseline (watched server poll with no screen read).
        assertNull(tracker.lastActivity("s1", pane("p1", Status.IDLE), null))
        // First screen hash with unchanged status records the hash baseline without stamping.
        now = 40_000L
        assertNull(tracker.lastActivity("s1", pane("p1", Status.IDLE), "h1"))
        // Repeating that same hash stays unknown.
        now = 70_000L
        assertNull(tracker.lastActivity("s1", pane("p1", Status.IDLE), "h1"))
        // A later hash change stamps the real change time.
        now = 100_000L
        assertEquals(100_000L, tracker.lastActivity("s1", pane("p1", Status.IDLE), "h2"))
        assertEquals(100_000L, tracker.at("s1", "p1"))
    }
}
