package com.billmongan.herdrdroid.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.17: many alerts from one pane collapse into one group, at most one new alert per 30 s. */
class NotifyGroup2217Test {
    @Test fun aBurstFromOnePaneCollapsesIntoOneGroup() {
        val shown = (0 until 5).map { AlertGrouping.offer("s|p", "q1", it * 1_000L) }
        assertTrue(shown.first().show)
        assertEquals(1, shown.first().pending)
        assertFalse(shown.drop(1).any { it.show })
        assertEquals(5, shown.last().pending)
    }

    @Test fun differentPanesAreLimitedOnTheirOwn() {
        assertTrue(AlertGrouping.offer("s|a", "qa", 0).show)
        assertTrue(AlertGrouping.offer("s|b", "qb", 1_000L).show)
        assertFalse(AlertGrouping.offer("s|a", "qa", 2_000L).show)
        assertFalse(AlertGrouping.offer("s|b", "qb", 3_000L).show)
    }

    @Test fun aNewPromptIdentityBreaksTheRateLimitOnce() {
        assertTrue(AlertGrouping.offer("s|p", "first", 0).show)
        assertTrue(AlertGrouping.offer("s|p", "second", 10_000L).show)
        // The one break-through is spent, so another new identity waits for the window to reopen.
        assertFalse(AlertGrouping.offer("s|p", "third", 20_000L).show)
    }

    @Test fun theRateLimitReopensAfterThirtySeconds() {
        assertTrue(AlertGrouping.offer("s|p", "first", 0).show)
        assertFalse(AlertGrouping.offer("s|p", "first", 29_999L).show)
        assertTrue(AlertGrouping.offer("s|p", "second", 30_000L).show)
    }

    @Test fun anAnsweredOrClearedPromptLeavesTheGroup() {
        assertTrue(AlertGrouping.offer("s|p", "a", 0).show)
        assertTrue(AlertGrouping.offer("s|p", "b", 1_000L).show)
        assertEquals(3, AlertGrouping.offer("s|p", "c", 2_000L).pending)
        AlertGrouping.answered("s|p", "b")
        assertEquals(2, AlertGrouping.offer("s|p", "c", 3_000L).pending)
        AlertGrouping.clear("s|p")
        val fresh = AlertGrouping.offer("s|p", "d", 4_000L)
        assertTrue(fresh.show)
        assertEquals(1, fresh.pending)
    }
}
