package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.codexUnansweredConfirmation
import com.billmongan.herdrdroid.herdr.codexWrappedQuestion
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.hermesClarify
import com.billmongan.herdrdroid.notify.AppBus
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.notify.NotifyAction
import com.billmongan.herdrdroid.notify.alertIdentity
import com.billmongan.herdrdroid.questions.Risk
import com.billmongan.herdrdroid.questions.riskOf
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.QuestionLog
import com.billmongan.herdrdroid.voice.VoiceControls
import com.billmongan.herdrdroid.voice.ConfirmationGrammar
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class SuccessiveCardAnswerTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    @Test fun livePiQuestionOverridesWorkingUntilDismissed() = fixture("pi", piQuestion) {
        status(Status.WORKING)
        readSelectedPane()
        assertEquals("Trust", displayed().choices.first().label)
        assertEquals(Status.WORKING, vm.pane("p1")?.status)
        assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
        assertTrue(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
        assertEquals(Status.WORKING, vm.shownStatus(checkNotNull(vm.pane("p1")), "other-server"))
        assertEquals(1, guardedVisibleReads)

        val card = displayed()
        val target = checkNotNull(vm.paneTextTarget)
        recentResult = ExecResult(0, piQuestion, "")
        frame = "Continuing after the question."
        readSelectedPane()
        assertEquals(Status.WORKING, vm.shownStatus(checkNotNull(vm.pane("p1"))))
        assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
        answer(card, target)
        assertTrue(sent.isEmpty())
    }

    @Test fun piQuestionInVisibleButNotRecentOutputOverridesWorking() = fixture("pi", piQuestion) {
        status(Status.WORKING)
        recentResult = ExecResult(0, "Preparing a question", "")
        readSelectedPane()
        assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
        assertEquals("Trust", displayed().choices.first().label)
        assertEquals(1, guardedVisibleReads)
        assertTrue(sent.isEmpty())
    }

    @Test fun incompleteOrScrolledPiQuestionDoesNotOverrideWorking() = fixture("pi", piQuestion) {
        status(Status.WORKING)
        recentResult = ExecResult(0, piQuestion, "")
        for (visible in listOf("", "↑↓ navigate  enter select  escape/ctrl+c cancel", "$piQuestion\nContinuing after the question.")) {
            frame = visible
            readSelectedPane()
            assertEquals(Status.WORKING, vm.shownStatus(checkNotNull(vm.pane("p1"))))
            assertNull(vm.paneTextTarget)
        }
        frame = piQuestion
        liveScrollOffset = 3
        readSelectedPane()
        assertEquals(Status.WORKING, vm.shownStatus(checkNotNull(vm.pane("p1"))))
        assertNull(vm.paneTextTarget)
        assertTrue(sent.isEmpty())
    }

    @Test fun piQuestionStatusDoesNotFollowAReplacedOccupant() = fixture("pi", piQuestion) {
        status(Status.WORKING)
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.paneTextTarget)
        terminal = "replacement"
        status(Status.WORKING)
        assertEquals(Status.WORKING, vm.shownStatus(checkNotNull(vm.pane("p1"))))
        answer(card, target)
        assertTrue(sent.isEmpty())
    }

    /** A blocked pi pane whose question is not pi's select (no hint row) answers on the first tap. */
    @Test fun blockedPiNumberedPromptWithoutTheSelectHintAnswersOnTheFirstTap() = fixture("pi",
        "Some earlier output\n\nDo you want to proceed?\n \u276f 1. Yes\n   2. No") {
        status(Status.NEEDS_YOU)
        readSelectedPane()
        val card = displayed()
        assertEquals(listOf("Yes", "No"), card.choices.map { it.label })
        answer(card, checkNotNull(vm.paneTextTarget ?: vm.cardTarget("p1")), index = 1)
        assertTrue("the first tap is sent, not refused as a changed card", sent.isNotEmpty())
    }

    @Test fun hermesClarifyFromVisibleViewportSendsOnlyOneDigitForLiveChoice() =
        fixture("hermes", hermesClarify) {
            status(Status.WORKING)
            recentResult = ExecResult(0, "Preparing a question", "")
            readSelectedPane()
            assertEquals(1, guardedVisibleReads)
            val card = displayed()
            val target = checkNotNull(vm.paneTextTarget)
            assertTrue(sent.isEmpty())
            repeat(2) { answer(card, target, index = 1) }
            // 2.2.15 (the user: "arrows to the option, then Enter"): from the highlight on 1, Down then Enter.
            assertEquals(listOf("down enter"), sent)
        }

    /** 2.2.32: pi's prompt read without its hint, on a pane herdr calls done: Yes and No both reach it. */
    @Test fun aPiPromptWithoutItsHintTakesYesAndNo() {
        val bare = checkNotNull(SuccessiveCardAnswerTest::class.java.getResource(
            "/screens/pi/hd2232/done-gate-nohint-94.txt")).readText().trimEnd()
        for ((index, keys) in listOf(0 to "enter", 1 to "down enter")) fixture("pi", bare) {
            status(Status.DONE)
            readSelectedPane()
            answer(displayed(), checkNotNull(vm.paneTextTarget), index = index)
            assertEquals(keys, sent.first())
        }
    }

    /** 2.2.7 (the user, "check right before send"): the screen changed after the card's last read: nothing typed, and a new tap can go. */
    @Test fun aScreenChangedBeforeTheKeysIsNotSentAndCanBeAnsweredAgain() =
        fixture("hermes", hermesClarify) {
            status(Status.WORKING)
            recentResult = ExecResult(0, "Preparing a question", "")
            readSelectedPane()
            val card = displayed()
            beforeCheck = { ansiOverride = frame + "\nA new line under the question" }
            answer(card, checkNotNull(vm.paneTextTarget), index = 1)
            assertTrue(sent.isEmpty())
            assertEquals(1, cardChecksRefused)
            // 2.2.8: never "the question changed": the card shows what is on screen now, nothing typed.
            assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
            beforeCheck = null
            ansiOverride = null
            readSelectedPane()
            answer(card, checkNotNull(vm.paneTextTarget), index = 1)
            assertEquals("not held as already answered", listOf("down enter"), sent)
        }

    /** 2.2.20: the computer had no free channel for the answer's keys: nothing was typed, the card stays, and a second tap sends once. */
    @Test fun anAnswerWithNoFreeChannelKeepsTheCardAndTheSecondTapSendsOnce() = fixture("hermes", hermesClarify) {
        status(Status.WORKING)
        recentResult = ExecResult(0, "Preparing a question", "")
        readSelectedPane()
        val card = displayed()
        noChannelFor = "'send-keys' 'p1' 'down' 'enter'"
        answer(card, checkNotNull(vm.paneTextTarget), index = 1)
        assertTrue(sent.isEmpty())
        assertNull("the refusal was used", noChannelFor)
        assertEquals("Not sent. The computer is busy.", vm.notice)
        assertEquals("the card stays", card.choices, displayed().choices)
        answer(displayed(), checkNotNull(vm.paneTextTarget), index = 1)
        assertEquals(listOf("down enter"), sent)
    }

    /**
     * 2.2.7 (the user: "silently auto fail over to it with a notification toast"): no python3 on the
     * computer: the answer is checked by the shell version in the same tap, the toast says so
     * once, and the next answer goes straight to the shell check with no toast.
     */
    @Test fun withoutPython3TheAnswerFallsOverToTheShellCheckWithOneToast() =
        fixture("hermes", hermesClarify) {
            pythonMissing = true
            status(Status.WORKING)
            recentResult = ExecResult(0, "Preparing a question", "")
            readSelectedPane()
            val card = displayed()
            answer(card, checkNotNull(vm.paneTextTarget), index = 1)
            assertEquals(listOf("down enter"), sent)
            assertEquals(1 to 1, pythonChecks to shellChecks)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("python3 isn't on Fixture, so answers are checked with the shell version.",
                org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
            assertEquals(1, org.robolectric.shadows.ShadowToast.shownToastCount())
            // A new question; its answer goes straight to the shell check, and nothing is said again.
            frame = hermesClarify.replace("Which database", "Which cache")
            readSelectedPane()
            val next = displayed()
            sent.clear()
            answer(next, checkNotNull(vm.paneTextTarget), index = 0)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("enter"), sent)
            assertEquals("no Python check this time", 1 to 2, pythonChecks to shellChecks)
            assertEquals(1, org.robolectric.shadows.ShadowToast.shownToastCount())
        }

    /** 2.2.7 (Grok's review): "Switch to Claude" opens the Claude pane, never a saved server whose name only sounds alike. */
    @Test fun aBareAgentNameOpensThePaneNotALookAlikeServer() = fixture("claude", "❯ ") {
        vm.saveServer(Server(id = "fixture-cloud", name = "cloud", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr"))
        speak("Switch to Claude")
        assertEquals("Opening Claude on Fixture.", spoken)
        assertEquals("fixture", vm.current?.id)
    }

    private fun grokScreen(name: String) = checkNotNull(javaClass.getResource("/screens/grok/synthetic-2.2.8-approval/$name")) { name }.readText()
    private fun grokTick(s: String, n: Int) = s.replace("1m53s", "1m${53 + n}s").replace("7m33s", "7m${33 + n}s").replace("⇣196k", "⇣${196 + n}k")

    /** 2.2.8 (the user: "grok has a question but keeps saying it changed and won't send"): its running times tick between the read and the keys. */
    @Test fun grokTimersTickingBetweenTheReadAndTheKeysStillSend() = fixture("grok", grokScreen("approval-whole.ansi")) {
        readSelectedPane()
        val card = displayed()
        assertEquals("Yes, proceed", card.choices[0].label)
        var n = 0
        beforeCheck = { frame = grokTick(frame, ++n) }
        answer(card, index = 1)
        assertEquals(listOf("down enter"), sent)
        assertEquals(0, cardChecksRefused)
    }

    /** 2.2.8 (the user: "just render the question and then give the buttons"): a changed dialog at the send: nothing typed, the card shows it now. */
    @Test fun aDialogChangedAtTheSendUpdatesTheCardAndSendsNothing() = fixture("grok", grokScreen("approval-whole.ansi")) {
        readSelectedPane()
        val card = displayed()
        beforeCheck = { frame = frame.replace("ls -la build/cache", "ls -la build/other") }
        answer(card, index = 0)
        assertTrue(sent.isEmpty())
        assertEquals(1, cardChecksRefused)
        assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
        assertEquals("fixture" to "p1", vm.cardUpdatedAt)
        assertTrue("the card shows the new command", displayed().question.contains("ls -la build/other"))
        assertEquals(card.choices[0].label, vm.carriedAnswerFor("p1", displayed()))
        // Its fresh buttons answer it.
        beforeCheck = null
        // 2.2.15: the agent closes its dialog on the answer (an unchanged dialog would get one more Enter).
        afterSend = "Done."
        answer(displayed(), index = 0)
        assertEquals(listOf("enter"), sent)
    }

    /**
     * 2.2.13 (the user: "it shouldn't be rejecting my commands"): the question changed before the tap's read. Nothing goes to
     * the new question by itself; the card shows it, the tapped answer carried over (same label there), and one tap sends it.
     */
    @Test fun aChangedQuestionCarriesTheTappedAnswerForOneTap() = fixture("grok", grokScreen("approval-whole.ansi")) {
        readSelectedPane()
        val card = displayed()
        val tapped = card.choices[1].label
        frame = frame.replace("ls -la build/cache", "ls -la build/other")
        answer(card, index = 1)
        assertTrue(sent.isEmpty())
        assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
        assertNull(vm.carriedAnswerFor("p1", card))
        val fresh = displayed()
        assertTrue(fresh.question.contains("ls -la build/other"))
        assertEquals(tapped, vm.carriedAnswerFor("p1", fresh))
        answer(fresh, index = fresh.choices.indexOfFirst { it.label == tapped })
        assertEquals(1, sent.size)
        assertNull(vm.carriedAnswerFor("p1", fresh))
    }

    @Test fun aLaterQuestionWithTheSameLabelsDoesNotInheritCarry() = fixture("grok", grokScreen("approval-whole.ansi")) {
        readSelectedPane()
        val card = displayed()
        frame = frame.replace("ls -la build/cache", "ls -la build/other")
        answer(card, index = 1)
        assertEquals(card.choices[1].label, vm.carriedAnswerFor("p1", displayed()))
        val replacement = frame
        frame = frame.replace("ls -la build/other", "ls -la build/later")
        readSelectedPane()
        readSelectedPane()
        val later = displayed()
        assertEquals(card.choices.map { it.label }, later.choices.map { it.label })
        assertNull(vm.carriedAnswerFor("p1", later))
        frame = replacement
        readSelectedPane()
        assertNull("an identical later approval is a new question", vm.carriedAnswerFor("p1", displayed()))
        assertTrue(sent.isEmpty())
    }

    /** 2.2.13: the voice path never says "The question changed. No answer was sent."; it updates the card and sends nothing. */
    @Test fun aVoiceAnswerThatNoLongerFitsUpdatesTheCardNotARefusal() = fixture("grok", grokScreen("approval-whole.ansi")) {
        readSelectedPane()
        val card = displayed()
        val heard = mutableListOf<String>()
        vm.answerChoice("p1", card, card.choices[0], voiceAllowed = { false }, target = checkNotNull(vm.cardTarget("p1")),
            feedback = { heard += it })
        drainUntil { !vm.answerInFlight("p1") }
        assertTrue(sent.isEmpty())
        assertTrue(heard.toString(), heard.none { it.contains("The question changed") })
        assertEquals(listOf("Use the current card to answer this question."), heard)
        assertEquals("fixture" to "p1", vm.cardUpdatedAt)
        assertNull("no replacement was verified", vm.carriedAnswerFor("p1", displayed()))
    }

    @Test fun agyLongCommandReplacedAtTheSendIsRefused() = fixture(
        "agy", res("/screens/agy/derived-2.2.8-format/long-command-approval.txt"),
    ) {
        readSelectedPane()
        val card = displayed()
        assertEquals("Yes, run command", card.choices.first().label)
        assertTrue(card.question.contains("JOBS=4"))

        beforeCheck = { frame = frame.replace("JOBS=4", "JOBS=8") }
        answer(card)
        assertEquals(1, cardChecksRefused)
        assertTrue(sent.isEmpty())
        assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
        assertTrue(displayed().question.contains("JOBS=8"))
    }

    /** 2.2.8: the dialog changed before the tap's read: the card shows it now, nothing typed. */
    @Test fun aDialogChangedBeforeTheTapUpdatesTheCardAndSendsNothing() = fixture("grok", grokScreen("approval-whole.ansi")) {
        readSelectedPane()
        val card = displayed()
        frame = frame.replace("Yes, proceed", "Yes, run it")
        answer(card, index = 0)
        assertTrue(sent.isEmpty())
        assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
        assertEquals("Yes, run it", displayed().choices[0].label)
    }

    /** 2.2.8: the dialog is gone at the send: nothing typed, and the card goes with it. */
    @Test fun aDialogGoneAtTheSendRemovesTheCard() = fixture("grok", grokScreen("approval-whole.ansi")) {
        readSelectedPane()
        val card = displayed()
        beforeCheck = { frame = "  ~/work/demo\n\n  Listed the build cache.\n" }
        answer(card, index = 0)
        assertTrue(sent.isEmpty())
        assertNull(detectPrompt(vm.paneText, blocked = false, agent = "grok"))
    }

    /** 2.2.13 (Codex): the ordinary Approve and Deny buttons get the answered-at-the-computer refusal too. */
    @Test fun ompApproveAnsweredAtTheComputerBetweenTheReadAndTheSendSendsNothingAndRemovesTheCard() =
        fixture("omp", res("/screens/omp/live-2026-11-30-approval/commit-approval.ansi")) {
        readSelectedPane()
        val card = displayed()
        assertTrue(card.ompApproval)
        val after = res("/screens/omp/live-2026-11-30-approval/after-answered.ansi")
        beforeCheck = { frame = after }
        answer(card, index = 0)
        assertTrue(sent.isEmpty())
        assertEquals(1, cardChecksRefused)
        assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
        assertNull(detectPrompt(vm.paneText, blocked = false, agent = "omp"))
    }

    @Test fun ompDenyAnsweredAtTheComputerBeforeTheTapIsRefused() =
        fixture("omp", res("/screens/omp/live-2026-11-30-approval/commit-approval.ansi")) {
        readSelectedPane()
        val card = displayed()
        frame = res("/screens/omp/live-2026-11-30-approval/after-answered.ansi")
        answer(card, index = 1)
        assertTrue(sent.isEmpty())
        assertEquals(OMP_ANSWERED_NOTE, vm.toast)
        assertNull(detectPrompt(vm.paneText, blocked = false, agent = "omp"))
    }

    @Test fun ompApproveAnsweredAtTheComputerBeforeTheTapIsRefusedAndRemovesTheCard() =
        fixture("omp", res("/screens/omp/live-2026-11-30-approval/commit-approval.ansi")) {
        readSelectedPane()
        val card = displayed()
        frame = res("/screens/omp/live-2026-11-30-approval/after-answered.ansi")
        answer(card, index = 0)
        assertTrue(sent.isEmpty())
        assertEquals(OMP_ANSWERED_NOTE, vm.toast)
        assertNull(detectPrompt(vm.paneText, blocked = false, agent = "omp"))
    }

    /** 2.2.8: approve-everything is never one tap, and a clipped command is expanded before it can be answered. */
    @Test fun grokAlwaysApproveIsRefusedAndAClippedCommandExpandsFirst() = fixture("grok", grokScreen("approval-clipped.ansi")) {
        readSelectedPane()
        val card = displayed()
        assertTrue(card.clipped)
        answer(card, index = 0)
        assertEquals(CLIPPED_NOTE, vm.notice)
        answer(card, index = 2)
        // The user (2026-11-25): the tap asks first; Grok's unnumbered row is one no key reaches, so the
        // dialog only says why, and its Confirm (were it pressed) sends nothing.
        val ask = checkNotNull(vm.approveAllPending).ask
        assertEquals(com.billmongan.herdrdroid.herdr.blockedChoiceReason(card.choices[2]), ask.reason)
        vm.confirmApproveAll()
        drainUntil { !vm.answerInFlight("p1") }
        assertTrue(sent.isEmpty())
        afterSend = grokScreen("approval-whole.ansi")
        vm.answerCardKey(vm.cardTarget("p1"), card, "ctrl+f", "Pressed Ctrl+F")
        drainUntil { !vm.answerInFlight("p1") }
        assertEquals(listOf("ctrl+f"), sent)
        val expanded = displayed()
        assertFalse(expanded.clipped)
        sent.clear()
        afterSend = null
        answer(expanded, index = 2)
        assertTrue("always-approve still not sent", sent.isEmpty())
    }

    /** Clipped Grok expands once across Chat and Questions without recording answer history or touching drafts. */
    @Test fun grokAutoExpandSendsOnceAcrossSurfacesAndPreservesDraftAndHistory() = fixture("grok", grokScreen("approval-clipped.ansi")) {
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.cardTarget("p1"))
        val draft = AppViewModel.ChatAnswerDraft(target, card, null, "keep me")
        vm.setChatAnswerDraft("fixture", "p1", draft)
        afterSend = null
        vm.answerCardKey(target, card, "ctrl+f", "Pressed Ctrl+F")
        vm.answerCardKey(target, card, "ctrl+f", "Pressed Ctrl+F")
        drainUntil { !vm.answerInFlight("p1") && sent == listOf("ctrl+f") }
        vm.answerCardKey(target, card, "ctrl+f", "Pressed Ctrl+F")
        drainUntil { !vm.answerInFlight("p1") }
        vm.screen = Screen.Questions
        val questionsTarget = checkNotNull(vm.questionsCardTarget("p1", "fixture"))
        vm.answerCardKey(questionsTarget, card, "ctrl+f", "Pressed Ctrl+F")
        drainUntil { !vm.answerInFlight("p1") }
        assertEquals(listOf("ctrl+f"), sent)
        assertSame(draft, vm.chatAnswerDraft("fixture", "p1"))
        assertNull(vm.approveAllPending)
        assertTrue(vm.questionsFor("p1").none { it.state == com.billmongan.herdrdroid.transcript.QState.ANSWERED || it.action != null })
    }

    /** Once Ctrl+F expands the command, the fresh full card can be answered normally without another expand. */
    @Test fun grokAutoExpandExpandsThenAllowsAnsweringWithoutSecondExpand() = fixture("grok", grokScreen("approval-clipped.ansi")) {
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.cardTarget("p1"))
        afterSend = grokScreen("approval-whole.ansi")
        vm.answerCardKey(target, card, "ctrl+f", "Pressed Ctrl+F")
        drainUntil { !vm.answerInFlight("p1") && sent == listOf("ctrl+f") }
        assertEquals(listOf("ctrl+f"), sent)
        val expanded = displayed()
        assertFalse(expanded.clipped)
        assertEquals("Yes, proceed", expanded.choices[0].label)
        sent.clear()
        // 2.2.15: the agent closes its dialog on the answer (leaving it unchanged triggers submitReceiptAfter's guarded retry Enter).
        afterSend = "Done."
        answer(expanded, index = 0)
        assertEquals(listOf("enter"), sent)
    }

    @Test fun grokAutoExpandRefusesWhenBackgroundLockedScrolledCoreOrNonGrok() {
        fixture("grok", grokScreen("approval-clipped.ansi")) {
            readSelectedPane()
            val card = displayed()
            val target = checkNotNull(vm.cardTarget("p1"))
            foreground(false)
            vm.answerCardKey(target, card, "ctrl+f", "Pressed Ctrl+F")
            drainUntil { !vm.answerInFlight("p1") }
            assertTrue(sent.isEmpty())
            foreground(true)
            locked(true)
            vm.answerCardKey(target, card, "ctrl+f", "Pressed Ctrl+F")
            drainUntil { !vm.answerInFlight("p1") }
            assertTrue(sent.isEmpty())
            locked(false)
            liveScrollOffset = 1
            status(Status.NEEDS_YOU, scrollOffset = 1)
            vm.answerCardKey(target, card, "ctrl+f", "Pressed Ctrl+F")
            drainUntil { !vm.answerInFlight("p1") }
            assertTrue(sent.isEmpty())
            liveScrollOffset = 0
            status(Status.NEEDS_YOU, scrollOffset = 0)
            setBackend(Backend.CORE)
            vm.answerCardKey(checkNotNull(vm.cardTarget("p1")), card, "ctrl+f", "Pressed Ctrl+F")
            drainUntil { !vm.answerInFlight("p1") }
            assertTrue(sent.isEmpty())
            assertNull(vm.chatAnswerDraft("fixture", "p1"))
        }
        fixture("claude", robustClaude("first")) {
            readSelectedPane()
            val clippedNonGrok = displayed().copy(clipped = true)
            vm.answerCardKey(checkNotNull(vm.cardTarget("p1")), clippedNonGrok, "ctrl+f", "Pressed Ctrl+F")
            drainUntil { !vm.answerInFlight("p1") }
            assertTrue(sent.isEmpty())
        }
    }

    /** Pre-send LinkDown or bad pane data during expand preflight refuses cleanly without crash, input, or poisoned shot. */
    @Test fun grokAutoExpandPreflightFailureRefusesWithoutCrashOrInput() {
        fixture("grok", grokScreen("approval-clipped.ansi")) {
            readSelectedPane()
            val card = displayed()
            val target = checkNotNull(vm.cardTarget("p1"))
            onPaneGet = { throw com.billmongan.herdrdroid.ssh.LinkDown(java.io.IOException("fixture: preflight link down")) }
            vm.answerCardKey(target, card, "ctrl+f", "Pressed Ctrl+F")
            drainUntil { !vm.answerInFlight("p1") }
            onPaneGet = null
            assertTrue(sent.isEmpty())
            assertNotEquals(Link.CONNECTED, vm.link)
            assertTrue(vm.questionsFor("p1").none { it.state == com.billmongan.herdrdroid.transcript.QState.ANSWERED || it.action != null })
        }
        fixture("grok", grokScreen("approval-clipped.ansi")) {
            readSelectedPane()
            val card = displayed()
            val target = checkNotNull(vm.cardTarget("p1"))
            afterGuardedVisibleRead = { throw org.json.JSONException("fixture: bad pane json") }
            vm.answerCardKey(target, card, "ctrl+f", "Pressed Ctrl+F")
            drainUntil { !vm.answerInFlight("p1") }
            assertTrue(sent.isEmpty())
            assertEquals(Link.CONNECTED, vm.link)
            assertTrue(vm.questionsFor("p1").none { it.state == com.billmongan.herdrdroid.transcript.QState.ANSWERED || it.action != null })
            afterSend = grokScreen("approval-whole.ansi")
            vm.answerCardKey(target, card, "ctrl+f", "Pressed Ctrl+F")
            drainUntil { !vm.answerInFlight("p1") && sent == listOf("ctrl+f") }
            assertEquals(listOf("ctrl+f"), sent)
        }
    }

    /** The expand keeps waiting for a busy pane lane: a held lane is a retry, and the key goes once the lane is free. */
    @Test fun grokExpandRetriesABusyLaneThenSendsOnce() = fixture("grok", grokScreen("approval-clipped.ansi")) {
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.cardTarget("p1"))
        vm.answerLaneWaitMs = 1
        val release = checkNotNull(vm.paneDispatch.tryAcquire("fixture" to "p1"))
        afterSend = grokScreen("approval-whole.ansi")
        vm.answerCardKey(target, card, "ctrl+f", "Pressed Ctrl+F")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
        assertTrue(sent.isEmpty())
        release()
        drainWithTime { sent.isNotEmpty() }
        assertEquals(listOf("ctrl+f"), sent)
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("ctrl+f"), sent)
    }

    /** A lost acknowledgement is never followed by a second Ctrl+F for the same occupant and screen. */
    @Test fun grokExpandAfterAnUncertainDeliveryNeverSendsASecondKey() = fixture("grok", grokScreen("approval-clipped.ansi")) {
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.cardTarget("p1"))
        failAfterSend = true
        repeat(3) {
            vm.answerCardKey(target, card, "ctrl+f", "Pressed Ctrl+F")
            drainUntil { !vm.answerInFlight("p1") }
            readSelectedPane()
        }
        assertEquals(listOf("ctrl+f"), sent)
    }

    /** The occupant changes after the guarded read: the guard refuses before the key reaches the computer, and a later clean expand sends. */
    @Test fun grokExpandRefusesWhenTheOccupantChangesBeforeTheSend() = fixture("grok", grokScreen("approval-clipped.ansi")) {
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.cardTarget("p1"))
        afterGuardedVisibleRead = { terminal = "replacement" }
        vm.answerCardKey(target, card, "ctrl+f", "Pressed Ctrl+F")
        drainUntil { !vm.answerInFlight("p1") }
        assertTrue(sent.isEmpty())
        assertEquals("refused by the app's own guard, not by the check on the computer", 0, cardChecksRefused)
        terminal = "t1"
        status(Status.NEEDS_YOU)
        readSelectedPane()
        afterSend = grokScreen("approval-whole.ansi")
        vm.answerCardKey(checkNotNull(vm.cardTarget("p1")), displayed(), "ctrl+f", "Pressed Ctrl+F")
        drainUntil { !vm.answerInFlight("p1") && sent == listOf("ctrl+f") }
        assertEquals(listOf("ctrl+f"), sent)
    }

    /** A pane that is closing, or whose close was confirmed after the attempt began, gets no Ctrl+F. */
    @Test fun grokExpandRefusesWhileTheGateIsClosingOrAfterTheEpochChanged() = fixture("grok", grokScreen("approval-clipped.ansi")) {
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.cardTarget("p1"))
        val key = listOf("fixture" to "p1")
        writeGate().beginClose(key)
        vm.answerCardKey(target, card, "ctrl+f", "Pressed Ctrl+F")
        drainUntil { !vm.answerInFlight("p1") }
        assertTrue("closing", sent.isEmpty())
        writeGate().endClose(key)
        afterGuardedVisibleRead = { writeGate().beginClose(key); writeGate().endClose(key) }
        vm.answerCardKey(target, card, "ctrl+f", "Pressed Ctrl+F")
        drainUntil { !vm.answerInFlight("p1") }
        assertTrue("epoch changed during the attempt", sent.isEmpty())
        afterSend = grokScreen("approval-whole.ansi")
        vm.answerCardKey(target, card, "ctrl+f", "Pressed Ctrl+F")
        drainUntil { !vm.answerInFlight("p1") && sent == listOf("ctrl+f") }
        assertEquals(listOf("ctrl+f"), sent)
    }

    private fun res(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()
    private val grokScan get() = res("/screens/grok/derived-2.2.8-corpus/001-grok-live-approval-status-above.txt")
    private val grokAlways = "Yes, and don't ask again for anything (always-approve mode)"

    /**
     * the user (2026-11-25): an approve-from-now-on option asks "Approve everything from now on?" first:
     * Cancel sends nothing, Confirm sends exactly that option's keys, under the usual check.
     */
    @Test fun grokAlwaysApproveAsksFirstThenConfirmSendsItsKeys() = fixture("grok", grokScan) {
        readSelectedPane()
        val card = displayed()
        val i = card.choices.indexOfFirst { it.label == grokAlways }
        assertTrue(i >= 0)
        answer(card, index = i)
        val ask = checkNotNull(vm.approveAllPending).ask
        assertEquals(grokAlways, ask.label)
        assertNull(ask.reason)
        assertEquals(com.billmongan.herdrdroid.herdr.menuKeys(card, card.choices[i]), ask.keys)
        assertTrue(sent.isEmpty())
        vm.cancelApproveAll()
        drainUntil { !vm.answerInFlight("p1") }
        assertNull(vm.approveAllPending)
        assertTrue("cancel sends nothing", sent.isEmpty())
        answer(card, index = i)
        vm.confirmApproveAll()
        drainUntil { !vm.answerInFlight("p1") }
        assertEquals(listOf(checkNotNull(ask.keys).joinToString(" ")), sent)
    }

    @Test fun claudeAndCodexStandingPermissionsAskFirstThenConfirmSendsTheirKeys() {
        for ((agent, path) in listOf("claude" to "/screens/claude/captured-2026-11-13/bash-permission.txt",
                "codex" to "/screens/codex/captured-2026-11-13/run-command.txt")) fixture(agent, res(path)) {
            readSelectedPane()
            val card = displayed()
            val i = card.choices.indexOfFirst { com.billmongan.herdrdroid.herdr.grantsStandingPermission(it.label) }
            assertTrue(agent, i >= 0)
            answer(card, index = i)
            val ask = checkNotNull(vm.approveAllPending) { agent }.ask
            assertNull(agent, ask.reason)
            assertTrue(agent, sent.isEmpty())
            vm.confirmApproveAll()
            drainUntil { !vm.answerInFlight("p1") }
            assertEquals(agent, listOf(checkNotNull(ask.keys).joinToString(" ")), sent)
            // An ordinary option still goes in one tap.
            sent.clear()
            readSelectedPane()
            val again = displayed()
            answer(again, index = 0)
            assertNull(agent, vm.approveAllPending)
        }
    }

    /** The user (2026-11-25): the label changed between the card and Confirm: the card is redrawn, nothing sent. */
    @Test fun aChangedLabelAtConfirmRedrawsInsteadOfSending() = fixture("grok", grokScan) {
        readSelectedPane()
        val card = displayed()
        answer(card, index = card.choices.indexOfFirst { it.label == grokAlways })
        checkNotNull(vm.approveAllPending)
        frame = frame.replace("Yes, and don't ask again for anything", "Yes, and don't ask again for this folder")
        vm.confirmApproveAll()
        drainUntil { !vm.answerInFlight("p1") }
        assertTrue(sent.isEmpty())
        assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
    }

    /** The user (2026-11-25): a cut-off label is never sent from the dialog, which says why. */
    @Test fun aCutOffAlwaysApproveLabelOnlyExplains() = fixture("grok", grokScan.replace(grokAlways, "Yes, and don't ask again f…")) {
        readSelectedPane()
        val card = displayed()
        val i = card.choices.indexOfFirst { it.label.startsWith("Yes, and don't ask again f") }
        assertTrue(card.choices.map { it.label }.toString(), i >= 0)
        answer(card, index = i)
        val ask = checkNotNull(vm.approveAllPending).ask
        assertNotNull(ask.reason)
        assertNull(ask.keys)
        vm.confirmApproveAll()
        drainUntil { !vm.answerInFlight("p1") }
        assertTrue(sent.isEmpty())
    }

    private fun ompScreen(name: String) = checkNotNull(javaClass.getResource("/screens/omp/live-2026-11-24-ask/$name")) { name }.readText()

    /**
     * 2.2.7 (the user: "not get stuck"): "Other" on Oh My Pi's Ask dialog takes typed text: the highlight
     * moves there (checked), the text is typed and Enter confirms it, each under the check of the read before it.
     */
    @Test fun ompOtherTakesTypedTextThenEnter() = fixture("omp", ompScreen("ask-open-first.ansi")) {
        readSelectedPane()
        val card = displayed()
        val other = card.choices.single { it.label == "Other: type your own" }
        val moved = ompScreen("ask-open-first.ansi").replace("❯ ◉ Leave", "  ◉ Leave").replace("  ○ Other", "❯ ○ Other")
        afterSend = moved
        afterText = moved.replace("❯ ○ Other:  type your own", "❯ ◉ Other: look at the logs first")
        var delivered = false
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, other, "look at the logs first") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down down", "text:look at the logs first", "enter"), sent)
        assertTrue(delivered)
    }

    private fun ompForm(name: String) = checkNotNull(javaClass.getResource("/screens/omp/live-2026-11-28-ask/$name")) { name }.readText()

    /**
     * 2.2.12 (Codex's review of the omp Ask fix): a typed answer not bound to the Other row would go in
     * wherever the highlight is, and Enter on an option row submits that row. Nothing is sent.
     */
    @Test fun ompAskTypedAnswerWithoutTheOtherRowSendsNothing() = fixture("omp", ompForm("probe-start.txt")) {
        readSelectedPane()
        val card = displayed()
        assertNotNull(card.ompAsk)
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, null, "keep it for now") { error("Typed reply sent") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(sent.toString(), sent.isEmpty())
        // The card offers no unbound typed answer for it.
        assertFalse(com.billmongan.herdrdroid.ui.offersUnboundTypedAnswer(card))
    }

    /** 2.2.12 (Codex's review): Other already holds text: typing would add to it, so nothing is sent. */
    @Test fun ompAskOtherThatAlreadyHoldsTextIsNotTypedInto() = fixture("omp", ompForm("probe-other-typed.txt")) {
        readSelectedPane()
        val card = displayed()
        val other = card.choices.single { com.billmongan.herdrdroid.herdr.isTypedAnswerChoice(it.label) }
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, other, "something else") { error("Typed reply sent") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(sent.toString(), sent.isEmpty())
    }

    /** 2.2.12: the bound Other row: moved to (checked: focused, field empty), then the text and Enter. */
    @Test fun ompAskOtherMovesThenTypesIntoTheEmptyField() = fixture("omp", ompForm("probe-start.txt")) {
        readSelectedPane()
        val card = displayed()
        val other = card.choices.single { com.billmongan.herdrdroid.herdr.isTypedAnswerChoice(it.label) }
        afterSend = ompForm("probe-on-other.txt")
        afterText = ompForm("probe-other-typed.txt")
        var delivered = false
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, other, "keep it for now") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down", "text:keep it for now", "enter"), sent)
        assertTrue(delivered)
    }

    @Test fun ompAskWithMillionTokenGaugeCanTypeIntoOther() = fixture("omp", res("/screens/omp/captured-19.3-ask/radio.txt")) {
        readSelectedPane()
        val card = displayed()
        val other = card.choices.single { it.label == "Other: type your own" }
        val focused = frame.replace("│ ❯ ◉ Green", "│   ◉ Green").replace("│   ○ Other:", "│ ❯ ○ Other:")
        afterSend = focused
        afterText = focused.replace("❯ ○ Other: type your own", "❯ ◉ Other: Violet sample").replace("◉ Green", "○ Green")
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, other, "Violet sample") {}
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down", "text:Violet sample", "enter"), sent)
    }

    /** 2.2.12 (Codex's review of omp-ask2): blank text for Other is refused: nothing is moved or typed. */
    @Test fun ompAskOtherRefusesBlankText() = fixture("omp", ompForm("probe-start.txt")) {
        readSelectedPane()
        val card = displayed()
        val other = card.choices.single { com.billmongan.herdrdroid.herdr.isTypedAnswerChoice(it.label) }
        for (blank in listOf("", "   ")) vm.answerTyped(checkNotNull(vm.paneTextTarget), card, other, blank) { error("Typed reply sent") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(sent.toString(), sent.isEmpty())
    }

    /** 2.2.12: the pasted text did not show in Other (ignored input): Enter is never sent. */
    @Test fun ompAskOtherWithIgnoredTextSendsNoEnter() = fixture("omp", ompForm("probe-start.txt")) {
        readSelectedPane()
        val card = displayed()
        val other = card.choices.single { com.billmongan.herdrdroid.herdr.isTypedAnswerChoice(it.label) }
        afterSend = ompForm("probe-on-other.txt")
        afterText = ompForm("probe-on-other.txt")
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, other, "keep it for now") { error("Typed reply sent") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down", "text:keep it for now"), sent)
    }

    /** 2.2.12: the dialog changed after the paste (another text shows): Enter is never sent. */
    @Test fun ompAskOtherWithAnotherTextSendsNoEnter() = fixture("omp", ompForm("probe-start.txt")) {
        readSelectedPane()
        val card = displayed()
        val other = card.choices.single { com.billmongan.herdrdroid.herdr.isTypedAnswerChoice(it.label) }
        afterSend = ompForm("probe-on-other.txt")
        afterText = ompForm("probe-other-typed.txt")
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, other, "something else") { error("Typed reply sent") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down", "text:something else"), sent)
    }

    /** 2.2.12 (Codex's re-review): the typed text shows on the focused row but the old radio is still on: no Enter. */
    @Test fun ompAskOtherWithTheOldRadioStillOnSendsNoEnter() = fixture("omp", ompForm("probe-start.txt")) {
        readSelectedPane()
        val card = displayed()
        val other = card.choices.single { com.billmongan.herdrdroid.herdr.isTypedAnswerChoice(it.label) }
        afterSend = ompForm("probe-on-other.txt")
        afterText = ompForm("probe-other-typed.txt").replace("  ○ Yes, delete the file", "  ◉ Yes, delete the file").replace("❯ ◉ Other:", "❯ ○ Other:")
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, other, "keep it for now") { error("Typed reply sent") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down", "text:keep it for now"), sent)
    }

    /** 2.2.12 (Codex's re-review): Cancel's second Esc needs a read that shows the pane is not working; an unknown status sends none. */
    @Test fun ompAskCancelWithAnUnknownStatusSendsOnlyTheFirstEsc() = fixture("omp", ompScreen("ask-open-first.ansi")) {
        status(Status.IDLE)
        readSelectedPane()
        val card = displayed()
        afterSend = ompUnfocused()
        agentStatusRaw = "unknown"
        vm.answerChoice("p1", card, card.choices[card.choices.indexOfFirst { it.label == ompCancel() }], target = checkNotNull(vm.cardTarget("p1")))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("esc"), sent)
        assertEquals("Ask still open; tap Cancel again when omp is idle", vm.notice)
    }

    private fun ompFormScreen() = checkNotNull(javaClass.getResource("/screens/omp/live-2026-11-29-form/form-text-field.visible.txt")).readText()
    private val ompFormValue = "REVIEW READY omp corpus-final2 SHIP|BLOCK"

    /** 2.2.12: a new value for omp's form field: emptied (checked), then typed, and Enter submits it. */
    @Test fun ompFormFieldIsEmptiedThenTypedAndSubmitted() = fixture("omp", ompFormScreen()) {
        readSelectedPane()
        val card = displayed()
        val edit = card.choices.single { it.keys == "omp-form:edit" }
        afterSend = ompFormScreen().replace(ompFormValue, " ".repeat(ompFormValue.length))
        var delivered = false
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, edit, "REVIEW READY omp corpus-final2 SHIP") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("ctrl+e ctrl+u", "text:REVIEW READY omp corpus-final2 SHIP", "enter"), sent)
        assertTrue(delivered)
    }

    /** 2.2.12: the field didn't empty: nothing is typed after the keys that tried. */
    @Test fun ompFormFieldThatDidNotEmptyIsNotTypedInto() = fixture("omp", ompFormScreen()) {
        readSelectedPane()
        val card = displayed()
        val edit = card.choices.single { it.keys == "omp-form:edit" }
        afterSend = ompFormScreen()
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, edit, "SHIP") { error("Typed reply sent") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("ctrl+e ctrl+u"), sent)
    }

    private fun claudeWriteIn(name: String) = res("/screens/claude/captured-2.1.335-typed-edit/$name.ansi")

    private fun robustClaude(name: String) = res("/screens/claude/captured-2214-robust/$name.ansi")

    @Test fun directPasteTypesOnceIntoAnUnchangedComposer() = fixture("claude", robustClaude("after-cancel")) {
        status(Status.IDLE)
        val terminal = readTerminal()
        var pasted = false
        vm.pasteTerminalText("p1", terminal, "Draft", direct = true) { pasted = true }
        drainUntil { pasted }
        assertEquals(listOf("text:Draft"), sent)
    }

    @Test fun directPasteStopsWhenAQuestionReplacesTheComposer() = fixture("claude", robustClaude("after-cancel")) {
        status(Status.IDLE)
        val old = readTerminal()
        frame = robustClaude("first")
        assertTrue(old.text != readTerminal().text)
        status(Status.IDLE)
        var finished = false
        vm.pasteTerminalText("p1", old, "1", finished = { finished = true }, direct = true) {
            error("Stale paste delivered")
        }
        assertTrue(finished)
        assertTrue(sent.isEmpty())
    }

    @Test fun terminalPasteWhileClaudeQuestionIsOpenDoesNotPressEnter() = fixture("claude", robustClaude("first")) {
        val terminal = readTerminal()
        frame = robustClaude("revisit-focused")
        afterText = robustClaude("revised-draft")
        var pasted = false
        vm.pasteTerminalText("p1", terminal, "Revised report") { pasted = true }
        drainUntil { pasted }
        assertEquals(listOf("text:Revised report"), sent)
        assertEquals("Revised report", shown().claudeWriteIn)
    }

    @Test fun staleClaudeQuestionAllowsExplicitChatSendToTheVerifiedEmptyComposer() =
        fixture("claude", robustClaude("first")) {
            readSelectedPane()
            val target = vm.cardTarget("p1")
            frame = robustClaude("after-cancel")
            var delivered = false
            vm.sendToFreshClaudeComposer(target, "Continue with the sample") { delivered = true }
            drainWithTime { !vm.answerInFlight("p1") }
            assertTrue(delivered)
            assertEquals(listOf("text:Continue with the sample", "enter"), sent)
        }

    @Test fun changedClaudeChatQuestionKeepsDraftUntilExplicitSendOnFreshCard() = fixture("claude", robustClaude("second")) {
        val original = shown()
        val target = vm.cardTarget("p1")
        val draft = AppViewModel.ChatAnswerDraft(target, original, original.choices.single { it.label == "Type something." },
            "Compact ledger")
        vm.setChatAnswerDraft("fixture", "p1", draft)
        frame = robustClaude("first")
        var delivered = false
        vm.sendChatAnswerDraft(target, original, draft) { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        // The write-in was refused on the changed card: nothing sent, the draft stays with the answer's own note.
        assertFalse(delivered)
        assertTrue(sent.isEmpty())
        assertEquals(draft, vm.chatAnswerDraft("fixture", "p1"))

        val focused = robustClaude("custom-draft")
        afterKeys = { keys -> when (keys) {
            "down down" -> focused.replace("Compact ledger", "Type something.")
            "enter" -> robustClaude("second")
            else -> null
        } }
        afterText = focused
        vm.sendChatAnswerDraft(vm.cardTarget("p1"), shown(), draft) { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down", "text:Compact ledger", "enter"), sent)
        assertTrue(delivered)
    }

    // 2.2.15 (the user: "Draft kept, reopen the original terminal"): a reconnect makes a new client and connection for the
    // same terminal: it is the same destination.
    @Test fun aReconnectIsTheSameChatAnswerDestination() = fixture("claude", robustClaude("second")) {
        val target = checkNotNull(vm.cardTarget("p1"))
        assertTrue(vm.sameChatAnswerDestination(target, target.copy(connection = Any())))
        assertFalse(vm.sameChatAnswerDestination(target, target.copy(server = "other")))
    }

    /**
     * U1 K1 reconnect: a Kiro migration choice captured before a reconnect cannot emit keys
     * on the new connection. Same terminal, same screen; only the connection object changed,
     * so the captured target's isCurrent check refuses before any write.
     */
    @Test fun kiroMigrationAnswerAfterReconnectSendsNoKeys() =
        fixture("kiro", res("/screens/kiro/derived-2.2.11/v3-migration.txt").trimEnd()) {
            readSelectedPane()
            val card = displayed()
            assertEquals("Kiro CLI 3.0 is here", card.question)
            val target = checkNotNull(vm.paneTextTarget)
            swapConnection()
            reconnected()
            answer(card, target)
            assertTrue("stale pre-reconnect migration answer must send nothing: $sent", sent.isEmpty())
        }


    private fun Fixture.confirmedClaudeChatCard(): Prompt {
        readSelectedPane()
        readSelectedPane()
        return checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
    }

    private fun Fixture.pickClaudeAndVerifyReceipt(card: Prompt, position: Int = 0, expectedKeys: String = "enter") {
        val choice = card.choices[position]
        afterSend = "● Answered Claude's questions:\n  ⎿  · ${card.question} → ${choice.label}\n\n──────────\n❯ \n──────────"
        var delivered = false
        vm.answerChoice("p1", card, choice, target = vm.paneTextTarget, onDelivered = { delivered = true })
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf(expectedKeys), sent)
        assertTrue(vm.notice, delivered)
        assertNull(vm.cardParse("p1", vm.paneText))
    }

    @Test fun claudeIdenticalRedrawUsesLiveFocusAndConfirmsTheAnswer() =
        fixture("claude", robustClaude("album-question")) {
            val card = confirmedClaudeChatCard()
            frame = robustClaude("album-redrawn")
            afterSend = robustClaude("album-receipt")
            var delivered = false
            vm.answerChoice("p1", card, card.choices.first(), target = vm.paneTextTarget, onDelivered = { delivered = true })
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("up up enter"), sent)
            assertTrue(vm.notice, delivered)
            assertNull(vm.cardParse("p1", vm.paneText))
            assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
        }

    @Test fun claudeBenignGuardRaceRereadsBeforeSendingOnce() =
        fixture("claude", robustClaude("webmobile-question")) {
            val card = confirmedClaudeChatCard()
            beforeCheck = {
                frame = robustClaude("webmobile-focused")
                beforeCheck = null
            }
            pickClaudeAndVerifyReceipt(card, expectedKeys = "up up enter")
            assertEquals(1, cardChecksRefused)
        }

    @Test fun claudeWrapWidthChangeAcceptsTheSameOptions() =
        fixture("claude", capturedClaudeBatch("three-wide-q2")) {
            val card = confirmedClaudeChatCard()
            frame = capturedClaudeBatch("three-narrow-q2-checked")
            afterSend = capturedClaudeBatch("three-narrow-q3")
            var delivered = false
            vm.answerChoice("p1", card, checkNotNull(card.claudeCheckboxAction), target = vm.paneTextTarget,
                onDelivered = { delivered = true })
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("down down down down enter"), sent)
            assertTrue(vm.notice, delivered)
        }

    @Test fun claudeSpinnerAndHerdrStatusChangeDoNotInvalidateTheAnswer() =
        fixture("claude", robustClaude("webmobile-question")) {
            val card = confirmedClaudeChatCard()
            status(Status.WORKING)
            frame = "✻ Thinking…\n" + frame
            pickClaudeAndVerifyReceipt(card)
        }

    @Test fun claudeTrulyChangedQuestionRefreshesChatAndAcceptsOnlyTheNewTap() =
        fixture("claude", robustClaude("webmobile-question")) {
            val card = confirmedClaudeChatCard()
            frame = robustClaude("webmobile-question").replace("What should the fictional WebMobile demo keep?",
                "Which layout should the fictional WebMobile demo try first?")
            vm.answerChoice("p1", card, card.choices.first(), target = vm.paneTextTarget)
            drainWithTime { !vm.answerInFlight("p1") }
            assertTrue(sent.isEmpty())
            assertFalse(vm.notice == CARD_UPDATED_NOTE)
            val fresh = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            assertTrue(fresh.question.contains("try first"))
            pickClaudeAndVerifyReceipt(fresh)
        }

    @Test fun claudeChangedTabQuestionWithSameTabTitlesRequiresANewPick() =
        fixture("claude", capturedClaudeBatch("four-wide-q1")) {
            val card = confirmedClaudeChatCard()
            frame = capturedClaudeBatch("four-wide-q1").replace("Minimal (Recommended)", "Minimal export (Recommended)")
            vm.answerChoice("p1", card, card.choices.first(), target = vm.paneTextTarget)
            drainWithTime { !vm.answerInFlight("p1") }
            assertTrue(sent.isEmpty())
            val fresh = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            assertEquals("Question 1 of 4", fresh.shownParts().step)
            assertEquals("Minimal export (Recommended)", fresh.choices.first().label)
            afterSend = capturedClaudeBatch("four-wide-q2")
            var delivered = false
            vm.answerChoice("p1", fresh, fresh.choices.first(), target = vm.paneTextTarget, onDelivered = { delivered = true })
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("enter"), sent)
            assertTrue(vm.notice, delivered)
        }

    @Test fun webMobileTwoOptionClaudeQuestionRendersInChatAndSendsCustomAnswer() =
        fixture("claude", robustClaude("webmobile-question")) {
            status(Status.IDLE)
            recentResult = ExecResult(0, "Earlier response without the open question.", "")
            readSelectedPane()
            readSelectedPane()
            val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            assertEquals("WebMobile", card.shownParts().tabs.single().title)
            assertEquals(listOf("Keep the current layout", "Use the compact layout", "Type something.", "Chat about this"),
                card.choices.map { it.label })
            assertEquals(listOf("Reuse the demo layout.", "Show the condensed demo layout."),
                card.choices.take(2).map { it.description })
            assertTrue(sent.isEmpty())

            val input = "Keep both layouts available"
            afterKeys = { keys -> when (keys) {
                "down down" -> robustClaude("webmobile-focused")
                "enter" -> "● Answered Claude's questions:\n  ⎿  · ${card.question} → $input\n\n──────────\n❯ \n──────────"
                else -> null
            } }
            afterText = robustClaude("webmobile-typed")
            var delivered = false
            vm.answerTyped(vm.paneTextTarget, card, card.choices[2], input) { delivered = true }
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("down down", "text:$input", "enter"), sent)
            assertTrue(delivered)
            assertNull(vm.cardParse("p1", vm.paneText))
        }

    @Test fun webMobileLongAskAcceptsOtherFromChatAndConfirmsItsReceipt() =
        fixture("claude", robustClaude("webmobile-long-question")) {
            status(Status.IDLE)
            recentResult = ExecResult(0, "Earlier response without the open question.", "")
            val card = confirmedClaudeChatCard()
            assertEquals("WebMobile", card.shownParts().tabs.single().title)
            assertTrue(card.question.contains("keeps every field visible on a small screen."))
            assertEquals(4, card.choices.size)
            val input = "Keep both layouts available"
            afterKeys = { keys -> when (keys) {
                "down down" -> robustClaude("webmobile-long-focused")
                "enter" -> "● Answered Claude's questions:\n  ⎿  · ${card.question} → $input\n\n──────────\n❯ \n──────────"
                else -> null
            } }
            afterText = robustClaude("webmobile-long-typed")
            var delivered = false
            sendClaudeOtherDraft(card, input) { delivered = true }
            assertEquals(listOf("down down", "text:$input", "enter"), sent)
            assertTrue(vm.notice, delivered)
            assertFalse(vm.notice == CARD_UPDATED_NOTE)
            assertNull(vm.cardParse("p1", vm.paneText))
        }

    @Test fun claudeCheckboxWriteInConfirmsItsNativeCheckWithoutTogglingItOff() =
        fixture("claude", robustClaude("sections-focused")) {
            val card = shown()
            assertTrue(card.claudeWriteInFocused)
            val other = card.choices.single { it.label == "[ ] Type something" }
            afterText = robustClaude("sections-typed")
            var delivered = false
            vm.answerTyped(vm.cardTarget("p1"), card, other, "Append index") { delivered = true }
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("text:Append index"), sent)
            assertTrue(delivered)
            assertEquals("[✔] Type something", shown().choices.single { it.keys == other.keys }.label)
            val manuallyToggledOff = checkNotNull(detectPrompt(robustClaude("sections-enter"), true, "claude"))
            assertEquals("[ ] Type something", manuallyToggledOff.choices.single { it.keys == other.keys }.label)
        }

    private fun Fixture.sendClaudeOtherDraft(card: Prompt, text: String, delivered: () -> Unit) {
        val other = card.choices.single { it.label == "Type something." }
        val draft = AppViewModel.ChatAnswerDraft(vm.paneTextTarget, card, other)
        vm.setChatAnswerDraft("fixture", "p1", draft)
        assertTrue(sent.isEmpty())
        val typed = draft.withText(text)
        vm.setChatAnswerDraft("fixture", "p1", typed)
        vm.sendChatAnswerDraft(vm.paneTextTarget, card, typed) { delivered() }
        drainWithTime { !vm.answerInFlight("p1") }
    }

    @Test fun batchClaudeOtherOpensWithArrowsAndSubmitsAfterSeparateReviewTap() =
        fixture("claude", robustClaude("type-batch-open")) {
            val first = confirmedClaudeChatCard()
            afterKeys = { keys -> when (keys) {
                "down down" -> robustClaude("type-batch-focused")
                "enter" -> robustClaude("type-batch-next")
                else -> null
            } }
            afterText = robustClaude("type-batch-typed")
            var delivered = false
            sendClaudeOtherDraft(first, "Carousel") { delivered = true }
            assertTrue(vm.notice, delivered)
            assertEquals(listOf("down down", "text:Carousel", "enter"), sent)

            val second = confirmedClaudeChatCard()
            assertEquals("Question 2 of 2", second.shownParts().step)
            afterKeys = null
            afterSend = robustClaude("type-batch-review")
            vm.answerChoice("p1", second, second.choices.first(), target = vm.paneTextTarget)
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("down down", "text:Carousel", "enter", "enter"), sent)

            val review = confirmedClaudeChatCard()
            assertTrue(vm.paneText.contains("→ Carousel"))
            assertEquals("Submit answers", review.choices.first().label)
            afterSend = "● Answered Claude's questions:\n" +
                "  ⎿  · What layout should the fictional album use? → Carousel\n" +
                "     · How should the fictional album be ordered? → By title\n\n──────────\n❯ \n──────────"
            delivered = false
            vm.answerChoice("p1", review, review.choices.first(), target = vm.paneTextTarget, onDelivered = { delivered = true })
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("down down", "text:Carousel", "enter", "enter", "enter"), sent)
            assertTrue(vm.notice, delivered)
            assertNull(vm.cardParse("p1", vm.paneText))
        }

    @Test fun singleClaudeWriteInWaitsForTheCapturedNativeAnswerReceipt() =
        fixture("claude", robustClaude("single-question")) {
            afterKeys = { keys -> when (keys) {
                "down down down" -> robustClaude("single-focused")
                "enter" -> robustClaude("single-receipt")
                else -> null
            } }
            afterText = robustClaude("single-typed")
            var delivered = false
            sendClaudeOtherDraft(confirmedClaudeChatCard(), "purple") { delivered = true }
            assertEquals(listOf("down down down", "text:purple", "enter"), sent)
            assertTrue(delivered)
        }

    @Test fun composerWaitsForTheUntabbedTypeSomethingCardToBeAnswered() =
        fixture("claude", robustClaude("single-question")) {
            afterKeys = { keys -> when (keys) {
                "down down down" -> robustClaude("single-focused")
                "enter" -> robustClaude("single-receipt")
                else -> null
            } }
            afterText = robustClaude("single-typed")
            val card = confirmedClaudeChatCard()
            assertNull(card.claudeWriteIn)
            val route = vm.sendComposerText(checkNotNull(vm.pane("p1")), "purple", card, vm.paneTextTarget, terminalView = false)
            assertEquals(AppViewModel.ComposerRoute.QUEUED, route)
            assertTrue(sent.isEmpty())
            assertFalse(vm.answerInFlight("p1"))
            assertEquals("purple", vm.queued.single().text)
            var delivered = false
            sendClaudeOtherDraft(card, "purple") { delivered = true }
            assertTrue(delivered)
            assertEquals(listOf("down down down", "text:purple", "enter"), sent)
        }

    // grok's review, finding 5: the same answer's receipt already above the dialog from an earlier turn
    // is not taken as this answer's: only a receipt newer than the keys confirms it.
    private fun receiptAbove(screen: String) = robustClaude("single-receipt").lines()
        .let { l -> l.take(l.indexOfFirst { "Saut" in it } + 1) }.joinToString("\n") + "\n" + screen

    @Test fun anOlderMatchingReceiptAboveTheDialogDoesNotConfirmTheAnswer() =
        fixture("claude", receiptAbove(robustClaude("single-question"))) {
            afterKeys = { keys -> when (keys) {
                "down down down" -> receiptAbove(robustClaude("single-focused"))
                // The dialog closes but no new receipt is drawn yet: only the old one shows.
                "enter" -> robustClaude("single-receipt")
                else -> null
            } }
            afterText = receiptAbove(robustClaude("single-typed"))
            var delivered = false
            sendClaudeOtherDraft(confirmedClaudeChatCard(), "purple") { delivered = true }
            assertEquals(listOf("down down down", "text:purple", "enter"), sent)
            // 2.3.1: Enter went, so the answer is spent all the same; only the note says that nothing confirmed it.
            assertTrue(delivered)
            assertEquals("the old receipt is not this answer's", CLAUDE_ANSWER_UNCONFIRMED, vm.notice)
        }

    @Test fun aNewReceiptBelowAnOlderMatchingOneConfirmsTheAnswerOnce() =
        fixture("claude", receiptAbove(robustClaude("single-question"))) {
            afterKeys = { keys -> when (keys) {
                "down down down" -> receiptAbove(robustClaude("single-focused"))
                "enter" -> receiptAbove(robustClaude("single-receipt"))
                else -> null
            } }
            afterText = receiptAbove(robustClaude("single-typed"))
            var delivered = false
            sendClaudeOtherDraft(confirmedClaudeChatCard(), "purple") { delivered = true }
            assertEquals(listOf("down down down", "text:purple", "enter"), sent)
            assertTrue(delivered)
        }

    @Test fun typedChatDraftSendsOnceAsOrdinaryTextWhenClaudeAskIsGone() =
        fixture("claude", robustClaude("first")) {
            val card = confirmedClaudeChatCard()
            val other = card.choices.single { it.label == "Type something." }
            val text = "Continue with the sample"
            val draft = AppViewModel.ChatAnswerDraft(vm.paneTextTarget, card, other, text)
            vm.setChatAnswerDraft("fixture", "p1", draft)
            frame = robustClaude("after-cancel")
            var delivered = false
            repeat(2) { vm.sendChatAnswerDraft(vm.paneTextTarget, card, draft) { delivered = true } }
            drainWithTime { delivered && !vm.answerInFlight("p1") }
            assertEquals(listOf("text:$text", "enter"), sent)
            assertFalse(vm.notice == CARD_UPDATED_NOTE)
        }

    @Test fun claudeInitialWriteInReadsBackTextBeforeAdvancing() = fixture("claude", robustClaude("first")) {
        val focused = robustClaude("custom-draft")
        afterKeys = { keys -> when (keys) {
            "down down" -> focused.replace("Compact ledger", "Type something.")
            "enter" -> robustClaude("second")
            else -> null
        } }
        afterText = focused
        var delivered = false
        runEdit("Compact ledger", mutableListOf()) { delivered = true }
        assertEquals(listOf("down down", "text:Compact ledger", "enter"), sent)
        assertTrue(delivered)
    }

    @Test fun claudeChatCanRevisitTheEarlierTabWithoutAnswering() = fixture("claude", robustClaude("second")) {
        val current = shown()
        afterSend = robustClaude("revisit")
        vm.moveToQuestion(vm.cardTarget("p1"), current, 0, "Layout")
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("left"), sent)
        val earlier = shown()
        assertEquals("Layout", earlier.shownParts().tabs.single { it.current }.title)
        assertEquals("Compact ledger", earlier.claudeWriteIn)
    }

    @Test fun claudeRevisitedWriteInReadsBackReplacementAndNativeAdvance() = fixture("claude", robustClaude("revisit")) {
        val focused = robustClaude("revisit-focused")
        afterKeys = { keys -> when (keys) {
            "down down" -> focused
            "ctrl+u" -> focused.replace("Compact ledger", "Type something.")
            "enter" -> robustClaude("revised-next")
            else -> null
        } }
        afterText = robustClaude("revised-draft")
        var delivered = false
        runEdit("Revised report", mutableListOf()) { delivered = true }
        assertEquals(listOf("down down", "ctrl+u", "text:Revised report", "enter"), sent)
        assertTrue(delivered)
    }

    @Test fun claudeRevisitedWriteInRendersThePriorAnswer() {
        fun card(name: String) = checkNotNull(detectPrompt(claudeWriteIn(name), true, "claude"))
        assertEquals(null, card("before").claudeWriteIn)
        assertEquals("Violet sample", card("typed").claudeWriteIn)
        val revisited = card("back")
        assertFalse(revisited.terminalReview)
        assertEquals("Violet sample", revisited.claudeWriteIn)
        assertEquals("3", revisited.choices.single { it.label == "Type something." }.keys)
    }

    @Test fun claudeRevisitedWriteInVerifiesClearPasteAndSubmit() = fixture("claude", claudeWriteIn("back")) {
        val card = shown()
        assertEquals("Violet sample", card.claudeWriteIn)
        val edit = card.choices.single { it.label == "Type something." }
        val focused = claudeWriteIn("typed").replace("☐ Color", "☒ Color")
        afterKeys = { keys -> when (keys) {
            "down down" -> focused
            "ctrl+u" -> focused.replace("Violet sample", "Type something.")
            "enter" -> robustClaude("revised-next").replace("Layout", "Color").replace("Detail", "Shape")
            else -> null
        } }
        afterText = focused.replace("Violet sample", "Orange sample")
        var delivered = false
        vm.answerTyped(vm.cardTarget("p1"), card, edit, "Orange sample") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down", "ctrl+u", "text:Orange sample", "enter"), sent)
        assertTrue(delivered)
    }

    @Test fun claudeWriteInDoesNotPasteAfterTheFieldFailsToClear() = fixture("claude", claudeWriteIn("typed")) {
        val card = shown()
        val edit = card.choices.single { it.label == "Type something." }
        vm.answerTyped(vm.cardTarget("p1"), card, edit, "Orange sample") { fail("Edit submitted") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("ctrl+u"), sent)
    }

    @Test fun claudeWriteInPlaceholderLiteralSendsNothing() = fixture("claude", claudeWriteIn("back")) {
        val card = shown()
        val edit = card.choices.single { it.label == "Type something." }
        vm.answerTyped(vm.cardTarget("p1"), card, edit, "Type something.") { fail("Edit submitted") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun claudeWriteInTooLongForTheRowSendsNothing() = fixture("claude", claudeWriteIn("back")) {
        val card = shown()
        assertTrue(card.claudeWriteInMax in 1..200)
        val edit = card.choices.single { it.label == "Type something." }
        vm.answerTyped(vm.cardTarget("p1"), card, edit, "x".repeat(card.claudeWriteInMax + 1)) { fail("Edit submitted") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun claudeWriteInWideCharactersCountAsTwoColumns() = fixture("claude", claudeWriteIn("back")) {
        val card = shown()
        val edit = card.choices.single { it.label == "Type something." }
        val wide = "\u754c".repeat(card.claudeWriteInMax / 2 + 1)
        assertTrue(wide.length <= card.claudeWriteInMax)
        vm.answerTyped(vm.cardTarget("p1"), card, edit, wide) { fail("Edit submitted") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun claudeWriteInRestoresWhenTheClearIsNotConfirmed() = fixture("claude", claudeWriteIn("back")) {
        val card = shown()
        val edit = card.choices.single { it.label == "Type something." }
        val focused = claudeWriteIn("typed").replace("\u2610 Color", "\u2612 Color")
        afterKeys = { keys -> if (keys == "down down" || keys == "ctrl+u") focused else null }
        vm.answerTyped(vm.cardTarget("p1"), card, edit, "Orange sample") { fail("Edit submitted") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down", "ctrl+u"), sent)
    }

    private fun Fixture.writeInFrames(): String {
        val focused = claudeWriteIn("typed").replace("\u2610 Color", "\u2612 Color")
        afterKeys = { keys -> when (keys) {
            "down down" -> focused
            "ctrl+u" -> focused.replace("Violet sample", "Type something.")
            else -> null
        } }
        return focused
    }

    private fun Fixture.runEdit(text: String, messages: MutableList<String>, delivered: () -> Unit = { fail("Edit submitted") }) {
        val card = shown()
        val edit = card.choices.single { it.label == "Type something." }
        vm.answerTyped(vm.cardTarget("p1"), card, edit, text, { messages += it }, delivered)
        drainWithTime { !vm.answerInFlight("p1") }
    }

    @Test fun claudeWriteInVerifiedRestoreWhenThePasteIsNotConfirmed() = fixture("claude", claudeWriteIn("back")) {
        val focused = writeInFrames()
        val cleared = focused.replace("Violet sample", "Type something.")
        afterTextFn = { t -> if (t == "Violet sample") focused.replace("Violet sample", t) else cleared }
        val messages = mutableListOf<String>()
        runEdit("Orange sample", messages)
        assertEquals(listOf("down down", "ctrl+u", "text:Orange sample", "text:Violet sample"), sent)
        assertFalse("enter" in sent)
        assertEquals(listOf("Not sent. The previous answer was put back unchanged."), messages)
    }

    @Test fun claudeWriteInSaysTheFieldMayHaveChangedWhenRestoreFails() = fixture("claude", claudeWriteIn("back")) {
        val focused = writeInFrames()
        afterText = focused.replace("Violet sample", "Type something.")
        val messages = mutableListOf<String>()
        runEdit("Orange sample", messages)
        assertFalse("enter" in sent)
        assertEquals(listOf("Not sent. The answer field may have changed; check the current card before answering."), messages)
    }

    @Test fun claudeWriteInLeavesSomeoneElsesTextAlone() = fixture("claude", claudeWriteIn("back")) {
        val focused = writeInFrames()
        afterText = focused.replace("Violet sample", "Typed elsewhere")
        val messages = mutableListOf<String>()
        runEdit("Orange sample", messages)
        assertEquals(listOf("down down", "ctrl+u", "text:Orange sample"), sent)
        assertEquals(1, messages.size)
        assertTrue(messages.single().contains("other text"))
    }

    @Test fun claudeWriteInRefusedEnterReportsTheRestore() = fixture("claude", claudeWriteIn("back")) {
        val focused = writeInFrames()
        afterTextFn = { t -> focused.replace("Violet sample", t) }
        var checks = 0
        beforeCheck = { checks++; ansiOverride = if (checks == 4) frame + "\nA new line under the question" else null }
        val messages = mutableListOf<String>()
        runEdit("Orange sample", messages)
        assertFalse("enter" in sent)
        assertEquals(1, messages.size)
        assertFalse(messages.single().contains("updated"))
        assertTrue(messages.single().startsWith("Not sent. The "))
    }

    @Test fun claudeWriteInRefusedPasteReportsTheFieldState() = fixture("claude", claudeWriteIn("back")) {
        writeInFrames()
        var checks = 0
        beforeCheck = { checks++; ansiOverride = if (checks >= 3) frame + "\nA new line under the question" else null }
        val messages = mutableListOf<String>()
        runEdit("Orange sample", messages)
        assertEquals(1, messages.size)
        assertEquals("Not sent. The answer field may have changed; check the current card before answering.", messages.single())
    }


    // 2.2.13 round 5 (Codex BLOCK 86a2a55a): recovery acts only on states reachable from a write that
    // was confirmed or may have reached the pane, never after a definite refusal before any input.
    @Test fun claudeWriteInRefusedClearLeavesAnInterveningNativeClearAlone() = fixture("claude", claudeWriteIn("back")) {
        val focused = writeInFrames()
        var checks = 0
        beforeCheck = { checks++; if (checks == 2) frame = focused.replace("Violet sample", "Type something.") }
        val messages = mutableListOf<String>()
        runEdit("Orange sample", messages)
        assertEquals(listOf("down down"), sent)
        assertFalse(sent.any { it.startsWith("text:") })
        assertFalse(messages.any { it.contains("put back") })
    }

    @Test fun claudeWriteInRefusedClearLeavesAnInterveningReplacementDraftAlone() = fixture("claude", claudeWriteIn("back")) {
        val focused = writeInFrames()
        var checks = 0
        beforeCheck = { checks++; if (checks == 2) frame = focused.replace("Violet sample", "Orange sample") }
        val messages = mutableListOf<String>()
        runEdit("Orange sample", messages)
        assertEquals(listOf("down down"), sent)
    }

    @Test fun claudeWriteInRefusedPasteLeavesAnInterveningReplacementDraftAlone() = fixture("claude", claudeWriteIn("back")) {
        val focused = writeInFrames()
        var checks = 0
        beforeCheck = { checks++; if (checks == 3) frame = focused.replace("Violet sample", "Orange sample") }
        val messages = mutableListOf<String>()
        runEdit("Orange sample", messages)
        assertEquals(listOf("down down", "ctrl+u"), sent)
        assertFalse("enter" in sent)
        assertEquals(1, messages.size)
        assertTrue(messages.single().contains("other text"))
    }

    @Test fun claudeWriteInRefusedPasteStillRestoresTheFieldItClearedItself() = fixture("claude", claudeWriteIn("back")) {
        val focused = writeInFrames()
        afterTextFn = { t -> focused.replace("Violet sample", t) }
        var checks = 0
        // The check refuses the paste once (a transient extra row); the recovery read then sees the cleared field.
        beforeCheck = { checks++; if (checks == 3) { ansiOverride = frame + "\nA new line under the question"; afterGuardedVisibleRead = { ansiOverride = null } } }
        val messages = mutableListOf<String>()
        runEdit("Orange sample", messages)
        assertEquals(listOf("down down", "ctrl+u", "text:Violet sample"), sent)
        assertEquals(listOf("Not sent. The previous answer was put back unchanged."), messages)
    }

    @Test fun claudeWriteInUncertainClearIsStillRestored() = fixture("claude", claudeWriteIn("back")) {
        val focused = writeInFrames()
        afterTextFn = { t -> focused.replace("Violet sample", t) }
        var checks = 0
        beforeCheck = { checks++; failAfterSend = checks == 2 }
        val messages = mutableListOf<String>()
        runEdit("Orange sample", messages)
        failAfterSend = false
        assertEquals(listOf("down down", "ctrl+u", "text:Violet sample"), sent)
        assertFalse("enter" in sent)
        assertEquals(listOf("Not sent. The previous answer was put back unchanged."), messages)
    }

    @Test fun claudeWriteInUncertainPasteIsClearedAndRestored() = fixture("claude", claudeWriteIn("back")) {
        val focused = writeInFrames()
        afterTextFn = { t -> focused.replace("Violet sample", t) }
        failNextText = true
        val messages = mutableListOf<String>()
        runEdit("Orange sample", messages)
        assertEquals(listOf("down down", "ctrl+u", "text:Orange sample", "ctrl+u", "text:Violet sample"), sent)
        assertFalse("enter" in sent)
        assertEquals(listOf("Not sent. The previous answer was put back unchanged."), messages)
    }

    // 2.2.13 round 6 (Codex BLOCK d51b6bc3): a write permit revoked at admission sent nothing, so it
    // must not mark the phase as sent, even when the app is back in the foreground before recovery.
    @Test fun claudeWriteInRevokedClearAdmissionLeavesAnInterveningNativeClearAlone() = fixture("claude", claudeWriteIn("back")) {
        val focused = writeInFrames()
        onAdmit = { n -> if (n == 2) { frame = focused.replace("Violet sample", "Type something."); revokeNextAdmission() } }
        val messages = mutableListOf<String>()
        runEdit("Orange sample", messages)
        assertEquals(listOf("down down"), sent)
        assertFalse(messages.any { it.contains("put back") })
    }

    @Test fun claudeWriteInRevokedPasteAdmissionLeavesAnInterveningReplacementDraftAlone() = fixture("claude", claudeWriteIn("back")) {
        val focused = writeInFrames()
        onAdmit = { n -> if (n == 3) { frame = focused.replace("Violet sample", "Orange sample"); revokeNextAdmission() } }
        val messages = mutableListOf<String>()
        runEdit("Orange sample", messages)
        assertEquals(listOf("down down", "ctrl+u"), sent)
        assertEquals(1, messages.size)
        assertTrue(messages.single().contains("other text"))
    }

    @Test fun claudeWriteInDecomposedTextIsMeasuredAndVerifiedAsComposed() = fixture("claude", claudeWriteIn("back")) {
        val card = shown()
        val decomposed = "x\u0301".repeat(card.claudeWriteInMax / 2 + 1)
        val messages = mutableListOf<String>()
        runEdit(decomposed, messages)
        assertEquals(emptyList<String>(), sent)
        assertEquals(1, messages.size)
    }

    @Test fun claudeWriteInShortDecomposedTextIsSentComposed() = fixture("claude", claudeWriteIn("back")) {
        val focused = writeInFrames()
        afterTextFn = { t -> focused.replace("Violet sample", t) }
        val focus = afterKeys
        afterKeys = { keys -> if (keys == "enter")
            robustClaude("revised-next").replace("Layout", "Color").replace("Detail", "Shape") else focus?.invoke(keys) }
        var delivered = false
        runEdit("cafe\u0301", mutableListOf()) { delivered = true }
        assertEquals(listOf("down down", "ctrl+u", "text:caf\u00e9", "enter"), sent)
        assertTrue(delivered)
    }

    /** 2.2.12: Skip: Esc hands the keys to the composer (checked: no focus in the form), then the reply. */
    @Test fun ompFormSkipGoesToTheComposer() = fixture("omp", ompFormScreen()) {
        readSelectedPane()
        val card = displayed()
        val skip = card.choices.single { it.keys == "omp-form:skip" }
        afterSend = ompFormScreen().replace("❯ message", "  message")
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, skip, "not now, carry on") {}
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("esc", "text:not now, carry on", "enter"), sent)
    }

    /** 2.2.12: Submit as shown is Enter in the field. */
    @Test fun ompFormSubmitAsShownIsEnter() = fixture("omp", ompFormScreen()) {
        readSelectedPane()
        val card = displayed()
        answer(card, index = card.choices.indexOfFirst { it.keys == "omp-form:submit" })
        assertEquals(listOf("enter"), sent)
    }

    @Test fun ompFormSubmitsOnTheFirstTapWhenOnlyTheStatusTimerTicks() = fixture("omp", ompFormScreen()) {
        readSelectedPane()
        val card = displayed()
        val shown = frame
        assertTrue("uses the captured timer row", "❓ 3m" in shown)
        beforeCheck = { frame = shown.replace("❓ 3m", "❓ 4m") }
        answer(card, index = card.choices.indexOfFirst { it.keys == "omp-form:submit" })
        assertEquals(listOf("enter"), sent)
        assertEquals(0, cardChecksRefused)
    }

    /** 2.2.7: Submit moves the highlight down, one checked step at a time, and presses Enter only on Submit. */
    @Test fun ompSubmitStepsDownToSubmitThenEnter() = fixture("omp", ompScreen("ask-open-other.ansi")) {
        readSelectedPane()
        val card = displayed()
        val submit = card.choices.single { it.keys == com.billmongan.herdrdroid.herdr.OmpAsk.SUBMIT }
        // Down folds the open question, its selection kept (shortened), and puts the highlight on Submit.
        afterSend = ompScreen("ask-submit.ansi").replace("   Leave as CHECK-F…   List the 7 commit…   The commits are…   ✓ Other: look at the…",
            "   ✓ Leave as CHECK-F…   List the 7 commit…   The commits are…   Other: look at the…")
        vm.answerChoice("p1", card, submit, target = checkNotNull(vm.paneTextTarget))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down", "enter"), sent)
    }

    /** Codex's re-review: an answer that changes while the highlight moves to Submit stops the Submit; Enter never goes. */
    @Test fun ompSubmitStopsWhenAnAnswerChangesOnTheWay() = fixture("omp", ompScreen("ask-open-other.ansi")) {
        readSelectedPane()
        val card = displayed()
        val submit = card.choices.single { it.keys == com.billmongan.herdrdroid.herdr.OmpAsk.SUBMIT }
        afterSend = ompScreen("ask-submit.ansi").replace("   Leave as CHECK-F…   List the 7 commit…   The commits are…   ✓ Other: look at the…",
            "   ✓ Leave as CHECK-F…   List the 7 commit…   The commits are…   Other: look at the…")
            .replace("✓ Leave as CHECK-FIRST   Check", "Leave as CHECK-FIRST   ✓ Check")
        vm.answerChoice("p1", card, submit, target = checkNotNull(vm.paneTextTarget))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals("only the first Down", listOf("down"), sent)
        assertEquals("The current answer field could not be verified. Wait for the card to refresh and try again.", vm.notice)
    }

    /** Grok's re-review: OpenCode's own-answer row: the digit, then the text and Enter, each under the check. */
    @Test fun openCodeOwnAnswerGoesThroughTheCheck() = fixture("opencode", nativeQuestion(1)) {
        readSelectedPane()
        val card = displayed()
        val digit = checkNotNull(card.openCodeCustom)
        afterSend = nativeQuestion(1).replace("┃  ↑↓ select  enter submit  esc dismiss", "┃  enter submit  esc close")
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, Choice("Type your own answer", digit, false), "MariaDB") {}
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf(digit, "text:MariaDB", "enter"), sent)
        assertEquals("the digit and the text each went through the check", 2, pythonChecks + shellChecks)
    }

    /** 2.2.7 (the user: "the stop button in chat view doesn't work"): each agent's own interrupt, once. */
    @Test fun stopSendsEachAgentsInterruptOnce() {
        val want = mapOf(
            "claude" to "esc", "codex" to "esc", "copilot" to "esc", "agy" to "esc", "vibe" to "esc", "pi" to "esc",
            "omp" to "esc", "muse" to "esc", "opencode" to "esc esc", "opencode-work" to "esc esc",
            "grok" to "ctrl+c", "kiro" to "ctrl+c", "hermes" to "ctrl+c",
        )
        for ((agent, keys) in want) fixture(agent, "working on it") {
            status(Status.WORKING)
            vm.stopPane(checkNotNull(vm.pane("p1")))
            drainUntil { sent.isNotEmpty() }
            assertEquals(agent, listOf(keys), sent)
        }
    }

    /**
     * The regression: Stop went through the pane's send queue, so it waited behind other input to the
     * pane and, with the link down, was kept and sent after the reconnect. Now it goes at once, past a
     * held lane and past a screen that changed, and is never kept for later.
     */
    @Test fun stopGoesAtOnceAndIsNeverKeptForLater() = fixture("claude", "working on it") {
        status(Status.WORKING)
        val lanes = AppViewModel::class.java.getDeclaredField("paneDispatch").apply { isAccessible = true }.get(vm)
            as com.billmongan.herdrdroid.herdr.PaneDispatch
        val held = checkNotNull(lanes.tryAcquire("fixture" to "p1"))
        try {
            frame = "a different screen"
            vm.stopPane(checkNotNull(vm.pane("p1")))
            drainUntil { sent.isNotEmpty() }
            assertEquals("past a busy lane and a changed screen", listOf("esc"), sent)
        } finally { held() }
        sent.clear()
        val field = AppViewModel::class.java.getDeclaredField("link\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (field.get(vm) as androidx.compose.runtime.MutableState<Link>).value = Link.RECONNECTING
        vm.stopPane(checkNotNull(vm.pane("p1")))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(vm.sendNoticeFor("p1").orEmpty(), vm.sendNoticeFor("p1").orEmpty().startsWith("Not stopped"))
        (field.get(vm) as androidx.compose.runtime.MutableState<Link>).value = Link.CONNECTED
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("not sent after the reconnect either", sent.isEmpty())
        // 2.2.15: a new terminal or session of the same agent is not another occupant: Stop goes.
        val pane = checkNotNull(vm.pane("p1"))
        terminal = "replacement"
        vm.stopPane(pane)
        drainUntil { sent.isNotEmpty() }
        assertEquals(listOf("esc"), sent)
        sent.clear()
        // Another agent on both reads: nothing typed, and Stop anyway offered with both readings.
        com.billmongan.herdrdroid.herdr.RefusalPolicy.REREAD_MS = 0
        liveAgent = "codex"
        vm.stopPane(pane)
        drainUntil { com.billmongan.herdrdroid.herdr.SendAnyway.ask != null }
        assertTrue(sent.isEmpty())
        com.billmongan.herdrdroid.herdr.SendAnyway.dismiss()
        com.billmongan.herdrdroid.herdr.RefusalPolicy.REREAD_MS = 400
    }

    /** Codex's review: the app locking (or the server changing) during Stop's pane read stops the keys. */
    @Test fun stopIsNotSentWhenTheAppLocksDuringItsRead() = fixture("claude", "working on it") {
        status(Status.WORKING)
        val lockedField = AppViewModel::class.java.getDeclaredField("locked\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        onPaneGet = { (lockedField.get(vm) as androidx.compose.runtime.MutableState<Boolean>).value = true }
        vm.stopPane(checkNotNull(vm.pane("p1")))
        drainUntil { vm.notice.orEmpty().startsWith("Not stopped") }
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("locked"))
        assertTrue(sent.isEmpty())
    }

    /**
     * 2.2.8 (the user: "it said it couldn't read it although it looked like a fairly standard question"): when
     * the recent read can't prove the dialog, the live screen is read, and its proven dialog is the card.
     */
    @Test fun agyNativePickerUsesFreshViewportAndDiscardsStaleRecentCard() {
        val picker = checkNotNull(javaClass.getResource(
            "/screens/agy/captured-1.5.18-native-question/picker.txt"
        )).readText()
        fixture("agy", picker) {
            status(Status.WORKING)
            recentResult = ExecResult(0, "Preparing the question.", "")
            repeat(3) { readSelectedPane() }
            assertTrue(checkNotNull(vm.cardParse("p1", vm.paneText)).terminalReview)
            assertTrue(vm.paneText.contains("Which fixture label?"))

            recentResult = ExecResult(0, picker, "")
            frame = "Continuing after the question."
            repeat(3) { readSelectedPane() }
            assertFalse(vm.paneText.contains("Which fixture label?"))
            assertNull(vm.cardParse("p1", vm.paneText))
            assertTrue(sent.isEmpty())
        }
    }

    @Test fun agyFileAccessShowsDetailsAndSendsOnlyTheSelectedDigit() {
        val screen = res("/screens/agy/derived-2.2.11/file-access.txt")
        val preview = checkNotNull(detectPrompt(screen, false, "agy"))
        assertEquals("Allow access to this file?", preview.question)
        assertEquals(listOf("Yes, allow access", "Yes, and always allow non-workspace access", "No, deny access", "Cancel"),
            preview.choices.map { it.label })
        assertTrue(preview.shownParts().details.any { it.contains("Reason: The helper is outside the current workspace.") })
        assertTrue(preview.shownParts().details.any { it.contains("Read: /work/tools/helper") })
        assertEquals(listOf(listOf("1"), listOf("2"), listOf("3"), listOf("esc")),
            preview.choices.map { com.billmongan.herdrdroid.herdr.menuKeys(preview, it) })
        val write = checkNotNull(detectPrompt(screen.replace("Read: ", "Write: "), false, "agy"))
        assertTrue(write.shownParts().details.any { it.contains("Write: /work/tools/helper") })
        fixture("agy", screen) {
            readSelectedPane()
            val shown = displayed()
            val target = checkNotNull(vm.paneTextTarget)
            answer(shown, target, index = 1)
            assertTrue(sent.isEmpty())
            assertNotNull(vm.approveAllPending)
            vm.cancelApproveAll()
            frame = screen.replace("/work/tools/helper", "/work/other/helper")
            answer(shown, target, index = 0)
            assertTrue("the old card must not authorize the replacement path", sent.isEmpty())
            frame = screen
            readSelectedPane()
            recentResult = ExecResult(0, screen, "")
            afterSend = ">"
            status(Status.IDLE)
            answer(displayed(), checkNotNull(vm.paneTextTarget), index = 2)
            assertEquals(listOf("3"), sent)
            assertNull(vm.cardParse("p1", vm.paneText))
        }
    }

    @Test fun agyClippedApprovalUsesFreshViewportAndDiscardsStaleRecentCard() {
        val clipped = checkNotNull(javaClass.getResource(
            "/screens/agy/captured-1.5.18-tall/clipped-a.txt"
        )).readText()
        fixture("agy", clipped) {
            status(Status.WORKING)
            recentResult = ExecResult(0, "Preparing the command.", "")
            repeat(3) { readSelectedPane() }
            assertTrue(checkNotNull(vm.cardParse("p1", vm.paneText)).terminalReview)
            assertTrue(vm.paneText.contains("fixture-a-011"))

            recentResult = ExecResult(0, clipped, "")
            frame = "Continuing after the approval."
            repeat(3) { readSelectedPane() }
            assertFalse(vm.paneText.contains("fixture-a-011"))
            assertNull(vm.cardParse("p1", vm.paneText))
            assertTrue(sent.isEmpty())
        }
    }

    @Test fun grokPrivacyOverlayUsesFreshViewportAndDiscardsStaleRecentCard() {
        val picker = checkNotNull(javaClass.getResource(
            "/screens/grok/captured-1.0.92-picker-draft/privacy-picker.txt"
        )).readText()
        fixture("grok", picker) {
            status(Status.WORKING)
            recentResult = ExecResult(0, "Opening settings.", "")
            repeat(3) { readSelectedPane() }
            assertTrue(checkNotNull(vm.cardParse("p1", vm.paneText)).terminalReview)
            assertTrue(vm.paneText.contains("Coding data, retention, and training"))

            recentResult = ExecResult(0, picker, "")
            frame = "Continuing after closing settings."
            repeat(3) { readSelectedPane() }
            assertFalse(vm.paneText.contains("Coding data, retention, and training"))
            assertNull(vm.cardParse("p1", vm.paneText))
            assertTrue(sent.isEmpty())
        }
    }

    @Test fun anUnprovenRecentReadFallsBackToTheLiveScreen() = fixture("claude",
        checkNotNull(javaClass.getResource("/screens/claude/synthetic-2.2.8-multiq/four-tabs-first.ansi")).readText()) {
        val live = frame
        val plain = com.billmongan.herdrdroid.herdr.stripAnsi(live).replace("\r", "").lines()
        recentResult = ExecResult(0, (listOf("❯ a stray echoed message") + plain.dropWhile { !it.startsWith("❯ 1.") }).joinToString("\n"), "")
        repeat(3) { readSelectedPane() }
        val p = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
        assertEquals("Which step should run first in the sample build?", p.shownParts().heading)
        assertFalse("the live screen, not the stray row", vm.paneText.contains("stray echoed"))
        assertTrue(p.choices.isNotEmpty())
        assertTrue(guardedVisibleReads > 0)
    }

    /** 2.2.8: Oh My Pi's approval box answered from the card while herdr calls it working: Deny, and a typed steer. */
    @Test fun ompApprovalBoxAnswersWhileHerdrSaysWorking() {
        val box = checkNotNull(javaClass.getResource("/screens/omp/synthetic-2.2.8-approval/approval-three.ansi")).readText()
        fixture("omp", box) {
            status(Status.WORKING)
            readSelectedPane()
            val card = checkNotNull(detectPrompt(vm.paneText, false, "omp")).forCard()
            answer(card, checkNotNull(vm.cardTarget("p1")), index = card.choices.indexOfFirst { it.label == "Deny" })
            assertEquals(listOf("down down enter"), sent)
        }
        fixture("omp", box) {
            status(Status.WORKING)
            readSelectedPane()
            val card = checkNotNull(detectPrompt(vm.paneText, false, "omp")).forCard()
            val steer = card.choices.single { it.keys == com.billmongan.herdrdroid.herdr.OMP_STEER }
            vm.answerTyped(checkNotNull(vm.cardTarget("p1")), card, steer, "use the cached copy instead") {}
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("text:use the cached copy instead", "enter"), sent)
        }
    }

    /**
     * 2.2.8 (the user: "I can't send a message while a question card is open ... let me send it from the app
     * at least"): a message sent while Oh My Pi's approval box is open waits in the app's queue; nothing is
     * typed into the box (where typing would deny the tool and steer).
     */
    @Test fun aMessageWhileTheApprovalIsOpenWaitsAndTypesNothing() =
        fixture("omp", checkNotNull(javaClass.getResource("/screens/omp/synthetic-2.2.8-approval/approval-three.ansi")).readText()) {
            status(Status.WORKING)
            readSelectedPane()
            assertTrue(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
            vm.enqueue("p1", "also check the cache")
            repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4)); Thread.sleep(5) }
            assertTrue("nothing typed into the box", sent.isEmpty())
            assertEquals(listOf("also check the cache"), vm.queued.filter { it.paneId == "p1" }.map { it.text })
        }

    /**
     * 2.2.8 (Codex's review 1): the live read is the card even when it shows the dialog closed. A stale
     * recent read with an unproven dialog, then a live screen with only the composer: no card, ever.
     */
    @Test fun aLiveComposerOutranksAStaleUnprovenRecentDialog() = fixture("claude",
        "Earlier reply line.\n\n" + "─".repeat(40) + "\n❯ \n" + "─".repeat(40) + "\n  ? for shortcuts\n") {
        val path = "/screens/claude/captured-2.1.332-ask3-long/tab1-60x21.visible.txt"
        val stale = checkNotNull(javaClass.getResource(path)).readText()
        val unproven = checkNotNull(detectPrompt(stale, true, "claude", "2.1.332")).forCard()
        assertTrue(unproven.terminalReview)
        assertTrue(unproven.choices.isEmpty())
        val composer = frame
        recentResult = ExecResult(0, stale, "")
        repeat(com.billmongan.herdrdroid.herdr.FALLBACK_READS + 4) {
            readSelectedPane()
            val card = vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude")
            assertTrue("no card from the stale recent dialog (read ${it + 1})", card == null || card.choices.isEmpty())
            assertEquals("the live screen, not the recent read (read ${it + 1})", composer.trimEnd(), vm.paneText.trimEnd())
        }
        assertTrue(guardedVisibleReads > 0)
        assertTrue(sent.isEmpty())
    }

    private fun ompCancel() = com.billmongan.herdrdroid.herdr.OmpAsk.CANCEL_LABEL
    private fun ompUnfocused() = ompScreen("ask-open-first.ansi").replace("❯ ◉ Leave", "  ◉ Leave")

    /** 2.2.12: Cancel, the Ask closed by the first Esc: one Esc, nothing more. */
    @Test fun ompAskCancelClosedByTheFirstEscSendsOne() = fixture("omp", ompScreen("ask-open-first.ansi")) {
        readSelectedPane()
        val card = displayed()
        afterSend = "  ⎋ done\n"
        vm.answerChoice("p1", card, card.choices[card.choices.indexOfFirst { it.label == ompCancel() }], target = checkNotNull(vm.cardTarget("p1")))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("esc"), sent)
    }

    /** 2.2.12: the first Esc only handed the keys to the composer and the pane is idle: the second Esc cancels. */
    @Test fun ompAskCancelIdleSendsTheSecondEsc() = fixture("omp", ompScreen("ask-open-first.ansi")) {
        status(Status.IDLE)
        readSelectedPane()
        val card = displayed()
        afterSend = ompUnfocused()
        vm.answerChoice("p1", card, card.choices[card.choices.indexOfFirst { it.label == ompCancel() }], target = checkNotNull(vm.cardTarget("p1")))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("esc", "esc"), sent)
    }

    /** 2.2.12: the same, but the pane is working: a second Esc would interrupt the agent, so the card says to tap again. */
    @Test fun ompAskCancelWhileWorkingSendsOnlyTheFirstEsc() = fixture("omp", ompScreen("ask-open-first.ansi")) {
        readSelectedPane()
        val card = displayed()
        afterSend = ompUnfocused()
        status(Status.WORKING)
        vm.answerChoice("p1", card, card.choices[card.choices.indexOfFirst { it.label == ompCancel() }], target = checkNotNull(vm.cardTarget("p1")))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("esc"), sent)
        assertEquals("Ask still open; tap Cancel again when omp is idle", vm.notice)
    }

    /** 2.2.12: the Ask is unchanged after the first Esc (the highlight still on it): no second Esc. */
    @Test fun ompAskCancelThatChangedNothingSendsOnlyTheFirstEsc() = fixture("omp", ompScreen("ask-open-first.ansi")) {
        status(Status.IDLE)
        readSelectedPane()
        val card = displayed()
        vm.answerChoice("p1", card, card.choices[card.choices.indexOfFirst { it.label == ompCancel() }], target = checkNotNull(vm.cardTarget("p1")))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("esc"), sent)
        assertEquals("Ask still open; tap Cancel again when omp is idle", vm.notice)
    }

    /** 2.2.12 (review of omp-ask2): an approval card offers no unbound "Type a different answer"; typing there denies the tool. */
    @Test fun ompApprovalBoxTakesNoUnboundTypedAnswer() {
        val box = checkNotNull(javaClass.getResource("/screens/omp/synthetic-2.2.8-approval/approval-three.ansi")).readText()
        fixture("omp", box) {
            status(Status.WORKING)
            readSelectedPane()
            val card = checkNotNull(detectPrompt(vm.paneText, false, "omp")).forCard()
            assertTrue(card.ompApproval)
            assertFalse(com.billmongan.herdrdroid.ui.offersUnboundTypedAnswer(card))
            // 2.2.17 cheap review: the capability agrees with this guard, so the card shows no button for it.
            assertNull(com.billmongan.herdrdroid.herdr.TypedFallback.freeTextPlan("omp", card, "no thanks"))
            vm.answerTyped(checkNotNull(vm.cardTarget("p1")), card, null, "no thanks") { error("Typed reply sent") }
            drainWithTime { !vm.answerInFlight("p1") }
            assertTrue(sent.toString(), sent.isEmpty())
        }
    }

    /**
     * 2.2.17 safe-answers: unbound free text into a choice prompt is refused on every harness; a
     * prompt's options are answered by their keys, never by text typed into the dialog.
     */
    @Test fun fallbackTextReachesTheHarnessWhenThePromptAllowsIt() = fixture("claude",
        "Some earlier output\n\nDo you want to proceed?\n \u276f 1. Yes\n   2. No") {
        readSelectedPane()
        val card = displayed()
        assertFalse(card.choices.any { com.billmongan.herdrdroid.herdr.isTypedAnswerChoice(it.label) })
        assertNull(com.billmongan.herdrdroid.herdr.TypedFallback.freeTextPlan("claude", card, "hello there"))
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, null, "hello there") { error("Typed reply sent") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(sent.toString(), sent.isEmpty())
    }

    /** 2.2.17 cheap review: OpenCode's permission row refuses unbound text+Enter so Enter cannot confirm Allow once. */
    @Test fun openCodePermissionRefusesUnboundTypedAnswer() = fixture(
        "opencode",
        checkNotNull(javaClass.getResource("/screens/opencode/captured-2.3.2-dialogs/perm-134.ansi")).readText().trimEnd(),
    ) {
        readSelectedPane()
        val card = checkNotNull(detectPrompt(vm.paneText, true, "opencode")).forCard()
        assertTrue(card.openCodePermission)
        assertNull(com.billmongan.herdrdroid.herdr.TypedFallback.freeTextPlan("opencode", card, "no thanks"))
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, null, "no thanks") { error("Typed reply sent") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(sent.toString(), sent.isEmpty())
    }

    /** 2.2.12 (review of omp-ask2): a form button never types its internal id into the field. */
    @Test fun ompFormButtonNeverTypesItsIdWhenTappedAsAChoice() = fixture("omp", ompFormScreen()) {
        readSelectedPane()
        val card = displayed()
        for (keys in listOf("omp-form:edit", "omp-form:skip")) {
            answer(card, index = card.choices.indexOfFirst { it.keys == keys })
        }
        assertTrue(sent.toString(), sent.isEmpty())
    }

    /** 2.2.12: Skip on a form that already shows no focus sends no Esc: the composer already has the keys. */
    @Test fun ompFormSkipWithNoFocusSendsNoEsc() = fixture("omp", ompFormScreen().replace("❯ message", "  message")) {
        readSelectedPane()
        val card = displayed()
        val skip = card.choices.single { it.keys == "omp-form:skip" }
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, skip, "not now, carry on") {}
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("text:not now, carry on", "enter"), sent)
    }

    /** 2.2.7: the pane's occupant changed after the card's last read: nothing typed. */
    @Test fun anOccupantChangedBeforeTheKeysIsNotSent() =
        fixture("hermes", hermesClarify) {
            status(Status.WORKING)
            recentResult = ExecResult(0, "Preparing a question", "")
            readSelectedPane()
            val card = displayed()
            beforeCheck = { terminal = "replacement" }
            answer(card, checkNotNull(vm.paneTextTarget), index = 1)
            assertTrue(sent.isEmpty())
            assertEquals(1, cardChecksRefused)
            // 2.2.8: never "the question changed": the card shows what is on screen now, nothing typed.
            assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
        }

    @Test fun hermesClarifyNeverSendsToChangedOrReplacementViewport() =
        fixture("hermes", hermesClarify) {
            readSelectedPane()
            val card = displayed()
            val target = checkNotNull(vm.paneTextTarget)
            val original = frame
            recentResult = ExecResult(0, original, "")
            for (changed in listOf(original.replace("Postgres", "PostgreSQL"),
                original.replace("▸ 1.", "  1."), hermesComposer, "")) {
                frame = changed
                answer(card, target)
                assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
            }
            frame = original
            terminal = "replacement"
            answer(card, target)
            assertTrue(sent.isEmpty())
        }

    @Test fun newerHermesApprovalReplacesClarifyWithoutReceivingItsDigit() = bothMessagingSettings("hermes", hermesClarify) {
        readSelectedPane()
        val clarify = displayed()
        val target = checkNotNull(vm.paneTextTarget)
        assertTrue(clarify.hermesClarify)
        recentResult = ExecResult(0, hermesClarify, "")
        val approval = checkNotNull(javaClass.getResource(
            "/screens/hermes/derived-1.4.9/1001-dangerous-command-approval.txt")).readText().trimEnd()
        frame = "$hermesClarify\n\n$approval"

        answer(clarify, target, index = 1)
        assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
        readSelectedPane()
        val newer = displayed()
        assertTrue(newer.question, newer.question.contains("Dangerous Command"))
        assertFalse(newer.hermesClarify)
        assertFalse(newer.terminalReview)
        assertTrue(newer.choices.isNotEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun hermesClarifyBlocksAForcedMessageAndGenericCardInput() = fixture("hermes", hermesClarify) {
        status(Status.IDLE)
        recentResult = ExecResult(0, hermesComposer, "")
        vm.sendMessage(checkNotNull(vm.pane("p1")), "not an answer", force = true)
        drainUntil { vm.pendingSends.any { it.waiting } || sent.isNotEmpty() }
        assertTrue(vm.pendingSends.single().waiting)
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.paneTextTarget)
        vm.answerCardKey(target, card, "enter", "generic Enter")
        vm.answerTyped(target, card, null, "draft") { error("Typed reply sent") }
        assertTrue(sent.isEmpty())
        // 2.1.2 (the user: "The alert should offer whatever options the question does"): the alert's
        // option goes in after the strict re-read shows the same question; 2.2.15: as arrows and Enter, here
        // the highlighted first option, so Enter alone.
        recentResult = ExecResult(0, hermesClarify, "")
        alert(card)
        assertEquals(listOf("enter"), sent)
    }

    @Test fun recentOnlyHermesClarifyDoesNotCreateAQuestionFromScrollback() = bothMessagingSettings("hermes", hermesComposer) {
        status(Status.IDLE)
        recentResult = ExecResult(0, hermesClarify, "")
        readSelectedPane()
        assertEquals(hermesComposer, vm.paneText)
        assertTrue(vm.questionsFor("p1").isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun hermesUsageInLiveViewportIsNotTheOldQuestionAndSendsNoKey() = fixture("hermes", hermesUsage) {
        recentResult = ExecResult(0, firstStep, "")
        readSelectedPane()
        assertEquals(hermesUsage, vm.paneText)
        assertNull(detectPrompt(vm.paneText, true, "hermes"))
        assertTrue(vm.questionsFor("p1").isEmpty())
        assertNull(vm.usageOverlayFor("p1"))
        assertEquals(Status.WORKING, vm.shownStatus(checkNotNull(vm.pane("p1"))))
        assertTrue(sent.isEmpty())
    }

    @Test fun hermesUsageQueueDrainsWhenComposerReturnsEvenWithStaleBlockedStatus() = fixture("hermes", hermesUsage) {
        readSelectedPane()
        vm.enqueue("p1", "queued follow-up")
        vm.sendQueuedImmediately(vm.queued.single())
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4))
        assertTrue(sent.isEmpty())
        assertEquals(1, vm.queued.size)

        recentResult = ExecResult(0, hermesUsage, "")
        frame = hermesComposer
        readSelectedPane()
        assertEquals(Status.IDLE, vm.shownStatus(checkNotNull(vm.pane("p1"))))
        recentResult = ExecResult(0, "Old scrollback without Usage", "")
        readSelectedPane()
        assertEquals(hermesComposer, vm.paneText)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4))
        drainUntil { sent.isNotEmpty() }
        assertTrue(vm.queued.isEmpty())
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4))
        assertEquals(listOf("text:queued follow-up", "enter"), sent)
    }

    @Test fun hermesUsageHeldSendRetriesWhenComposerReturnsWithStaleBlockedStatus() = fixture("hermes", hermesUsage) {
        readSelectedPane()
        vm.sendMessage(checkNotNull(vm.pane("p1")), "held follow-up", force = true)
        drainUntil { vm.pendingSends.any { it.waiting } }
        assertTrue(sent.isEmpty())
        frame = "$hermesUsage\n${hermesComposer.replace("❯", "❯ remote draft")}"
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        assertTrue(sent.isEmpty())
        frame = "$hermesUsage\n$hermesComposer"
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        drainUntil { sent.isNotEmpty() }
        assertEquals(listOf("text:held follow-up", "enter"), sent)
    }

    @Test fun hermesUsageFromRecentOnlyDoesNotOverrideBlockedStatus() = fixture("hermes", hermesComposer) {
        recentResult = ExecResult(0, hermesUsage, "")
        readSelectedPane()
        assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
        vm.enqueue("p1", "do not send based on scrollback")
        vm.sendQueuedImmediately(vm.queued.single())
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4))
        assertEquals(1, vm.queued.size)
        assertTrue(sent.isEmpty())
    }

    @Test fun hermesUsageComposerProofCannotSendThroughANewApproval() = fixture("hermes", hermesUsage) {
        readSelectedPane()
        recentResult = ExecResult(0, hermesUsage, "")
        frame = hermesComposer
        readSelectedPane()
        assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))

        frame = checkNotNull(javaClass.getResource(
            "/screens/hermes/derived-1.4.9/1001-dangerous-command-approval.txt")).readText().trimEnd()
        vm.sendMessage(checkNotNull(vm.pane("p1")), "do not paste into the approval", force = true)
        drainUntil { vm.pendingSends.any { it.waiting } || sent.isNotEmpty() }
        assertTrue(sent.isEmpty())
        readSelectedPane()
        assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
        assertTrue(displayed().choices.isNotEmpty())
    }

    @Test fun doneHermesPaneShowsItsOwnGatewayWait() = fixture("hermes", hermesComposer) {
        status(Status.DONE, sessionId = "pane-stored-session")
        gatewaySnapshot("""{"sessions":[
            {"id":"other-runtime","session_key":"other-stored-session","status":"waiting"},
            {"id":"pane-runtime","session_key":"pane-stored-session","status":"waiting","current":false}
        ]}""")
        val pane = checkNotNull(vm.pane("p1"))
        assertEquals(Status.NEEDS_YOU, vm.shownStatus(pane))
        assertTrue(vm.hasPendingQuestion(pane))
        vm.sendMessage(pane, "must not reach the approval")
        drainUntil { vm.pendingSends.any { it.waiting } || sent.isNotEmpty() }
        assertTrue(sent.isEmpty())
    }

    @Test fun doneHermesPaneKeepsDoneForAnUnrelatedGatewayWait() = fixture("hermes", hermesComposer) {
        status(Status.DONE, sessionId = "pane-stored-session")
        gatewaySnapshot("""{"sessions":[
            {"id":"other-runtime","session_key":"other-stored-session","status":"waiting","current":true},
            {"id":"pane-runtime","session_key":"pane-stored-session","status":"idle","current":false}
        ]}""")
        val pane = checkNotNull(vm.pane("p1"))
        assertEquals(Status.DONE, vm.shownStatus(pane))
        // 2.1.5: a wait proven to be another conversation's no longer holds this pane's sends.
        assertFalse(vm.hasPendingQuestion(pane))
        status(Status.NEEDS_YOU, sessionId = "pane-stored-session")
        assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
    }

    // 2.1.5 (the user: "hermes thinks there is a question right now but there is not and so it is
    // stuck"): the live server1 screen, idle after a cross-server notice, while another stored
    // conversation (a Telegram turn on an open approval) waits on the gateway.
    @Test fun idleHermesPaneIsNotHeldByAnotherConversationsGatewayWait() = fixture("hermes", idleNoticeScreen) {
        status(Status.IDLE, sessionId = "pane-stored-session")
        gatewaySnapshot("""{"sessions":[
            {"id":"other-runtime","session_key":"other-stored-session","status":"waiting","source":"telegram"},
            {"id":"pane-runtime","session_key":"pane-stored-session","status":"idle","source":"cli"}
        ]}""")
        assertNull(detectPrompt(frame, false, "hermes"))
        val pane = checkNotNull(vm.pane("p1"))
        assertEquals(Status.IDLE, vm.shownStatus(pane))
        assertFalse(vm.hasPendingQuestion(pane))
        vm.sendMessage(pane, "hello hermes")
        drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.held != null } }
        assertTrue("held: ${vm.pendingSends.map { it.held }}", sent.isNotEmpty())
    }

    @Test fun idleHermesPaneStillHeldByItsOwnOrAnUnattributedGatewayWait() = fixture("hermes", idleNoticeScreen) {
        status(Status.IDLE, sessionId = "pane-stored-session")
        gatewaySnapshot("""{"sessions":[
            {"id":"other-runtime","session_key":"other-stored-session","status":"idle"},
            {"id":"pane-runtime","session_key":"pane-stored-session","status":"waiting"}
        ]}""")
        assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
        assertTrue(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
        gatewaySnapshot("""{"sessions":[
            {"id":"other-runtime","session_key":null,"status":"waiting"},
            {"id":"pane-runtime","session_key":"pane-stored-session","status":"idle"}
        ]}""")
        assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
        assertTrue(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
        // No session identity from herdr: nothing proves the wait is elsewhere.
        status(Status.IDLE)
        gatewaySnapshot("""{"sessions":[
            {"id":"other-runtime","session_key":"other-stored-session","status":"waiting"}
        ]}""")
        assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
        assertTrue(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
        vm.sendMessage(checkNotNull(vm.pane("p1")), "must wait")
        drainUntil { vm.pendingSends.any { it.waiting } || sent.isNotEmpty() }
        assertTrue(sent.isEmpty())
    }

    @Test fun doneHermesPaneKeepsConservativeWaitWhenIdentityIsMissing() = fixture("hermes", hermesComposer) {
        status(Status.DONE)
        gatewaySnapshot("""{"sessions":[
            {"id":"other-runtime","session_key":"other-stored-session","status":"waiting"}
        ]}""")
        assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))

        status(Status.DONE, sessionId = "pane-stored-session")
        // A runtime ID alone does not establish a stored-key binding to this inventory.
        gatewaySnapshot("""{"sessions":[
            {"id":"pane-stored-session","session_key":"other-stored-session","status":"waiting"}
        ]}""")
        assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))

        gatewaySnapshot("""{"sessions":[
            {"id":"other-runtime","session_key":null,"status":"waiting"},
            {"id":"pane-runtime","session_key":"pane-stored-session","status":"idle"}
        ]}""")
        assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
    }

    @Test fun hermesUsageDoesNotOverrideGatewayApprovalOrAuthorizeAReplacement() = fixture("hermes", hermesUsage) {
        status(Status.IDLE)
        readSelectedPane()
        vm.enqueue("p1", "original occupant only")
        recentResult = ExecResult(0, hermesUsage, "")
        frame = hermesComposer
        readSelectedPane()
        gatewaySnapshot("""{"sessions":[{"status":"waiting"}]}""")
        assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4))
        assertTrue(sent.isEmpty())
        assertEquals(1, vm.queued.size)

        gatewaySnapshot("""{"sessions":[]}""")
        // 2.2.15 (refusal policy A-guard 2): a replacement is another agent; a restarted terminal of the same Hermes is not.
        liveAgent = "codex"
        status(Status.IDLE)
        readSelectedPane()
        vm.sendQueuedImmediately(vm.queued.single())
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4))
        assertTrue(sent.isEmpty())
        assertEquals(1, vm.queued.size)
        // Review r1: the guard shows who it was queued for and who is there now, with Send anyway.
        val ask = checkNotNull(com.billmongan.herdrdroid.herdr.SendAnyway.ask)
        assertTrue(ask.readings.toString(), ask.readings.any { "codex" in it })
        com.billmongan.herdrdroid.herdr.SendAnyway.dismiss()
    }

    @Test fun hermesUsageHoldsEvenAForcedSendUntilLiveComposerReturns() = fixture("hermes", hermesUsage) {
        val composer = "$hermesUsage\n──────────\n❯\n──────────\n☤ fixture · 1K/100K"
        status(Status.DONE)
        // Recent output looks ready even though the live viewport has no composer.
        recentResult = ExecResult(0, composer, "")
        vm.sendMessage(checkNotNull(vm.pane("p1")), "fixture follow-up", force = true)
        drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
        assertTrue("writes=$sent, pending=${vm.pendingSends}", vm.pendingSends.single().waiting)
        assertTrue(sent.isEmpty())
        frame = "Redrawing…" // Clearing the report isn't proof that the composer returned.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        assertTrue(sent.isEmpty())
        frame = composer
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        drainUntil { sent.isNotEmpty() }
        assertEquals(listOf("prompt:fixture follow-up"), sent)
    }

    @Test fun hermesUsageQueuedMessageWaitsForComposerAndDoesNotHideLaterRealQuestion() = fixture("hermes", hermesUsage) {
        status(Status.DONE)
        readSelectedPane()
        vm.enqueue("p1", "queued follow-up")
        vm.sendQueuedImmediately(vm.queued.single())
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4))
        assertEquals("queued follow-up", vm.queued.single().text)
        assertTrue(sent.isEmpty())

        val approval = checkNotNull(javaClass.getResource(
            "/screens/hermes/derived-1.4.9/1001-dangerous-command-approval.txt")).readText().trimEnd()
        frame = "$hermesUsage\n$approval"
        readSelectedPane()
        assertTrue(shown().choices.isNotEmpty())
        assertEquals("queued follow-up", vm.queued.single().text)
        assertTrue(sent.isEmpty())

        frame = "$hermesUsage\n──────────\n❯\n──────────\n☤ fixture · 1K/100K"
        readSelectedPane()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4))
        drainUntil { sent.isNotEmpty() }
        assertTrue(vm.queued.isEmpty())
        assertEquals(listOf("prompt:queued follow-up"), sent)
    }

    @Test fun claudeCheckboxActionsDispatchOnlyTheirNativeRows() = fixture("claude", claudeNext) {
        readSelectedPane()
        val target = checkNotNull(vm.paneTextTarget)
        assertTrue(sent.isEmpty())
        afterSend = claudeNext.replace("[ ] tox", "[✓] tox")
        answer(displayed(), target, index = 1)
        assertEquals(listOf("down space"), sent)

        fun tap(card: Prompt, label: String) {
            val row = checkNotNull(card.answerRows().firstOrNull { it.label == label }) { "Missing $label" }
            vm.answerChoice("p1", card, row, target = target)
            drainUntil { !vm.answerInFlight("p1") }
        }
        val next = displayed()
        val checked = frame
        val submitFrame = claudeNext.replace("☐ Runners", "☒ Runners").replace("    Next", "    Submit")
        frame = submitFrame
        tap(next, "Next")
        frame = checked.replace("    Next", "    Next\n    Submit")
        tap(next, "Next")
        frame = checked.replace("    Next\n", "")
        tap(next, "Next")
        frame = checked
        terminal = "replacement"
        tap(next, "Next")
        terminal = "t1"
        liveScrollOffset = 1
        tap(next, "Next")
        liveScrollOffset = 0
        assertEquals(listOf("down space"), sent)

        // Focus moved since the card was shown. Read the live highlight, not the captured one.
        frame = checked.replace("❯ 1.", "  1.").replace("    Next", "❯   Next")
        afterSend = submitFrame
        tap(next, "Next")
        assertEquals(listOf("down space", "enter"), sent)

        afterSend = claudeReview
        tap(displayed(), "Submit")
        assertEquals(listOf("down space", "enter", "down down down enter"), sent)
        val review = shown()
        assertEquals("Submit answers", review.choices.first().label)

        afterSend = null
        frame = claudeReview.replace("→ Python", "→ Rust")
        answer(review, target)
        frame = claudeReview
        terminal = "replacement"
        answer(review, target)
        terminal = "t1"
        vm.answerChoice("another-pane", review, review.choices.first(), target = target)
        assertEquals(listOf("down space", "enter", "down down down enter"), sent)

        frame = claudeReview.replace("❯ 1.", "  1.").replace("  2.", "❯ 2.")
        answer(review, target)
        answer(review, target)
        assertEquals(listOf("down space", "enter", "down down down enter", "up enter"), sent)
    }

    @Test fun claudeConfiguredEditorHintPreservesNextAndSubmitOnFreshRead() = fixture("claude", claudeNext) {
        for (label in listOf("Next", "Submit")) {
            val base = claudeNext.replace("    Next", "    $label")
            val typed = base.replace("❯ 1.", "  1.").replace("  3. [ ] Type", "❯ 3. [ ] Type")
                .replace(" · Esc to cancel", " · ctrl+g to edit in vim · Esc to cancel")
            frame = typed
            readSelectedPane()
            val card = displayed()
            val row = card.answerRows().singleOrNull { it.label == label }
            assertNotNull("Missing $label on the custom-answer row", row)
            val target = checkNotNull(vm.paneTextTarget)
            val prior = sent.toList()
            fun tap() {
                vm.answerChoice("p1", card, checkNotNull(row), target = target)
                drainUntil { !vm.answerInFlight("p1") }
            }
            frame = typed.replace("ctrl+g to edit in vim", "ctrl+g to edit in vim before continuing")
            tap()
            assertEquals(prior, sent)
            frame = typed
            afterSend = if (label == "Submit") claudeReview else null
            tap()
            assertEquals(prior + "down enter", sent)
            if (label == "Submit") assertEquals("Submit answers", shown().choices.first().label)
        }
    }

    @Test fun claudeAskWithNoVisibleHighlightDoesNotTypeAnOptionDigit() =
        fixture("claude", firstStep.replace("❯ 1.", "  1.")) {
            readSelectedPane()
            val card = displayed()
            assertNull(card.selected)
            assertTrue("displayed prompt must require terminal review: ${card.choices}", card.terminalReview)
            assertTrue("no actions on terminal review", card.choices.isEmpty())
            vm.answerChoice("p1", card, Choice("Blue", "1", false), target = checkNotNull(vm.paneTextTarget))
            drainUntil { !vm.answerInFlight("p1") }
            assertTrue("no digit must reach the pane: $sent", sent.isEmpty())
        }

    @Test fun claudeAskThatLosesHighlightBeforeTheTapDoesNotSend() = fixture("claude", firstStep) {
        readSelectedPane()
        val card = displayed()
        assertEquals("1", card.selected)
        frame = frame.replace("❯ 1.", "  1.")
        answer(card)
        assertTrue(sent.isEmpty())
    }

    @Test fun claudeCheckboxActionMissingOrAmbiguousIsNotAnAnswerRow() {
        fun labels(frame: String, agent: String = "claude") = detectPrompt(frame, true, agent)?.answerRows().orEmpty().map { it.label }
        assertTrue("Next" in labels(claudeNext))
        for (frame in listOf(claudeMulti, claudeNext.replace("    Next\n", ""),
            claudeNext.replace("    Next", "    Next\n    Submit"),
            claudeNext.replace("    Next", "❯   Next"), // two visible focus markers
            "$claudeNext\n──────────\n❯\n──────────")) {
            assertTrue(labels(frame).none { it == "Next" || it == "Submit" })
        }
        assertFalse("Next" in labels(claudeNext, "codex"))
    }

    @Test fun claudeCheckboxActionIsNotReplayedAfterAnUnconfirmedDelivery() = fixture("claude", claudeNext) {
        readSelectedPane()
        val target = checkNotNull(vm.paneTextTarget)
        val card = displayed()
        val next = card.answerRows().single { it.label == "Next" }
        failAfterSend = true
        repeat(2) {
            vm.answerChoice("p1", card, next, target = target)
            drainUntil { !vm.answerInFlight("p1") }
        }
        assertEquals(listOf("down down down enter"), sent)
    }

    @Test fun openCodeBackgroundDrawerIsNotAQuestionAndDoesNotReceiveChat() =
        fixture("opencode-work", openCodeDrawer) {
            recentResult = ExecResult(0, openCodePermission, "")
            readSelectedPane()
            assertEquals(openCodeDrawer, vm.paneText)
            assertNull(detectPrompt(vm.paneText, true, "opencode-work"))
            assertTrue(vm.questionsFor("p1").isEmpty())
            assertTrue(vm.blocksNormalSend(checkNotNull(vm.pane("p1")).copy(status = Status.WORKING), frame))
            assertTrue(sent.isEmpty())

            // Close/redraw is simulated externally; observation must never dismiss the drawer.
            frame = openCodeComposer
            readSelectedPane()
            assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
            assertTrue(sent.isEmpty())
        }

    @Test fun openCodeStaleBlockedStatusAndRecentPermissionDoNotHoldNormalChat() =
        bothMessagingSettings("opencode", openCodeComposer) {
            recentResult = ExecResult(0, openCodePermission, "")
            readSelectedPane()

            assertEquals(1, guardedVisibleReads)
            assertEquals(openCodeComposer, vm.paneText)
            assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
            assertTrue(vm.questionsFor("p1").isEmpty())
            assertTrue(sent.isEmpty())

            var delivered = false
            vm.sendMessage(checkNotNull(vm.pane("p1")), "Fixture chat") { delivered = true }
            drainUntil { delivered || vm.pendingSends.any { it.waiting } }
            assertTrue(delivered)
            assertEquals(listOf("text:Fixture chat", "enter"), sent)
        }

    @Test fun openCodePermissionAppearingBeforeSendStillHoldsChat() = fixture("opencode", openCodeComposer) {
        recentResult = ExecResult(0, openCodeComposer, "")
        readSelectedPane()
        assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
        frame = openCodePermission

        vm.sendMessage(checkNotNull(vm.pane("p1")), "Fixture chat")
        drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
        assertTrue(sent.isEmpty())
        assertTrue(vm.pendingSends.single().waiting)

        readSelectedPane()
        assertEquals(listOf("Allow once", "Always allow", "Reject"), shown().choices.map { it.label })
        assertEquals(openCodePermission, vm.paneText)
        assertTrue(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
    }

    @Test fun nativeOpenCodeApprovalUsesFreshFocusAndNeverOffersStandingPermission() {
        for (agent in listOf("opencode", "opencode-work")) fixture(agent, openCodePermission) {
            status(Status.WORKING)
            recentResult = ExecResult(0, "Preparing the next step", "")
            readSelectedPane()
            val card = displayed()
            assertEquals(listOf("Allow once", "Always allow", "Reject"), card.choices.map { it.label })
            assertTrue(card.shownParts().command.orEmpty().contains(approvalCommand))
            assertTrue(sent.isEmpty())
            frame = focusedPermission("Always allow")
            answer(card, checkNotNull(vm.paneTextTarget))
            assertEquals(listOf("left enter"), sent)
        }
    }

    // 2.1.2 (the user, 2026-11-21): OpenCode 2.3.2's permission dialog while herdr says done.
    @Test fun openCode232PermissionShowsItsCardWhileHerdrSaysDoneAndAnswersThroughTheSamePath() {
        val v232 = checkNotNull(javaClass.getResource("/screens/opencode/live-2026-11-21/permission-shell-2.3.2.txt")).readText()
        fun focused(focus: String) = listOf("Allow once", "Always allow", "Reject").fold(v232) { t, label ->
            t.replace("   $label", "   \u001B[${if (label == focus) 44 else 49}m$label\u001B[0m")
        }
        for (status in listOf(Status.DONE, Status.IDLE)) fixture("opencode-work", v232) {
            status(status)
            readSelectedPane()
            val card = displayed()
            assertFalse(card.terminalReview)
            assertEquals(listOf("Allow once", "Always allow", "Reject"), card.choices.map { it.label })
            assertTrue(card.shownParts().command.orEmpty().contains("echo hi > ~/scratch/x"))
            assertTrue(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
            assertTrue(sent.isEmpty())
            frame = focused("Allow once")
            // 2.2.15: the agent closes its dialog on the answer (an unchanged dialog would get one more Enter).
            afterSend = "Done."
            answer(card, checkNotNull(vm.paneTextTarget))
            assertEquals(listOf("enter"), sent)
        }
        fixture("opencode", v232) {
            status(Status.DONE)
            readSelectedPane()
            val card = displayed()
            frame = focused("Allow once")
            answer(card, checkNotNull(vm.paneTextTarget), index = 2)
            assertEquals(listOf("esc"), sent)
        }
    }

    // 2.2.19 (the user: "Opencode permission didn't render in chat view please fix in 2.2.19"): real OpenCode
    // 2.5.1 dialogs, styled as herdr 0.9.5 sends them (CR LF row ends), through the Chat view's own card path.
    @Test fun openCode251PermissionShowsItsChatCardAndAnswers() {
        // OpenCode 2.3.2's (hd2215) first, as the control.
        val names = listOf("hd2215/opencode/34-approval-sudo") + listOf("251-permission-wide", "251-permission-edit",
            "251-permission-wrapped", "251-permission-sidebar", "251-permission-sidebar-long", "251-permission-bgshell",
            "251-permission-chain", "251-permission-subagent", "251-permission-mount").map { "hd2219/opencode/$it" }
        val failures = mutableListOf<String>()
        for (n in names) for (crlf in listOf(false, true)) for (st in listOf(Status.NEEDS_YOU, Status.WORKING, Status.DONE)) {
            val capture = res("/captures/$n.ansi").let { if (crlf) it.replace("\n", "\r\n") else it }
            val what = "$n crlf=$crlf $st"
            for ((index, keys) in listOf(0 to "enter", 2 to "esc")) try {
                fixture("opencode", capture) {
                    status(st)
                    // Two reads of the same screen confirm a card, as the Chat view's read loop does (2.2.2).
                    repeat(2) { readSelectedPane() }
                    val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "OpenCode")) { "no chat card" }
                    assertFalse("card: ${card.question}", card.terminalReview)
                    assertEquals(listOf("Allow once", "Always allow", "Reject"), card.choices.map { it.label })
                    afterSend = "Done."
                    answer(card, checkNotNull(vm.paneTextTarget) { "no answer target" }, index = index)
                    assertEquals(listOf(keys), sent)
                }
            } catch (e: Throwable) {
                failures += "$what ${keys}: ${e.message}"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun wrappedOpenCodePermissionReconstructsTokensAndKeepsGuardedButtons() {
        val capture = checkNotNull(javaClass.getResource(
            "/screens/opencode/derived-2.2.10/permission-wrapped.txt")).readText()
        val styled = listOf("Allow once", "Always allow", "Reject").fold(capture) { text, label ->
            text.replace(label, "\u001B[${if (label == "Allow once") 44 else 49}m$label\u001B[0m")
        }
        fixture("opencode", styled) {
            readSelectedPane()
            val card = displayed()
            assertFalse(card.terminalReview)
            assertTrue(card.shownParts().command.orEmpty().contains(
                "tool.py -\nc 12345 --preview --format text --file /home/user/project/fixture/fixture/\nfixtures/data.json"
            ))
            assertEquals(listOf("Allow once", "Always allow", "Reject"), card.choices.map { it.label })
            assertNull(card.selected)
            answer(card, checkNotNull(vm.paneTextTarget), index = 1)
            assertTrue(sent.isEmpty())
            val ask = checkNotNull(vm.approveAllPending).ask
            assertNull(ask.keys)
            assertNull(ask.reason)
            vm.confirmApproveAll()
            drainUntil { !vm.answerInFlight("p1") }
            assertEquals(listOf("right enter"), sent)
        }
    }

    @Test fun wrappedOpenCodePermissionFallsBackForUnframedOrClippedRows() {
        val frame = res("/screens/opencode/derived-2.2.10/permission-wrapped.txt")
        val changedFrames = listOf(
            frame.replace("  ┃  c 12345", "     c 12345"),
            frame.replace("fixtures/data.json", "fixtures/…"),
            frame.replace("  ┃  △ Permission required\n", ""),
        )
        for (changed in changedFrames) {
            val card = checkNotNull(detectPrompt(changed, blocked = false, agent = "opencode"))
            assertTrue(card.terminalReview)
            assertTrue(card.choices.isEmpty())
        }
    }

    @Test fun openCodePermissionWithoutBlankRowsAroundWrappedCommandShowsCard() {
        val capture = res("/screens/opencode/derived-2.2.12/permission-no-blank.txt")
        val styled = listOf("Allow once", "Always allow", "Reject").fold(capture) { text, label ->
            text.replace(label, "\u001B[${if (label == "Allow once") 44 else 49}m$label\u001B[0m")
        }
        fixture("opencode", styled) {
            readSelectedPane()
            val card = displayed()
            assertFalse(card.terminalReview)
            assertEquals("Permission required", card.question)
            assertTrue(card.shownParts().command.orEmpty().contains("-f /home/user/work/\nchanges.json"))
            assertEquals(listOf("Allow once", "Always allow", "Reject"), card.choices.map { it.label })
            answer(card, checkNotNull(vm.paneTextTarget), index = 1)
            vm.confirmApproveAll()
            drainUntil { !vm.answerInFlight("p1") }
            assertEquals(listOf("right enter"), sent)
        }
    }

    /**
     * 2.2.12 (the user: on OpenCode every permission card had to be answered in the terminal): the spinner glyph,
     * the status footer and a sidebar counter redraw between the card's read and its send. Each choice still
     * sends its keys, through the chat view's own path (a tap, then the confirm for Always allow).
     */
    @Test fun openCodePermissionChoicesSendFromChatWhileTheRunningRowsRedraw() {
        val capture = res("/screens/opencode/derived-2.2.12/permission-no-blank.txt")
        val styled = listOf("Allow once", "Always allow", "Reject").fold(capture) { text, label ->
            text.replace(label, "\u001B[${if (label == "Allow once") 44 else 49}m$label\u001B[0m")
        }
        val expected = listOf("enter", "right enter", "esc")
        for (agent in listOf("opencode", "opencode-work")) for ((index, keys) in expected.withIndex()) fixture(agent, styled) {
            readSelectedPane()
            val card = displayed()
            assertFalse(card.terminalReview)
            val shown = frame
            beforeCheck = { frame = shown.replace("⠹", "⠼").replace("13.9K (6%)", "14.2K (7%)") }
            answer(card, checkNotNull(vm.paneTextTarget), index = index)
            if (index == 1) {
                assertTrue("Always allow asks first", sent.isEmpty())
                vm.confirmApproveAll()
                drainUntil { !vm.answerInFlight("p1") }
            }
            assertEquals("$agent choice $index", listOf(keys), sent)
            assertEquals(0, cardChecksRefused)
        }
    }

    @Test fun narrowOpenCode243PermissionChecksTheLivePaneBeforeSending() {
        val capture = res("/fixtures/opencode-narrow-visible-243.ansi")
        for (agent in listOf("opencode", "opencode-work")) for (changed in listOf(false, true)) fixture(agent, capture) {
            readSelectedPane()
            val card = shown()
            assertFalse(card.terminalReview)
            if (changed) beforeCheck = { terminal = "replacement-terminal" }
            else afterSend = openCodeToolRunning
            answer(card, checkNotNull(vm.paneTextTarget))
            assertEquals(if (changed) emptyList<String>() else listOf("enter"), sent)
            if (changed) assertTrue(cardChecksRefused > 0)
        }
    }

    /** 2.2.12 round 2 (Codex BLOCK): a row under the hint overwritten by new output, same height, sends nothing. */
    @Test fun openCodePermissionSendsNothingWhenARowUnderTheHintIsOverwritten() {
        val capture = res("/screens/opencode/derived-2.2.12/permission-no-blank.txt")
        val styled = capture.replace("Allow once", "\u001B[44mAllow once\u001B[0m")
        val replacements = listOf("  ┃  ⠙ pytest -q tests/", "  ┃  Ask anything... \"Fix a TODO in the codebase\"", "  ┃  3 passed in 0.4s")
        for (row in replacements) fixture("opencode", styled) {
            readSelectedPane()
            val card = displayed()
            val shown = frame
            beforeCheck = { frame = (shown.trimEnd('\n').lines().dropLast(1) + row).joinToString("\n") + "\n" }
            answer(card, checkNotNull(vm.paneTextTarget), index = 0)
            assertTrue("sent nothing for $row: $sent", sent.isEmpty())
            assertTrue(cardChecksRefused > 0)
        }
    }

    /** 2.2.12 round 3 (Codex BLOCK): a bare path replacing the footer row is not chrome; nothing is sent. */
    @Test fun openCodePermissionSendsNothingWhenABarePathReplacesTheFooter() {
        val capture = res("/screens/opencode/derived-2.2.12/permission-no-blank.txt")
        val styled = capture.replace("Allow once", "\u001B[44mAllow once\u001B[0m")
        for (row in listOf("~/agents/opencode-x", "/work/project")) fixture("opencode", styled) {
            readSelectedPane()
            val card = displayed()
            val shown = frame
            beforeCheck = { frame = (shown.trimEnd('\n').lines().dropLast(1) + row).joinToString("\n") + "\n" }
            answer(card, checkNotNull(vm.paneTextTarget), index = 0)
            assertTrue("sent nothing for $row: $sent", sent.isEmpty())
            assertTrue(cardChecksRefused > 0)
        }
    }

    @Test fun openCodePermissionWithoutBlankRowsStaysStrict() {
        val frame = res("/screens/opencode/derived-2.2.12/permission-no-blank.txt")
        val changedFrames = listOf(
            frame.replace("  ┃  △ Permission required\n", ""),
            frame.replace("Always allow", "Sometimes   "),
            frame.replace("⇆ select  enter confirm", ""),
            frame.trimEnd('\n') + "\n  ┃  ⠹ cd /home/user/work && ls\n",
        )
        for (changed in changedFrames) {
            val card = detectPrompt(changed, blocked = false, agent = "opencode")?.forCard()
            assertFalse(card != null && !card.terminalReview && card.choices.isNotEmpty())
        }
    }

    @Test fun wrappedOpenCodeStandingPermissionWithUnprovenFocusSendsNothing() =
        fixture("opencode", res("/screens/opencode/derived-2.2.10/permission-wrapped.txt")) {
            readSelectedPane()
            val card = displayed()
            answer(card, checkNotNull(vm.paneTextTarget), index = 1)
            assertNull(checkNotNull(vm.approveAllPending).ask.reason)
            vm.confirmApproveAll()
            drainUntil { !vm.answerInFlight("p1") }
            assertTrue(sent.isEmpty())
        }

    @Test fun nativeOpenCodeRejectDoesNotConfirmTheHighlightedApproval() = fixture("opencode", openCodePermission) {
        readSelectedPane()
        val card = displayed()
        frame = focusedPermission("Allow once")
        // Reject is the third button since 2.1.2 shows Always allow too.
        answer(card, checkNotNull(vm.paneTextTarget), index = 2)
        assertEquals(listOf("esc"), sent)
    }

    @Test fun nativeOpenCodeApprovalRefusesUnverifiedFocusChangedCommandDrawerAndOccupant() =
        fixture("opencode-work", openCodePermission) {
            readSelectedPane()
            val card = displayed()
            val target = checkNotNull(vm.paneTextTarget)
            answer(card, target)
            assertTrue(sent.isEmpty())
            frame = focusedPermission("Allow once").replace("pip install", "pip  install")
            answer(card, target)
            assertTrue(sent.isEmpty())
            frame = openCodeDrawer
            answer(card, target)
            assertTrue(sent.isEmpty())
            frame = focusedPermission("Allow once")
            terminal = "replacement"
            answer(card, target)
            assertTrue(sent.isEmpty())
        }

    @Test fun nativeOpenCodeClippedApprovalIsTerminalOnly() = fixture("opencode", openCodePermission.replace(approvalCommand, "…")) {
        readSelectedPane()
        val card = displayed()
        assertTrue(card.terminalReview)
        assertTrue(card.choices.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun nativeOpenCodeQuestionUsesFreshSelection() {
        for (agent in listOf("opencode", "opencode-work")) fixture(agent, openCodeQuestion) {
            status(Status.WORKING)
            recentResult = ExecResult(0, "Preparing a question", "")
            readSelectedPane()
            val card = displayed()
            assertEquals("Which database should the fixture use?", card.question)
            assertEquals(listOf("SQLite", "Postgres", "Type your own answer"), card.choices.map { it.label })
            assertTrue(sent.isEmpty())
            frame = openCodeQuestion.replace(">1.", " 1.").replace(" 2.", ">2.")
            answer(card, checkNotNull(vm.paneTextTarget))
            assertEquals(listOf("up enter"), sent)
        }
    }

    @Test fun codexHookTrustRequiresConfirmationAndClearsWhenCodexShowsDetails() =
        fixture("codex", hooksBrowser) {
            readSelectedPane()
            val card = displayed()
            assertEquals(listOf("Trust all", "Review", "Close"), card.choices.map { it.label })
            assertEquals(listOf("t"), com.billmongan.herdrdroid.herdr.menuKeys(card, card.choices[0]))
            assertEquals(listOf("enter"), com.billmongan.herdrdroid.herdr.menuKeys(card, card.choices[1]))
            assertEquals(listOf("esc"), com.billmongan.herdrdroid.herdr.menuKeys(card, card.choices[2]))
            val target = checkNotNull(vm.paneTextTarget)
            vm.answerChoice("p1", card, card.choices.first(), target = target)
            assertNotNull(vm.approveAllPending)
            assertTrue(sent.isEmpty())
            vm.cancelApproveAll()
            assertTrue(sent.isEmpty())
            vm.answerChoice("p1", card, card.choices.first(), target = target)
            frame = hooksBrowser.replace("1 hook needs review", "2 hooks need review").replace("it can run", "they can run")
            vm.confirmApproveAll()
            drainUntil { !vm.answerInFlight("p1") }
            assertTrue("confirmation of a changed hook table must refuse", sent.isEmpty())
            frame = hooksBrowser
            readSelectedPane()
            val live = displayed()
            recentResult = ExecResult(0, hooksBrowser, "")
            afterSend = hooksTrusted
            vm.answerChoice("p1", live, live.choices.first(), target = checkNotNull(vm.paneTextTarget))
            vm.confirmApproveAll()
            drainUntil { sent == listOf("t") && vm.paneText.contains("enter details") }
            assertNull(vm.cardParse("p1", vm.paneText))
        }

    @Test fun codexHookReviewSendsEnterThenHandsOffToTheTerminal() = fixture("codex", hooksBrowser) {
        readSelectedPane()
        val card = displayed()
        afterSend = hooksDetail
        vm.answerChoice("p1", card, card.choices.single { it.label == "Review" },
            target = checkNotNull(vm.paneTextTarget))
        drainUntil { sent == listOf("enter") && vm.paneText.contains("esc back") }
        assertEquals(listOf("enter"), sent)
        assertNull(vm.cardParse("p1", vm.paneText))
    }

    @Test fun codexHookBrowserClosesWithEsc() = fixture("codex", hooksBrowser) {
        readSelectedPane()
        val card = displayed()
        status(Status.IDLE)
        afterSend = "› "
        answer(card, checkNotNull(vm.paneTextTarget), index = 2)
        assertEquals(listOf("esc"), sent)
        assertNull(vm.cardParse("p1", vm.paneText))
    }

    @Test fun codexStartupHookMenuUsesItsOwnArrowKeysAndRequiresTrustConfirmation() {
        val frame = hooksFixture("startup")
        val card = checkNotNull(detectPrompt(frame, false, "codex"))
        assertEquals("Hooks need review", card.question)
        assertEquals(listOf("Review", "Trust all and continue", "Continue without trusting"), card.choices.map { it.label })
        assertEquals(listOf("down", "enter"), com.billmongan.herdrdroid.herdr.approveAllAsk(card, card.choices[1])?.keys)
        assertNull(detectPrompt("$hooksBrowser\n\n› New input", false, "codex")?.takeIf { it.choices.any { c -> c.label == "Trust all" } })
        assertNull(detectPrompt(hooksBrowser.replace("PreToolUse", "invalid row"), false, "codex")?.takeIf { it.choices.any { c -> c.label == "Trust all" } })
    }

    @Test fun clippedCodexQuestionProbesTheLiveViewportWithoutSendingKeys() = fixture("codex", codexUnansweredConfirmation) {
        status(Status.WORKING)
        val clipped = codexWrappedQuestion.substringAfter('\n')
        recentResult = ExecResult(0, clipped, "")
        readSelectedPane()
        assertEquals(1, guardedVisibleReads)
        assertEquals(codexUnansweredConfirmation, vm.paneText)
        val card = displayed()
        assertTrue(card.terminalReview)
        val target = checkNotNull(vm.paneTextTarget)
        vm.answerChoice("p1", card, Choice("Proceed", "1", true), target = target)
        vm.answerCardKey(target, card, "enter", "Proceed")
        assertTrue(sent.isEmpty())

        frame = "› Next request"
        readSelectedPane()
        // 2.1.0: text in the input box is a draft, so the live viewport is read once more, with its
        // styles, for the draft card. Reading it types nothing.
        assertEquals(3, guardedVisibleReads)
        assertEquals(frame, vm.paneText)
        assertNull(detectPrompt(vm.paneText, false, "codex"))
        assertEquals("Next request", vm.paneDraft?.text)
        assertTrue(sent.isEmpty())
    }

    // ---- 2.1.0: Muse Code's quota warning as a question card --------------------------------

    private val museQuota: String get() = checkNotNull(javaClass.classLoader?.getResource("screens/muse/derived-2.1.0/quota-fast-full.txt")).readText()

    /** The warning read with styles: option [hi] bold and blue, the others plain. */
    private fun museStyled(hi: Int?): String {
        var n = 0
        return museQuota.lines().joinToString("\n") { row ->
            if (com.billmongan.herdrdroid.herdr.MUSE_QUOTA_TITLES.any { row.trimStart().startsWith(it) } && row.startsWith("  ") && !row.startsWith("    ")) {
                n++
                if (n == hi) "  \u001B[1;38;2;120;170;255m${row.trimStart()}\u001B[0m" else "  \u001B[38;2;230;230;230m${row.trimStart()}\u001B[0m"
            } else row
        }
    }

    @Test fun museQuotaWarningIsACardAnsweredOnlyOnATap() = fixture("muse", museQuota) {
        for (st in listOf(Status.NEEDS_YOU, Status.IDLE)) {
            status(st)
            ansiOverride = museStyled(1)
            readSelectedPane()
            assertTrue(sent.isEmpty())
            val card = displayed()
            assertTrue(card.museQuota)
            assertEquals(4, card.choices.size)
        }
        val card = displayed()
        val both = card.choices.first { it.label.startsWith("Both") }
        vm.answerChoice("p1", card, both, target = checkNotNull(vm.paneTextTarget))
        drainUntil { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down enter"), sent)
    }

    @Test fun museQuotaKeepGoingDismissesAndAnUnknownHighlightSendsNothing() = fixture("muse", museQuota) {
        status(Status.IDLE)
        ansiOverride = museStyled(null)
        readSelectedPane()
        val card = displayed()
        vm.answerChoice("p1", card, card.choices.last(), target = checkNotNull(vm.paneTextTarget))
        drainUntil { !vm.answerInFlight("p1") }
        assertTrue(sent.isEmpty())
        assertEquals("The highlighted option was not visible. Try the current card.", vm.notice)

        ansiOverride = museStyled(2)
        readSelectedPane()
        val again = displayed()
        vm.answerChoice("p1", again, again.choices.last(), target = checkNotNull(vm.paneTextTarget))
        drainUntil { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down enter"), sent)
    }

    // ---- 2.1.0: a draft in the pane's input box, sent or cleared from the chat --------------

    private val draftRule = "─".repeat(60)
    private fun hermesBox(vararg rows: String) =
        (listOf("  ┊ review done", draftRule) + rows + listOf(draftRule, " ☤ gpt-6.1-sol · 295K/500K")).joinToString("\n")

    private fun Fixture.waitForDraftAction() {
        val deadline = System.nanoTime() + 5_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
            if (vm.paneDraftBusy("p1") == null) return
            Thread.sleep(1)
        } while (System.nanoTime() < deadline)
        fail("Draft action did not finish")
    }

    /** Runs until the draft send watch for "p1" has ended. */
    private fun Fixture.waitForDraftWatch() {
        val deadline = System.nanoTime() + 12_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
            Thread.sleep(1)
            if (vm.draftWatchJobs.none { it.key.second == "p1" }) return
        } while (System.nanoTime() < deadline)
        fail("The draft watch never ended")
    }

    // ---- 2.3.6 (A): after Enter, look in the log; press again only while the box still holds it ----

    /**
     * The log reader's answer: a user item per row of [text], as the agent's chat logs a sent message.
     * A delayed entry becomes visible only after Enter and the requested simulated time.
     */
    private fun Fixture.logRead(text: String?, afterEnterMs: Long? = null) {
        val start = android.os.SystemClock.elapsedRealtime()
        logRead = if (text == null) {
            { """{"ok":false,"why":"no log here","items":[]}""" }
        } else {
            val items = text.lines().filter { it.isNotBlank() }.mapIndexed { i, r ->
                """{"k":"u$i","t":"user","text":${org.json.JSONObject.quote(r)}}"""
            }.joinToString(",")
            val body = """{"ok":true,"cur":{"off":9},"reset":false,"more":false,"items":[$items]}"""
            {
                if (afterEnterMs != null && ("enter" !in sent || android.os.SystemClock.elapsedRealtime() - start < afterEnterMs))
                    """{"ok":true,"items":[]}"""
                else body
            }
        }
    }

    /** The watcher's card line for "p1", or null when no watch runs. */
    private fun Fixture.watchLine(): String? = vm.draftWatches[vm.current?.id to "p1"]?.text

    /**
     * 2.3.6 A: the log decides. When it already holds the draft's words, no second Enter goes and the
     * card says so; the box still holding the text is not proof on its own. The send itself must report
     * SENT so the watch starts, since its own confirmation is the box read.
     */
    @Test fun theLogProvesTheDraftWentSoNoSecondEnterGoes() = fixture("hermes", hermesBox("❯ run the build")) {
        status(Status.IDLE)
        readSelectedPane()
        val draft = checkNotNull(vm.paneDraft)
        // The agent took it: the box reads empty, and the log has the words.
        afterSend = hermesBox("❯ ")
        logRead("run the build", afterEnterMs = 0)
        vm.sendPaneDraft(draft)
        waitForDraftAction()
        drainWithTime { watchLine()?.startsWith("Sent.") == true }
        assertTrue(watchLine().orEmpty(), watchLine().orEmpty().startsWith("Sent."))
        assertEquals("one Enter only: the log already has it", 1, sent.count { it == "enter" })
    }

    /** An unchanged log and the same draft permit another guarded Enter. */
    @Test fun anUnchangedLogAndTheSameBoxAllowAnotherEnter() = fixture("hermes", hermesBox("❯ run the build")) {
        status(Status.IDLE)
        readSelectedPane()
        val draft = checkNotNull(vm.paneDraft)
        logRead("someone else's words")
        vm.sendPaneDraft(draft)
        waitForDraftAction()
        // The screen keeps the box full, so the watch presses again while it runs.
        drainWithTime { sent.count { it == "enter" } >= 2 }
        assertTrue("the watch presses while the box holds the same words", sent.count { it == "enter" } >= 2)
    }

    /** A second send in the same pane is watched too: the first watch's job must not be left behind. */
    @Test fun aSecondSendInTheSamePaneIsWatchedAgain() = fixture("hermes", hermesBox("❯ first draft")) {
        status(Status.IDLE)
        readSelectedPane()
        afterSend = hermesBox("❯ ")
        logRead("first draft", afterEnterMs = 0)
        vm.sendPaneDraft(checkNotNull(vm.paneDraft))
        waitForDraftAction()
        waitForDraftWatch()
        assertNull(vm.draftWatchJobs[vm.current?.id to "p1"])

        frame = hermesBox("❯ second draft")
        readSelectedPane()
        sent.clear()
        logRead("second draft", afterEnterMs = 0)
        vm.sendPaneDraft(checkNotNull(vm.paneDraft))
        waitForDraftAction()
        drainWithTime { watchLine() != null }
        assertNotNull("the second send is watched", vm.draftWatchJobs[vm.current?.id to "p1"])
    }

    /** An old message with the same words is not this send: with no new one, Enter goes again. */
    @Test fun anOldMessageWithTheSameWordsIsNotThisSend() = fixture("hermes", hermesBox("❯ run it")) {
        status(Status.IDLE)
        readSelectedPane()
        // The log already holds these words once, and the box still does: nothing new arrived.
        logRead("run it")
        vm.sendPaneDraft(checkNotNull(vm.paneDraft))
        waitForDraftAction()
        drainWithTime { sent.count { it == "enter" } >= 2 }
        assertFalse(watchLine().orEmpty().startsWith("Sent."))
        assertTrue("no second Enter: the log had them before the tap",
            watchLine()?.startsWith("Sent.") != true || sent.count { it == "enter" } >= 2)
        assertEquals("the count did not grow, so Enter went again", 2, sent.count { it == "enter" })
    }

    /** The box can empty a few seconds before the log catches up; that ends Sent, with no extra Enter. */
    @Test fun anEmptyBoxBeforeTheLogStillEndsSentWithoutAnotherEnter() = fixture("hermes", hermesBox("❯ run the build")) {
        status(Status.IDLE)
        readSelectedPane()
        afterSend = hermesBox("❯ ")
        logRead("run the build", afterEnterMs = 12_000)
        vm.sendPaneDraft(checkNotNull(vm.paneDraft))
        waitForDraftAction()
        // The box reads empty at once, the log only later: keep looking, then say Sent.
        drainWithTime { watchLine()?.startsWith("Sent.") == true }
        assertTrue(watchLine().orEmpty(), watchLine().orEmpty().startsWith("Sent."))
        assertEquals(1, sent.count { it == "enter" })
    }

    /** With no readable log and an emptied box, the last line is the Sent one, not the unconfirmed one. */
    @Test fun noLogAndAnEmptyBoxEndOnTheSentLine() = fixture("hermes", hermesBox("❯ run the build")) {
        status(Status.IDLE)
        readSelectedPane()
        afterSend = hermesBox("❯ ")
        logRead(null)
        vm.sendPaneDraft(checkNotNull(vm.paneDraft))
        waitForDraftAction()
        drainWithTime { watchLine()?.startsWith("Sent:") == true }
        assertTrue(watchLine().orEmpty(), watchLine().orEmpty().contains("input box is empty"))
    }

    // ---- 2.3.6 (C): a draft left sitting is sent by the app itself, once, and never where it must not ----

    /**
     * Backdates the current observation without changing the draft or waiting in real time.
     */
    private fun Fixture.seenAgo(text: String, ago: Long) {
        assertEquals(text, vm.paneDraft?.text)
        vm.stuckDraftSince = android.os.SystemClock.elapsedRealtime() - ago
    }

    /** A draft that has sat 20 seconds unchanged goes by itself, through the same guarded Enter. */
    @Test fun aDraftThatSitsUnchangedIsSentByTheAppItself() = fixture("hermes", hermesBox("❯ run the build")) {
        status(Status.IDLE)
        readSelectedPane()
        val draft = checkNotNull(vm.paneDraft)
        afterSend = hermesBox("❯ ")
        seenAgo(draft.text, com.billmongan.herdrdroid.STUCK_DRAFT_QUIET_MS + 5_000)
        frame = hermesBox("❯ run the build")
        readSelectedPane()
        drainWithTime { "enter" in sent }
        assertEquals("the app pressed Enter once for the stuck draft", 1, sent.count { it == "enter" })
    }

    @Test fun returningToTheSameTextStartsANewQuietPeriod() = fixture("hermes", hermesBox("❯ run it")) {
        status(Status.IDLE)
        readSelectedPane()
        seenAgo("run it", STUCK_DRAFT_QUIET_MS + 1)
        frame = hermesBox("❯ editing")
        readSelectedPane()
        frame = hermesBox("❯ run it")
        readSelectedPane()
        assertTrue(sent.isEmpty())
    }

    @Test fun aQuestionArrivingDuringTheAutomaticCheckGetsNoEnter() = fixture("hermes", hermesBox("❯ run it")) {
        status(Status.IDLE)
        readSelectedPane()
        seenAgo("run it", STUCK_DRAFT_QUIET_MS + 1)
        beforeDraftCheck = { frame = "Allow this command?\n❯ 1. Yes\n  2. No\nEnter to select" }
        readSelectedPane()
        waitForDraftAction()
        assertNull(beforeDraftCheck)
        assertTrue(sent.isEmpty())
    }

    @Test fun anUnreadableBaselineCannotTurnAnOldMessageIntoConfirmation() = fixture("hermes", hermesBox("❯ again")) {
        status(Status.IDLE)
        readSelectedPane()
        logRead(null)
        vm.sendPaneDraft(checkNotNull(vm.paneDraft))
        waitForDraftAction()
        logRead("again")
        waitForDraftWatch()
        assertEquals(UNCONFIRMED_DRAFT, watchLine())
        assertEquals(listOf("enter"), sent)
    }

    /** Off in Settings: nothing is sent, however long it sits. */
    @Test fun offInSettingsLeavesTheDraftAlone() = fixture("hermes", hermesBox("❯ run the build")) {
        vm.stuckDrafts.change(false)
        status(Status.IDLE)
        readSelectedPane()
        val draft = checkNotNull(vm.paneDraft)
        seenAgo(draft.text, com.billmongan.herdrdroid.STUCK_DRAFT_QUIET_MS * 4)
        frame = hermesBox("❯ run the build")
        readSelectedPane()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertTrue("nothing was typed with the switch off", sent.isEmpty())
    }

    /** A slash command is offered Send and Clear instead, never sent by the app. */
    @Test fun aSlashCommandIsNeverSentByTheAppItself() = fixture("hermes", hermesBox("❯ /clear")) {
        status(Status.IDLE)
        readSelectedPane()
        val draft = checkNotNull(vm.paneDraft)
        seenAgo(draft.text, com.billmongan.herdrdroid.STUCK_DRAFT_QUIET_MS * 4)
        frame = hermesBox("❯ /clear")
        readSelectedPane()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertTrue("a command is not sent by the app", sent.isEmpty())
    }

    /** One text is sent once: a second round does not send it again. */
    @Test fun theSameStuckTextIsSentOnlyOnce() = fixture("hermes", hermesBox("❯ run the build")) {
        status(Status.IDLE)
        readSelectedPane()
        val draft = checkNotNull(vm.paneDraft)
        afterSend = hermesBox("❯ ")
        seenAgo(draft.text, com.billmongan.herdrdroid.STUCK_DRAFT_QUIET_MS + 5_000)
        frame = hermesBox("❯ run the build")
        readSelectedPane()
        drainWithTime { "enter" in sent }
        val first = sent.count { it == "enter" }
        frame = hermesBox("❯ run the build")
        readSelectedPane()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertEquals("no second send of the same text", first, sent.count { it == "enter" })
    }

    @Test fun hermesDraftIsShownAndSendDraftPressesEnterOnce() = fixture("hermes", hermesBox("❯ Please draft the reply", "about the vault push")) {
        status(Status.IDLE)
        readSelectedPane()
        val draft = checkNotNull(vm.paneDraft)
        assertEquals("Please draft the reply\nabout the vault push", draft.text)
        assertTrue(draft.actionable && draft.clearable)
        assertTrue(sent.isEmpty())
        afterSend = hermesBox("❯ ")
        vm.sendPaneDraft(draft)
        waitForDraftAction()
        assertEquals(listOf("enter"), sent)
        assertNull(vm.notice)
        drainWithTime { watchLine() == "Sent: Hermes's input box is empty." }
        assertEquals("Sent: Hermes's input box is empty.", watchLine())
    }

    @Test fun clearDraftPressesOnlyBackspace() = fixture("hermes", hermesBox("❯ two lines", "of draft")) {
        status(Status.IDLE)
        readSelectedPane()
        val draft = checkNotNull(vm.paneDraft)
        afterSend = hermesBox("❯ ")
        vm.clearPaneDraft(draft)
        waitForDraftAction()
        assertEquals(1, sent.size)
        // The probe: a few Backspaces, read back; the box was empty after them.
        assertEquals(List(minOf("two lines\nof draft".length, com.billmongan.herdrdroid.herdr.PaneDraftAction.CLEAR_PROBE)) { "backspace" },
            sent.single().split(' '))
        assertEquals("Draft cleared from Hermes's input box.", vm.notice)
    }

    @Test fun clearDraftIsRefusedWhenTheOccupantChanges() = fixture("hermes", hermesBox("❯ two lines", "of draft")) {
        status(Status.IDLE)
        readSelectedPane()
        val draft = checkNotNull(vm.paneDraft)
        terminal = "t2" // Another terminal is in the pane now.
        status(Status.IDLE)
        vm.clearPaneDraft(draft)
        waitForDraftAction()
        assertTrue(sent.isEmpty())
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().startsWith("Not cleared:"))
    }

    @Test fun aSlashCommandDraftHasNoSendButClearStays() = fixture("hermes", hermesBox("❯ /clear")) {
        status(Status.IDLE)
        readSelectedPane()
        val draft = checkNotNull(vm.paneDraft)
        // 2.3.6: the note says why a tap waits; Clear stays offered, and Send still sends nothing on its own.
        assertTrue(draft.sendNote.orEmpty().contains("Sending waits"))
        assertTrue(draft.clearable)
        vm.sendPaneDraft(draft)
        waitForDraftAction()
        assertTrue(sent.isEmpty())
    }

    @Test fun aPlaceholderIsReadWithStylesOnceNotEveryPoll() = fixture("codex", "› Explain this codebase\n\n  footer") {
        status(Status.IDLE)
        ansiPlaceholder = true
        readSelectedPane()
        val first = guardedVisibleReads
        readSelectedPane()
        readSelectedPane()
        assertNull(vm.paneDraft)
        assertEquals(first, guardedVisibleReads)
    }

    @Test fun draftChangedAtTheComputerIsNotSent() = fixture("hermes", hermesBox("❯ first version")) {
        status(Status.IDLE)
        readSelectedPane()
        val draft = checkNotNull(vm.paneDraft)
        frame = hermesBox("❯ first version, edited")
        vm.sendPaneDraft(draft)
        waitForDraftAction()
        assertTrue(sent.isEmpty())
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().startsWith("Not sent: the box now holds other text"))
        // The reason is said once and not kept per pane.
        assertTrue(vm.paneDraftAction.stopNote.isEmpty())
    }

    /** Review r1 B1: the computer's box check failing once on a draft that reads the same is read again, and one Enter goes. */
    @Test fun sendDraftReadsAgainWhenTheComputersCheckFailsOnAnUnchangedDraft() = fixture("hermes", hermesBox("❯ first draft")) {
        status(Status.IDLE)
        readSelectedPane()
        val draft = checkNotNull(vm.paneDraft)
        refuseDraftChecks = 2
        logRead("")
        vm.sendPaneDraft(draft)
        waitForDraftAction()
        drainWithTime { sent.count { it == "enter" } >= 2 }
        assertEquals(vm.notice.orEmpty(), 0, refuseDraftChecks.coerceAtLeast(0))
        // The first five-second check sees the same draft and sends one more Enter.
        assertEquals(vm.notice.orEmpty(), 2, sent.count { it == "enter" })
        assertNull(com.billmongan.herdrdroid.herdr.SendAnyway.ask)
        // Turned down on every read: it waits with no dialog and no Enter, and Cancel ends it (2.2.32).
        frame = hermesBox("❯ second draft")
        readSelectedPane()
        val second = checkNotNull(vm.paneDraft)
        sent.clear()
        refuseDraftChecks = 100
        vm.sendPaneDraft(second)
        waitForDraftWait()
        assertTrue(sent.isEmpty())
        vm.cancelPaneDraft("p1")
        waitForDraftAction()
        refuseDraftChecks = 0
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(10))
        assertTrue("cancelled: never sent", sent.isEmpty())
        assertNull(com.billmongan.herdrdroid.herdr.SendAnyway.ask)
    }

    private fun Fixture.waitForDraftWait() {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (vm.paneDraftBusy("p1") != DRAFT_WAITS) {
            if (System.nanoTime() > deadline) fail("The draft never waited: ${vm.paneDraftBusy("p1")} ${vm.notice}")
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
            Thread.sleep(1)
        }
    }

    /** 2.2.32: a busy pane is waited out after one tap; the reason shows only after a while, and Enter goes once. */
    @Test fun sendDraftWaitsForABusyPaneAndSendsItOnce() = fixture("hermes", hermesBox("❯ first draft")) {
        status(Status.IDLE)
        readSelectedPane()
        val draft = checkNotNull(vm.paneDraft)
        status(Status.WORKING)
        vm.sendPaneDraft(draft)
        waitForDraftWait()
        vm.sendPaneDraft(draft)
        assertTrue(sent.isEmpty())
        assertNull("no reason yet", vm.sendNoticeFor("p1"))
        repeat(50) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3)); Thread.sleep(2) }
        assertTrue(vm.sendNoticeFor("p1").orEmpty(), vm.sendNoticeFor("p1").orEmpty().startsWith("Waiting to send the draft: "))
        status(Status.IDLE)
        afterSend = hermesBox("❯ ")
        waitForDraftAction()
        assertEquals(listOf("enter"), sent)
        assertNull("its note goes with it", vm.sendNoticeFor("p1"))
    }

    /** 2.2.32: a draft that waits is for the session you saw it in, never for the next one. */
    @Test fun aWaitingDraftNeverGoesToAnotherSession() = fixture("hermes", hermesBox("❯ first draft")) {
        status(Status.IDLE)
        readSelectedPane()
        val draft = checkNotNull(vm.paneDraft)
        status(Status.WORKING)
        vm.sendPaneDraft(draft)
        waitForDraftWait()
        terminal = "t2"
        status(Status.IDLE)
        waitForDraftAction()
        assertTrue(sent.isEmpty())
    }

    @Test fun sendDraftRefusesAReplacementAtTheHostGuard() = fixture("hermes", hermesBox("❯ first draft")) {
        status(Status.IDLE)
        readSelectedPane()
        val draft = checkNotNull(vm.paneDraft)
        beforeDraftCheck = { frame = hermesBox("❯ replacement draft") }
        vm.sendPaneDraft(draft)
        waitForDraftAction()
        assertNull(beforeDraftCheck)
        assertTrue(sent.isEmpty())
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().startsWith("Not sent: the box now holds other text"))
    }

    @Test fun noDraftNoCardAndNoExtraRead() = fixture("hermes", hermesBox("❯ ")) {
        status(Status.IDLE)
        readSelectedPane()
        val reads = guardedVisibleReads
        readSelectedPane()
        assertNull(vm.paneDraft)
        assertTrue(sent.isEmpty())
        assertEquals(reads * 2, guardedVisibleReads)
    }

    @Test fun nativeOpenCodeColorOnlyQuestionSendsOneDigitFromChat() {
        for (agent in listOf("opencode", "opencode-work")) fixture(agent, nativeQuestion(1)) {
            status(Status.WORKING)
            recentResult = ExecResult(0, "Preparing a question", "")
            readSelectedPane()
            val card = displayed()
            assertEquals("Which database should the fixture use?", card.question)
            assertTrue(sent.isEmpty())
            val target = checkNotNull(vm.paneTextTarget)
            frame = nativeQuestion(2)
            answer(card, target, index = 1)
            assertEquals(vm.notice, listOf("2"), sent)
        }
    }

    /**
     * 2.2.12 (Codex's review of the long question): the 60-column lab capture, whose options run past
     * the bottom of the screen, is answerable only from its styles. Chat reads it with them, as the
     * Questions view does, so Chat shows the same answerable card; without styles it stays terminal review.
     */
    @Test fun openCodeLongQuestionBelowTheScreenIsAnswerableInChat() {
        val dir = "/screens/opencode/lab-2.3.2-long-question"
        val plain = res("$dir/60x47.txt")
        val styled = res("$dir/60x47.ansi")
        for (status in listOf(Status.NEEDS_YOU, Status.IDLE)) fixture("opencode", plain) {
            ansiOverride = styled
            status(status)
            repeat(3) { readSelectedPane() }
            val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "OpenCode"))
            assertFalse("$status: ${card.question}", card.terminalReview)
            assertEquals("$status", listOf("Single column", "Two columns"), card.choices.map(Choice::label))
            assertTrue("$status", card.shownParts().blocks.any { it.text.contains("Start of the long lab question") })
            assertTrue(sent.isEmpty())
            answer(card, checkNotNull(vm.paneTextTarget), index = 1)
            assertEquals("$status: ${vm.notice}", listOf("2"), sent)
        }
        // The same screen read without its styles: a card answered in Terminal, nothing sent.
        fixture("opencode", plain) {
            repeat(3) { readSelectedPane() }
            val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "OpenCode"))
            assertTrue(card.terminalReview)
            assertTrue(card.choices.isEmpty())
        }
    }

    @Test fun nativeOpenCodeQuestionRefusesChangedClippedEditingOrReplacedViewport() = fixture("opencode", nativeQuestion(1)) {
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.paneTextTarget)
        // Keep scrollback readable even when the final live viewport is unavailable.
        recentResult = ExecResult(0, nativeQuestion(1), "")
        for (changed in listOf(
            nativeQuestion(2).replace("Server database", "Different database"),
            nativeQuestion(2).replace("Which database should the fixture use?", ""),
            nativeQuestion(3).replace("┃  ↑↓ select", "┃      Type your own answer\n┃  ↑↓ select"),
            nativeQuestion(2).replace("enter submit", "enter toggle"),
            openCodePermission, openCodeDrawer, openCodeComposer, "",
        )) {
            frame = changed
            answer(card, target, index = 1)
            assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
        }
        frame = nativeQuestion(2)
        liveScrollOffset = 1
        answer(card, target, index = 1)
        liveScrollOffset = 0
        terminal = "replacement"
        answer(card, target, index = 1)
        terminal = "t1"
        connection = Any()
        answer(card, target, index = 1)
        assertTrue(sent.isEmpty())
    }

    @Test fun workingClaudeDiscoversAQuestionFromTheLiveViewport() = fixture("claude", firstStep) {
        val card = frame
        val recent = "Claude is preparing a response."
        status(Status.WORKING)
        recentResult = ExecResult(0, recent, "")
        readSelectedPane()
        assertEquals(1, guardedVisibleReads)
        assertEquals(card, vm.paneText)
        assertTrue(detectPrompt(vm.paneText, false, "claude")!!.choices.isNotEmpty())

        for (nonCard in listOf("", "❯ Next request")) {
            frame = nonCard
            readSelectedPane()
            assertEquals(recent, vm.paneText)
        }
        assertEquals(3, guardedVisibleReads)

        recentResult = ExecResult(0, card, "")
        frame = card
        readSelectedPane()
        assertEquals(4, guardedVisibleReads)
        assertEquals(card, vm.paneText)

        status(Status.WORKING, scrollOffset = 1)
        recentResult = ExecResult(0, recent, "")
        frame = card
        readSelectedPane()
        assertEquals(4, guardedVisibleReads)
        assertEquals(recent, vm.paneText)
        assertTrue(sent.isEmpty())
    }

    @Test fun workingClaudeRecoversAnIncompleteQuestionFromTheLiveViewport() = fixture("claude", firstStep) {
        val complete = frame
        val partial = complete.lineSequence().filterNot { it.trimStart().matches(Regex("❯?\\s*[123]\\. .*")) }
            .joinToString("\n")
        assertTrue(checkNotNull(detectPrompt(partial, false, "claude")).choices.isEmpty())
        status(Status.WORKING)
        recentResult = ExecResult(0, partial, "")

        readSelectedPane()

        assertEquals(1, recentReads)
        assertEquals(1, guardedVisibleReads)
        assertEquals(complete, vm.paneText)
        assertEquals(listOf("Blue", "Orange", "Type something."),
            detectPrompt(vm.paneText, false, "claude")?.choices?.map { it.label })

        for (incomplete in listOf(partial, "", "❯ Next request")) {
            frame = incomplete
            readSelectedPane()
            assertEquals(partial, vm.paneText)
            assertTrue(checkNotNull(detectPrompt(vm.paneText, false, "claude")).choices.isEmpty())
        }
        assertEquals(4, guardedVisibleReads)

        status(Status.WORKING, scrollOffset = 1)
        frame = complete
        readSelectedPane()
        assertEquals(4, guardedVisibleReads)
        assertEquals(partial, vm.paneText)
        assertTrue(sent.isEmpty())
    }

    @Test fun voiceStagesVisibleApprovalDirectlyAndSendsOnlyAfterFullReadback() = bothMessagingSettings("codex", command("alpha-beta")) {
        // 2.2.2: voice answers only the open pane's confirmed card, so Chat reads it twice first.
        readSelectedPane(); readSelectedPane()
        val chatReads = recentReads
        recentResult = ExecResult(0, "Working on the report", "")
        assertTrue(shown().choices.isNotEmpty())
        speak("option 1")
        assertEquals("voice itself reads no recent output", chatReads, recentReads)
        assertTrue(spoken.contains("Fixture") && spoken.contains("echo alpha-beta") && spoken.contains("Yes, proceed"))
        assertNull(voice.confirmationGrammar())
        assertTrue(sent.isEmpty())
        completeSpeech()
        assertEquals(ConfirmationGrammar.ANSWER, voice.confirmationGrammar())
        speak("confirm answer")
        drainUntil { !vm.answerInFlight("p1") }
        assertEquals(spoken, listOf("y"), sent)
        speak("confirm answer")
        assertEquals(listOf("y"), sent)
    }

    @Test fun voiceRefusesChangedApprovalButCanStageDenialWithAStandingAlternative() = fixture("codex", command("alpha-beta")) {
        frame = frame.replace("  2. No", "  2. Yes, and don't ask again (a)\n  3. No")
        speak("answer option two")
        completeSpeech()
        assertNull(voice.confirmationGrammar())
        speak("answer option one")
        completeSpeech()
        frame = frame.replace("alpha-beta", "alphabeta")
        speak("confirm answer")
        drainUntil { !vm.answerInFlight("p1") }
        assertTrue(sent.isEmpty())
        // 2.2.2: voice sends only once Chat has confirmed the changed card (two matching reads, the
        // open pane's own read cadence); the refused confirm above read it only once.
        readSelectedPane(); readSelectedPane()
        speak("answer option three")
        completeSpeech()
        speak("confirm answer")
        drainUntil { !vm.answerInFlight("p1") }
        assertEquals(spoken, listOf("esc"), sent)
    }

    @Test fun voiceListsOnlyVerifiedCardsAndRefusesAReplacedOccupant() = fixture("claude", firstStep.replace("  ☐ Size", "")) {
        speak("list questions")
        assertTrue(spoken, spoken.contains("Which option should the sample use?"))
        assertTrue(sent.isEmpty())
        speak("read question")
        assertTrue(spoken, spoken.contains("Option 2. Orange"))
        speak("option 1")
        completeSpeech()
        terminal = "t2"
        speak("confirm answer")
        drainUntil { !vm.answerInFlight("p1") }
        assertTrue(sent.isEmpty())
        speak("list questions")
        assertTrue(spoken, spoken.contains("could not verify", ignoreCase = true))
    }

    @Test fun voiceRefusesAStaleDisplayedCardBeforeStaging() = fixture("codex", command("alpha-beta")) {
        readSelectedPane()
        assertNotNull(vm.paneTextTarget)
        frame = command("alphabeta")
        speak("option 1")
        completeSpeech()
        assertNull(voice.confirmationGrammar())
        speak("confirm answer")
        assertTrue(sent.isEmpty())
    }

    @Test fun voiceRefusesEarlyConfirmationCancellationAndTypedOrMultiChoice() = fixture("claude", firstStep) {
        speak("option 1")
        completeSpeech()
        assertNull(voice.confirmationGrammar()) // Multi-question dialog.
        frame = frame.replace("  ☐ Size", "")
        speak("option 3")
        completeSpeech()
        assertNull(voice.confirmationGrammar()) // Typed option.
        speak("option 1")
        speak("confirm answer") // Readback never completed.
        assertTrue(sent.isEmpty())
        speak("option 1")
        completeSpeech()
        speak("cancel answer")
        speak("confirm answer")
        assertTrue(sent.isEmpty())
    }

    @Test fun voiceUsesLiveHighlightAndDoesNotRepeatUnconfirmedDelivery() = fixture("claude", firstStep.replace("  ☐ Size", "")) {
        // 2.2.2: voice answers only the open pane's confirmed card, so Chat reads it twice first.
        readSelectedPane(); readSelectedPane()
        speak("option 2")
        completeSpeech()
        frame = frame.replace("❯ 1. Blue", "  1. Blue").replace("  2. Orange", "❯ 2. Orange")
        failAfterSend = true
        speak("confirm answer")
        drainUntil { !vm.answerInFlight("p1") }
        assertTrue(spoken, spoken.startsWith("Could not confirm delivery"))
        assertEquals(listOf("enter"), sent)
        speak("option 2")
        completeSpeech()
        speak("confirm answer")
        drainUntil { !vm.answerInFlight("p1") }
        assertEquals(listOf("enter"), sent)
    }

    @Test fun successiveClaudeTabsWithIdenticalQuestionAndOptionsBothSend() = fixture("claude", firstStep) {
        val first = shown()
        // 2.2.15: the agent closes its dialog on the answer (an unchanged dialog would get one more Enter).
        afterSend = "Done."
        answer(first)
        assertEquals(listOf("enter"), sent)
        assertTrue(vm.notice.orEmpty().startsWith("Sent "))

        frame = secondStep
        val next = shown()
        assertEquals(first.question, next.question)
        assertEquals(first.choices, next.choices)
        assertNotEquals(first.parts?.step, next.parts?.step)
        assertTrue(QuestionLog.sameCard(QuestionLog.signature(first), QuestionLog.signature(next)))
        answer(next)
        assertEquals(vm.notice, listOf("enter", "enter"), sent)
    }

    private fun capturedClaudeBatch(name: String): String = checkNotNull(
        javaClass.getResource("/captures/claude-2214-multi/$name.ansi")
    ).readText()

    @Test fun chatAnswersAllFourCapturedClaudeTabsAndSubmitsExplicitly() =
        fixture("claude", capturedClaudeBatch("four-wide-q1")) {
            status(Status.IDLE)
            recentResult = ExecResult(0, "Earlier response without the open question.", "")
            val options = listOf("Minimal (Recommended)", "Totals only", "Plain text", "Short note")
            fun chatQuestion(): Prompt {
                readSelectedPane()
                readSelectedPane()
                return checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            }
            var receipts = 0
            fun choose(card: Prompt, label: String, readback: String?) {
                afterSend = readback
                val choice = card.choices.single { it.label == label }
                vm.answerChoice("p1", card, choice, target = checkNotNull(vm.paneTextTarget),
                    onDelivered = { receipts++ })
                drainUntil { !vm.answerInFlight("p1") }
            }
            for ((index, label) in options.withIndex()) {
                val question = chatQuestion()
                assertEquals("Question ${index + 1} of 4", question.shownParts().step)
                assertEquals(listOf("Setup", "Details", "Preview", "Notes", "Submit"), question.shownParts().tabs.map { it.title })
                assertFalse(question.terminalReview)
                assertEquals(index, sent.size)
                val next = if (index == options.lastIndex) "four-wide-review" else "four-wide-q${index + 2}"
                choose(question, label, capturedClaudeBatch(next))
                assertEquals(index + 1, receipts)
            }
            val review = chatQuestion()
            assertTrue(review.shownParts().tabs.last().current)
            assertTrue(options.all { vm.paneText.contains("→ $it") })
            assertEquals(List(4) { "enter" }, sent)
            val questions = com.billmongan.herdrdroid.herdr.stripAnsi(capturedClaudeBatch("four-wide-review"))
                .lines().filter { it.trimStart().startsWith("│") }
                .map { it.trim().removePrefix("│").trim() }
                .chunked(2).map { it.joinToString(" ").removePrefix("● ") }
            val receipt = questions.zip(options).mapIndexed { i, (q, a) ->
                "${if (i == 0) "  ⎿  · " else "     · "}$q → $a"
            }.joinToString("\n")
            choose(review, "Submit answers", "● Answered Claude's questions:\n$receipt\n\n──────────\n❯ \n──────────")
            assertEquals(List(5) { "enter" }, sent)
            assertEquals(5, receipts)
            assertNull(vm.cardParse("p1", vm.paneText))
        }

    @Test fun chatDoesNotConfirmSubmissionWhenTheNativeReviewOnlyDisappears() =
        fixture("claude", capturedClaudeBatch("four-wide-review")) {
            readSelectedPane()
            readSelectedPane()
            val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            assertEquals("Submit answers", card.choices.first().label)
            afterSend = "──────────\n❯ \n──────────"
            var receipts = 0
            vm.answerChoice("p1", card, card.choices.first(), target = checkNotNull(vm.paneTextTarget),
                onDelivered = { receipts++ })
            drainUntil {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
                !vm.answerInFlight("p1")
            }
            assertEquals(listOf("enter"), sent)
            assertEquals(0, receipts)
            assertTrue(vm.notice.orEmpty().contains("not confirmed"))
        }

    @Test fun chatChecksCapturedCheckboxReadbackAndDoesNotRetryUnacknowledgedChoice() =
        fixture("claude", capturedClaudeBatch("three-narrow-q2-checked")) {
            // The original checked capture is the readback. Remove the two checkmarks to recreate
            // that same question and focus immediately before the user turns on the first option.
            frame = frame.replace("☒ Fields", "☐ Fields").replace("[✔]", "[ ]")
            readSelectedPane()
            readSelectedPane()
            val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            assertTrue(card.multi)
            val choice = card.choices.first { it.label == "[ ] Name" }
            var receipts = 0
            vm.answerChoice("p1", card, choice, target = checkNotNull(vm.paneTextTarget), onDelivered = { receipts++ })
            drainUntil {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
                !vm.answerInFlight("p1")
            }
            assertEquals(listOf("space"), sent)
            assertEquals(0, receipts)
            assertTrue(vm.notice.orEmpty().contains("not confirmed"))

            // Simulate the native redraw arriving later after that same tap. No app retry occurs.
            frame = capturedClaudeBatch("three-narrow-q2-checked")
            readSelectedPane()
            readSelectedPane()
            val checked = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            assertTrue(checked.choices.any { it.label == "[✔] Name" })
            afterSend = frame.replace("☒ Fields", "☐ Fields").replace("[✔]", "[ ]")
            vm.answerChoice("p1", checked, checked.choices.first { it.label == "[✔] Name" },
                target = checkNotNull(vm.paneTextTarget), onDelivered = { receipts++ })
            drainUntil { !vm.answerInFlight("p1") }
            assertEquals(listOf("space", "space"), sent)
            assertEquals(1, receipts)
        }

    @Test fun claudeBackgroundAskShowsThirdTabAndAdvancesToTheFourth() = fixture("claude", backgroundAsk("third")) {
        readSelectedPane()
        val third = displayed()
        assertEquals("Question 3 of 4", third.parts?.step)
        assertEquals(listOf(true, true, false, false, false), third.parts?.tabs?.map { it.done })
        assertEquals(listOf("Wait for completion", "Try again", "Type something.", "Chat about this"),
            third.choices.map { it.label })
        assertEquals(listOf("down", "enter"), com.billmongan.herdrdroid.herdr.menuKeys(third, third.choices[1]))
        afterSend = backgroundAsk("fourth")
        answer(third, checkNotNull(vm.paneTextTarget), index = 1)
        assertEquals(listOf("down enter"), sent)
        readSelectedPane()
        val fourth = displayed()
        assertEquals("Question 4 of 4", fourth.parts?.step)
        assertEquals("Choose a brief time window for the next step. The window starts when work resumes.", fourth.question)
        assertEquals(listOf("Use a short window", "Use a longer window", "Decide later", "Type something.", "Chat about this"),
            fourth.choices.map { it.label })
    }

    @Test fun terminalEnterClearsClaudeBackgroundAskWhenTheComposerReturns() = fixture("claude", backgroundAsk("fourth")) {
        readSelectedPane()
        val question = displayed()
        assertEquals("Question 4 of 4", question.parts?.step)
        showTerminalQuestionAlert(question)
        try {
            val terminal = readTerminal()
            afterSend = "❯ "
            vm.sendTerminalKeys("p1", terminal, "enter")
            drainUntil { sent == listOf("enter") && vm.paneText == "❯ " }
            assertNull(vm.cardParse("p1", vm.paneText))
            assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
            assertFalse(terminalAlertIsShowing())
        } finally {
            clearTerminalAlert()
        }
    }

    @Test fun terminalEnterClearsTheCardAndWaitingBadgeFromLiveScreen() = fixture("claude", firstStep) {
        readSelectedPane()
        assertNotNull(vm.cardParse("p1", vm.paneText))
        showTerminalQuestionAlert(shown())
        try {
            val terminal = readTerminal()
            recentResult = ExecResult(0, firstStep, "")
            afterSend = "❯ "
            vm.sendTerminalKeys("p1", terminal, "enter")
            drainUntil { sent == listOf("enter") && vm.paneText == "❯ " }
            assertNull("the live terminal no longer asks a question", vm.cardParse("p1", vm.paneText))
            assertNotEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
            assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
            assertFalse(terminalAlertIsShowing())
            readSelectedPane()
            assertNull("old recent output cannot reopen the answered prompt", vm.cardParse("p1", vm.paneText))
        } finally {
            clearTerminalAlert()
        }
    }

    @Test fun vibeCardAnswerRefusesFocusChangeAfterTheLiveRead() {
        val modal = checkNotNull(javaClass.getResource("/screens/vibe/derived-2.2.11/release.ansi")).readText()
        fixture("vibe", modal) {
            readSelectedPane()
            val card = displayed()
            beforeCheck = { frame = modal.replace("\u001B[48;5;7m", "") }
            answer(card, index = 1)
            assertTrue(sent.isEmpty())
            assertEquals(1, cardChecksRefused)
        }
        fixture("vibe", modal) {
            readSelectedPane()
            val card = displayed()
            afterSend = "> "
            answer(card, index = 1)
            assertEquals(listOf("right enter"), sent)
        }
    }

    @Test fun vibeTerminalEnterClearsTheReleaseCardOnceTheComposerReturns() {
        val modal = checkNotNull(javaClass.getResource("/screens/vibe/derived-2.2.11/release.ansi")).readText()
        fixture("vibe", modal) {
            readSelectedPane()
            assertTrue(shown().vibeRelease)
            val terminal = readTerminal()
            recentResult = ExecResult(0, modal, "")
            afterSend = "> "
            vm.sendTerminalKeys("p1", terminal, "enter")
            drainUntil { sent == listOf("enter") && vm.paneText == "> " }
            assertNull(vm.cardParse("p1", vm.paneText))
            assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
        }
    }

    @Test fun selectedOpenCodePaneKeepsTheRecoveredCommandVisibleForReview() {
        val history = res("/long-dialog-2211/opencode.txt").trimEnd('\n').lines()
        val viewport = history.takeLast(36).joinToString("\n")
        fixture("opencode", viewport) {
            recentCapture = { lines -> history.takeLast(lines).joinToString("\n") }
            readSelectedPane()
            val prompt = checkNotNull(vm.cardParse("p1", vm.paneText))
            val details = (prompt.shownParts().blocks.map { it.text } + prompt.region.orEmpty()).joinToString("\n")
            assertTrue(details.contains("sample-record-000"))
            assertTrue(details.contains("sample-record-206"))
            assertTrue(prompt.terminalReview)
            assertTrue(sent.isEmpty())
        }
    }

    @Test fun openCodeTerminalEnterClearsPermissionWhenTheLiveToolStarts() =
        fixture("opencode", focusedPermission("Allow once")) {
            readSelectedPane()
            val question = shown()
            assertTrue(question.openCodePermission)
            showTerminalQuestionAlert(question)
            try {
                val terminal = readTerminal()
                recentResult = ExecResult(0, frame, "")
                afterSend = openCodeToolRunning
                vm.sendTerminalKeys("p1", terminal, "enter")
                drainUntil { sent == listOf("enter") && vm.paneText == openCodeToolRunning }
                assertNull(vm.cardParse("p1", vm.paneText))
                assertEquals(Status.WORKING, vm.shownStatus(checkNotNull(vm.pane("p1"))))
                assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
                assertFalse(terminalAlertIsShowing())

                frame = openCodeComposer
                readTerminal()
                assertNull("the previous permission remains only in recent history", vm.cardParse("p1", vm.paneText))
                assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
            } finally {
                clearTerminalAlert()
            }
        }

    @Test fun openCodeTerminalEnterClearsPermissionOnCapturedSpinnerAndComposerLayout() =
        fixture("opencode", focusedPermission("Allow once")) {
            readSelectedPane()
            val permission = shown()
            showTerminalQuestionAlert(permission)
            try {
                val terminal = readTerminal()
                val after = res("/screens/opencode/derived-2.2.11/after-enter-working.txt").trimEnd()
                recentResult = ExecResult(0, frame, "")
                afterSend = after
                vm.sendTerminalKeys("p1", terminal, "enter")
                drainUntil { sent == listOf("enter") && vm.paneText == after }
                assertNull(vm.cardParse("p1", vm.paneText))
                assertEquals(Status.WORKING, vm.shownStatus(checkNotNull(vm.pane("p1"))))
                assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
                assertFalse(terminalAlertIsShowing())
            } finally {
                clearTerminalAlert()
            }
        }

    @Test fun openCodeTerminalEnterClearsPermissionOnEmptySessionComposerWithoutSpinner() =
        fixture("opencode", focusedPermission("Allow once")) {
            readSelectedPane()
            showTerminalQuestionAlert(shown())
            try {
                val terminal = readTerminal()
                val after = openCodeComposer.replace("┃  Ask anything...", "┃\n┃\n┃")
                recentResult = ExecResult(0, frame, "")
                afterSend = after
                vm.sendTerminalKeys("p1", terminal, "enter")
                drainUntil { sent == listOf("enter") && vm.paneText == after }
                assertNull(vm.cardParse("p1", vm.paneText))
                assertEquals(Status.IDLE, vm.shownStatus(checkNotNull(vm.pane("p1"))))
                assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
                assertFalse(terminalAlertIsShowing())
            } finally {
                clearTerminalAlert()
            }
        }

    @Test fun openCodeTerminalEnterPreservesTheLivePermissionAndRefusesAReusedViewport() =
        fixture("opencode", focusedPermission("Reject")) {
            readSelectedPane()
            showTerminalQuestionAlert(shown())
            try {
                val terminal = readTerminal()
                val before = recentReads
                vm.sendTerminalKeys("p1", terminal, "down", "enter")
                drainUntil { sent == listOf("down enter") && recentReads > before }
                assertNotNull(vm.cardParse("p1", vm.paneText))
                assertTrue(terminalAlertIsShowing())
                frame = openCodeToolRunning
                afterGuardedVisibleRead = { this.terminal = "replacement-terminal" }
                readTerminal()
                assertNotNull(vm.cardParse("p1", vm.paneText))
                assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
                assertTrue(terminalAlertIsShowing())
            } finally {
                clearTerminalAlert()
            }
        }

    /**
     * 2.2.11 (the user: "in terminal view when I then hit Enter for that question it keeps the card there
     * as if it still thinks there's a question"). After Enter on a permission, or after Reject, OpenCode
     * goes straight back to its in-session box (three bare rows over "Build · <model>", no "Ask
     * anything…" placeholder). That box is the proof the question is gone, as the home-screen one is.
     */
    private fun Fixture.openCodeTerminalAnswerClears(focus: String, after: String, expected: Status) {
        readSelectedPane()
        showTerminalQuestionAlert(shown())
        try {
            val terminal = readTerminal()
            recentResult = ExecResult(0, frame, "")
            afterSend = after
            vm.sendTerminalKeys("p1", terminal, "enter")
            drainUntil { sent == listOf("enter") && vm.paneText == after }
            assertNull("$focus: no card on the session box", vm.cardParse("p1", vm.paneText))
            assertEquals(expected, vm.shownStatus(checkNotNull(vm.pane("p1"))))
            assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
            assertFalse(terminalAlertIsShowing())
        } finally {
            clearTerminalAlert()
        }
    }

    @Test fun openCodeTerminalEnterClearsPermissionOnTheSessionComposer() =
        fixture("opencode", focusedPermission("Allow once")) {
            openCodeTerminalAnswerClears("Allow once",
                res("/screens/opencode/derived-2.2.11/after-answer-session-composer.txt").trimEnd(), Status.IDLE)
        }

    @Test fun openCodeTerminalRejectClearsPermissionOnTheSessionComposer() =
        fixture("opencode", focusedPermission("Reject")) {
            openCodeTerminalAnswerClears("Reject",
                res("/screens/opencode/derived-2.2.11/after-answer-session-composer.txt").trimEnd(), Status.IDLE)
        }

    @Test fun openCodeTerminalEnterClearsPermissionOnTheRunningCommandSpinner() =
        fixture("opencode", focusedPermission("Allow once")) {
            openCodeTerminalAnswerClears("Allow once",
                res("/screens/opencode/derived-2.2.11/after-enter-running-command.txt").trimEnd(), Status.WORKING)
        }

    @Test fun openCodeOlderPermissionInTheHistoryDoesNotKeepTheCard() =
        fixture("opencode", focusedPermission("Allow once")) {
            openCodeTerminalAnswerClears("Allow once",
                res("/screens/opencode/derived-2.2.11/after-answer-session-composer-old-box.txt").trimEnd(), Status.IDLE)
        }

    @Test fun openCodeTerminalEnterKeepsTheCardWhileThePermissionBoxIsStillThere() =
        fixture("opencode", focusedPermission("Allow once")) {
            readSelectedPane()
            showTerminalQuestionAlert(shown())
            try {
                val terminal = readTerminal()
                val still = res("/screens/opencode/derived-2.2.11/permission-after-tool.txt").trimEnd()
                recentResult = ExecResult(0, frame, "")
                afterSend = still
                vm.sendTerminalKeys("p1", terminal, "enter")
                drainUntil { sent == listOf("enter") && vm.paneText == still }
                assertNotNull(vm.cardParse("p1", vm.paneText))
                assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
                assertTrue(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
            } finally {
                clearTerminalAlert()
            }
        }

    @Test fun terminalAnswerKeepsTheOldCardUntilASecondLiveQuestionArrives() = fixture("claude", firstStep) {
        readSelectedPane()
        val first = shown()
        showTerminalQuestionAlert(first)
        try {
            val terminal = readTerminal()
            val before = recentReads
            vm.sendTerminalKeys("p1", terminal, "enter")
            drainUntil { sent == listOf("enter") && recentReads > before }
            assertNotNull(vm.cardParse("p1", vm.paneText))
            assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
            assertTrue(terminalAlertIsShowing())
            recentResult = ExecResult(0, firstStep, "")
            frame = firstStep.replace("Which option", "Which layout")
            assertNotEquals(first.question, shown().question)
            readTerminal()
            readTerminal()
            assertEquals(shown().question, vm.cardParse("p1", vm.paneText)?.question)
            assertFalse(terminalAlertIsShowing())
        } finally {
            clearTerminalAlert()
        }
    }

    @Test fun terminalAnswerCannotClearItsCardFromAnUnverifiedViewport() = fixture("claude", firstStep) {
        readSelectedPane()
        val shownFrame = readTerminal()
        val before = recentReads
        vm.sendTerminalKeys("p1", shownFrame, "enter")
        drainUntil { sent == listOf("enter") && recentReads > before }
        frame = "❯ "
        recentResult = ExecResult(0, firstStep, "")
        liveScrollOffset = 2
        readTerminal()
        assertNotNull(vm.cardParse("p1", vm.paneText))
        assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
        liveScrollOffset = 0
        afterGuardedVisibleRead = { terminal = "different-terminal" }
        readTerminal()
        assertNotNull(vm.cardParse("p1", vm.paneText))
        assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
    }

    @Test fun terminalAnswerKeepsTheCardOnAnUnrecognizedRedrawEvenWithIdleStatus() = fixture("claude", firstStep) {
        readSelectedPane()
        val terminal = readTerminal()
        val before = recentReads
        vm.sendTerminalKeys("p1", terminal, "enter")
        drainUntil { sent == listOf("enter") && recentReads > before }
        status(Status.IDLE)
        frame = "A partial redraw"
        readTerminal()
        assertNotNull(vm.cardParse("p1", vm.paneText))
        assertEquals(Status.NEEDS_YOU, vm.shownStatus(checkNotNull(vm.pane("p1"))))
    }

    @Test fun terminalLetterAnswerClearsCodexAndGivesLiveScreenAuthority() = fixture("codex", command("alpha-beta")) {
        readSelectedPane()
        val terminal = readTerminal()
        recentResult = ExecResult(0, frame, "")
        afterSend = "› "
        vm.sendTerminalKeys("p1", terminal, "y")
        drainUntil { sent == listOf("y") && vm.paneText == "› " }
        assertNull(vm.cardParse("p1", vm.paneText))
        assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
    }

    @Test fun terminalClearedBadgeStaysClearInPaneListUntilTheNextLiveQuestion() = fixture("claude", firstStep) {
        readSelectedPane()
        val terminal = readTerminal()
        recentResult = ExecResult(0, firstStep, "")
        afterSend = "❯ "
        vm.sendTerminalKeys("p1", terminal, "enter")
        drainUntil { sent == listOf("enter") && vm.openQuestionCount() == 0 }
        vm.screen = Screen.Tabs
        assertEquals("stale native blocked status is not another question", 0, vm.openQuestionCount())
        frame = firstStep.replace("Which option", "Which layout")
        pollTerminalPaneStatus()
        drainUntil { vm.openQuestionCount() == 1 }
    }

    @Test fun ordinaryOutputAfterClaudeAnswerIsNotAnotherQuestion() =
        verifyPostAnswerOutput("claude", firstStep, "enter")

    @Test fun ordinaryOutputAfterCodexApprovalIsNotAnotherQuestion() =
        verifyPostAnswerOutput("codex", command("alpha-beta"), "y")

    private fun verifyPostAnswerOutput(agent: String, card: String, key: String) = fixture(agent, card) {
        // Recent output retains the old dialog while the agent starts printing its answer.
        val prose = "The report now answers this heading:\nWhich format should the example use?"
        afterSend = "$card\n\n$prose"
        answer(shown())
        assertEquals(listOf(key), sent)
        assertEquals(Status.NEEDS_YOU, vm.pane("p1")?.status)
        assertEquals(afterSend, vm.paneText)
        assertNull("post-answer prose must not produce a card",
            detectPrompt(vm.paneText, blocked = true, agent = agent))
    }

    @Test fun oldTapCannotRepeatAnApprovalAfterAnotherDecisionAndRedraw() = checkApprovalReplay(false)

    @Test fun oldQuestionsTapCannotRepeatAnApprovalAfterAnotherDecisionAndRedraw() = checkApprovalReplay(true)

    private fun checkApprovalReplay(questions: Boolean) = fixture("codex", command("first")) {
        if (questions) vm.screen = Screen.Questions
        fun target() = checkNotNull(if (questions) vm.questionsCardTarget("p1") else vm.cardTarget("p1"))
        val first = shown()
        val originalTarget = target()
        answer(first, originalTarget)
        frame = command("second")
        val second = shown()
        answer(second, target())
        assertEquals(listOf("y", "y"), sent)

        answer(second, target())
        answer(first, originalTarget)
        assertEquals(listOf("y", "y"), sent)
        frame = command("first")
        answer(first, originalTarget)
        answer(first, target())
        assertEquals(listOf("y", "y"), sent)

        // An independent request can legitimately repeat the original command.
        answer(shown(), target())
        assertEquals(listOf("y", "y", "y"), sent)
    }

    @Test fun punctuationOnlyChangeInApprovalIsNotAlreadyAnswered() = fixture("codex", command("alpha-beta")) {
        val first = shown()
        answer(first)
        assertEquals(listOf("y"), sent)
        frame = command("alphabeta")
        val next = shown()
        assertNotEquals(first.approvalIdentity, next.approvalIdentity)
        assertTrue(QuestionLog.sameCard(QuestionLog.signature(first), QuestionLog.signature(next)))
        answer(next)
        assertEquals(vm.notice, listOf("y", "y"), sent)
    }

    @Test fun aFreshNotificationAnswerIsNotBlockedByThePreviousAppAnswer() = fixture("claude", firstStep) {
        answer(shown())
        // The button identifies the new option, not just a question shared with the earlier step.
        frame = secondStep.replace("1. Blue", "1. Green")
        alert(shown())
        assertEquals(listOf("enter", "enter"), sent)
    }

    @Test fun updateWidgetRefreshesWaitingTileWhenOnlyQuestionsCountChanges() = fixture("claude", firstStep) {
        val m = AppViewModel::class.java.getDeclaredMethod("updateWidget", List::class.java).apply { isAccessible = true }
        val pane = Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/work")
        val src = com.billmongan.herdrdroid.questions.QuestionSource(
            "watched", "Watched", false,
            Pane("p2", "tab2", "w1", "claude", Status.NEEDS_YOU, "", "/work"),
        )
        m.invoke(vm, listOf(pane))
        // 2.3.7: the fixture's own agent waits, and the tile counts it also while the list is closed.
        assertEquals(1, com.billmongan.herdrdroid.notify.WaitingTileState.count)
        vm.questionsFeed.aggregator.update(listOf(src, src.copy(pane = src.pane.copy(id = "p3"))))
        vm.questionsFeed.publish()
        assertEquals("equal to Waiting on you", vm.openQuestionCount(), com.billmongan.herdrdroid.notify.WaitingTileState.count)
        assertEquals(2, com.billmongan.herdrdroid.notify.WaitingTileState.count)
    }

    @Test fun lockingVaultRedactsAlreadyPostedWaitingSummaryWithoutPaneCountChange() = fixture("claude", firstStep) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        vm.screen = Screen.Questions
        val serverId = vm.current!!.id
        val pane = checkNotNull(vm.pane("p1"))
        val target = checkNotNull(vm.questionsCardTarget("p1"))
        val src = com.billmongan.herdrdroid.questions.QuestionSource(serverId, "Server", true, pane, connection = connection)
        val lowPrompt = com.billmongan.herdrdroid.herdr.Prompt(
            "List files?",
            listOf(
                com.billmongan.herdrdroid.herdr.Choice("Yes, proceed", "1", false),
                com.billmongan.herdrdroid.herdr.Choice("No", "2", false),
            ),
        )
        vm.questionsFeed.aggregator.update(listOf(src))
        vm.questionsFeed.aggregator.applyRead(src, com.billmongan.herdrdroid.questions.QuestionRead(lowPrompt, target))
        val updateWidget = AppViewModel::class.java.getDeclaredMethod("updateWidget", List::class.java).apply { isAccessible = true }
        updateWidget.invoke(vm, listOf(pane))
        val before = nm.activeNotifications.firstOrNull { it.id == com.billmongan.herdrdroid.notify.Notify.WAITING_NOTIFICATION_ID }?.notification
        assertNotNull("unlocked waiting summary posted", before)
        assertEquals("verified low risk summary", 1, before!!.actions.orEmpty().size)
        assertTrue(before.extras.getCharSequence(androidx.core.app.NotificationCompat.EXTRA_BIG_TEXT).toString().contains("List files?"))

        // Lock without changing panes or counts: refreshAppLock must immediately redact the posted summary.
        vm.refreshAppLock(needsUnlock = true)
        val after = nm.activeNotifications.firstOrNull { it.id == com.billmongan.herdrdroid.notify.Notify.WAITING_NOTIFICATION_ID }?.notification
        assertNotNull("redacted waiting summary remains posted", after)
        assertEquals(0, after!!.actions.orEmpty().size)
        assertEquals(0, androidx.core.app.NotificationCompat.WearableExtender(after).actions.size)
        assertEquals(
            com.billmongan.herdrdroid.notify.Notify.LOCKED_TEXT,
            after.extras.getCharSequence(androidx.core.app.NotificationCompat.EXTRA_BIG_TEXT)?.toString(),
        )
    }

    @Test fun feedReadinessAndPromptChangesRefreshReadOnlySummaryWithoutPaneStatusChange() = fixture("codex", command("hello")) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        vm.screen = Screen.Questions
        val serverId = vm.current!!.id
        // Refreshing transitions the pane from READING to READY (count stays 1, pane status unchanged).
        kotlinx.coroutines.runBlocking { vm.questionsFeed.refreshNow() }
        val afterReady = nm.activeNotifications.firstOrNull { it.id == com.billmongan.herdrdroid.notify.Notify.WAITING_NOTIFICATION_ID }?.notification
        assertNotNull("summary posted when entry becomes READY", afterReady)
        assertEquals("verified low risk summary", 1, afterReady!!.actions.orEmpty().size)
        assertTrue(afterReady.extras.getCharSequence(androidx.core.app.NotificationCompat.EXTRA_BIG_TEXT).toString().contains("echo hello"))

        // Replace with a HIGH-risk prompt at the same count and unchanged pane status: private text updates, zero actions.
        frame = command("hello").replace("echo hello", "rm -rf /tmp/sample")
        vm.questionsFeed.reread("$serverId|p1")
        kotlinx.coroutines.runBlocking { vm.questionsFeed.refreshNow() }
        val afterHigh = nm.activeNotifications.firstOrNull { it.id == com.billmongan.herdrdroid.notify.Notify.WAITING_NOTIFICATION_ID }?.notification
        assertNotNull("summary stays posted for HIGH question", afterHigh)
        assertEquals("read-only summary has zero actions for HIGH question", 0, afterHigh!!.actions.orEmpty().size)
        assertTrue(afterHigh.extras.getCharSequence(androidx.core.app.NotificationCompat.EXTRA_BIG_TEXT).toString().contains("rm -rf /tmp/sample"))
    }

    @Test fun closingTheListForgetsItsWordsAndKeepsTheCount() = fixture("codex", command("hello")) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        val updateWidget = AppViewModel::class.java.getDeclaredMethod("updateWidget", List::class.java).apply { isAccessible = true }
        val idlePane = Pane("p1", "tab", "w1", "codex", Status.IDLE, "", "/fixture", terminalId = "t1")
        updateWidget.invoke(vm, listOf(idlePane))
        assertEquals("the fixture's agent waits", 1, com.billmongan.herdrdroid.notify.WaitingTileState.count)

        vm.screen = Screen.Questions
        kotlinx.coroutines.runBlocking { vm.questionsFeed.refreshNow() }
        assertEquals(1, com.billmongan.herdrdroid.notify.WaitingTileState.count)
        assertNotNull(nm.activeNotifications.firstOrNull { it.id == com.billmongan.herdrdroid.notify.Notify.WAITING_NOTIFICATION_ID })

        // 2.3.7: the agent still waits, so the tile and the notification keep the count. The question's words go.
        vm.questionsHidden()
        assertEquals(vm.openQuestionCount(), com.billmongan.herdrdroid.notify.WaitingTileState.count)
        assertEquals(1, com.billmongan.herdrdroid.notify.WaitingTileState.count)
        assertSame(vm.questionsFeed.aggregator, com.billmongan.herdrdroid.notify.WaitingTileState.aggregator)
        val left = checkNotNull(nm.activeNotifications.firstOrNull { it.id == com.billmongan.herdrdroid.notify.Notify.WAITING_NOTIFICATION_ID })
        assertFalse("hello" in left.notification.extras.toString())
    }

    @Test fun answeredNotificationRefreshesASecondQuestionWithoutAStatusChange() = fixture("claude", firstStep) {
        watchAnsweredSuccessor(secondStep)
    }

    @Test fun oldNotificationCannotAnswerAnIndistinguishableButtonOnTheNextStep() = fixture("claude", firstStep) {
        val first = shown()
        answer(first)
        frame = secondStep
        alert(first)
        assertEquals(listOf("enter"), sent)
    }

    @Test fun unchangedCardStillRejectsSequentialDuplicateAfterHighlightMoves() = fixture("claude", firstStep) {
        val first = shown()
        answer(first)
        frame = firstStep.replace("❯ 1. Blue", "  1. Blue").replace("  2. Orange", "❯ 2. Orange")
        val redraw = shown()
        assertNotEquals(first.selected, redraw.selected)
        answer(redraw)
        assertEquals(listOf("enter"), sent)
        assertTrue(vm.notice.orEmpty().startsWith("Already answered."))
    }

    @Test fun approvalFromRecentAnsiCanBeAnsweredOnTheSameLiveCard() = fixture("codex", command("alpha-beta")) {
        // Herdr's plain visible reader trims each row's end. Its ANSI reader can retain
        // trailing styled cells, including the spaces on the command row in this frame.
        ansiRows = true
        readSelectedPane()
        val shown = checkNotNull(detectPrompt(vm.paneText, blocked = true, agent = "codex")).forCard()
        assertTrue(shown.choices.isNotEmpty())
        assertFalse(shown.terminalReview)
        assertTrue(shown.parts?.command.orEmpty().endsWith("  "))
        answer(shown, checkNotNull(vm.paneTextTarget))
        assertEquals(vm.notice, listOf("y"), sent)
    }

    @Test fun approvalFromRecentAnsiRefusesChangedCommandWhitespace() = fixture("codex", command("alpha-beta")) {
        ansiRows = true
        readSelectedPane()
        val shown = checkNotNull(detectPrompt(vm.paneText, blocked = true, agent = "codex")).forCard()
        ansiRows = false
        answer(shown, checkNotNull(vm.paneTextTarget))
        assertTrue(sent.isEmpty())
        assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
    }

    @Test fun approvalRecoveredAfterFailedRecentReadCanBeAnswered() =
        verifyRecoveredApproval(ExecResult(1, "", "fixture read failure"), boundedVisible = true)

    @Test fun approvalRecoveredAfterEmptyRecentReadCanBeAnswered() =
        verifyRecoveredApproval(ExecResult(0, "", ""), boundedVisible = false)

    private fun verifyRecoveredApproval(recent: ExecResult, boundedVisible: Boolean) =
        fixture("codex", command("alpha-beta")) {
            recentResult = recent
            ansiRows = true
            readSelectedPane()
            assertEquals(listOf(boundedVisible), visibleReadsWithLineLimit)
            assertTrue(sent.isEmpty())
            val prompt = shownApproval()
            answer(prompt, checkNotNull(vm.paneTextTarget))
            assertEquals(vm.notice, listOf("y"), sent)
            assertTrue(prompt.parts?.command.orEmpty().endsWith("  "))
        }

    @Test fun recoveredApprovalRefusesChangedCommandWhitespace() = fixture("codex", command("alpha-beta")) {
        recentResult = ExecResult(0, "", "")
        ansiRows = true
        readSelectedPane()
        val prompt = shownApproval()
        ansiRows = false
        answer(prompt, checkNotNull(vm.paneTextTarget))
        assertEquals(vm.notice, emptyList<String>(), sent)
        assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
    }

    @Test fun staleApprovalCannotAnswerTheNewCommand() = fixture("codex", command("alpha-beta")) {
        val stale = shown()
        frame = command("alphabeta")
        answer(stale)
        assertTrue(sent.isEmpty())
        assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
    }

    @Test fun staleTargetCannotAnswerAfterOccupantOrConnectionReplacement() = fixture("claude", firstStep) {
        val old = checkNotNull(vm.cardTarget("p1"))
        val prompt = shown()
        terminal = "t2" // Only the remote metadata has changed.
        answer(prompt, old)
        assertTrue(sent.isEmpty())
        assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)

        terminal = "t1"
        connection = Any()
        answer(prompt, old)
        assertTrue(sent.isEmpty())
        assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
    }

    private fun bothMessagingSettings(agent: String, frame: String, test: Fixture.() -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = app.getSharedPreferences("app", Application.MODE_PRIVATE)
        try {
            for (enabled in listOf(false, true)) {
                fixture(agent, frame) {
                    vm.changeAgentMessaging(enabled)
                    assertEquals(enabled, vm.agentMessagingEnabled)
                    test()
                }
            }
        } finally {
            prefs.edit().remove("agentMessagingEnabled").apply()
        }
    }

    @Test fun kiroTerminalAnswerClearsMigrationCardFromTheVerifiedComposer() =
        fixture("kiro", res("/screens/kiro/derived-2.2.11/v3-migration.txt").trimEnd()) {
            readSelectedPane()
            val question = shown()
            assertEquals("Kiro CLI 3.0 is here", question.question)
            assertEquals(3, question.choices.size)
            showTerminalQuestionAlert(question)
            try {
                val terminal = readTerminal()
                recentResult = ExecResult(0, frame, "")
                afterSend = "❯ ask a question or describe a task ↵"
                vm.sendTerminalKeys("p1", terminal, "down", "enter")
                drainUntil { sent == listOf("down enter") && vm.paneText == afterSend }
                assertNull(vm.cardParse("p1", vm.paneText))
                assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
                assertFalse(terminalAlertIsShowing())
            } finally {
                clearTerminalAlert()
            }
        }

    /**
     * U1 K1: a stale Kiro V3 migration approval cannot send keys after the pane's terminal is
     * replaced. Refresh the selected pane, capture the displayed migration card and its
     * non-null paneTextTarget, swap the fixture terminal, then invoke the captured card and
     * target: the occupant guard refuses and zero keys go out.
     */
    @Test fun kiroMigrationAnswerOnAReplacedTerminalSendsNoKeys() =
        fixture("kiro", res("/screens/kiro/derived-2.2.11/v3-migration.txt").trimEnd()) {
            readSelectedPane()
            val card = displayed()
            assertEquals("Kiro CLI 3.0 is here", card.question)
            val target = checkNotNull(vm.paneTextTarget)
            terminal = "replacement"
            answer(card, target)
            assertTrue("stale migration answer must send nothing: $sent", sent.isEmpty())
        }

    @Test fun copilotAllowAllWaitsForConfirmation() =
        fixture("copilot", res("/screens/copilot/derived-2.2.11/permission-mode.txt").trimEnd()) {
            readSelectedPane()
            val question = displayed()
            answer(question, index = 2)
            assertTrue(sent.isEmpty())
            assertEquals("Allow All", checkNotNull(vm.approveAllPending).ask.label)
            vm.cancelApproveAll()
            assertTrue(sent.isEmpty())
            answer(question, index = 2)
            vm.confirmApproveAll()
            drainUntil { !vm.answerInFlight("p1") }
            assertEquals(listOf("down down enter"), sent)
        }

    @Test fun copilotTerminalAnswerClearsPermissionModeCardFromVerifiedComposer() =
        fixture("copilot", res("/screens/copilot/derived-2.2.11/permission-mode.txt").trimEnd()) {
            readSelectedPane()
            showTerminalQuestionAlert(displayed())
            try {
                val terminal = readTerminal()
                recentResult = ExecResult(0, frame, "")
                afterSend = "╻" + "▄".repeat(24) + "\n┃\n╹" + "▀".repeat(24) +
                    "\n← open sidebar · Interactive · Assisted Permissions · / commands"
                vm.sendTerminalKeys("p1", terminal, "down", "enter")
                drainUntil { sent == listOf("down enter") && vm.paneText == afterSend }
                assertNull(vm.cardParse("p1", vm.paneText))
                assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
                assertFalse(terminalAlertIsShowing())
            } finally {
                clearTerminalAlert()
            }
        }

    /**
     * U1 K1 idle arrival: a late tap on the captured migration card after the same terminal
     * has advanced to a fresh idle composer (a newer read applied, no send in between) sends
     * nothing. Distinct from the replaced-terminal case (same terminal throughout) and both
     * K2 cases (approval spend and a delayed read): here the screen itself moved on.
     */
    @Test fun kiroMigrationTapAfterIdleArrivalSendsNothing() =
        fixture("kiro", res("/screens/kiro/derived-2.2.11/v3-migration.txt").trimEnd()) {
            readSelectedPane()
            val card = displayed()
            assertEquals("Kiro CLI 3.0 is here", card.question)
            val target = checkNotNull(vm.paneTextTarget)

            // Same terminal, no send: the pane advances on its own to the verified idle composer,
            // and a newer read applies it (paneText is the idle screen, no card parses).
            frame = "❯ ask a question or describe a task ↵"
            readSelectedPane()
            assertEquals(frame, vm.paneText)
            assertNull(vm.cardParse("p1", vm.paneText))
            assertNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Kiro"))
            assertTrue(sent.isEmpty())

            // The late tap on the captured card/target is refused by the fresh-read guard:
            // zero keys to the original terminal, and no card is resurrected.
            answer(card, target)
            assertTrue("late migration tap after idle arrival must send nothing: $sent", sent.isEmpty())
            assertNull(vm.cardParse("p1", vm.paneText))
            assertNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Kiro"))
        }

    private fun Fixture.postSummaryApproval(): android.content.Intent {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        vm.screen = Screen.Questions
        val pane = checkNotNull(vm.pane("p1"))
        val src = com.billmongan.herdrdroid.questions.QuestionSource(vm.current!!.id, "Server", true, pane, connection = connection)
        val agg = vm.questionsFeed.aggregator
        agg.update(listOf(src))
        agg.applyRead(src, com.billmongan.herdrdroid.questions.QuestionRead(shown(), checkNotNull(vm.questionsCardTarget("p1"))))
        vm.refreshWaitingSummaryAndTile()
        val n = app.getSystemService(android.app.NotificationManager::class.java).activeNotifications
            .single { it.id == com.billmongan.herdrdroid.notify.Notify.WAITING_NOTIFICATION_ID }.notification
        assertEquals("Expected a single eligible approval", 1, n.actions.orEmpty().size)
        return android.content.Intent(shadowOf(n.actions.single().actionIntent).savedIntent)
    }

    private fun Fixture.tapSummary(intent: android.content.Intent) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        com.billmongan.herdrdroid.notify.ActionReceiver().onReceive(app, intent)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun Fixture.expectSummaryRefusal(intent: android.content.Intent) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        tapSummary(intent)
        drainUntil { sent.isNotEmpty() || nm.activeNotifications.any {
            it.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString() == "Open HerdrDroid to answer"
        } }
        assertTrue(sent.isEmpty())
    }

    @Test fun theWaitingSummaryActionAnswersThroughItsExactOrigin() = fixture("codex", command("hello")) {
        tapSummary(postSummaryApproval())
        drainUntil { sent.isNotEmpty() && !vm.answerInFlight("p1") }
        assertEquals(listOf("y"), sent)
    }

    @Test fun aProtectedSummaryDropsItsApprovalDuringBackgroundFeedUpdates() = fixture("codex", command("hello")) {
        foreground(true)
        appLock(true)
        postSummaryApproval()
        foreground(false)
        vm.refreshWaitingSummaryAndTile()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val notify = com.billmongan.herdrdroid.notify.Notify
        val summary = app.getSystemService(android.app.NotificationManager::class.java).activeNotifications
            .single { it.id == notify.WAITING_NOTIFICATION_ID }.notification
        assertTrue(summary.actions.isNullOrEmpty())
        assertEquals(notify.LOCKED_TEXT, summary.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT)?.toString())
    }

    @Test fun summaryChecksRiskEvenWhenTheCommandAndChoicesMatch() = fixture("codex", command("hello")) {
        val posted = shown()
        val parts = checkNotNull(posted.parts)
        val reason = QBlock(QKind.TEXT, "Reason: remove unused files")
        val fresh = posted.copy(parts = parts.copy(blocks = parts.blocks + reason))
        assertEquals(alertIdentity(posted), alertIdentity(fresh))
        assertNotNull(Notify.summaryChoice(posted))
        assertNull(Notify.summaryChoice(fresh))
    }

    @Test fun summaryRefusesANewHighRiskReasonOnTheLivePane() = fixture("codex", command("hello")) {
        val intent = postSummaryApproval()
        frame = frame.replace("?", "?\nReason: remove unused files")
        assertEquals(Risk.HIGH, riskOf(shown()))
        expectSummaryRefusal(intent)
    }

    @Test fun aWaitingSummaryActionForAChangedQuestionSendsNothing() = fixture("codex", command("hello")) {
        val intent = postSummaryApproval()
        frame = command("different")
        expectSummaryRefusal(intent)
    }

    @Test fun aGoneQuestionCannotBeApprovedFromTheSummary() = fixture("codex", command("hello")) {
        val intent = postSummaryApproval()
        frame = "Done"
        expectSummaryRefusal(intent)
    }

    @Test fun aWaitingSummaryActionForAnotherPaneSendsNothing() = fixture("codex", command("hello")) {
        expectSummaryRefusal(postSummaryApproval().putExtra(com.billmongan.herdrdroid.notify.Notify.EXTRA_PANE, "p2"))
    }

    @Test fun aWaitingSummaryActionForAnotherServerSendsNothing() = fixture("codex", command("hello")) {
        expectSummaryRefusal(postSummaryApproval().putExtra(com.billmongan.herdrdroid.notify.Notify.EXTRA_SERVER, "other"))
    }

    @Test fun anIdenticalQuestionAfterReconnectCannotUseThePreviousSummary() = fixture("codex", command("hello")) {
        val intent = postSummaryApproval()
        connection = Any()
        expectSummaryRefusal(intent)
    }

    @Test fun aReplayedWaitingSummaryTapSendsOnce() = fixture("codex", command("hello")) {
        val intent = postSummaryApproval()
        tapSummary(intent)
        drainUntil { sent.isNotEmpty() && !vm.answerInFlight("p1") }
        tapSummary(intent)
        assertEquals(listOf("y"), sent)
    }

    @Test fun replacingTheSummaryInvalidatesTheEarlierQuestionEvenIfItReturns() = fixture("codex", command("hello")) {
        val intent = postSummaryApproval()
        frame = command("other")
        postSummaryApproval()
        frame = command("hello")
        expectSummaryRefusal(intent)
    }

    /**
     * hd2218-lows-4 L2: one pane holds one live notification token. A new needs-you alert for the
     * pane supersedes the waiting summary's binding, so the summary's older token is refused and
     * sends nothing, even though the question itself is unchanged.
     */
    @Test fun aNewAlertForThePaneRetiresTheSummaryToken() = fixture("codex", command("hello")) {
        val intent = postSummaryApproval()
        val pane = checkNotNull(vm.pane("p1"))
        val h = AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }.get(vm) as Herdr
        assertNotNull(vm.registerAlertOrigin(vm.current!!.id, pane, h, h.connectionIdentity))
        expectSummaryRefusal(intent)
    }

    private fun fixture(agent: String, frame: String, test: Fixture.() -> Unit) {
        val f = Fixture(agent, frame)
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            // Finish queued Compose snapshot dispatch before Robolectric resets the shared looper.
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    internal class Fixture(private val agent: String, var frame: String) : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        val sent = mutableListOf<String>()
        var failAfterSend = false
        /** 2.2.15 (PR #31 re-review 2): the next send of exactly these keys loses the link ([dropLinkAfterStart]: after its exec). */
        var dropLinkOnKeys: String? = null
        var dropLinkAfterStart = true
        /** The link is back (the test's reconnect): connected again, no reconnect loop running. */
        fun reconnected() {
            (AppViewModel::class.java.getDeclaredField("reconnectJob").apply { isAccessible = true }.get(vm) as? kotlinx.coroutines.Job)?.cancel()
            state("link", Link.CONNECTED)
            field("herdr").set(vm, herdrClient)
            shadowOf(Looper.getMainLooper()).idle()
        }
        private lateinit var herdrClient: Herdr
        /** The next plain paste reaches the pane but its acknowledgement is lost (an uncertain delivery). */
        var failNextText = false
        /** The next `pane run` records its write, then returns exit -2 (an uncertain delivery). */
        @Volatile var failNextRunUncertain: Boolean = false
        var afterSend: String? = null
        /** The frame after a plain pasted text (no Enter), when a test needs the typed row on screen. */
        var afterText: String? = null
        var afterTextFn: ((String) -> String?)? = null
        var ansiRows = false
        /** 2.2.15: herdr's agent prompt (an idle pane's send) is recorded for every agent, not only Hermes. */
        var recordPrompts = false
        var terminal = "t1"
        /** Mint a fresh connection object, as a real reconnect does for this fake. */
        fun swapConnection() { connection = Any() }
        /** 2.2.15: another agent in the pane (herdr's pane list and pane get report it), or null for [agent]. */
        var liveAgent: String? = null
        var liveScrollOffset = 0
        var recentReads = 0
        var recentResult: ExecResult? = null
        var recentCapture: ((Int) -> String)? = null
        val visibleReadsWithLineLimit = mutableListOf<Boolean>()
        var guardedVisibleReads = 0
        var afterGuardedVisibleRead: (() -> Unit)? = null
        var spoken = ""
        private var speechDone: (() -> Unit)? = null
        val voice = VoiceControls(vm, { _, text, _, done -> spoken = text; speechDone = done }, { false })
        fun speak(command: String) = runBlocking { voice.handle(command) }
        fun completeSpeech() { speechDone?.invoke(); speechDone = null }

        init {
            herdrClient = Herdr(ssh, server.herdrPath, Backend.TUI, null, this)
            field("herdr").set(vm, herdrClient)
            state("current", server)

            status(Status.NEEDS_YOU)
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            vm.screen = Screen.Agent("p1")
            shadowOf(Looper.getMainLooper()).idle()
        }

        private var statusNow = Status.NEEDS_YOU
        /** The title of an agentless pane: null for the Hermes Telegram pane's own, or a plain shell's (set after init). */
        var agentlessTitle: String? = null
        private var sessionNow: String? = null
        fun foreground(on: Boolean) = state("foreground", on)
        fun appLock(on: Boolean) = state("appLock", on)
        fun locked(on: Boolean) = state("locked", on)

        /** The write gate of [vm], to close a pane the way a confirmed close does. */
        fun writeGate(): com.billmongan.herdrdroid.herdr.WriteGate = field("writeGate").get(vm) as com.billmongan.herdrdroid.herdr.WriteGate

        fun status(status: Status, scrollOffset: Int = 0, sessionId: String? = null, tabLabel: String = "") {
            statusNow = status
            sessionNow = sessionId
            state("panes", listOf(
            // An agentless pane (2.2.15, the Hermes Telegram pane) has no agent, as herdr's JSON reads ("agent":"").
            Pane("p1", "tab", "w1", (liveAgent ?: agent).ifBlank { null }, status, if ((liveAgent ?: agent).isBlank()) agentlessTitle ?: "Hermes Telegram" else "", "/fixture",
                sessionId = sessionId, scrollOffset = scrollOffset, terminalId = terminal, tabLabel = tabLabel)
            ))
        }

        fun gatewaySnapshot(json: String) = state("hermesLiveStates",
            com.billmongan.herdrdroid.hermes.HermesLiveState.fromResult(org.json.JSONObject(json)))

        fun shown() = checkNotNull(detectPrompt(frame, blocked = true, agent = agent)).forCard()
        fun displayed() = checkNotNull(detectPrompt(vm.paneText, blocked = false, agent = agent)).forCard()
        fun shownApproval() = checkNotNull(detectPrompt(vm.paneText, blocked = true, agent = "codex")).forCard().also {
            assertTrue(it.choices.isNotEmpty())
            assertFalse(it.terminalReview)
        }
        fun readTerminal(): AppViewModel.TerminalFrame {
            runBlocking { vm.readTerminalPane("p1") }
            return checkNotNull(vm.terminalFrame("p1"))
        }
        fun pollTerminalPaneStatus() {
            val h = field("herdr").get(vm) as Herdr
            vm.noticeChanges(server.id, server.label, listOf(checkNotNull(vm.pane("p1")))) { h }
        }
        fun showTerminalQuestionAlert(card: Prompt) {
            val app = vm.getApplication<Application>()
            shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
            com.billmongan.herdrdroid.notify.Notify.channels(app)
            com.billmongan.herdrdroid.notify.Notify.needsYou(app, server.id, server.label, "p1", agent,
                card.question, card.choices, agent)
        }
        fun terminalAlertIsShowing() =
            com.billmongan.herdrdroid.notify.Notify.isShowing(vm.getApplication<Application>(), server.id, "p1")
        fun clearTerminalAlert() =
            com.billmongan.herdrdroid.notify.Notify.clear(vm.getApplication<Application>(), server.id, "p1")
        fun readSelectedPane() = runBlocking { vm.readPane("p1") }
        fun answer(prompt: Prompt, target: AppViewModel.CardTarget = checkNotNull(vm.cardTarget("p1")), index: Int = 0) {
            vm.answerChoice("p1", prompt, prompt.choices[index], target = target)
            drainUntil { !vm.answerInFlight("p1") }
        }

        fun alert(prompt: Prompt, originOverride: String? = null, moves: Boolean = false) {
            val choice = prompt.choices.first()
            val reads = guardedVisibleReads
            val h = field("herdr").get(vm) as Herdr
            val bound = vm.bindFixtureAlert(NotifyAction(server.id, "p1", choice.keys, choice.pressEnter, prompt.question,
                label = choice.label, agent = agent,
                options = com.billmongan.herdrdroid.notify.alertOptionsSig(prompt.choices),
                identity = com.billmongan.herdrdroid.notify.alertIdentity(prompt)), h)
            assertTrue(AppBus.emit(if (originOverride == null) bound else bound.copy(origin = originOverride)))
            // An answer that moves first waits between its keys, so the looper's clock has to run.
            if (moves) drainWithTime { guardedVisibleReads > reads && !vm.answerInFlight("p1") }
            else drainUntil { guardedVisibleReads > reads && !vm.answerInFlight("p1") }
        }

        fun watchAnsweredSuccessor(nextFrame: String) {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
            val notify = com.billmongan.herdrdroid.notify.Notify
            notify.channels(app)
            state("watching", true)
            state("foreground", false)
            val h = field("herdr").get(vm) as Herdr
            val blocked = checkNotNull(vm.pane("p1"))
            fun poll() = vm.noticeChanges(server.id, server.label, listOf(blocked)) { h }
            val notifications = checkNotNull(app.getSystemService(android.app.NotificationManager::class.java))
            fun active() = notifications.activeNotifications.single { it.id == (server.id + "|p1").hashCode() }.notification
            val first = shown()
            val choice = first.choices.first()
            val old = vm.bindFixtureAlert(NotifyAction(server.id, "p1", choice.keys, choice.pressEnter,
                first.question, label = choice.label, agent = agent,
                options = com.billmongan.herdrdroid.notify.alertOptionsSig(first.choices),
                identity = com.billmongan.herdrdroid.notify.alertIdentity(first)), h)
            try {
                poll()
                assertTrue(AppBus.emit(old))
                drainUntil { sent.size == 1 && !vm.answerInFlight("p1") }
                assertEquals("Answered", active().extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString())

                val reads = guardedVisibleReads
                drainWithTime { guardedVisibleReads > reads }
                assertEquals("Answered", active().extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString())

                frame = nextFrame
                val nextPrompt = shown()
                val nextLabel = nextPrompt.choices.first().label
                assertEquals(choice.label, nextLabel)
                assertEquals(first.question, nextPrompt.question)
                assertNotEquals(old.identity, com.billmongan.herdrdroid.notify.alertIdentity(nextPrompt))
                // 2.2.20: it follows another question, so its alert only opens the app.
                fun titles() = active().actions.orEmpty().map { it.title.toString() }
                drainWithTime { titles() == listOf("Open") }
                com.billmongan.herdrdroid.notify.ActionReceiver().onReceive(app, android.content.Intent()
                    .putExtra(notify.EXTRA_SERVER, server.id)
                    .putExtra(notify.EXTRA_PANE, "p1")
                    .putExtra("origin", old.origin)
                    .putExtra("keys", old.keys))
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(listOf("enter"), sent)
                assertEquals(listOf("Open"), titles())
                answer(nextPrompt)
                drainUntil { sent.size == 2 && !vm.answerInFlight("p1") }
                assertEquals(listOf("enter", "enter"), sent)
            } finally {
                notify.clear(app, server.id, "p1")
            }
        }

        /** Final review round 2: the origin a needs-you alert for p1 would carry (null: the alert offers no buttons). */
        fun alertOrigin(): String? {
            val h = field("herdr").get(vm) as Herdr
            return vm.registerAlertOrigin(server.id, checkNotNull(vm.pane("p1")), h, h.connectionIdentity)
        }

        /** [drainUntil], with the main looper's clock moving on, for answers that wait between keys. */
        fun drainWithTime(done: () -> Boolean) {
            val deadline = System.nanoTime() + 10_000_000_000L
            do {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
                if (done()) return
                Thread.sleep(1)
            } while (System.nanoTime() < deadline)
            fail("Answer handler did not finish")
        }

        fun drainUntil(done: () -> Boolean) {
            val deadline = System.nanoTime() + 5_000_000_000L
            do {
                shadowOf(Looper.getMainLooper()).idle()
                if (done()) return
                Thread.sleep(1)
            } while (System.nanoTime() < deadline)
            fail("Answer handler did not finish")
        }

        override suspend fun bulk(command: String): ExecResult {
            assertTrue(command, command.contains("'pane' 'list'") && command.contains("'tab' 'list'"))
            return ok("""{"result":{"panes":[$pane]}}
                |@@herdrdroid-tabs@@
                |{"result":{"tabs":[]}}
            """.trimMargin())
        }

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult =
            if ((command.endsWith("- status") || command.contains("- status --label")) && input.isNotEmpty()) {
                ok("""{"ok":true,"tmp":[]}""")
            } else logRead?.takeIf { "transcript.py" in command }?.let { ok(it()) } ?: super.input(command, input, expectedConnection)

        /** 2.2.19: what the log reader prints, for a test that gives the agent a reader; null leaves it unexpected. */
        @Volatile var logRead: (() -> String)? = null
        override suspend fun follow(command: String, input: ByteArray, onLine: suspend (String) -> Unit): Int =
            if (logRead != null) 1 else super.follow(command, input, onLine)

        /** Runs as the pane's details are read (`pane get`), for what changes during that read. */
        var onPaneGet: (() -> Unit)? = null
        /** 2.2.7: answers waiting on the check before the keys; how many the check refused. */
        var cardChecksRefused = 0
        /** Final review of 2.2.15: writes that went as one `pane run` request (text and Enter together). */
        var submits = 0
        /** Runs as the check on the computer starts: what changed between the card's last read and the keys. */
        var beforeCheck: (() -> Unit)? = null
        /** Runs as a guarded write waits for admission, with its 1-based count (the send lane's own order). */
        var onAdmit: ((Int) -> Unit)? = null
        private var admits = 0
        override suspend fun beforeAdmit(command: String, expectedConnection: Any?) { admits++; onAdmit?.invoke(admits) }

        /** The app's foreground flag reads false once, at the next write admission, then true again. */
        private class DenyOnce : MutableState<Boolean> {
            var held = true
            var deny = false
            override var value: Boolean
                get() { if (deny) { deny = false; return false }; return held }
                set(v) { held = v }
            override fun component1() = value
            override fun component2(): (Boolean) -> Unit = { held = it }
        }
        private val denyOnce = DenyOnce()
        /** The next write's admission is refused (permit revoked) while the app is back in the foreground by recovery. */
        fun revokeNextAdmission() {
            if (!denyInstalled) { field("foreground\$delegate").set(vm, denyOnce); denyInstalled = true }
            denyOnce.deny = true
        }
        private var denyInstalled = false
        var beforeDraftCheck: (() -> Unit)? = null
        /** 2.2.15 review r1: how many more Send draft checks on the computer refuse (the screen moved there), then pass. */
        var refuseDraftChecks = 0
        var afterKeys: ((String) -> String?)? = null
        var roundTrip: () -> Unit = {}
        /** 2.2.17 (review M2 follow-up): how long a send-keys acknowledgement takes (0: at once), for a slow send. */
        var delayKeysMs = 0L
        /** 2.2.17: while > 0, that many pre-write send-lane `pane get` checks are delayed [delayGetMs]. */
        var slowSendGets = 0
        var delayGetMs = 0L
        /** 2.2.17: the next terminal occupant-check fails before any input runs on the host. */
        var refuseNextOccupantCheck = false
        /** 2.2.17 (review M2 follow-up): how many of the next pane reads take [delayReadsMs] (a slow follow-up read). */
        var slowReads = 0
        var delayReadsMs = 0L
        /** When set, the next recent read suspends on it (Kiro IDLE readPane enters recent first). */
        @Volatile var suspendNextRecentRead: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        /** 2.2.17 (review H1 follow-up): pane reads fail until cleared, for a screen that cannot be read. */
        var readFails = false
        /** 2.2.15: runs as a resume launch is taken (the agent coming back), when a test sets it. */
        var afterAgentStart: (() -> Unit)? = null
        /** 2.2.7: the computer has no python3; how many answers each check took. */
        var pythonMissing = false
        var pythonChecks = 0
        var shellChecks = 0

        /** 2.2.20: the next command with these words finds no free channel on the computer: it never runs. */
        var noChannelFor: String? = null

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            // Commands within one host-side check share one round trip.
            roundTrip()
            return executeOnHost(command, timeoutSeconds, expectedConnection)
        }

        private suspend fun executeOnHost(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if ("fcntl.flock" in command && "hashlib.sha256(screen)" in command) {
                // The fake host runs the locked command against the live fake pane.
                val inner = command.substringAfter(" 'p1' '").dropLast(1).replace("'\"'\"'", "'")
                return executeOnHost(inner, timeoutSeconds, expectedConnection)
            }
            // 2.2.33: the app reads each server's approval queue by itself; this computer has no such tool.
            if (" ask-queue " in command) return ExecResult(127, "", "")
            if (expectedConnection != null) assertSame(connection, expectedConnection)
            if (noChannelFor?.let { it in command } == true) {
                noChannelFor = null
                return ExecResult(com.billmongan.herdrdroid.herdr.NO_CHANNEL, "", "The computer is busy.")
            }
            if (command == "'/fixture/herdr' 'plugin' 'list' '--json'")
                return ExecResult(0, """{"result":{"plugins":[]}}""", "")
            // 2.2.15 integration: Send draft's input-box check (DRAFT_REGION_CHECK), as the computer would run it: the
            // occupant, then the same box rows with the same words and edges on the screen as it is now.
            if ("def same_edge" in command) {
                beforeDraftCheck?.also { beforeDraftCheck = null }?.invoke()
                val occupant = Regex("""'p1' '([0-9a-f]{64})' '-'""").find(command)!!.groupValues[1]
                val now = com.billmongan.herdrdroid.herdr.cardOccupantDigest(org.json.JSONObject(pane))
                val screen = ansiFrame()
                val args = Regex("""'([^']*)' '([^']*)' '([^']*)' '(\d+)' '(\d+)' '(\d+)' && echo""").find(command)!!.groupValues.drop(1)
                val region = args[3].toInt()..args[4].toInt()
                val rows = screen.split('\n')
                val same = now == occupant && liveScrollOffset == 0 && rows.size == args[5].toInt() && region.last < rows.size &&
                    com.billmongan.herdrdroid.herdr.draftRegionArgs(screen, region) == args
                if (!same || refuseDraftChecks-- > 0) return ExecResult(com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT, com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK, "")
                val send = command.substringAfter(" && echo ${com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK} && ")
                val result = executeOnHost(send, timeoutSeconds, expectedConnection)
                return result.copy(out = com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK + "\n" + result.out)
            }
            // 2.2.19: a message's occupant check, as the computer runs it: refused when another agent has the pane now.
            if (recordPrompts) Regex("""(?s)'p1' '([0-9a-f]{64})' '-'.* && echo ${com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK} && ('/fixture/herdr' 'agent' 'prompt' .*)$""").find(command)?.let { m ->
                beforeCheck?.invoke()
                if (com.billmongan.herdrdroid.herdr.cardOccupantDigest(org.json.JSONObject(pane)) != m.groupValues[1])
                    return ExecResult(com.billmongan.herdrdroid.herdr.OCCUPANT_CHANGED_EXIT, com.billmongan.herdrdroid.herdr.OCCUPANT_REFUSED_MARK + "\n", "")
                val result = executeOnHost(m.groupValues[2], timeoutSeconds, expectedConnection)
                return result.copy(out = com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK + "\n" + result.out)
            }
            if ("hashlib.sha256(screen)" !in command && Regex("""'p1' '[0-9a-f]{64}' '-'""").containsMatchIn(command) &&
                command.contains(" && echo ${com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK} && ") &&
                command.substringAfter(" && echo ${com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK} && ").startsWith("'/fixture/herdr' 'pane' 'send-")) {
                if (refuseNextOccupantCheck) { refuseNextOccupantCheck = false; return ExecResult(1, "", "fixture: occupant changed") }
                val send = command.substringAfter(" && echo ${com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK} && ")
                val result = executeOnHost(send, timeoutSeconds, expectedConnection)
                return result.copy(out = com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK + "\n" + result.out)
            }
            if ("hashlib.sha256(screen)" in command) {
                beforeDraftCheck?.also { beforeDraftCheck = null }?.invoke()
                val occupant = Regex("""'p1' '([0-9a-f]{64})' '-'""").find(command)!!.groupValues[1]
                val digest = Regex("""'p1' '([0-9a-f]{64})'(?: bottom)?(?: idle)? && echo""").find(command)!!.groupValues[1]
                val now = com.billmongan.herdrdroid.herdr.cardOccupantDigest(org.json.JSONObject(pane))
                val visible = com.billmongan.herdrdroid.herdr.sha256Hex(ansiFrame().toByteArray())
                if (now != occupant || visible != digest || refuseDraftChecks-- > 0)
                    return ExecResult(com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT, com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK, "")
                val send = command.substringAfter(" && echo ${com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK} && ")
                val result = executeOnHost(send, timeoutSeconds, expectedConnection)
                return result.copy(out = com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK + "\n" + result.out)
            }
            // 2.2.7: the check before a card's keys, run here as the computer would: against the
            // pane and screen as they are now, then each send it guards.
            Regex("""(?s)'p1' '([0-9a-f]{64})' '((?:r:[0-9]+:[0-9]+:)?[0-9a-f]{64})'.*\) && (.*)$""").find(command)?.takeIf { "herdrdroid-check" in command }?.let { m ->
                // The Python check, failing over to the shell check (as the command does) when this computer has no python3.
                val python = "def identity():" in command
                if (python) pythonChecks++
                val mark = if (python && pythonMissing) com.billmongan.herdrdroid.herdr.SHELL_CHECK_MARK + "\n" else ""
                if (!python || pythonMissing) shellChecks++
                beforeCheck?.invoke()
                // 2.2.8: the guard's dialog rows (or the whole screen) as the checks on the computer compare them.
                val occupantNow = com.billmongan.herdrdroid.herdr.cardOccupantDigest(org.json.JSONObject(pane))
                if (occupantNow != m.groupValues[1] || !com.billmongan.herdrdroid.herdr.cardGuardScreenMatches(ansiFrame(), m.groupValues[2], agent) || liveScrollOffset != 0) {
                    cardChecksRefused++
                    return ExecResult(com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT, mark + com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK + "\n", "")
                }
                var last = ok("")
                var echoed = ""
                for (part in m.groupValues[3].split(" && ")) {
                    if (part.startsWith("echo ")) { echoed += part.removePrefix("echo ") + "\n"; continue }
                    last = executeOnHost(part, timeoutSeconds, expectedConnection); if (last.exit != 0) break
                }
                return last.copy(out = mark + echoed + last.out)
            }
            return when {
                // Terminal revalidation lists the live panes when a public ID now has a different occupant.
                command.endsWith("'pane' 'list'") -> ok("""{"result":{"panes":[$pane]}}""")
                command.contains("'pane' 'list'") && command.contains("@@herdrdroid-tabs@@") ->
                    ok("""{"result":{"panes":[$pane]}}""" + "\n@@herdrdroid-tabs@@ 0\n" + """{"result":{"tabs":[]}}""")
                command.endsWith("'pane' 'get' 'p1'") -> {
                    if (slowSendGets > 0 && kotlin.coroutines.coroutineContext[com.billmongan.herdrdroid.ssh.SendTrace] != null) {
                        slowSendGets--; kotlinx.coroutines.delay(delayGetMs)
                    }
                    onPaneGet?.invoke(); ok("""{"result":{"pane":$pane}}""")
                }
                command.contains("'pane' 'read' 'p1' '--source' 'recent-unwrapped'") -> ok(ansiFrame())
                command.contains("'pane' 'read' 'p1' '--source' 'recent'") -> {
                    recentReads++
                    suspendNextRecentRead?.let { gate -> suspendNextRecentRead = null; gate.await() }
                    if (slowReads > 0) { slowReads--; kotlinx.coroutines.delay(delayReadsMs) }
                    if (readFails) ExecResult(1, "", "fixture: read lost") else recentResult ?: ok(recentCapture?.let { capture ->
                        val limit = checkNotNull(Regex("""'--lines' '(\d+)'""").find(command)).groupValues[1].toInt()
                        capture(limit)
                    } ?: ansiFrame())
                }
                command.contains("'pane' 'read' 'p1' '--source' 'visible'") -> {
                    visibleReadsWithLineLimit += command.contains("'--lines'")
                    if (readFails) ExecResult(1, "", "fixture: read lost") else {
                    if (expectedConnection != null) {
                        guardedVisibleReads++
                        afterGuardedVisibleRead?.also { afterGuardedVisibleRead = null }?.invoke()
                    }
                    if (slowReads > 0) { slowReads--; kotlinx.coroutines.delay(delayReadsMs) }
                    ok(if (command.endsWith("'--format' 'ansi'")) ansiFrame() else frame)
                    }
                }
                command.contains("def occupant():") && command.endsWith("'/fixture/herdr' 'p1' '$agent'") -> ok("")
                command.contains("'agent' 'prompt' 'p1' ") && (agent == "hermes" || recordPrompts) -> {
                    sent += "prompt:" + command.substringAfter("'p1' ").removeSurrounding("'")
                    ok("")
                }
                // 2.2.15: the resume launch after an agent update (`herdr agent start ... -- <args>`).
                command.contains("'agent' 'start' ") && command.contains("'--pane' 'p1'") -> {
                    sent += "agent-start:" + command.substringAfter("'agent' 'start' ").replace("'", "")
                    afterAgentStart?.invoke()
                    ok("")
                }
                // 2.2.15 (hd2215-auto-recover): herdr's own prompt for any agent, when a test opts in.
                command.contains("'agent' 'prompt' 'p1' ") && acceptAgentPrompt -> {
                    sent += "prompt:" + command.substringAfter("'p1' ").removeSurrounding("'")
                    afterSend?.let { frame = it }
                    afterPrompt?.invoke()
                    ok("")
                }
                command.contains("'pane' 'run' 'p1' ") -> {
                    submits++
                    sent += "text:" + command.substringAfter("'p1' ").removeSurrounding("'")
                    sent += "enter"
                    afterSend?.let { frame = it }
                    if (failNextRunUncertain) {
                        failNextRunUncertain = false
                        ExecResult(-2, "", "fixture: acknowledgement lost")
                    } else if (failAfterSend) ExecResult(1, "", "fixture lost acknowledgement") else ok("")
                }
                command.contains("'pane' 'send-text' 'p1' ") &&
                    command.contains(" && echo @@herdrdroid-text-pasted@@ && ") -> {
                    val text = command.substringAfter("'p1' ").substringBefore(" && echo @@herdrdroid-text-pasted@@ && ")
                    check(command.endsWith("'pane' 'send-keys' 'p1' 'enter'"))
                    sent += "text:" + text.removeSurrounding("'")
                    sent += "enter"
                    afterSend?.let { frame = it }
                    if (failAfterSend) ExecResult(1, "@@herdrdroid-text-pasted@@", "fixture lost acknowledgement")
                    else ok("@@herdrdroid-text-pasted@@")
                }
                command.contains("'pane' 'send-text' 'p1' ") -> {
                    val pasted = command.substringAfter("'p1' ").removeSurrounding("'")
                    sent += "text:" + pasted
                    (afterTextFn?.invoke(pasted) ?: afterText)?.let { frame = it }
                    if (failNextText) { failNextText = false; ExecResult(1, "", "fixture lost acknowledgement") } else ok("")
                }
                command.contains("'pane' 'send-keys' 'p1' ") && command.substringAfter("'p1' ").replace("'", "") == dropLinkOnKeys -> {
                    // 2.2.15 (PR #31 re-review 2): the link drops at these keys, as HerdrSsh reports it (a LinkDown
                    // with no ExecResult). After the exec went out ([dropLinkAfterStart]) the keys reached the pane
                    // and the transport had marked the action's SendTrace; before it, nothing was sent.
                    val keys = checkNotNull(dropLinkOnKeys)
                    dropLinkOnKeys = null
                    if (dropLinkAfterStart) {
                        if (kotlin.coroutines.coroutineContext[com.billmongan.herdrdroid.ssh.WriteCommand] != null)
                            kotlin.coroutines.coroutineContext[com.billmongan.herdrdroid.ssh.SendTrace]?.started = true
                        sent += keys
                        (afterKeys?.invoke(keys) ?: afterSend)?.let { frame = it }
                    }
                    throw com.billmongan.herdrdroid.ssh.LinkDown(java.io.IOException("fixture: link dropped at $keys"))
                }
                command.contains("'pane' 'send-keys' 'p1' ") -> {
                    val keys = command.substringAfter("'p1' ").replace("'", "")
                    if (delayKeysMs > 0) kotlinx.coroutines.delay(delayKeysMs)
                    sent += keys
                    (afterKeys?.invoke(keys) ?: afterSend)?.let { frame = it }
                    if (failAfterSend) ExecResult(1, "", "fixture lost acknowledgement") else ok("")
                }
                // 2.2.15: on Herdr Core ([setBackend]) its reads fail quietly (no pane for the poller) and any
                // other command is recorded, so a test sees every key or text the app tried to send there.
                onCore && (command.contains("'read' 'p1'") || command.contains("'ls' '--json'")) -> ExecResult(1, "", "fixture: no core pane")
                onCore -> { sent += "core:$command"; ok("") }
                // A poll left running by an earlier test lists panes after that test ended. It must fail quietly:
                // a throw there reaches whichever test runs next in the same JVM as UncaughtExceptionsBeforeTest,
                // so the shard split decided which test failed.
                command.contains("'pane' 'list'") -> ExecResult(1, "", "fixture: no pane list")
                // 2.3.2: Terminal view asks for earlier rows by itself when the screen fits: there are none here.
                "pane.selection.read" in command -> ExecResult(1, "", "fixture: no history")
                // The same for the background context and usage reports, which reach this fixture through
                // the command seam since hd-flaky-stalestatus-1215 instead of dialing the fixture host.
                command == com.billmongan.herdrdroid.herdr.CONTEXT_COMMAND ||
                    command == com.billmongan.herdrdroid.herdr.SAVED_QUOTA_REPORT_COMMAND || command.startsWith("PATH=\"\$HOME/.local/bin:\$PATH\" ") ->
                    ExecResult(1, "", "fixture: no background report")
                else -> throw AssertionError("Unexpected fixture command: $command")
            }
        }

        /** Rows starting "› " drawn as Codex draws a placeholder: a bold glyph, then faint text. */
        var ansiPlaceholder = false

        /** What a read with styles returns, when set (2.1.0, Muse's colour-only highlight). */
        var ansiOverride: String? = null

        private fun ansiFrame() = if (ansiOverride != null) ansiOverride!! else if (ansiPlaceholder) frame.lineSequence().joinToString("\n") {
            if (it.startsWith("› ")) "\u001B[1m› \u001B[0m\u001B[2m${it.removePrefix("› ")}\u001B[0m" else it
        } else if (!ansiRows) frame else frame.lineSequence().joinToString("\n") {
            if (it.startsWith("$ ")) "$it\u001B[44m  \u001B[0m" else it
        }

        /** 2.2.15: `agent prompt` for any agent is accepted (recorded as "prompt:TEXT"); [afterPrompt] runs after it. */
        var acceptAgentPrompt = false
        var afterPrompt: (() -> Unit)? = null

        /** A raw agent_status for the live pane (e.g. one herdr does not report), over [statusNow]. */
        var agentStatusRaw: String? = null
        private val pane get() = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"${liveAgent ?: agent}","agent_status":"${agentStatusRaw ?: when (statusNow) {
            Status.IDLE -> "idle"; Status.DONE -> "done"; Status.WORKING -> "working"; else -> "blocked"
        }}","cwd":"/fixture","terminal_id":"$terminal"${sessionNow?.let { ""","agent_session":{"agent":"$agent","kind":"id","value":"$it"}""" } ?: ""},"scroll":{"offset_from_bottom":$liveScrollOffset}}"""
        private fun ok(out: String) = ExecResult(0, out, "")
        /** 2.2.15: the same pane on another backend (Herdr Core gives no occupant digest, so no screen check). */
        fun setBackend(backend: Backend) { onCore = backend == Backend.CORE; field("herdr").set(vm, Herdr(ssh, server.herdrPath, backend, null, this)) }
        private var onCore = false

        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
    }

    /**
     * U1 K2 (pre-redraw scope only): a second tap on the same spent Kiro approval card, while
     * the screen has not yet redrawn, sends no second key. Deny once is the first guarded `n`;
     * the approval still shows (afterSend keeps the frame), the card is held by answeredCards,
     * and an immediate re-tap on the captured card/target is refused with exactly one `n` total.
     */
    @Test fun kiroSecondTapOnSpentApprovalSendsNoSecondKeyBeforeRedraw() =
        fixture("kiro", res("/screens/kiro/derived-1.4.9/0901-default-page-label-set.txt").trimEnd()) {
            readSelectedPane()
            val card = displayed()
            assertTrue(card.kiroOnceShortcuts)
            val deny = card.choices.first { it.label == "Deny once" }
            val target = checkNotNull(vm.paneTextTarget)
            // No redraw: the approval screen stays exactly as captured after the key.
            afterSend = frame
            vm.answerChoice("p1", card, deny, target = target)
            drainUntil { !vm.answerInFlight("p1") }
            assertEquals(listOf("n"), sent)
            // The approval is still present on screen and on the wire (afterSend kept the frame,
            // and the answer's own re-read confirms it a second time, so the lookup shows it).
            // The spent protection is the recent-answer hold in answerChoice, not the lookup:
            // a second tap on the same captured card and target reaches that guard and sends
            // no second key, exactly one guarded `n` total.
            assertEquals(card.question, vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Kiro")?.question)
            vm.answerChoice("p1", card, deny, target = target)
            drainUntil { !vm.answerInFlight("p1") }
            assertEquals("second tap on the spent card must send nothing: $sent", listOf("n"), sent)
        }

    /**
     * U1 K2 late read: an old migration read suspended in flight must not resurrect the card
     * after a guarded answer and a newer verified idle read have landed. The old read is held
     * on a deferred gate (deterministic, no sleeps), the answer dismisses to the idle composer,
     * and only then is the stale migration screen released into the completed read path.
     * UI stays idle, no revived card, and no second key.
     */
    @Test fun kiroDelayedMigrationReadDoesNotResurrectCardAfterGuardedAnswer() =
        fixture("kiro", res("/screens/kiro/derived-2.2.11/v3-migration.txt").trimEnd()) {
            readSelectedPane()
            val card = displayed()
            assertEquals("Kiro CLI 3.0 is here", card.question)
            val target = checkNotNull(vm.paneTextTarget)

            // Suspend the NEXT read (the old in-flight one) on a deferred gate. Kiro IDLE
            // readPane always enters the recent branch first (never visible for this card),
            // so the gate lives there; the recentReads counter proves it truly suspends.
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            suspendNextRecentRead = gate
            val startsBefore = recentReads
            val staleRead = vm.viewModelScope.launch { vm.readPane("p1") }
            drainUntil { recentReads > startsBefore }
            assertFalse("old read must still be suspended", staleRead.isCompleted)

            // Guarded answer dismisses to the verified idle composer; a newer read lands it.
            afterSend = "❯ ask a question or describe a task ↵"
            vm.answerChoice("p1", card, card.choices.first(), target = target)
            drainUntil { !vm.answerInFlight("p1") }
            assertEquals(listOf("enter"), sent)
            drainUntil { vm.paneText == afterSend }
            assertNull(vm.cardParse("p1", vm.paneText))
            assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))

            // Release the stale migration screen into the completed old read: it must be
            // dropped by the attempt guard, leaving idle UI and exactly one key.
            frame = res("/screens/kiro/derived-2.2.11/v3-migration.txt").trimEnd()
            gate.complete(Unit)
            drainUntil { staleRead.isCompleted }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(afterSend, vm.paneText)
            assertNull(vm.cardParse("p1", vm.paneText))
            assertNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Kiro"))
            assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
            assertEquals(listOf("enter"), sent)
        }

    private companion object {
        fun backgroundAsk(step: String) = checkNotNull(SuccessiveCardAnswerTest::class.java.getResource(
            "/screens/claude/derived-2.2.11/background-ask-$step.txt")).readText().trimEnd()

        fun hooksFixture(name: String) = checkNotNull(SuccessiveCardAnswerTest::class.java.getResource(
            "/screens/codex/derived-hooks-0.172.0/$name.txt")).readText().trimEnd()

        val hooksBrowser = hooksFixture("browser")
        val hooksTrusted = hooksBrowser
            .replace("  ⚠ 1 hook needs review before it can run.\n", "")
            .replace("t trust all · enter review · esc close", "enter details · esc close")
        val hooksDetail = """
            PreToolUse hooks
            1 hook needs review before it can run.

            › [ ] 1 Fixture hook

            t trust · esc back
        """.trimIndent()

        val piQuestion = checkNotNull(SuccessiveCardAnswerTest::class.java.getResource(
            "/screens/pi/derived-1.4.9/0502-project-trust.txt")).readText().trimEnd()
        val claudeMulti = screenFixture("0109-askuserquestion-multi-select-review-and--2")
        val claudeNext = checkNotNull(SuccessiveCardAnswerTest::class.java.getResource(
            "/screens/claude/derived-checkbox-2.1.326/next.txt")).readText().trimEnd()
        val claudeReview = screenFixture("0109-askuserquestion-multi-select-review-and-")
        fun screenFixture(name: String) = checkNotNull(SuccessiveCardAnswerTest::class.java.getResource(
            "/screens/claude/derived-1.4.9/$name.txt")).readText().trimEnd()

        val hermesUsage = """
            Session Token Usage
            ───────────────────
            Model: fixture
            Input tokens: 1,024
            Output tokens: 25
            Total tokens: 1,049
            API calls: 2
            Current context: 1,024 / 100,000 (1%)
        """.trimIndent()
        /** The live server1 Hermes screen, idle after a cross-server notice (2.1.5), with its styles. */
        val idleNoticeScreen = checkNotNull(SuccessiveCardAnswerTest::class.java.getResource(
            "/screens/hermes/live-2026-11-22-idle-notice/visible.ansi")).readText().replace("\r", "").trimEnd()
        const val hermesComposer = "──────────\n❯\n──────────\n☤ fixture · 1K/100K"
        val openCodeComposer = """
            Should I continue with the report?

            ┃  Ask anything...
            ┃  Build · Fixture Model
            ╹▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀
            ~/fixture              tab agents  ctrl+p commands
        """.trimIndent()

        val openCodeToolRunning = """
            ┃  ⠹ echo sample
            ┃    wrapped…
            ┃
               Press ctrl+b to move running work to the background
        """.trimIndent()

        const val approvalCommand = "/fixture/.venv/bin/python -m pip install fixture"
        val openCodePermission = """
            ┃  △ Permission required
            ┃  # Shell command
            ┃  ${'$'} $approvalCommand
            ┃  Allow once   Always allow   Reject                    ⇆ select  enter confirm
        """.trimIndent()

        // OpenCode colors the selected button but does not change its text.
        fun focusedPermission(focus: String) = listOf("Allow once", "Always allow", "Reject").fold(openCodePermission) { text, label ->
            val color = if (label == focus) 44 else 49
            text.replace(label, "\u001B[${color}m$label\u001B[0m")
        }

        val openCodeQuestion = """
            ┃  Which database should the fixture use?
            ┃
            ┃  >1. SQLite
            ┃   2. Postgres
            ┃   3. Type your own answer
            ┃
            ┃  ↑↓ select  enter confirm  esc dismiss
        """.trimIndent()

        // Source-derived OpenCode QuestionPrompt: color-only focus, descriptions, and single-select footer.
        fun nativeQuestion(focus: Int) = """
            ┃
            ┃  Which database should the fixture use?
            ┃
            ┃  ${nativeOption(1, "SQLite", focus)}
            ┃     Local database
            ┃  ${nativeOption(2, "Postgres", focus)}
            ┃     Server database
            ┃  ${nativeOption(3, "Type your own answer", focus)}
            ┃
            ┃  ↑↓ select  enter submit  esc dismiss
            ┃
        """.trimIndent()

        private fun nativeOption(i: Int, label: String, focus: Int) =
            if (i == focus) "\u001B[44m$i. $label\u001B[0m" else "$i. $label"

        // Synthetic reconstruction from the reported structural markers, not a live capture.
        val openCodeDrawer = """
            Press ctrl+b to move running work to the background
            Subagents     Shell     Terminals
            No background work
            esc     show inactive ctrl+a tabs
        """.trimIndent()

        val firstStep = """
            ←  ☐ Color  ☐ Size  ✔ Submit  →
            Which option should the sample use?
            ❯ 1. Blue
              2. Orange
              3. Type something.
            Enter to select · Tab/Arrow keys to navigate · Esc to cancel
        """.trimIndent()

        val secondStep = firstStep.replace("☐ Color  ☐ Size", "☒ Color  ☐ Size")

        fun command(arg: String) = """
            Would you like to run the following command?
            ${'$'} echo $arg
            › 1. Yes, proceed (y)
              2. No, and tell Codex what to do differently (esc)
            Press enter to confirm or esc to cancel
        """.trimIndent()
    }
}
