package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.HermesTelegramPrompt
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.markScreenNeedsYou
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.18 (Bill, 2026-12-15: "Hermes telegram reports a question but there isn't one please fix in 2.2.18"):
 * the Hermes Telegram pane must report a question or waiting state only for a live pending block,
 * never when the block was settled, answered elsewhere, or followed by a new user/hermes turn.
 */
class HermesTelegramFalseQuestion2218Test {
    private fun baseScreen(): String = checkNotNull(
        javaClass.getResource("/screens/hermes-telegram/false-question-2218/screen.txt")
    ).readText().trimEnd()

    private val pane = Pane("p1", "w1:t1", "w1", null, Status.UNKNOWN, "Hermes Telegram", "/fixture")

    @Test fun liveQuestionBlockWithNothingAfterIsDetected() {
        val screen = baseScreen()
        val prompt = checkNotNull(HermesTelegramPrompt.detect(screen))
        assertTrue(prompt.hermesTelegram)
        assertFalse(prompt.terminalReview)
        assertEquals(
            listOf("/answer @1 #1", "/answer @1 #2", "/answer @1 #3", "/skip @1"),
            prompt.choices.map { it.keys },
        )
        val marked = markScreenNeedsYou(listOf(pane), mapOf("p1" to screen)).single()
        assertEquals(Status.NEEDS_YOU, marked.status)
    }

    @Test fun settledOrAnsweredElsewhereNoteAfterBlockIsNoQuestion() {
        val settledVariants = listOf(
            "(a pending prompt was settled)",
            "(a pending prompt was settled)\nList status of each >",
            "(a pending prompt\nwas settled)\nList status of each >",
            "(already answered elsewhere; nothing was sent: already_resolved)\nList status of each >",
        )
        for (tail in settledVariants) {
            val screen = baseScreen() + "\n" + tail
            assertNull("settled tail must not detect a question: $tail", HermesTelegramPrompt.detect(screen))
            assertNull("settled tail must not detect via detectPrompt: $tail", detectPrompt(screen, false, null))
            val marked = markScreenNeedsYou(listOf(pane), mapOf("p1" to screen)).single()
            assertEquals("settled tail must not mark NEEDS_YOU: $tail", Status.UNKNOWN, marked.status)
        }
    }

    @Test fun userOrHermesLineAfterBlockIsNoQuestion() {
        val movedOnVariants = listOf(
            "user> next request",
            "hermes> continuing with the task",
            "user> ",
            "hermes> ",
            "Sent (queued)",
            "No pending approvals or questions.",
            "No pending approvals or questions.\nList status of each >",
        )
        for (tail in movedOnVariants) {
            val screen = baseScreen() + "\n" + tail
            assertNull("moved-on tail must not detect a question: $tail", HermesTelegramPrompt.detect(screen))
            assertNull("moved-on tail must not detect via detectPrompt: $tail", detectPrompt(screen, false, null))
            val marked = markScreenNeedsYou(listOf(pane), mapOf("p1" to screen)).single()
            assertEquals("moved-on tail must not mark NEEDS_YOU: $tail", Status.UNKNOWN, marked.status)
        }
    }

    @Test fun liveReadOnlyPromptNotesStillRenderTerminalReview() {
        val liveNotes = listOf(
            "(this prompt carries no execution generation; it can only be answered in Telegram)",
            "(the herdr-bridge Hermes plugin is not installed and enabled on this gateway; this pane is read and reply only)",
            "(approve and answer need a real terminal on stdin and stdout; refused)",
        )
        for (note in liveNotes) {
            val screen = baseScreen() + "\n" + note + "\nList status of each >"
            val prompt = HermesTelegramPrompt.detect(screen)
            assertNotNull("live read-only note should stay a review card: $note", prompt)
            assertTrue(prompt!!.terminalReview)
            assertTrue(prompt.choices.isEmpty())
        }
    }
}
