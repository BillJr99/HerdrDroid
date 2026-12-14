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
        assertFalse(s.offer("srv", "p", "occ", Status.WORKING, "same screen"))
        now = StaleStatus.STALE_AFTER_MS - 1
        assertFalse(s.offer("srv", "p", "occ", Status.WORKING, "same screen"))
        now = StaleStatus.STALE_AFTER_MS
        assertTrue(s.offer("srv", "p", "occ", Status.WORKING, "same screen"))
        // Still stale on later polls.
        now = StaleStatus.STALE_AFTER_MS * 2
        assertTrue(s.offer("srv", "p", "occ", Status.WORKING, "same screen"))
    }

    @Test fun aChangeClearsIt() {
        now = 0
        assertFalse(s.offer("srv", "p", "occ", Status.WORKING, "a"))
        now = StaleStatus.STALE_AFTER_MS
        assertTrue(s.offer("srv", "p", "occ", Status.WORKING, "a"))
        now += 1
        assertFalse(s.offer("srv", "p", "occ", Status.WORKING, "b"))
        now = StaleStatus.STALE_AFTER_MS * 2 + 1
        assertTrue(s.offer("srv", "p", "occ", Status.WORKING, "b"))
    }

    @Test fun aStatusChangeClearsIt() {
        now = 0
        s.offer("srv", "p", "occ", Status.WORKING, "a")
        now = StaleStatus.STALE_AFTER_MS
        assertTrue(s.offer("srv", "p", "occ", Status.WORKING, "a"))
        now += 1
        assertFalse(s.offer("srv", "p", "occ", Status.IDLE, "a"))
        // Working again starts the wait over, even on the same screen.
        now = StaleStatus.STALE_AFTER_MS * 2
        assertFalse(s.offer("srv", "p", "occ", Status.WORKING, "a"))
        now = StaleStatus.STALE_AFTER_MS * 3
        assertTrue(s.offer("srv", "p", "occ", Status.WORKING, "a"))
    }

    @Test fun idleAndDoneAreNeverStale() {
        now = 0
        assertFalse(s.offer("srv", "p", "occ", Status.IDLE, "a"))
        now = StaleStatus.STALE_AFTER_MS * 5
        assertFalse(s.offer("srv", "p", "occ", Status.DONE, "a"))
        assertFalse(s.offer("srv", "p", "occ", Status.IDLE, "a"))
        assertFalse(s.offer("srv", "p", "occ", Status.UNKNOWN, "a"))
    }

    @Test fun aPaneIdReusedOnAnotherServerIsNotStaleAtOnce() {
        now = 0
        assertFalse(s.offer("a", "p", "occ", Status.WORKING, "same"))
        now = StaleStatus.STALE_AFTER_MS
        assertTrue(s.offer("a", "p", "occ", Status.WORKING, "same"))
        // The pane leaves and a new pane on another server reuses the id with the same screen.
        s.retain(setOf("b|p|occ"))
        now = StaleStatus.STALE_AFTER_MS * 2
        assertFalse(s.offer("b", "p", "occ", Status.WORKING, "same"))
    }

    @Test fun aPaneIdReusedAfterPruneIsNotStaleAtOnce() {
        now = 0
        s.offer("a", "p", "occ", Status.WORKING, "same")
        now = StaleStatus.STALE_AFTER_MS
        assertTrue(s.offer("a", "p", "occ", Status.WORKING, "same"))
        s.retain(emptySet())
        now = StaleStatus.STALE_AFTER_MS * 2
        assertFalse(s.offer("a", "p", "occ", Status.WORKING, "same"))
    }

    /** M1: a reused pane id whose occupant changed starts a fresh wait instead of inheriting stale. */
    @Test fun aReusedPaneIdWithANewOccupantStartsFresh() {
        now = 0
        assertFalse(s.offer("a", "p", "claude|s1|t1", Status.WORKING, "same"))
        now = StaleStatus.STALE_AFTER_MS
        assertTrue(s.offer("a", "p", "claude|s1|t1", Status.WORKING, "same"))
        now = StaleStatus.STALE_AFTER_MS + 1_000
        assertFalse(s.offer("a", "p", "codex|s2|t2", Status.WORKING, "same"))
        now = StaleStatus.STALE_AFTER_MS * 2 + 1_000
        assertTrue(s.offer("a", "p", "codex|s2|t2", Status.WORKING, "same"))
    }

    @Test fun aWallClockTimeInOutputIsContentNotChrome() {
        assertNotEquals(StaleStatus.normalize("log 12:00"), StaleStatus.normalize("log 12:10"))
        // The agent's own "done hh:mm" chrome still normalizes away.
        assertEquals(StaleStatus.normalize("done 5:19 AM"), StaleStatus.normalize("done 5:20 AM"))
    }

    @Test fun aRewordedHintRowIsStillChrome() {
        val a = fixture("reworded-hint.txt")
        val b = a.replace("esc to interrupt (ctrl+c)", "esc to interrupt")
        assertEquals(StaleStatus.normalize(a), StaleStatus.normalize(b))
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

    /** L2: real content starting with a hint phrase plus extra words must not be dropped as chrome. */
    @Test fun contentRowStartingWithHintPhraseIsNotDroppedAsChrome() {
        assertNotEquals(
            StaleStatus.normalize("esc to interrupt failed with exit 1"),
            StaleStatus.normalize("esc to interrupt failed with exit 2"),
        )
        assertNotEquals(
            StaleStatus.normalize("enter submit  build failed"),
            StaleStatus.normalize("enter submit  build passed"),
        )
        assertNotEquals(
            StaleStatus.normalize("tab to add notes · build failed"),
            StaleStatus.normalize("tab to add notes · build passed"),
        )
    }

    /** L1: captured pipe-separated Codex hint rows normalize away equally. */
    @Test fun capturedCodexPipeSeparatedHintRowsNormalizeEqual() {
        val body = "  1. Option A\n  2. Option B"
        val twoPart = "$body\n  tab to add notes | enter to submit answer\n  esc to interrupt"
        val threePart = "$body\n  tab to add notes | enter to submit answer | esc to interrupt"
        assertEquals(StaleStatus.normalize(twoPart), StaleStatus.normalize(threePart))
        assertEquals(StaleStatus.normalize(body), StaleStatus.normalize(threePart))
    }

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/captures/hd2217-stale/$name")) { name }.readText().trimEnd()
}
