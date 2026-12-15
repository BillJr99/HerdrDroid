package com.billmongan.herdrdroid.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.17: many alerts from one pane collapse into one group, at most one new alert per 30 s. */
class NotifyGroup2217Test {
    @Test fun aBurstFromOnePaneCollapsesIntoOneGroup() {
        // Five distinct prompts within the window: the first shows, the first new identity breaks
        // through once, the rest wait behind it, and the group finally holds all five.
        val shown = (0 until 5).map { AlertGrouping.offer("burst|p", "q$it", it * 1_000L) }
        assertTrue(shown[0].show)
        assertTrue("the first new identity must break through once", shown[1].show)
        assertFalse(shown[2].show)
        assertFalse(shown[3].show)
        assertFalse(shown[4].show)
        assertEquals(5, shown.last().pending)
    }

    @Test fun repeatsOfTheShownIdentityDoNotGrowTheGroup() {
        assertTrue(AlertGrouping.offer("dedup|p", "q1", 0).show)
        assertFalse(AlertGrouping.offer("dedup|p", "q1", 1_000L).show)
        assertEquals(1, AlertGrouping.pending("dedup|p"))
    }

    @Test fun answeringTheOnlyCopyLeavesNothing() {
        AlertGrouping.offer("dup|p", "q1", 0)
        AlertGrouping.offer("dup|p", "q1", 1_000L)
        AlertGrouping.answered("dup|p", "q1")
        assertEquals(0, AlertGrouping.pending("dup|p"))
    }

    // Fix round 2 review findings (M1/M2): a duplicate is only a duplicate when an actionable
    // identity is actually shown for that pane.

    @Test fun aLaterQuestionIsANewDecisionWhenTheEarlierOneWasNotYetAnswered() {
        val now = System.currentTimeMillis()
        AlertGrouping.offer("srv|p-m1", "a", now)
        assertFalse(AlertGrouping.offer("srv|p-m1", "b", now + 1).duplicate)
    }

    @Test fun aRepeatStillKeepsADuplicatePendingUntilSomethingIsShown() {
        val now = System.currentTimeMillis()
        AlertGrouping.offer("srv|p-m1b", "a", now)
        assertFalse(AlertGrouping.offer("srv|p-m1b", "a", now + 1).show)
    }

    @Test fun aFreshAnswerTurnsARepeatIntoANewDecision() {
        val now = System.currentTimeMillis()
        AlertGrouping.offer("srv|p-m2", "a", now)
        AlertGrouping.offer("srv|p-m2", "a", now + 1)
        AlertGrouping.answered("srv|p-m2", "a")
        assertEquals(0, AlertGrouping.pending("srv|p-m2"))
        assertTrue(AlertGrouping.offer("srv|p-m2", "a", now + 2).show)
        assertEquals(1, AlertGrouping.pending("srv|p-m2"))
    }

    @Test fun aQuietUpdateThatWasAlreadyAnsweredLeavesNothingNew() {
        val now = System.currentTimeMillis()
        AlertGrouping.offer("srv|p-m2b", "a", now)
        AlertGrouping.answered("srv|p-m2b", "a")
        AlertGrouping.quietUpdate("srv|p-m2b", "a")
        assertEquals(0, AlertGrouping.pending("srv|p-m2b"))
    }

    @Test fun aRepeatOfTheShownPromptIsADuplicate() {
        assertTrue(AlertGrouping.offer("dup2|p", "q1", 0).show)
        val repeat = AlertGrouping.offer("dup2|p", "q1", 1_000L)
        assertFalse(repeat.show)
        assertTrue(repeat.duplicate)
        assertEquals(1, repeat.pending)
    }

    @Test fun quietUpdateRetargetsTheShownIdentity() {
        assertTrue(AlertGrouping.offer("quiet|p", "neutral", 0).show)
        AlertGrouping.quietUpdate("quiet|p", "confirmed")
        assertEquals(1, AlertGrouping.pending("quiet|p"))
        // The confirmed prompt is now the shown one: a repeat is a duplicate, not a break-through.
        val repeat = AlertGrouping.offer("quiet|p", "confirmed", 1_000L)
        assertTrue(repeat.duplicate)
        assertFalse(repeat.show)
        // Answering the confirmed identity removes it; the neutral one is already gone.
        AlertGrouping.answered("quiet|p", "confirmed")
        assertEquals(0, AlertGrouping.pending("quiet|p"))
    }

    @Test fun differentPanesAreLimitedOnTheirOwn() {
        assertTrue(AlertGrouping.offer("panes|a", "qa", 0).show)
        assertTrue(AlertGrouping.offer("panes|b", "qb", 1_000L).show)
        assertFalse(AlertGrouping.offer("panes|a", "qa", 2_000L).show)
        assertFalse(AlertGrouping.offer("panes|b", "qb", 3_000L).show)
    }

    @Test fun aNewPromptIdentityBreaksTheRateLimitOnce() {
        assertTrue(AlertGrouping.offer("identity|p", "first", 0).show)
        assertTrue(AlertGrouping.offer("identity|p", "second", 10_000L).show)
        // The one break-through is spent, so another new identity waits for the window to reopen.
        assertFalse(AlertGrouping.offer("identity|p", "third", 20_000L).show)
    }

    @Test fun theRateLimitReopensAfterThirtySeconds() {
        assertTrue(AlertGrouping.offer("window|p", "first", 0).show)
        assertFalse(AlertGrouping.offer("window|p", "first", 29_999L).show)
        assertTrue(AlertGrouping.offer("window|p", "second", 30_000L).show)
    }

    @Test fun anAnsweredOrClearedPromptLeavesTheGroup() {
        assertTrue(AlertGrouping.offer("answered|p", "a", 0).show)
        assertTrue(AlertGrouping.offer("answered|p", "b", 1_000L).show)
        assertEquals(3, AlertGrouping.offer("answered|p", "c", 2_000L).pending)
        AlertGrouping.answered("answered|p", "b")
        assertEquals(2, AlertGrouping.pending("answered|p"))
        AlertGrouping.clear("answered|p")
        val fresh = AlertGrouping.offer("answered|p", "d", 4_000L)
        assertTrue(fresh.show)
        assertEquals(1, fresh.pending)
    }

    @Test fun answeringBWhileAPendingLetsAReturnAsShown() {
        assertTrue(AlertGrouping.offer("ab|p", "a", 0).show)
        assertTrue(AlertGrouping.offer("ab|p", "b", 1_000L).show)
        AlertGrouping.answered("ab|p", "b")
        val again = AlertGrouping.offer("ab|p", "a", 2_000L)
        assertFalse(again.duplicate)
        assertTrue(again.show)
        assertEquals(1, again.pending)
    }

    @Test fun quietUpdateForAnsweredPromptReturnsFalse() {
        assertTrue(AlertGrouping.offer("qa|p", "q", 0).show)
        AlertGrouping.answered("qa|p", "q")
        assertFalse(AlertGrouping.quietUpdate("qa|p", "q"))
        assertEquals(0, AlertGrouping.pending("qa|p"))
    }
}
