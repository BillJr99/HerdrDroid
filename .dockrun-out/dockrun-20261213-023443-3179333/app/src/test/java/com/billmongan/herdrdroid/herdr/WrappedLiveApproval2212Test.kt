package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WrappedLiveApproval2212Test {
    @Test fun codexOptionWrapFromTheCapturedPickerCanBeRecovered() = runBlocking {
        val prompt = recover(codexHistory(completeLabel = true), 3, "codex")
        assertTrue("The reconstructed command and its two native keys should be actionable.", prompt.recoveredClippedApproval)
        assertTrue(prompt.choices[1].label.contains("detached-005"))
        assertEquals(listOf("p"), menuKeys(prompt, prompt.choices[1]))
        assertTrue(prompt.shownParts().blocks.any { it.kind == QKind.COMMAND && it.text.contains("first line") })
        assertEquals("1", prompt.selected)
    }

    @Test fun missingCapturedShortcutKeepsEvenACompleteCommandInReview() = runBlocking {
        val prompt = recover(codexHistory(completeLabel = false), 3, "codex")
        assertFalse(prompt.recoveredClippedApproval)
        assertTrue(prompt.terminalReview)
    }

    private fun codexHistory(completeLabel: Boolean): List<String> {
        val options = lines("codex/live-2026-11-26-tall/first-visible.ansi")
            .dropWhile { !stripAnsi(it).trimStart().startsWith("› 1.") }
            .map { row ->
                // The original capture also clips the end of the standing approval label.
                // Supply the closing delimiter and shortcut for the complete-menu case.
                if (completeLabel && stripAnsi(row).trimEnd().endsWith("detached-005")) row.trimEnd() + "` (p)" else row
            }
        return listOf("  Would you like to run the following command?", "",
            "  \$ printf 'first line' &&", "    printf 'last line'") + options
    }

    @Test fun agyOptionWrapFromTheCapturedPickerCanBeRecovered() = runBlocking {
        val options = lines("agy/captured-1.5.18-tall/clipped-a.txt")
            .dropWhile { !it.trimStart().startsWith("> 1.") }
        val history = listOf("Requesting permission for:", "",
            "   printf 'complete command'", "", "Run this command?") + options
        val prompt = recover(history, 4, "agy")
        assertTrue(prompt.recoveredClippedApproval)
        assertEquals(4, prompt.choices.size)
        assertTrue(prompt.choices[1].label.contains("start with 'printf'"))
    }

    @Test fun theCapturedCodexAbbreviationRemainsReviewOnly() = runBlocking {
        val raw = lines("codex/live-2026-11-26-tall/first-recent.ansi").dropWhile {
            !stripAnsi(it).trimStart().startsWith("Would you like to run")
        }
        val prompt = recover(raw, 26, "codex")
        assertFalse(prompt.recoveredClippedApproval)
        assertTrue(prompt.terminalReview)
    }

    @Test fun anInlineOrTrailingAbbreviationNeverGrantsAnswerKeys() = runBlocking {
        for (abbreviation in listOf("[… 77 lines] ^a view all", "printf fixture...")) {
            val history = listOf("  Would you like to run the following command?", "  \$ printf complete",
                "    $abbreviation", "› 1. Yes, proceed (y)", "  2. No, cancel",
                "  Press enter to confirm or esc to cancel")
            val prompt = recover(history, 2, "codex")
            assertFalse(abbreviation, prompt.recoveredClippedApproval)
            assertTrue(abbreviation, prompt.terminalReview)
        }
    }

    private suspend fun recover(rows: List<String>, clippedRows: Int, agent: String): Prompt {
        val viewport = rows.drop(clippedRows).joinToString("\n") + "\n\n"
        val history = rows.joinToString("\n")
        val recovered = completeClippedDialog(viewport, true, agent, null) { history }
        return checkNotNull(detectPrompt(recovered, true, agent))
    }

    private fun lines(relative: String) =
        checkNotNull(javaClass.getResource("/screens/$relative")).readText().lines()
}
