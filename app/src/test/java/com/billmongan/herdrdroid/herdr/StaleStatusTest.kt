package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.17: a working pane whose screen has not changed for 10 minutes is stale; a change clears it. */
class StaleStatusTest {
    private var now = 0L
    private val s = StaleStatus { now }

    @Test fun theDefaultIsTenMinutes() {
        assertEquals(10 * 60_000L, StaleStatus.STALE_AFTER_MS)
    }

    @Test fun workingWithTheSameScreenForNMinutesIsStale() {
        now = 0
        assertFalse(s.offer("p", Status.WORKING, "same screen"))
        now = StaleStatus.STALE_AFTER_MS - 1
        assertFalse(s.offer("p", Status.WORKING, "same screen"))
        now = StaleStatus.STALE_AFTER_MS
        assertTrue(s.offer("p", Status.WORKING, "same screen"))
        // Still stale on later polls.
        now = StaleStatus.STALE_AFTER_MS * 2
        assertTrue(s.offer("p", Status.WORKING, "same screen"))
    }

    @Test fun aChangeClearsIt() {
        now = 0
        assertFalse(s.offer("p", Status.WORKING, "a"))
        now = StaleStatus.STALE_AFTER_MS
        assertTrue(s.offer("p", Status.WORKING, "a"))
        now += 1
        assertFalse(s.offer("p", Status.WORKING, "b"))
        now = StaleStatus.STALE_AFTER_MS * 2 + 1
        assertTrue(s.offer("p", Status.WORKING, "b"))
    }

    @Test fun aStatusChangeClearsIt() {
        now = 0
        s.offer("p", Status.WORKING, "a")
        now = StaleStatus.STALE_AFTER_MS
        assertTrue(s.offer("p", Status.WORKING, "a"))
        now += 1
        assertFalse(s.offer("p", Status.IDLE, "a"))
        // Working again starts the wait over, even on the same screen.
        now = StaleStatus.STALE_AFTER_MS * 2
        assertFalse(s.offer("p", Status.WORKING, "a"))
        now = StaleStatus.STALE_AFTER_MS * 3
        assertTrue(s.offer("p", Status.WORKING, "a"))
    }

    @Test fun idleAndDoneAreNeverStale() {
        now = 0
        assertFalse(s.offer("p", Status.IDLE, "a"))
        now = StaleStatus.STALE_AFTER_MS * 5
        assertFalse(s.offer("p", Status.DONE, "a"))
        assertFalse(s.offer("p", Status.IDLE, "a"))
        assertFalse(s.offer("p", Status.UNKNOWN, "a"))
    }

    @Test fun spinnerOnlyChangesNormalizeEqual() {
        for (agent in listOf("claude", "codex", "opencode")) {
            val a = fixture("$agent-a.txt")
            val b = fixture("$agent-b.txt")
            assertEquals("[$agent] spinner and timer changes must normalize away", StaleStatus.normalize(a), StaleStatus.normalize(b))
        }
    }

    @Test fun aRealLineChangeIsDifferent() {
        val a = fixture("claude-a.txt")
        assertNotEquals(StaleStatus.normalize(a), StaleStatus.normalize("$a\nnew output"))
        assertNotEquals(StaleStatus.normalize(a), StaleStatus.normalize(a.replace("Dog", "Cat")))
    }

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/captures/hd2217-stale/$name")) { name }.readText().trimEnd()
}
