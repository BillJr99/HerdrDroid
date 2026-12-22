package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.ARROW_FAILED_READ_REFUSAL
import com.billmongan.herdrdroid.ARROW_UNVERIFIED_CARD_REFUSAL
import com.billmongan.herdrdroid.CARD_MAY_HAVE_SENT
import com.billmongan.herdrdroid.CLIPPED_NOTE
import com.billmongan.herdrdroid.CURRENT_CARD_NOTE
import com.billmongan.herdrdroid.FREE_TEXT_FIELD_HOLDS_TEXT
import com.billmongan.herdrdroid.FREE_TEXT_NO_CHECK
import com.billmongan.herdrdroid.OCCUPANT_REFUSAL
import com.billmongan.herdrdroid.QUESTION_GONE_NOTE
import com.billmongan.herdrdroid.QUESTION_UNVERIFIED_NOTE
import com.billmongan.herdrdroid.TERMINAL_INPUT_REFUSAL
import com.billmongan.herdrdroid.VIEW_SWITCH_REFUSAL
import com.billmongan.herdrdroid.herdr.CLIPPED_TOP_UNAVAILABLE_NOTE
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.UNREAD_SCREEN
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.hasRealDialogSignal
import com.billmongan.herdrdroid.herdr.readingQuestionCard
import com.billmongan.herdrdroid.herdr.unreadQuestionCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.19 (the user: "Terminal view often works when chat view doesn't make this really robust make it work";
 * "no refusals no failed renders"): every state that used to leave Chat with no way to answer now offers the
 * raw-key panel ([ChatFallback]); every refusal notice arms it.
 */
class ChatRobust2219Test {
    private fun res(name: String) = checkNotNull(javaClass.getResource("/chat-robust-2219/$name")).readText().replace("\r", "")
    private val yesNo = listOf(Choice("Yes", "1", false), Choice("No", "2", false))
    private val confident = Prompt("Proceed?", yesNo)

    @Test fun everyFormerRefusalArmsThePanel() {
        val refusals = listOf(
            TERMINAL_INPUT_REFUSAL, ARROW_UNVERIFIED_CARD_REFUSAL, ARROW_FAILED_READ_REFUSAL, VIEW_SWITCH_REFUSAL,
            QUESTION_UNVERIFIED_NOTE, QUESTION_GONE_NOTE, CURRENT_CARD_NOTE, FREE_TEXT_NO_CHECK, FREE_TEXT_FIELD_HOLDS_TEXT,
            CLIPPED_NOTE, CARD_MAY_HAVE_SENT, OCCUPANT_REFUSAL,
            "The current answer field could not be verified. Wait for the card to refresh and try again.",
            "The app couldn't verify the question, so your text was not sent.",
            "The app can't verify a shortcut that moves a running OpenCode task to the background. Use Terminal.",
        )
        refusals.forEach { r ->
            assertTrue("arms: $r", ChatFallback.isRefusal(r))
            // Armed, the panel shows even under a confident card: a refused card send always has a way forward.
            assertTrue("panel after: $r", ChatFallback.shows(blocked = true, prompt = confident, promptLike = true, armed = true))
        }
    }

    @Test fun ordinaryNoticesDoNotArm() {
        listOf("Sent.", "Updated to the question on screen now. Nothing was sent; check it and tap again.", null, "")
            .forEach { assertFalse("$it", ChatFallback.isRefusal(it)) }
    }

    @Test fun everyDeadEndCardShowsThePanel() {
        val deadEnds = mapOf(
            "unread question" to unreadQuestionCard("Claude"),
            "reading question" to readingQuestionCard("Claude"),
            "unread screen" to unreadQuestionCard("Claude").copy(region = listOf(UNREAD_SCREEN)),
            "can't verify details" to Prompt("Proceed?", yesNo, terminalReview = true),
            "top off screen" to Prompt(CLIPPED_TOP_UNAVAILABLE_NOTE, yesNo, terminalReview = true, topOffScreen = true),
            "clipped command" to Prompt("Run this?", yesNo, clipped = true),
            "options unreadable" to Prompt("Pick one", emptyList(), region = listOf("1) a", "2) b")),
            "sessions list" to Prompt("Claude's sessions", yesNo, claudeBackground = true),
        )
        deadEnds.forEach { (name, p) ->
            assertFalse(name, ChatFallback.confident(p))
            assertTrue(name, ChatFallback.shows(blocked = true, prompt = p, promptLike = false, armed = false))
            assertTrue("$name, before herdr says blocked", ChatFallback.shows(blocked = false, prompt = p, promptLike = false, armed = false))
        }
        // Blocked with no card at all (the parser read nothing, or an error hid it), or a prompt-like screen.
        assertTrue(ChatFallback.shows(blocked = true, prompt = null, promptLike = false, armed = false))
        assertTrue(ChatFallback.shows(blocked = false, prompt = null, promptLike = true, armed = false))
    }

