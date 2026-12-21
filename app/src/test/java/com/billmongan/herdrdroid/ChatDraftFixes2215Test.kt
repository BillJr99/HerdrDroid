package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.15, agy's review of PR #38: a chat answer draft never goes to another agent, session or server without a
 * visible choice (F1); the reasons enqueue gives are not overwritten (F2); the in-flight retry re-reads the
 * question, checks the server and runs once per pane (F3); plus the 20 s retry and plain-text queued fallbacks.
 */
@RunWith(AndroidJUnit4::class)
class ChatDraftFixes2215Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun res(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()
    private fun claude(name: String) = res("/screens/claude/captured-2214-robust/$name.ansi")

    private fun fixture(frame: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", frame)
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun AppViewModel.setState(name: String, value: Any?) {
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(this) as MutableState<Any?>).value = value
    }

    private fun SuccessiveCardAnswerTest.Fixture.draftFor(): Pair<AppViewModel.ChatAnswerDraft, AppViewModel.CardTarget> {
        readSelectedPane()
        val target = checkNotNull(vm.cardTarget("p1"))
        val card = checkNotNull(com.billmongan.herdrdroid.herdr.detectPrompt(vm.paneText, blocked = true, agent = "claude")).forCard()
        val draft = AppViewModel.ChatAnswerDraft(target, card, card.choices.single { it.label == "Type something." }, "Compact ledger")
        vm.setChatAnswerDraft("fixture", "p1", draft)
        return draft to target
    }

    // F1: another occupant is in the pane: nothing is sent, the reason shows, and Send anyway / Keep draft are offered.
    @Test fun aDraftNeverGoesToAnotherOccupantWithoutAChoice() = fixture(claude("second")) {
        val (draft, _) = draftFor()
        status(Status.NEEDS_YOU, sessionId = "other-session")
        val now = checkNotNull(vm.cardTarget("p1"))
        var delivered = false
        vm.sendChatAnswerDraft(now, draft.prompt, draft) { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertFalse(delivered)
        assertTrue(sent.isEmpty())
        assertEquals(CHAT_DRAFT_OCCUPANT_CHANGED, vm.notice)
        assertNotNull(vm.chatDraftMismatch)
        assertEquals(draft, vm.chatAnswerDraft("fixture", "p1"))
        vm.keepChatDraft()
        assertNull(vm.chatDraftMismatch)
        assertEquals("the draft is kept", draft, vm.chatAnswerDraft("fixture", "p1"))
    }

    @Test fun sendAnywayDeliversTheDraftToTheNewOccupantInOneTap() = fixture(claude("second")) {
        val (draft, _) = draftFor()
        status(Status.NEEDS_YOU, sessionId = "other-session")
        vm.sendChatAnswerDraft(checkNotNull(vm.cardTarget("p1")), draft.prompt, draft) { }
        assertNotNull(vm.chatDraftMismatch)
        frame = claude("after-cancel")
        var delivered = false
        vm.sendChatDraftAnyway(null) { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(delivered)
        assertEquals(listOf("text:Compact ledger", "enter"), sent)
        assertNull(vm.chatDraftMismatch)
    }

    // F1 (cleared composer path): the occupant changed under a stale target: never queued unbound, never sent.
    @Test fun aClearedComposerSendToAChangedOccupantQueuesAndSendsNothing() = fixture(claude("second")) {
        val (draft, target) = draftFor()
        frame = claude("after-cancel")
        status(Status.NEEDS_YOU, sessionId = "other-session")
        vm.sendChatAnswerDraft(target, null, draft) { }
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(sent.isEmpty())
        assertTrue(vm.queued.isEmpty())
        assertNotNull(vm.chatDraftMismatch)
        assertEquals(CHAT_DRAFT_OCCUPANT_CHANGED, vm.notice)
    }

    // F2 plus the plain-text queued fallback for a clipped card: refused enqueue keeps its own reason.
    @Test fun aRefusedQueueKeepsItsOwnReasonNotStillWaiting() = fixture(claude("second")) {
        val (draft, target) = draftFor()
        val clipped = draft.prompt.copy(clipped = true)
        val stale = target.copy(pane = target.pane.copy(cwd = "/elsewhere"))
        val d = draft.copy(target = stale)
        vm.setChatAnswerDraft("fixture", "p1", d)
        vm.sendChatAnswerDraft(stale, clipped, d) { }
        assertEquals(QUEUED_OCCUPANT_CHANGED, vm.notice)
        assertEquals(d, vm.chatAnswerDraft("fixture", "p1"))
    }

    @Test fun aClippedCardQueuesTheDraftAsPlainTextBehindTheQuestion() = fixture(claude("second")) {
        val (draft, target) = draftFor()
        val clipped = draft.prompt.copy(clipped = true)
        var delivered = false
        vm.sendChatAnswerDraft(target, clipped, draft) { delivered = true }
        assertTrue(delivered)
        assertEquals(listOf("Compact ledger"), vm.queued.map { it.text })
        assertNull("consumed", vm.chatAnswerDraft("fixture", "p1"))
        assertTrue(sent.isEmpty())
    }

    /** 2.2.18 (the user, 2026-12-15: "No need for a queued yellow banner"): the send still queues, but no note shows. */
    @Test fun aQueuedDraftShowsNoQueuedNote() = fixture(claude("second")) {
        val (draft, target) = draftFor()
        var delivered = false
        // No card prompt passed: this is the cleared-composer path (sendClearedAnswerDraft). The agent is still
        // busy on its open question, so the send cannot go straight in and is queued behind it.
        vm.sendChatAnswerDraft(target, null, draft) { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(delivered)
        assertEquals(listOf("Compact ledger"), vm.queued.map { it.text })
        assertTrue(sent.isEmpty())
        assertNull("no queued note at all: ${vm.notice}", vm.notice)
    }

    @Test fun aReviewedCardQueuesTheDraftAsPlainTextBehindTheQuestion() = fixture(claude("second")) {
        val (draft, target) = draftFor()
        val review = draft.prompt.copy(terminalReview = true)
        var delivered = false
        vm.sendChatAnswerDraft(target, review, draft) { delivered = true }
        assertTrue(delivered)
        assertEquals(listOf("Compact ledger"), vm.queued.map { it.text })
    }

    @Test fun aWriteInThatNoLongerFitsQueuesAsPlainText() = fixture(claude("second")) {
        val (draft, target) = draftFor()
        // The question now has no write-in row at all: the draft's write-in no longer fits.
        val other = draft.prompt.copy(choices = draft.prompt.choices.filterNot { it.label == "Type something." },
            question = "A different question?")
        var delivered = false
        vm.sendChatAnswerDraft(target, other, draft) { delivered = true }
        assertTrue(delivered)
        assertEquals(listOf("Compact ledger"), vm.queued.map { it.text })
        assertTrue(sent.isEmpty())
    }

    // F3 / the 20 s retry: while an answer is in flight Send waits and retries, one loop per pane.
    private fun SuccessiveCardAnswerTest.Fixture.inFlight(on: Boolean) =
        vm.setState("answeringCards", if (on) setOf("fixture" to "p1") else emptySet<Pair<String, String>>())

    @Test fun oneRetryLoopPerPaneAndItReReadsTheQuestion() = fixture(claude("second")) {
        val (draft, target) = draftFor()
        inFlight(true)
        var delivered = false
        repeat(3) { vm.sendChatAnswerDraft(target, draft.prompt, draft) { delivered = true } }
        assertEquals("one retry per (server, pane)", 1, vm.chatDraftRetries.size)
        // The question is gone while it waited: the retry delivers through the cleared composer, not the stale card.
        frame = claude("after-cancel")
        readSelectedPane()
        inFlight(false)
        drainWithTime { delivered }
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(delivered)
        assertEquals(listOf("text:Compact ledger", "enter"), sent)
        assertTrue(vm.chatDraftRetries.isEmpty())
    }

    @Test fun theRetryGivesUpAfterTwentySecondsWithAVisibleNote() = fixture(claude("second")) {
        val (draft, target) = draftFor()
        inFlight(true)
        vm.sendChatAnswerDraft(target, draft.prompt, draft) { }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(CHAT_DRAFT_RETRY_MS * (CHAT_DRAFT_RETRY_MAX + 1)))
        assertEquals(CHAT_DRAFT_STILL_WAITING, vm.notice)
        assertEquals(draft, vm.chatAnswerDraft("fixture", "p1"))
        assertTrue(vm.chatDraftRetries.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun theRetryNeverSendsFromTheBackground() = fixture(claude("second")) {
        val (draft, target) = draftFor()
        inFlight(true)
        var delivered = false
        vm.sendChatAnswerDraft(target, draft.prompt, draft) { delivered = true }
        vm.setState("foreground", false)
        inFlight(false)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(3_000))
        assertFalse(delivered)
        assertTrue(sent.isEmpty())
    }

    private fun SuccessiveCardAnswerTest.Fixture.mismatchedDraft(): AppViewModel.ChatAnswerDraft {
        val (draft, _) = draftFor()
        status(Status.NEEDS_YOU, sessionId = "other-session")
        vm.sendChatAnswerDraft(checkNotNull(vm.cardTarget("p1")), draft.prompt, draft) { }
        assertNotNull(vm.chatDraftMismatch)
        return draft
    }

    private fun SuccessiveCardAnswerTest.Fixture.panes(p: com.billmongan.herdrdroid.herdr.Pane) = vm.setState("panes", listOf(p))

    // agy D1: Send anyway is only for a real agent pane.
    @Test fun aProbePaneIsNeverOfferedTheDraft() = fixture(claude("second")) {
        val (draft, _) = draftFor()
        panes(com.billmongan.herdrdroid.herdr.Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/fixture", tabLabel = "probe-1", terminalId = "tp"))
        vm.sendChatAnswerDraft(checkNotNull(vm.cardTarget("p1")), draft.prompt, draft) { }
        assertNull(vm.chatDraftMismatch!!.offered)
        vm.sendChatDraftAnyway(null) { }
        assertTrue(sent.isEmpty())
        assertNotNull("still a choice, never a send", vm.chatDraftMismatch)
    }

    @Test fun aPlainShellPaneIsNeverOfferedTheDraft() = fixture(claude("second")) {
        val (draft, _) = draftFor()
        panes(com.billmongan.herdrdroid.herdr.Pane("p1", "tab", "w1", null, Status.IDLE, "zsh", "/fixture", terminalId = "ts"))
        vm.sendChatAnswerDraft(checkNotNull(vm.cardTarget("p1")), draft.prompt, draft) { }
        assertNull(vm.chatDraftMismatch!!.offered)
        vm.sendChatDraftAnyway(null) { }
        assertTrue(sent.isEmpty())
    }

    @Test fun aThirdOccupantAfterTheBannerGetsAFreshChoiceNotTheDraft() = fixture(claude("second")) {
        val draft = mismatchedDraft()
        val offered = checkNotNull(vm.chatDraftMismatch!!.offered)
        status(Status.NEEDS_YOU, sessionId = "third-session")
        frame = claude("after-cancel")
        vm.sendChatDraftAnyway(null) { }
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(sent.isEmpty())
        val fresh = checkNotNull(vm.chatDraftMismatch)
        assertEquals("third-session", fresh.offered?.sessionId)
        assertTrue(offered.sessionId != fresh.offered?.sessionId)
        assertEquals(draft, vm.chatAnswerDraft("fixture", "p1"))
    }

    @Test fun editingTheDraftRemovesTheStaleChoice() = fixture(claude("second")) {
        val draft = mismatchedDraft()
        vm.setChatAnswerDraft("fixture", "p1", draft.withText("changed"))
        assertNull(vm.chatDraftMismatch)
    }

    // agy D2: the live occupant read decides, not the app's cached pane list.
    @Test fun aLiveOccupantChangeTheCacheHasNotSeenQueuesNothing() = fixture(claude("second")) {
        val (draft, target) = draftFor()
        val cached = checkNotNull(vm.pane("p1"))
        frame = claude("after-cancel")
        status(Status.NEEDS_YOU, sessionId = "live-other")
        panes(cached)
        vm.sendChatAnswerDraft(target, null, draft) { }
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(vm.queued.isEmpty())
        assertTrue(sent.isEmpty())
        assertNotNull(vm.chatDraftMismatch)
    }
}
