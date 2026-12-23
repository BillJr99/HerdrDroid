package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.ChatFallback
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.33: a question or approval always has a whole card or the raw keys, whatever herdr says of the pane. All screens
 * here are invented, in the shape of captured ones ([RenderAll2232Test] sweeps the captured ones themselves).
 */
class WholeOptions2233Test {
    private val copilot = """
        |╭──────────────────────────────────────╮
        |│ Run command                          │
        |│                                      │
        |│ touch sample.txt                     │
        |│                                      │
        |│ Do you want to run this command?     │
        |│                                      │
        |│ ❯ 1. Yes                             │
        |│   2. Yes, and don't ask again for    │
        |│      touch commands in this folder   │
        |│   3. No, and tell Copilot what to    │
        |│      do differently (Esc to stop)    │
        |│                                      │
        |│ ↑↓ to navigate · Enter to select ·   │
        |│ Esc to cancel                        │
        |╰──────────────────────────────────────╯
    """.trimMargin().trim()

    private fun text(c: Choice) = letters(c.label + " " + c.description.orEmpty())

    @Test fun aWrappedApprovalShowsEveryWordItGrants() {
        val card = checkNotNull(detectPrompt(copilot, blocked = true, agent = "copilot"))
        assertEquals(3, card.choices.size)
        assertTrue(card.choices[1].toString(), "touch commands in this folder".let(::letters) in text(card.choices[1]))
        assertTrue(card.choices[2].toString(), "do differently".let(::letters) in text(card.choices[2]))
        // Read again, it is the same card: the check before a tap compares them.
        assertEquals(card, detectPrompt("$copilot\n", blocked = true, agent = "copilot"))
    }

    @Test fun aRowOfTheNextOptionOrTheFooterIsNeverAdded() {
        val card = checkNotNull(detectPrompt(copilot, blocked = true, agent = "copilot"))
        assertEquals("yes", text(card.choices[0]))
        assertFalse("navigate" in text(card.choices[2]))
    }

    @Test fun aHalfDrawnMenuOffersTheKeysWhileTheAgentIsCalledWorking() {
        val menus = mapOf(
            "claude" to "Which size?\n❯ 1. Small\n     the short one\n  2. Large",
            "codex" to "  Pick a size?\n\n  › 1. Small\n    2. Large",
            "opencode" to "┃  Pick a size?\n┃\n┃  1. Small\n┃ ❯ 2. Large",
            "vibe" to "  Run this tool?\n\n  › Yes\n    Yes, always\n    No",
        )
        for ((agent, screen) in menus) {
            assertTrue("$agent\n$screen", showsOpenMenu(screen, agent))
            val reads = QuestionReads()
            var state = QuestionState.READING
            repeat(48) { state = reads.onRead("m", screen, agent, null, false, false, mayWait = false) }
            assertEquals(agent, QuestionState.FAILED, state)
        }
    }

    @Test fun aListInAMessageOrOverTheInputBoxIsNoMenu() {
        val rule = "─".repeat(60)
        val quiet = mapOf(
            "a plain list" to ("claude" to "● Two ways:\n  1. Keep it\n  2. Drop it"),
            "over the box" to ("claude" to "● Two ways:\n  1. Keep it\n  2. Drop it\n\n$rule\n❯ \n$rule\n  ⏵⏵ auto mode on"),
            "an echoed message" to ("claude" to "❯ make it blue\n  and larger\n\n● Working on it"),
            "an echoed numbered message" to ("claude" to "❯ 1. make it blue\n  2. and larger\n\n● On it.\n\n$rule\n❯ \n$rule"),
            "a codex list" to ("codex" to "• Two ways:\n  1. Keep it\n  2. Drop it\n\n› "),
            "a quote" to ("pi" to "> one\n  two\n\nThe text above is a quote."),
        )
        for ((name, s) in quiet) assertFalse(name, showsOpenMenu(s.second, s.first))
    }

    @Test fun aDialogBeingDrawnUnderAClosedOneIsNotTheOldOne() {
        val half = copilot + "\n\n╭──────────────────────────────────────╮\n│ Run command                          │\n│                                      │\n│ Do you want to run this command?     │"
        assertNull(detectPrompt(half, blocked = true, agent = "copilot"))
        // Whole again, it is a card again.
        assertNotNull(detectPrompt("$half\n│                                      │\n│ ❯ 1. Yes                             │\n│   2. No                              │\n│                                      │\n│ ↑↓ to navigate · Enter to select     │\n╰──────────────────────────────────────╯", blocked = true, agent = "copilot"))
    }

    @Test fun whatTheCardCannotReadStillOffersTheKeys() = runBlocking {
        val odd = "Something new\n\n  ❯ Alpha\n    Beta"
        assertTrue(showsOpenMenu(odd, "vibe"))
        assertTrue(ChatFallback.shows(blocked = true, card = null, promptLike = true, armed = false))
    }
}
