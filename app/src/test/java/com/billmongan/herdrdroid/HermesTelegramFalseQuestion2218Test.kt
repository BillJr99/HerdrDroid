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
 * 2.2.18 (the user, 2026-12-15: "Hermes telegram reports a question but there isn't one please fix in 2.2.18"):
 * the Hermes Telegram pane must report a question or waiting state only for a live pending block,
 * never when the block was settled, answered elsewhere, or followed by a new user/hermes turn.
 */
class HermesTelegramFalseQuestion2218Test {
    private fun baseScreen(): String = checkNotNull(
        javaClass.getResource("/screens/hermes-telegram/false-question-2218/screen.txt")
    ).readText().trimEnd()

    private val pane = Pane("p1", "w1:t1", "w1", null, Status.UNKNOWN, "Hermes Telegram", "/fixture")

    /**
     * Cheap review of 7ccbfcfdc82c, round 4: the moved-on headers are exactly the plugin's own "user>" and
     * "hermes>" (a trailing blank allowed). A "word>" shape rule was tried and dropped live cards, because the
     * pane's own input row is a session title and ">", so any other "name>" row stays the empty input row.
     */
    @Test fun onlyThePluginTurnHeadersAreMovedOnTails() {
        assertNull(HermesTelegramPrompt.detect(baseScreen() + "\nhermes> \n"))
        assertNotNull(HermesTelegramPrompt.detect(baseScreen() + "\nabout>\n"))
    }

    /**
     * Cheap review of 7ccbfcfdc82c, round 4: the live-note list is the plugin's current strings, so a note it
     * does not know ends the card (fail closed) rather than being shown as live.
     */
    @Test fun anUnrecognisedNoteUnderTheBlockEndsTheCard() {
        assertNull(HermesTelegramPrompt.detect(baseScreen() + "\n(some future plugin note)\n"))
        assertNull(HermesTelegramPrompt.detect(baseScreen() + "\nsome future bare note\n"))
    }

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
            "question #1 carries no execution generation; answer it in Telegram",
            "approval #1 carries no execution generation; answer it in Telegram",
            "approve and answer need a real terminal on stdin and stdout; refused",
            "the herdr-bridge Hermes plugin is not installed and enabled on this gateway; " +
                "this pane is read and reply only",
        )
        for (note in liveNotes) {
            val screen = baseScreen() + "\n" + note + "\nList status of each >"
            val prompt = HermesTelegramPrompt.detect(screen)
            assertNotNull("live read-only note should stay a review card: $note", prompt)
            assertTrue(prompt!!.terminalReview)
            assertTrue(prompt.choices.isEmpty())
            val shown = note.removePrefix("(").removeSuffix(")")
            assertTrue("the live note is shown: $note", prompt.shownParts().details.any { it == shown })
        }
    }

    /**
     * Muse review L1 of ffc2bb45cfd2: a bare refusal row is hard-wrapped at the pane's edge, so the
     * whole-row match missed it and the live prompt lost its card on a narrow pane. The whole
     * logical row must be joined back before it is matched.
     */
    @Test fun aWrappedBareRefusalRowStillRendersTheReviewCard() {
        val width = baseScreen().lines().maxOf { it.length }
        val refusals = listOf(
            "approve and answer need a real terminal on stdin and stdout; refused",
            "the herdr-bridge Hermes plugin is not installed and enabled on this gateway; " +
                "this pane is read and reply only",
        )
        for (refusal in refusals) {
            assertTrue("fixture refusal must wrap at the pane width: $refusal", refusal.length > width)
            val screen = baseScreen() + "\n" + refusal.take(width) + "\n" + refusal.drop(width) +
                "\nList status of each >"
            val prompt = HermesTelegramPrompt.detect(screen)
            assertNotNull("a wrapped bare refusal should stay a review card: $refusal", prompt)
            assertTrue(prompt!!.terminalReview)
            assertTrue(prompt.choices.isEmpty())
            assertTrue("the whole refusal is shown: $refusal", prompt.shownParts().details.any { it == refusal })
            val marked = markScreenNeedsYou(listOf(pane), mapOf("p1" to screen)).single()
            assertEquals("a wrapped bare refusal must mark NEEDS_YOU: $refusal", Status.NEEDS_YOU, marked.status)
        }
    }

    /**
     * Cheap review of 130dd9b55eb1 (omp-tmp3 M1): the plugin's unparenthesised no-generation refusals
     * (`approval #N`/`question #N carries no execution generation; answer it in Telegram`, printed when a
     * refused action leaves the prompt pending) are live notes too, so the card must not disappear.
     */
    @Test fun noGenerationRefusalRowsStillRenderTerminalReview() {
        val approval = "> == approval #3 ==\ncommand (redacted by Hermes, shown in full):\n  | echo hi\n" +
            "-- end of command #3 --\nreason: pushes to a remote\n" +
            "choices: once, session, always, deny   (/approve 3 CHOICE, /deny 3)\n"
        val gate = "approve and answer need a real terminal on stdin and stdout; refused"
        val screens = listOf(
            approval + "approval #3 carries no execution generation; answer it in Telegram\nList status of each >",
            approval + "(this prompt carries no execution generation; it can only be answered in Telegram)\nList status of each >",
            approval + gate + "\nList status of each >",
            baseScreen() + "\nquestion #1 carries no execution generation; answer it in Telegram\nList status of each >",
        )
        for (screen in screens) {
            val prompt = HermesTelegramPrompt.detect(screen)
            assertNotNull("a live no-generation note should stay a review card: $screen", prompt)
            assertTrue(prompt!!.terminalReview)
            assertTrue(prompt.choices.isEmpty())
            val marked = markScreenNeedsYou(listOf(pane), mapOf("p1" to screen)).single()
            assertEquals("a live no-generation note must mark NEEDS_YOU: $screen", Status.NEEDS_YOU, marked.status)
        }
    }
}
