package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.LiveSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.12: "herdr out of date" refreshes by itself after a fresh restart. */
class SessionRefresh2212Test {
    private fun live(sid: String?, stale: Boolean) = LiveSession(sid, "/p/$sid.jsonl", null, "claude-pid", stale)

    @Test fun backoffSchedule() {
        assertEquals(listOf(10_000L, 20_000L, 40_000L, 80_000L, 160_000L), (0..4).map { SessionRefresh.delayMs(it) })
        assertEquals(180_000L, SessionRefresh.delayMs(5))
        assertEquals(180_000L, SessionRefresh.delayMs(500))
        assertEquals(10_000L, SessionRefresh.delayMs(-3))
        assertTrue((0..50).all { SessionRefresh.delayMs(it) <= 180_000L })
    }

    @Test fun staleKeepsPollingHerdr() {
        val p = SessionRefresh.plan(null, live("new", true))
        assertTrue(p.pollHerdr)
        assertFalse(p.resetBackoff)
        assertFalse(p.dropOldChat)
    }

    @Test fun staleToFreshClearsTheWarningAndStopsPolling() {
        val p = SessionRefresh.plan(live("new", true), live("new", false))
        assertFalse(p.pollHerdr)
        assertTrue(p.resetBackoff)
        assertFalse("same session: the chat stays", p.dropOldChat)
    }

    @Test fun sessionIdChangeDropsTheOldChatAndPollsIfHerdrIsBehind() {
        val p = SessionRefresh.plan(live("old", false), live("new", true))
        assertTrue(p.dropOldChat)
        assertTrue(p.pollHerdr)
    }

    @Test fun sessionIdChangeWithHerdrCurrentStillDropsTheOldChat() {
        val p = SessionRefresh.plan(live("old", false), live("new", false))
        assertTrue(p.dropOldChat)
        assertFalse(p.pollHerdr)
    }

    @Test fun noChangeCases() {
        assertFalse(SessionRefresh.sessionChanged(null, live("a", false)))
        assertFalse(SessionRefresh.sessionChanged(live("a", false), live("a", true)))
        assertFalse(SessionRefresh.sessionChanged(live("a", false), null))
        assertFalse(SessionRefresh.sessionChanged(live(null, false), live("a", false)))
        assertFalse(SessionRefresh.plan(live("a", false), null).pollHerdr)
    }

    @Test fun reopeningAStalePaneStartsPollingAgain() {
        val stale = live("new", true)
        val t = SessionRefresh.token("s1", "p1", 7)
        assertTrue(SessionRefresh.needsStart(stale, null, t))
        assertFalse(SessionRefresh.needsStart(stale, t, t))
        assertFalse(SessionRefresh.needsStart(live("new", false), null, t))
    }

    @Test fun leavingThePaneStopsPolling() {
        val stale = live("new", true)
        val t = SessionRefresh.token("s1", "p1", 7)
        assertTrue(SessionRefresh.keepPolling(stale, t, t))
        assertFalse(SessionRefresh.keepPolling(stale, t, null))
        assertFalse(SessionRefresh.keepPolling(live("new", false), t, t))
    }

    @Test fun reusedPaneIdOnAnotherServerOrVisitDoesNotContinueTheOldLoop() {
        val stale = live("new", true)
        val old = SessionRefresh.token("s1", "p1", 7)
        val otherServer = SessionRefresh.token("s2", "p1", 7)
        val nextVisit = SessionRefresh.token("s1", "p1", 8)
        assertFalse(SessionRefresh.keepPolling(stale, old, otherServer))
        assertFalse(SessionRefresh.keepPolling(stale, old, nextVisit))
        assertTrue(SessionRefresh.needsStart(stale, old, otherServer))
        assertTrue(SessionRefresh.needsStart(stale, old, nextVisit))
    }
}
