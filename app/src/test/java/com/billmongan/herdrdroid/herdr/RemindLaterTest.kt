package com.billmongan.herdrdroid.herdr

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.1: when a reminder comes, and when its question is over. */
class RemindLaterTest {
    private val now = LocalDateTime.of(2026, 12, 23, 8, 40)
    private val r = Reminder("s", "p1", "claude", "Fixture", "Do you want to proceed?", 0, Status.NEEDS_YOU)

    @Test fun theTimes() {
        assertEquals(LocalDateTime.of(2026, 12, 24, 8, 0), RemindLater.tomorrowMorning(now))
        assertEquals(LocalDateTime.of(2027, 1, 1, 8, 0), RemindLater.tomorrowMorning(LocalDateTime.of(2026, 12, 31, 23, 59)))
        assertEquals("Reminder at 9:40", RemindLater.label(now.plusHours(1), now))
        assertEquals("Reminder tomorrow at 8:00", RemindLater.label(RemindLater.tomorrowMorning(now), now))
        assertEquals("Reminder 25 Dec at 8:00", RemindLater.label(LocalDateTime.of(2026, 12, 25, 8, 0), now))
    }

    @Test fun aPaneThatMovedOnEndsTheReminder() {
        assertTrue(RemindLater.stillWaiting(r, Status.NEEDS_YOU))
        assertTrue("not known says nothing", RemindLater.stillWaiting(r, Status.UNKNOWN))
        assertFalse(RemindLater.stillWaiting(r, Status.WORKING))
        assertFalse(RemindLater.stillWaiting(r, Status.IDLE))
        val asked = r.copy(status = Status.IDLE)
        assertTrue("done and idle are the same wait", RemindLater.stillWaiting(asked, Status.DONE))
        assertFalse(RemindLater.stillWaiting(asked, Status.WORKING))
    }

    @Test fun anotherQuestionIsNotTheReminders() {
        assertTrue(RemindLater.sameQuestion(r, "Do you want  to proceed?"))
        assertTrue(RemindLater.sameQuestion(r, null))
        assertFalse(RemindLater.sameQuestion(r, "Delete the folder?"))
    }

    @Test fun onlyAKnownTimeLimitIsSaid() {
        assertTrue(RemindLater.closesByItself("Question 1/2 · auto-resolves in 4m\n› 1. Yes"))
        assertTrue(RemindLater.closesByItself("╭─── Ask (30s) ───╮\n│ Which one? │"))
        assertTrue(RemindLater.closesByItself("↑/↓ to select, enter to confirm  (88s)"))
        assertFalse(RemindLater.closesByItself("Do you want to proceed?\n❯ 1. Yes\n  2. No"))
        assertFalse(RemindLater.closesByItself("The test took (30s)"))
    }
}
