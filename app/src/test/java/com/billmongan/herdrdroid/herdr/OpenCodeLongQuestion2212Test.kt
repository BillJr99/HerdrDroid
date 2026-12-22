package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.12 (the user: "long question cards must show the whole question and be answerable, for all
 * panes"): OpenCode 2.3.2's question tool with a 1200+ character question (paragraphs, a fenced
 * code block, a markdown table) and three options with long descriptions, captured live in the
 * agent lab (screens/opencode/lab-2.3.2-long-question). Before the fix the wide card showed only
 * the question's last paragraph, and at 60 columns, where the dialog runs past the bottom of the
 * terminal (OpenCode does not scroll it and keeps nothing in scrollback), there was no card at all
 * while herdr reported the pane idle.
 */
class OpenCodeLongQuestion2212Test {
    private fun screen(name: String): String =
        checkNotNull(javaClass.getResource("/screens/opencode/lab-2.3.2-long-question/$name")).readText()

    private fun text(p: Prompt): String = p.shownParts().blocks.joinToString("\n") { it.text }

    private val first = "Start of the long lab question: the release notes for 2.2.12 need one decision before anything is written."
    private val middle = "Context sentence 4 explains one more constraint on how the notes wrap on a narrow phone screen and in the terminal."
    private val last = "End of the long lab question: which layout should the lab pick?"
    private val code = "lab_layout = {'columns': 2, 'wrap': True}"
    private val table = "| 60x21 | short |"
    private val belowNote = "The rest of this dialog is below the bottom of the terminal. Open Terminal to see all of it."

    private fun assertWholeQuestion(name: String, p: Prompt) {
        val t = text(p)
        for (want in listOf(first, middle, last, code, "print(lab_layout)", table, "| 134x47 | tall |"))
            assertTrue("$name: card text lacks \"$want\":\n$t", t.contains(want))
        assertEquals(name, last, p.shownParts().heading)
        assertFalse(name, t.contains("Getting started"))
        assertFalse(name, t.contains("┃"))
    }

    @Test fun theWideCardShowsTheWholeQuestionAndAnswersWithTheOptionDigit() {
        for (name in listOf("134x47.ansi", "134x47.txt")) {
            val p = checkNotNull(detectPrompt(screen(name), true, "opencode"))
            assertFalse(name, p.terminalReview)
            assertEquals(name, listOf("Single column", "Two columns", "Stacked cards"), p.choices.map(Choice::label))
            assertWholeQuestion(name, p)
            assertEquals(name, listOf("2"), menuKeys(p, p.choices[1]))
            // The send guard covers the whole question, its first row included.
            val frame = checkNotNull(p.openCodeQuestionFrame)
            assertTrue(name, frame.contains("┃  Questions") && frame.contains("Start of the long lab question"))
        }
    }

    @Test fun aQuestionWhoseLastOptionsAreBelowTheScreenAnswersTheOptionsItShows() {
        val p = checkNotNull(detectPrompt(screen("60x47.ansi"), false, "opencode"))
        assertFalse(p.terminalReview)
        assertEquals(listOf("Single column", "Two columns"), p.choices.map(Choice::label))
        assertWholeQuestion("60x47.ansi", p)
        assertEquals(listOf("2"), menuKeys(p, p.choices[1]))
        assertNotNull(p.openCodeQuestionFrame)
        assertTrue(text(p).contains(belowNote))
        // Without its styles a numbered row could be a list in the question: shown, not answered.
        val plain = checkNotNull(detectPrompt(screen("60x47.txt"), false, "opencode"))
        assertTrue(plain.terminalReview)
        assertTrue(plain.choices.isEmpty())
        assertWholeQuestion("60x47.txt", plain)
        // A numbered list drawn in the question's own colour is never taken for the options.
        val list = screen("60x47.ansi").replace("\u001B[38;2;128;128;128m\u001B[48;2;20;20;20m2.", "\u001B[38;2;238;238;238m\u001B[48;2;20;20;20m2.")
        assertTrue(checkNotNull(detectPrompt(list, false, "opencode")).terminalReview)
        // herdr calls the pane idle: the screen still marks it as needing you.
        assertEquals(Status.NEEDS_YOU,
            markScreenNeedsYou(listOf(pane(Status.IDLE)), mapOf("pane" to screen("60x47.txt"))).single().status)
        // One changed letter in the question is another card: its keys never go to it.
        val shown = checkNotNull(detectPrompt(screen("60x47.ansi"), false, "opencode"))
        val changed = checkNotNull(detectPrompt(screen("60x47.ansi").replace("Context sentence 3", "Context sentence 9"), false, "opencode"))
        assertFalse(changed.terminalReview)
        assertFalse(cardAnswerStillFits(shown, changed))
        assertTrue(cardAnswerStillFits(shown, checkNotNull(detectPrompt(screen("60x47.ansi"), false, "opencode"))))
    }

    @Test fun aQuestionTallerThanTheScreenShowsWhatFitsAndSendsTheTerminal() {
        for (name in listOf("60x21.ansi", "60x21.txt")) {
            val p = checkNotNull(detectPrompt(screen(name), false, "opencode"))
            assertTrue(name, p.terminalReview)
            assertTrue(name, p.choices.isEmpty())
            val t = text(p)
            for (want in listOf(first, "Context sentence 6 explains one more constraint on", belowNote))
                assertTrue("$name: card text lacks \"$want\":\n$t", t.contains(want))
            assertFalse(name, t.contains("┃"))
        }
        assertEquals(Status.NEEDS_YOU,
            markScreenNeedsYou(listOf(pane(Status.IDLE)), mapOf("pane" to screen("60x21.txt"))).single().status)
    }

    /**
     * Codex's review: a tabbed form whose tab and focus the styles do not prove showed only the
     * question's last paragraph, even with the whole question on screen. Every paragraph between the
     * tab bar and the options reaches the card; it is still answered in Terminal.
     */
    @Test fun anUnprovenTabbedFormShowsEveryParagraphOfItsQuestion() {
        val question = checkNotNull(javaClass.getResource("/screens/opencode/live-2026-11-21/question-2.3.2.txt")).readText()
        val tabbed = question.replace("  ┃  ↑↓ select  enter submit  esc dismiss", "  ┃  ⇆ tab  ↑↓ select  enter confirm  esc dismiss")
            .replace("  ┃  Questions\n  ┃\n", "  ┃  Questions\n  ┃\n  ┃  Database  Cache  Submit\n  ┃\n")
            .replace("  ┃  Which database should the demo use?\n",
                "  ┃  The demo stores its fixtures in one database for every\n  ┃  run.\n  ┃\n  ┃  Which database should the demo use?\n")
        val p = checkNotNull(detectPrompt(tabbed, true, "opencode"))
        assertTrue(p.terminalReview)
        assertTrue(p.choices.isEmpty())
        assertEquals("Which database should the demo use?", p.question)
        val t = text(p)
        for (want in listOf("The demo stores its fixtures in one database for every run.", "Which database should the demo use?"))
            assertTrue("card text lacks \"$want\":\n$t", t.contains(want))
        for (chrome in listOf("Database  Cache  Submit", "Questions", "┃"))
            assertFalse("card text has \"$chrome\":\n$t", t.contains(chrome))
        // 2.2.15 (the user: "It still doesn't render all questions"): the options it shows are listed too, to read.
        assertTrue("card text lacks the options:\n$t", t.contains("1. SQLite (Recommended)") && t.contains("2. Postgres"))
    }

    private fun pane(status: Status) = Pane("pane", "tab", "window", "opencode", status, "", "/work", terminalId = "terminal")
}
