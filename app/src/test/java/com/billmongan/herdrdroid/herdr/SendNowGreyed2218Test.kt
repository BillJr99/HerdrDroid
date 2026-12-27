package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.18, card hd2218-sendnow-greyed (the user: "Send immediately is greyed out please fix in 2.2.18"; menu answer
 * "Yes, send it now"). Send now, Claude's own Ctrl+Enter, takes Claude's queued messages into the running turn,
 * also while Claude runs a task; queue detection survives a long or blank-row message; agents with no key that
 * sends a queued message sooner do not show the item at all. Real Claude Code 2.1.334 captures.
 */
class SendNowGreyed2218Test {
    private fun cap(n: String) = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.334-queued/$n.ansi")).readText()
    private val writing = cap("queued-while-writing")
    private val behindTask = cap("queued-behind-foreground-task")
    private val afterCtrlEnter = cap("after-ctrl-enter")
    private val queuedLine = "queued: then summarize it in one line"

    // -- Cause 2: a running task no longer keeps Send now off --

    @Test fun sendNowIsOfferedWhileClaudeRunsATask() {
        val offer = claudeSendNowOffer(behindTask, draftHold = null, dialogOpen = false)
        assertTrue(offer.toString(), offer is ClaudeOffer.QueuedOnly)
        assertEquals(listOf("❯ queued note one: after this, also print the date"), (offer as ClaudeOffer.QueuedOnly).queued)
        assertTrue(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, behindTask))
        // Background still sees the one task it can move.
        assertTrue(claudeKeyOffer(behindTask, null, false) is ClaudeOffer.Ready)
    }

    @Test fun sendNowIsOfferedWithNoTaskToo() {
        assertTrue(claudeSendNowOffer(writing, null, false) is ClaudeOffer.QueuedOnly)
    }

    @Test fun sendNowKeepsItsSafetyChecks() {
        // A draft, a dialog, no queue, or an idle Claude: no key, with Claude's own reason.
        for (o in listOf(
            claudeSendNowOffer(behindTask, "a draft", false),
            claudeSendNowOffer(behindTask, null, true),
            claudeSendNowOffer(afterCtrlEnter, null, false),
            claudeSendNowOffer(writing.replace("esc to interrupt", "? for shortcuts"), null, false),
        )) {
            assertTrue(o.toString(), o is ClaudeOffer.Refused)
            assertFalse((o as ClaudeOffer.Refused).why, o.why.contains("Background"))
        }
    }

    // -- Cause 3: a queued message past 12 rows, or with a blank row, keeps the queue --

    private fun withMessage(rows: List<String>) = writing.replace(queuedLine, rows.joinToString("\n"))

    @Test fun aMessageWrappedPastTwelveRowsIsStillQueued() {
        val rows = listOf("queued: first row") + (1..15).map { "  wrapped row $it" }
        val s = withMessage(rows)
        assertEquals(listOf("❯ " + rows.joinToString("\n")), claudeQueuedMessages(s))
        assertTrue(claudeSendNowOffer(s, null, false) is ClaudeOffer.QueuedOnly)
        assertTrue(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, s))
    }

    @Test fun aBlankRowInsideAMessageIsPartOfIt() {
        val s = withMessage(listOf("queued: first paragraph", "", "  second paragraph"))
        assertEquals(listOf("❯ queued: first paragraph\n\n  second paragraph"), claudeQueuedMessages(s))
        assertTrue(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, s))
    }

    @Test fun twoBlankRowsOrAnOrphanMarkerStillGiveNoQueue() {
        val gap = withMessage(listOf("queued: first paragraph", "", "", "  second paragraph"))
        assertNull(claudeQueuedIdentity(gap))
        assertFalse(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, gap))
        val orphan = writing.replace("❯ $queuedLine", "  has been told is good but has not yet tested, again.")
        assertNull(claudeQueuedIdentity(orphan))
    }

    // -- Cause 4: no greyed item for agents with no key --

    @Test fun sendImmediatelyIsHiddenForAgentsWithNoKey() {
        for (a in listOf("claude", "grok", "agy", "opencode", "muse")) assertTrue(a, sendImmediatelyOffered(a))
        for (a in listOf("codex", "pi", "omp", "kiro", "vibe", "copilot", null)) assertFalse(a.toString(), sendImmediatelyOffered(a))
    }

    // Coordinator follow-up: the item's subtitle says what Claude's path really does.
    @Test fun claudesSubtitleSaysItSendsIntoTheTurn() {
        assertEquals("Sends queued messages into Claude's running turn (its send-now key, after you confirm)", sendImmediatelyNote("claude"))
        assertFalse(sendImmediatelyNote("claude").contains("background"))
        assertEquals("Moves running commands to the background until it goes", sendImmediatelyNote("grok"))
    }

    // -- Claude Code 2.1.346 (captured live by the remove-queued lane): "ctrl+x ctrl+s to send now", stacked queue --

    private fun cap346(n: String) = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.346-queued/$n.ansi")).readText()
    private val one346 = cap346("one-queued")
    private val two346 = cap346("q-two-queued")

    @Test fun newHintSendsCtrlXCtrlS() {
        val offer = claudeSendNowOffer(one346, null, false)
        assertTrue(offer.toString(), offer is ClaudeOffer.QueuedOnly)
        offer as ClaudeOffer.QueuedOnly
        assertEquals(ClaudeTaskKey.CTRL_X_CTRL_S, offer.sendKey)
        assertEquals(listOf("❯ queued one: then summarize it in one line"), offer.queued)
        assertTrue(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, one346))
    }

    @Test fun oldHintKeepsCtrlEnter() {
        assertEquals(ClaudeTaskKey.CTRL_ENTER, (claudeSendNowOffer(writing, null, false) as ClaudeOffer.QueuedOnly).sendKey)
        assertEquals(ClaudeTaskKey.CTRL_ENTER, (claudeSendNowOffer(behindTask, null, false) as ClaudeOffer.QueuedOnly).sendKey)
    }

    @Test fun stackedQueueGivesEveryMessageButNotTheSentPrompt() {
        val offer = claudeSendNowOffer(two346, null, false)
        assertTrue(offer.toString(), offer is ClaudeOffer.QueuedOnly)
        assertEquals(listOf("❯ queued one: then summarize it in one line", "❯ queued two: and give it a title"), (offer as ClaudeOffer.QueuedOnly).queued)
        assertEquals(ClaudeTaskKey.CTRL_X_CTRL_S, offer.sendKey)
        assertTrue(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, two346))
    }

    @Test fun aStackedQueueWithoutStylesIsNotGuessed() {
        // Without styles the sent prompt and a queued row look alike, so the queue is not read at all.
        val plain = stripAnsi(two346)
        assertNull(claudeQueuedIdentity(plain))
        assertTrue(claudeSendNowOffer(plain, null, false) is ClaudeOffer.Refused)
    }

    @Test fun anUnknownSendNowKeyIsHiddenWithItsReason() {
        val s = one346.replace("ctrl+x ctrl+s to send now", "ctrl+q to send now")
        val offer = claudeSendNowOffer(s, null, false)
        assertTrue(offer.toString(), offer is ClaudeOffer.Refused)
        offer as ClaudeOffer.Refused
        assertTrue(offer.hide)
        assertTrue(offer.why, offer.why.contains("ctrl+q"))
        assertFalse(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, s))
    }

    @Test fun theConfirmationNamesTheKey() {
        assertTrue(claudeSendNowConfirmText("Claude", 1, ClaudeTaskKey.CTRL_X_CTRL_S).contains("Ctrl+X Ctrl+S"))
        assertTrue(claudeSendNowConfirmText("Claude", 1).contains("Ctrl+Enter"))
    }
}
