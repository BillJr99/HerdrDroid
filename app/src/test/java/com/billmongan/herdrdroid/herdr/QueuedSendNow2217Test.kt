package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.17: "Send immediately" on a greyed (queued) message in a Claude pane. The block is
 * [com.billmongan.herdrdroid.AppViewModel.sendImmediatelyBlock]: it must return null when
 * connected, no question is pending, and the latest read offers [ClaudeOffer.QueuedOnly], and
 * [com.billmongan.herdrdroid.AppViewModel.sendPendingImmediately] must route Claude to
 * askClaudeSendNow (the Ctrl+Enter confirmation) instead of pushUntilTaken (the Ctrl+B loop,
 * which never runs for Claude). 2.2.18 (the user, 2026-12-15: "Yes, send it now"): a movable
 * foreground task ([ClaudeOffer.Ready] for Background) no longer keeps Send immediately off;
 * [claudeSendNowOffer] offers the queue then too (see SendNowGreyed2218Test).
 *
 * The offers are checked here on the real 2.1.334 captures, as in [ClaudeSendNow2213Test];
 * the view model itself is exercised in BackgroundVm228Test, whose fixture drives a real
 * AppViewModel. Other agents keep the [backgroundSupport] reason, unchanged.
 */
class QueuedSendNow2217Test {
    private fun cap(n: String) = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.334-queued/$n.ansi")).readText()
    private val writing = cap("queued-while-writing")
    private val behindTask = cap("queued-behind-foreground-task")
    private val afterCtrlEnter = cap("after-ctrl-enter")

    @Test fun queuedOnlyEnablesSendImmediatelyForClaude() {
        val offer = claudeKeyOffer(writing, draftHold = null, dialogOpen = false)
        assertTrue(offer.toString(), offer is ClaudeOffer.QueuedOnly)
        assertEquals(listOf("❯ queued: then summarize it in one line"), (offer as ClaudeOffer.QueuedOnly).queued)
    }

    @Test fun readyOfferAlsoOffersSendNowForTheQueue() {
        val offer = claudeKeyOffer(behindTask, draftHold = null, dialogOpen = false)
        assertTrue(offer.toString(), offer is ClaudeOffer.Ready)
        // 2.2.18: was pinned off ("stays on the Background button"); the user chose to send it now.
        assertTrue(claudeSendNowOffer(behindTask, null, false) is ClaudeOffer.QueuedOnly)
    }

    @Test fun refusedOffersKeepSendImmediatelyBlocked() {
        // After Ctrl+Enter nothing is queued any more; a draft or a dialog also refuses.
        // 2.2.18: sendImmediatelyBlock gives Claude's own reason for these.
        assertTrue(claudeKeyOffer(afterCtrlEnter, null, false) is ClaudeOffer.Refused)
        assertTrue(claudeKeyOffer(writing, "a draft", false) is ClaudeOffer.Refused)
        assertTrue(claudeKeyOffer(writing, null, true) is ClaudeOffer.Refused)
        assertNotNull(backgroundSupport("claude", "Claude"))
    }

    @Test fun otherAgentsKeepTheirBackgroundSupportAnswer() {
        assertNull(backgroundSupport("grok", "Grok"))
        assertNull(backgroundSupport("agy", "Agy"))
        assertNotNull(backgroundSupport("opencode", "OpenCode"))
        assertNotNull(backgroundSupport("muse", "Muse"))
        assertNotNull(backgroundSupport("codex", "Codex"))
        // The manual Background button still passes for Claude; Send immediately does not
        // press Ctrl+B, it goes through askClaudeSendNow instead.
        assertNull(backgroundSupport("claude", "Claude", manual = true))
    }
}
