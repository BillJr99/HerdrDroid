package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.herdr.unreadQuestionCard
import com.billmongan.herdrdroid.herdr.readingQuestionCard
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.15 (the user, 2026-12-04: "No need to prompt me to see the entire question or to refresh a question just do it"):
 * the couldn't-read and "Reading it..." cards are read again by the app itself on a bounded backoff, with no keys;
 * Refresh question is only a secondary fallback after the first automatic reads, and the last read ends in a clear
 * final state.
 */
class QuestionAutoRead2215Test {
    @Test fun theBackoffGrowsAndIsBounded() {
        val p = QuestionAutoRead.PAUSES_MS
        assertTrue(p.size in 5..12)
        assertTrue("never shrinks: $p", p.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(1_000L, p.first())
        assertTrue("bounded: ${p.sum()} ms", p.sum() <= 150_000L)
        assertTrue(QuestionAutoRead.BEFORE_REFRESH in 1 until p.size)
    }

    @Test fun refreshIsOfferedOnlyAfterTheFirstAutomaticReads() {
        for (n in 0 until QuestionAutoRead.BEFORE_REFRESH) {
            assertEquals(QuestionAutoRead.Phase.READING, QuestionAutoRead.phase(n))
            assertFalse("no Refresh after $n reads", QuestionAutoRead.refreshOffered(n))
        }
        assertEquals(QuestionAutoRead.Phase.READING_WITH_FALLBACK, QuestionAutoRead.phase(QuestionAutoRead.BEFORE_REFRESH))
        assertTrue(QuestionAutoRead.refreshOffered(QuestionAutoRead.BEFORE_REFRESH))
        assertEquals(QuestionAutoRead.Phase.STOPPED, QuestionAutoRead.phase(QuestionAutoRead.PAUSES_MS.size))
    }

    @Test fun theCouldntReadAndReadingCardsAreReadAgain() {
        assertTrue(QuestionAutoRead.wanted(unreadQuestionCard("Claude")))
        assertTrue(QuestionAutoRead.wanted(readingQuestionCard("Claude")))
        assertFalse(QuestionAutoRead.wanted(com.billmongan.herdrdroid.herdr.Prompt("Continue?",
            listOf(com.billmongan.herdrdroid.herdr.Choice("Yes", "1", true)))))
    }

    @Test fun aLaterReadThatSucceedsEndsTheReadsBeforeAnyRefresh() = runBlocking {
        var resolved = false
        var reads = 0
        val pauses = mutableListOf<Long>()
        val made = QuestionAutoRead.run(
            stillWanted = { !resolved },
            read = { reads++; if (reads == 1) error("the first read fails") else if (reads == 2) resolved = true },
            done = { },
            pause = { pauses += it },
        )
        assertEquals("the failed read did not stop the reads; the second confirmed the question", 2, made)
        assertEquals(listOf(1_000L, 2_000L, 4_000L), pauses)
        assertFalse("Refresh was never offered", QuestionAutoRead.refreshOffered(made))
    }

    @Test fun readsThatNeverSucceedEndInAClearFinalState() = runBlocking {
        val seen = mutableListOf<Int>()
        val made = QuestionAutoRead.run(stillWanted = { true }, read = { error("unreadable") }, done = { seen += it }, pause = { })
        assertEquals(QuestionAutoRead.PAUSES_MS.size, made)
        assertEquals((1..made).toList(), seen)
        assertEquals(QuestionAutoRead.Phase.STOPPED, QuestionAutoRead.phase(made))
        val unread = checkNotNull(QuestionAutoRead.note(unreadQuestionCard("Claude"), made))
        assertTrue(unread, "stopped reading by itself" in unread && "Refresh question" in unread)
        val reading = checkNotNull(QuestionAutoRead.note(readingQuestionCard("Claude"), made))
        assertTrue(reading, "stopped reading by itself" in reading)
        assertEquals("The app keeps reading it by itself.", QuestionAutoRead.note(readingQuestionCard("Claude"), 1))
    }
}
