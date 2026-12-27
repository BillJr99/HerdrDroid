package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Test

/** 2.2.20: Claude Code 2.1.352's one-question multi-select has no "←/→ to switch" in its key hints, and had no card. */
class LoneMultiSelect2220Test {
    private val screen = checkNotNull(javaClass.getResource("/chat-robust-2219/claude-multiselect-which-ask.ansi")).readText()

    @Test fun aLoneMultiSelectQuestionHasItsCard() {
        val card = detectPrompt(screen, blocked = true, agent = "claude")
        assertNotNull(card)
        assertEquals("Which asks should stop for good? Pick all that apply.", card!!.question)
        // Read here, answered in the terminal: no capture shows what Claude draws after its Submit row.
        assertTrue(card.terminalReview && card.choices.isEmpty())
        val shown = card.shownParts().blocks.joinToString("\n") { it.text }
        for (option in listOf("Permission prompts", "Phone message Yes/No", "Lane deferral questions", "Disk cleanup menus"))
            assertTrue(option, option in shown)
    }

    @Test fun theSameQuestionAnsweredAboveTheInputBoxHasNone() {
        val rule = "─".repeat(93)
        val old = screen.trimEnd() + "\n\n● Done.\n\n$rule\n❯ \n$rule\n"
        assertEquals(null, detectPrompt(old, blocked = false, agent = "claude"))
    }
}