    @Test fun aConfidentCardOrAnIdlePaneShowsNoPanel() {
        assertTrue(ChatFallback.confident(confident))
        assertFalse(ChatFallback.shows(blocked = true, prompt = confident, promptLike = true, armed = false))
        assertFalse(ChatFallback.shows(blocked = false, prompt = null, promptLike = false, armed = false))
    }

    @Test fun pendingOnlyWhileAQuestionIsStillBeingRead() {
        assertTrue(ChatFallback.pending(readingQuestionCard("Claude"), promptLike = false))
        assertTrue(ChatFallback.pending(null, promptLike = true))
        assertFalse(ChatFallback.pending(confident, promptLike = true))
        assertFalse(ChatFallback.pending(unreadQuestionCard("Claude"), promptLike = true))
        assertFalse(ChatFallback.pending(null, promptLike = false))
    }

    /** Live captures from the lane's own claude and opencode tmp tabs (2026-12-17), including prompts no parser knows. */
    @Test fun liveCapturesAlwaysOfferAnAnswer() {
        // Claude Code 2.1.352's two-question Ask: the parser reads a confident card; no panel unless a send is refused.
        val ask = res("claude-ask-region.ansi")
        val askCard = detectPrompt(ask, blocked = true, agent = "claude")
        assertTrue("claude ask parses", ChatFallback.confident(askCard))
        assertTrue(hasRealDialogSignal(ask, "claude"))
        assertFalse(ChatFallback.shows(true, askCard, true, armed = false))
        assertTrue(ChatFallback.shows(true, askCard, true, armed = true))
        assertEquals(listOf("1", "2", "3"), ChatFallback.numberKeys(ChatFallback.snapshot(ask)))

        // A shell select menu, a y/N read and OpenCode's command palette, which no agent's parser was written for:
        // whatever a parser makes of them, the waiting pane has either a confident card or the panel, never neither.
        for ((file, agent) in listOf("shell-select-menu.ansi" to "claude", "shell-yn-prompt.ansi" to "claude",
            "opencode-command-palette.ansi" to "opencode")) {
            val screen = res(file)
            val card = detectPrompt(screen, blocked = true, agent = agent)
            val promptLike = hasRealDialogSignal(screen, agent)
            assertTrue(file, ChatFallback.confident(card) || ChatFallback.shows(blocked = true, prompt = card, promptLike = promptLike, armed = false))
            // And a refused send on any of them always brings the panel.
            assertTrue(file, ChatFallback.shows(blocked = true, prompt = card, promptLike = promptLike, armed = true))
            assertTrue(file, ChatFallback.snapshot(screen).isNotEmpty())
        }
        // Claude Code 2.1.352's one-question multi-select Ask with long descriptions (the one the user could not answer
        // in either view, 2026-12-17): a confident card or the panel, and the panel's keys include every row.
        val multi = res("claude-multiselect-which-ask.ansi")
        val multiCard = detectPrompt(multi, blocked = true, agent = "claude")
        assertTrue(hasRealDialogSignal(multi, "claude"))
        assertTrue(ChatFallback.confident(multiCard) || ChatFallback.shows(true, multiCard, true, armed = false))
        assertEquals(listOf("1", "2", "3", "4", "5"), ChatFallback.numberKeys(ChatFallback.snapshot(multi)))
        assertTrue(ChatFallback.navigationOnly(listOf("down")) && ChatFallback.navigationOnly(listOf("space")))
        assertFalse(ChatFallback.navigationOnly(listOf("enter")) || ChatFallback.navigationOnly(listOf("1")) ||
            ChatFallback.navigationOnly(listOf("esc")) || ChatFallback.navigationOnly(emptyList()))
        // The palette is no question card at all: the panel is the way to answer it while the pane waits.
        assertFalse(ChatFallback.confident(detectPrompt(res("opencode-command-palette.ansi"), blocked = true, agent = "opencode")))
        assertEquals(listOf("1", "2", "3"), ChatFallback.numberKeys(ChatFallback.snapshot(res("shell-select-menu.ansi"))))
        assertTrue(ChatFallback.snapshot(res("shell-yn-prompt.ansi")).last().contains("[y/N]"))
    }
}
