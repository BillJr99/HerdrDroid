package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 2.2.33: question and approval screens with one simulated change: other text above the dialog, or a dialog that is not
 * drawn to its end yet. The card must stay the one of the open dialog.
 */
class CardBreakQuestions2233Test {
    private fun screen(path: String) = checkNotNull(javaClass.getResource("/screens/$path")) { path }.readText()
    private fun card(text: String, path: String) = detectPrompt(text, true, path.substringBefore('/'))?.forCard()
    private fun options(p: Prompt?) = p?.choices?.map { it.label }
    private val oldList = "● Pick one of these:\n  1. Alpha option\n  2. Beta option\n  3. Gamma option\n\n"

    /** A tap on the card's first row would answer the dialog's "Yes" while the card says "Alpha option". */
    @Test fun aListInTheChatDoesNotReplaceTheOpenDialogsOptions() {
        for (path in listOf("pi/sim/rm-gate.ansi", "vibe/derived-1.4.9/0801-trust-this-folder.txt")) {
            val text = screen(path)
            assertEquals(path, listOf("Yes", "No"), options(card(text, path)))
            assertEquals("$path under an older list", listOf("Yes", "No"), options(card(oldList + text, path)))
        }
    }

    @Test fun aListInTheChatIsNoPartOfTheQuestion() {
        val wrong = listOf("codex/captured-2026-11-13/run-command.txt", "codex/captured-2026-11-14/edit-approval.txt",
            "agy/derived-1.4.9/1101-run-command.txt").filter { "Alpha option" in card(oldList + screen(it), it)?.question.orEmpty() }
        assertEquals(emptyList<String>(), wrong)
    }

    /** A read between two rows of a redraw: the last options are not there yet, so the card must not count as whole. */
    @Test fun aHalfDrawnQuestionDoesNotCountAsWhole() {
        val wrong = listOf("opencode/sim/question-narrow.ansi", "opencode/captured-2.2.13-question/question-down.visible.ansi",
            "opencode/lab-2.3.2-long-question/60x47.ansi", "grok/captured-2214-cross-harness/question.ansi").filter { path ->
            val text = screen(path)
            val whole = options(card(text, path))
            val rows = text.trimEnd('\n').split("\n")
            (1..12).any { cut ->
                val part = rows.dropLast(cut).joinToString("\n")
                val half = card(part, path)
                half != null && half.choices.isNotEmpty() && options(half) != whole &&
                    questionRead(part, half, path.substringBefore('/'), null, true).let { it.topped && it.complete }
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** Rows that end in spaces up to the pane's width look the same on the screen, so what is to be approved must stay on the card. */
    @Test fun trailingSpacesDoNotHideWhatIsApproved() {
        val wrong = listOf("bash-approval", "mcp-approval", "webfetch-approval").map { "claude/captured-2.1.332-$it/screen.ansi" }.filter { path ->
            val text = screen(path)
            val rows = text.trimEnd('\n').split("\n")
            val width = rows.maxOf { stripAnsi(it).length }
            val padded = rows.joinToString("\n") { it + " ".repeat(width - stripAnsi(it).length) }
            card(padded, path)?.question != card(text, path)?.question
        }
        assertEquals(emptyList<String>(), wrong)
    }
}
