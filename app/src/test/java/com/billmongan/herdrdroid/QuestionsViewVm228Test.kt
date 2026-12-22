package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.QuestionRead
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.8: answers from the Questions view go through exactly the checks the pane's own card uses:
 * the target bound to the client, connection, server, visit and occupant; a fresh read that must
 * still show the same card; and the check on the computer against the occupant and screen digests
 * of that read before any key is typed.
 */
@RunWith(AndroidJUnit4::class)
class QuestionsViewVm228Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    @Test fun aConfirmedEntryIsAnsweredThroughTheCardsCheckOnTheComputer() = fixture {
        val e = readEntry()
        assertEquals(EntryState.READY, e.state)
        assertTrue("two reads confirmed it", visibleReads >= 2)
        answer(e)
        assertEquals(listOf("y"), sent)
        assertEquals("the digest check ran before the key", 1, cardChecks)
    }

    /** 2.2.19: a screen read that fails once is taken again with a longer limit, so the question still shows. */
    @Test fun aFailedScreenReadIsTakenOnceMoreWithALongerLimit() = fixture {
        failVisible = 1
        val e = readEntry()
        assertEquals(EntryState.READY, e.state)
        assertTrue("limits: $visibleLimits", visibleLimits[0] < 9 && visibleLimits[1] == 9L && visibleLimits.drop(2).all { it < 9 })
    }

    /** Two failures in a row are a failed read: no third try in the same pass, and no card from nothing. */
    @Test fun aScreenReadThatFailsTwiceIsAFailedRead() = fixture {
        failVisible = 2
        runBlocking { vm.questionsFeed.refreshNow() }
        assertEquals("limits: $visibleLimits", 2, visibleLimits.size)
        assertTrue(vm.questionsFeed.entries.none { it.state == EntryState.READY })
        assertTrue(sent.isEmpty())
    }

    @Test fun agySubagentApprovalSendsOnlyTheGuardedCtrlK() = fixture("agy", agyApproval) {
        val e = readEntry()
        answer(e)
        assertEquals(listOf("ctrl+k"), sent)
        assertEquals(1, cardChecks)
    }

    @Test fun anAgySubagentCommandChangeAtTheHostSendsNothing() = fixture("agy", agyApproval) {
        val e = readEntry()
        beforeCheck = { frame = frame.replace("sample-only", "different-sample") }
        answer(e)
        assertTrue(sent.isEmpty())
        assertEquals(1, cardChecks)
        assertEquals(1, cardChecksRefused)
    }

    @Test fun kiroDenyOnceSendsOnlyTheGuardedN() = fixture("kiro", kiroApproval) {
        val e = readEntry()
        answer(e, choiceIndex = 2)
        assertEquals(listOf("n"), sent)
        assertEquals(1, cardChecks)
    }

    @Test fun claudeModelChoiceSendsTheGuardedSessionOnlyKeys() = fixture("claude", claudePicker()) {
        val e = readEntry()
        answer(e, choiceIndex = 3)
        assertEquals(listOf("down s"), sent)
        assertEquals(1, cardChecks)
    }

    @Test fun aChangedClaudeModelPickerAtTheHostSendsNothing() = fixture("claude", claudePicker()) {
        val e = readEntry()
        beforeCheck = { frame = frame.replace("Sonnet 5.5", "Sonnet 5.6") }
        answer(e, choiceIndex = 3)
        assertTrue(sent.isEmpty())
        assertEquals(1, cardChecksRefused)
    }

    @Test fun claudeExitDialogIsListedInQuestionsWhileWorking() = fixture("claude", claudeExit()) {
        status(Status.WORKING)
        runBlocking { vm.refreshPanes() }
        assertEquals(Status.NEEDS_YOU, vm.pane("p1")?.status)
        val e = readEntry()
        assertEquals(listOf("Stay", "Exit and stop tasks", "Move to background and exit"),
            e.prompt!!.choices.map { it.label })
        assertTrue(e.prompt!!.shownParts().details.contains("shell · Run the sample test service"))
        answer(e)
        assertEquals(listOf("down down enter"), sent)
        assertEquals(1, cardChecks)
    }

    @Test fun claudeExitDialogUsesTheCurrentFocusForExit() = fixture("claude", claudeExit()) {
        val e = readEntry()
        frame = frame.replace("❯ 1.", "  1.").replace("  3.", "❯ 3.")
        answer(e, choiceIndex = 1)
        assertEquals(listOf("up up enter"), sent)
        assertEquals(1, cardChecks)
    }

    @Test fun claudeExitDialogMoveToBackgroundFromFocusOneGoesDownThenEnter() = fixture("claude", claudeExit()) {
        val e = readEntry()
        answer(e, choiceIndex = 2)
        assertEquals(listOf("down enter"), sent)
    }

    @Test fun claudeExitDialogMoveToBackgroundFromFocusTwoIsJustEnter() = fixture("claude", claudeExit()) {
        frame = frame.replace("❯ 1.", "  1.").replace("  2.", "❯ 2.")
        val e = readEntry()
        // 2.2.15: the agent closes its dialog on the answer (an unchanged dialog would get one more Enter).
        afterSend = "Done."
        answer(e, choiceIndex = 2)
        assertEquals(listOf("enter"), sent)
    }

    @Test fun claudeExitDialogMoveToBackgroundFromFocusThreeGoesUpThenEnter() = fixture("claude", claudeExit()) {
        frame = frame.replace("❯ 1.", "  1.").replace("  3.", "❯ 3.")
        val e = readEntry()
        answer(e, choiceIndex = 2)
        assertEquals(listOf("up enter"), sent)
    }

    @Test fun claudeExitDialogChangedTaskBeforeCheckSendsNothing() = fixture("claude", claudeExit()) {
        val e = readEntry()
        beforeCheck = { frame = frame.replace("sample test service", "another task") }
        answer(e, choiceIndex = 2)
        assertTrue(sent.isEmpty())
        assertEquals(1, cardChecksRefused)
    }

    @Test fun claudeExitDialogChangedTaskBeforeFreshReadSendsNothing() = fixture("claude", claudeExit()) {
        val e = readEntry()
        frame = frame.replace("sample test service", "another task")
        answer(e, choiceIndex = 2)
        assertTrue(sent.isEmpty())
        assertEquals(0, cardChecks)
    }

    @Test fun claudeExitDialogAmbiguousFocusOffersNoChoices() = fixture("claude", claudeExit()) {
        frame = frame.replace("  2.", "❯ 2.")
        runBlocking { vm.questionsFeed.refreshNow() }
        val prompt = vm.questionsFeed.entries.single().prompt!!
        assertTrue(prompt.terminalReview)
        assertTrue(prompt.choices.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test fun claudeExitDialogChatShowsLiveFrameMissingFromRecentOutput() = fixture("claude", claudeExit()) {
        status(Status.WORKING)
        recent = "The sample build is complete."
        vm.screen = Screen.Agent("p1")
        runBlocking { repeat(2) { vm.readPane("p1") } }

        val displayed = vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude")
        assertEquals(listOf("Stay", "Exit and stop tasks", "Move to background and exit"),
            displayed?.choices?.map { it.label })
        assertTrue(visibleReads >= 2)
        assertTrue(sent.isEmpty())
    }

    @Test fun claudeExitDialogHasNoTypedAnswerOrRawKeyRoute() = fixture("claude", claudeExit()) {
        val e = readEntry()
        val prompt = e.prompt!!
        val target = e.target as AppViewModel.CardTarget
        frame = "The pane has returned to the composer."
        vm.answerTyped(target, prompt, null, "do not send") { fail("Typed answer delivered") }
        vm.answerCardKey(target, prompt, "enter", "Enter")
        settle()
        assertTrue(sent.isEmpty())
        assertEquals(0, cardChecks)
    }

    @Test fun claudeExitDialogRefusesTheChoiceWhenFreshFocusIsAmbiguous() = fixture("claude", claudeExit()) {
        val e = readEntry()
        frame = frame.replace("  2.", "❯ 2.")
        answer(e, choiceIndex = 1)
        assertTrue(sent.isEmpty())
        assertEquals(0, cardChecks)
    }

    @Test fun claudeExitDialogOrdinaryClaudePaneIsNotListedWhileIdle() = fixture("claude", "The sample build is complete.") {
        status(Status.IDLE)
        runBlocking { vm.refreshPanes(); vm.questionsFeed.refreshNow() }
        assertEquals(Status.IDLE, vm.pane("p1")?.status)
        assertTrue(vm.questionsFeed.entries.isEmpty())
    }

    /**
     * Timed default (2.2.17, cheap review M1): the tick pass must not answer a card that changed
     * since the snapshot was taken. Against an implementation that answers the snapshot entry
     * directly, the changed-card send below goes through and `sent` is non-empty.
     */
    @Test fun timedDefaultAnswersADueRecommendedCard() = fixture("claude", longReversible()) {
        val e = readEntry()
        vm.changeTimedDefaultEnabled(true)
        vm.changeTimedDefaultMinutes(1)
        // Backdate so the entry is due, then publish the list the tick reads.
        vm.questionsFeed.aggregator.backdateForTest(e.key, System.currentTimeMillis() - 60_000)
        runBlocking { vm.questionsFeed.refreshNow() }
        vm.checkTimedDefaults()
        settle()
        assertFalse("a due recommended card is answered", sent.isEmpty())
    }

    @Test fun timedDefaultSkipsAChangedCard() = fixture("claude", longReversible()) {
        val e = readEntry()
        vm.changeTimedDefaultEnabled(true)
        vm.changeTimedDefaultMinutes(1)
        // Backdate and publish, so the list the tick reads holds a due card.
        vm.questionsFeed.aggregator.backdateForTest(e.key, System.currentTimeMillis() - 60_000)
        runBlocking { vm.questionsFeed.refreshNow() }
        // Change the live card without publishing: the snapshot still shows the old prompt.
        val prompt = checkNotNull(e.prompt)
        val changed = prompt.copy(question = prompt.question + " (changed)")
        vm.questionsFeed.aggregator.applyRead(e.source, QuestionRead(changed, e.target))
        vm.questionsFeed.aggregator.backdateForTest(e.key, System.currentTimeMillis() - 60_000)
        sent.clear()
        vm.checkTimedDefaults()
        settle()
        assertTrue("a changed card is not picked by the timed default", sent.isEmpty())
    }

    @Test fun timedDefaultFiresAtMostOncePerPromptAcrossTicks() = fixture("claude", longReversible()) {
        val e = readEntry()
        vm.changeTimedDefaultEnabled(true)
        vm.changeTimedDefaultMinutes(1)
        vm.questionsFeed.aggregator.backdateForTest(e.key, System.currentTimeMillis() - 60_000)
        runBlocking { vm.questionsFeed.refreshNow() }
        vm.checkTimedDefaults()
        settle()
        assertFalse("first tick answers the due card", sent.isEmpty())
        // Prompt is still READY on the next 15 s tick (e.g. refusal or slow clear): must not fire again.
        sent.clear()
        vm.checkTimedDefaults()
        settle()
        assertTrue("second tick must not re-fire the same prompt: sent=$sent", sent.isEmpty())
    }

    @Test fun timedDefaultVetoIsObservableAndScopedToCurrentPrompt() = fixture("claude", longReversible()) {
        val e = readEntry()
        vm.changeTimedDefaultEnabled(true)
        vm.changeTimedDefaultMinutes(1)
        val reads = mutableListOf<Any>()
        val snap = androidx.compose.runtime.snapshots.Snapshot.takeSnapshot(readObserver = { reads += it })
        val before = try { snap.enter { vm.timedDefaultRemainingMs(e) } } finally { snap.dispose() }
        assertNotNull("eligible card has a countdown", before)

        val changed = mutableSetOf<Any>()
        val reg = androidx.compose.runtime.snapshots.Snapshot.registerApplyObserver { set, _ -> changed.addAll(set) }
        try {
            vm.vetoTimedDefault(e.key)
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        } finally {
            reg.dispose()
        }
        assertTrue("Keep waiting must notify a Compose state read by timedDefaultRemainingMs",
            reads.any { it in changed })
        assertNull("vetoed prompt hides its countdown", vm.timedDefaultRemainingMs(e))

        // A new reversible question in the same pane is not permanently vetoed.
        val nextPrompt = checkNotNull(e.prompt).copy(question = "Next reversible question?")
        vm.questionsFeed.aggregator.applyRead(e.source, QuestionRead(nextPrompt, e.target))
        val nextEntry = checkNotNull(vm.questionsFeed.aggregator.entry(e.key))
        assertNotNull("a new prompt on the same pane is eligible again", vm.timedDefaultRemainingMs(nextEntry))
    }

    @Test fun timedDefaultVetoAndAttemptSurviveHighlightMoveAndResetWhenIdenticalQuestionReturns() = fixture("claude", longReversible()) {
        val e = readEntry()
        vm.changeTimedDefaultEnabled(true)
        vm.changeTimedDefaultMinutes(1)
        val prompt = checkNotNull(e.prompt)
        val movedPrompt = prompt.copy(selected = if (prompt.selected == "1") "2" else "1")

        // 1. Highlight-only refresh after veto must keep the veto active and suppress the tick.
        vm.vetoTimedDefault(e.key)
        assertNull("vetoed card hides countdown", vm.timedDefaultRemainingMs(e))
        vm.questionsFeed.aggregator.applyRead(e.source, QuestionRead(movedPrompt, e.target))
        vm.questionsFeed.aggregator.backdateForTest(e.key, System.currentTimeMillis() - 60_000)
        runBlocking { vm.questionsFeed.refreshNow() }
        val afterMove = checkNotNull(vm.questionsFeed.aggregator.entry(e.key))
        assertNull("highlight move must not clear Keep waiting", vm.timedDefaultRemainingMs(afterMove))
        sent.clear()
        vm.checkTimedDefaults()
        settle()
        assertTrue("vetoed card must not fire after highlight move: sent=$sent", sent.isEmpty())

        // 2. Remove and recreate the exact same question in the same pane: must get a fresh countdown.
        vm.questionsFeed.aggregator.update(emptyList())
        vm.questionsFeed.aggregator.prune(System.currentTimeMillis() + 60_000)
        vm.questionsFeed.aggregator.update(listOf(e.source))
        vm.questionsFeed.aggregator.applyRead(e.source, QuestionRead(prompt, e.target))
        val recreated = checkNotNull(vm.questionsFeed.aggregator.entry(e.key))
        assertNotNull("recreated identical question must start a fresh countdown", vm.timedDefaultRemainingMs(recreated))

        // 3. Fire once on the recreated instance, then move highlight: must not fire a second time.
        vm.questionsFeed.aggregator.backdateForTest(e.key, System.currentTimeMillis() - 60_000)
        runBlocking { vm.questionsFeed.refreshNow() }
        sent.clear()
        vm.checkTimedDefaults()
        settle()
        assertFalse("recreated due card answers once", sent.isEmpty())
        vm.questionsFeed.aggregator.applyRead(e.source, QuestionRead(movedPrompt, e.target))
        vm.questionsFeed.aggregator.backdateForTest(e.key, System.currentTimeMillis() - 60_000)
        runBlocking { vm.questionsFeed.refreshNow() }
        sent.clear()
        vm.checkTimedDefaults()
        settle()
        assertTrue("highlight move after attempt must not fire a second time: sent=$sent", sent.isEmpty())
    }

    @Test fun timedDefaultVetoAndAttemptSurviveHideShowWithTickReorderedPanesAndResetOnChangedPrompt() = fixture("claude", longReversible()) {
        val e = readEntry()
        vm.changeTimedDefaultEnabled(true)
        vm.changeTimedDefaultMinutes(1)
        vm.vetoTimedDefault(e.key)
        assertNull("vetoed card hides countdown", vm.timedDefaultRemainingMs(e))

        // 1. Leave Questions, let a foreground 15 s tick run while hidden, then reopen with the same question.
        vm.questionsHidden()
        vm.checkTimedDefaults()
        settle()
        runBlocking { vm.questionsFeed.refreshNow() }
        val afterHideWithTick = checkNotNull(vm.questionsFeed.aggregator.entry(e.key))
        assertEquals("same unresolved question keeps its generation across hide/show + tick", e.generation, afterHideWithTick.generation)
        assertNull("Keep waiting survives hide/show with intervening tick", vm.timedDefaultRemainingMs(afterHideWithTick))
        vm.questionsFeed.aggregator.backdateForTest(e.key, System.currentTimeMillis() - 60_000)
        runBlocking { vm.questionsFeed.refreshNow() }
        sent.clear()
        vm.checkTimedDefaults()
        settle()
        assertTrue("vetoed card must not fire after hide/show + tick: sent=$sent", sent.isEmpty())

        // 2. Leave Questions without an intervening tick, then return with another pane listed before p1.
        vm.questionsHidden()
        val paneB = Pane("p2", "tab2", "w1", agent, Status.NEEDS_YOU, "", "/fixture", tabLabel = "other", scrollOffset = 0, terminalId = "t2")
        val paneA = Pane("p1", "tab", "w1", agent, Status.NEEDS_YOU, "", "/fixture", tabLabel = agent, scrollOffset = 0, terminalId = terminal)
        state("panes", listOf(paneB, paneA))
        runBlocking { vm.questionsFeed.refreshNow() }
        val afterReorder = checkNotNull(vm.questionsFeed.aggregator.entry(e.key))
        assertEquals("reordering panes across hide/show preserves p1 generation", e.generation, afterReorder.generation)
        assertNull("Keep waiting survives hide/show when another pane is listed first", vm.timedDefaultRemainingMs(afterReorder))
        vm.questionsFeed.aggregator.backdateForTest(e.key, System.currentTimeMillis() - 60_000)
        runBlocking { vm.questionsFeed.refreshNow() }
        sent.clear()
        vm.checkTimedDefaults()
        settle()
        assertTrue("vetoed card must not fire after reordered return: sent=$sent", sent.isEmpty())

        // 3. Leave Questions and return to a different question in the same pane: must NOT inherit the old veto.
        vm.questionsHidden()
        state("panes", listOf(paneA))
        frame = longReversible().replace(
            "Which documentation approach should the fictional project use?",
            "Which testing approach should the fictional project use?",
        )
        runBlocking { vm.questionsFeed.refreshNow() }
        val changed = checkNotNull(vm.questionsFeed.aggregator.entry(e.key))
        assertTrue("a different question on return gets a new generation", changed.generation != e.generation)
        assertNotNull("a different question on return is not blocked by the old veto", vm.timedDefaultRemainingMs(changed))

        // 4. An attempted card also stays suppressed across hide/show + intervening tick when still unresolved.
        vm.questionsFeed.aggregator.backdateForTest(e.key, System.currentTimeMillis() - 60_000)
        runBlocking { vm.questionsFeed.refreshNow() }
        sent.clear()
        vm.checkTimedDefaults()
        settle()
        assertFalse("changed due card answers once", sent.isEmpty())
        vm.questionsHidden()
        vm.checkTimedDefaults()
        settle()
        runBlocking { vm.questionsFeed.refreshNow() }
        vm.questionsFeed.aggregator.backdateForTest(e.key, System.currentTimeMillis() - 60_000)
        runBlocking { vm.questionsFeed.refreshNow() }
        sent.clear()
        vm.checkTimedDefaults()
        settle()
        assertTrue("attempted card must not fire again after hide/show + tick: sent=$sent", sent.isEmpty())
    }

    @Test fun timedDefaultVetoAndAttemptSurviveInconclusiveReadBetweenHideShowCycles() = fixture("claude", longReversible()) {
        val e = readEntry()
        vm.changeTimedDefaultEnabled(true)
        vm.changeTimedDefaultMinutes(1)
        vm.vetoTimedDefault(e.key)
        assertNull("vetoed card hides countdown", vm.timedDefaultRemainingMs(e))

        // 1. Veto -> hide -> reopen with unreadable (scrolled-back) pane -> UNREAD -> hide -> reopen readable.
        vm.questionsHidden()
        scrolled = 5
        runBlocking { vm.questionsFeed.refreshNow() }
        assertEquals(EntryState.UNREAD, vm.questionsFeed.aggregator.entry(e.key)?.state)
        vm.questionsHidden()
        scrolled = 0
        runBlocking { vm.questionsFeed.refreshNow() }
        val afterUnreadable = checkNotNull(vm.questionsFeed.aggregator.entry(e.key))
        assertEquals("vetoed question keeps generation across unreadable hide/show", e.generation, afterUnreadable.generation)
        assertNull("Keep waiting survives unreadable read between hide/show cycles", vm.timedDefaultRemainingMs(afterUnreadable))
        vm.questionsFeed.aggregator.backdateForTest(e.key, System.currentTimeMillis() - 60_000)
        runBlocking { vm.questionsFeed.refreshNow() }
        sent.clear()
        vm.checkTimedDefaults()
        settle()
        assertTrue("vetoed card must not fire after unreadable hide/show: sent=$sent", sent.isEmpty())

        // 2. New question fires once -> hide -> reopen with failed read (null) -> UNREAD -> hide -> reopen readable.
        frame = longReversible().replace(
            "Which documentation approach should the fictional project use?",
            "Which release approach should the fictional project use?",
        )
        vm.questionsFeed.reread(e.key)
        runBlocking { vm.questionsFeed.refreshNow() }
        val fresh = checkNotNull(vm.questionsFeed.aggregator.entry(e.key))
        assertTrue("changed question gets fresh generation", fresh.generation != e.generation)
        vm.questionsFeed.aggregator.backdateForTest(e.key, System.currentTimeMillis() - 60_000)
        runBlocking { vm.questionsFeed.refreshNow() }
        sent.clear()
        vm.checkTimedDefaults()
        settle()
        assertFalse("fresh due card answers once", sent.isEmpty())

        vm.questionsHidden()
        vm.questionsFeed.aggregator.update(listOf(fresh.source))
        vm.questionsFeed.aggregator.applyRead(fresh.source, null)
        assertEquals(EntryState.UNREAD, vm.questionsFeed.aggregator.entry(e.key)?.state)
        vm.questionsHidden()
        runBlocking { vm.questionsFeed.refreshNow() }
        val afterFailed = checkNotNull(vm.questionsFeed.aggregator.entry(e.key))
        assertEquals("attempted question keeps generation across failed-read hide/show", fresh.generation, afterFailed.generation)
        vm.questionsFeed.aggregator.backdateForTest(e.key, System.currentTimeMillis() - 60_000)
        runBlocking { vm.questionsFeed.refreshNow() }
        sent.clear()
        vm.checkTimedDefaults()
        settle()
        assertTrue("attempted card must not fire again after failed-read hide/show: sent=$sent", sent.isEmpty())
    }

    @Test fun timedDefaultCoexistsWithMergedPolicyProposer() = fixture("claude", longReversible()) {
        val e = readEntry()
        vm.changeTimedDefaultEnabled(true)
        vm.changeTimedDefaultMinutes(1)
        assertNotNull("policy proposer is wired for the connected server", vm.policyProposerFor(e.source.serverId))
        assertNotNull("timed default countdown stays active alongside policy proposer wiring", vm.timedDefaultRemainingMs(e))
    }

    @Test fun takeAllRecommendedAnswersTheRecommendedChoiceAndSkipsAChangedCard() = fixture("claude", longRecommended()) {
        val e = readEntry()
        vm.takeAllRecommended(listOf(e))
        settle()
        assertFalse("the recommended choice was sent", sent.isEmpty())
        // Change the card after the entry was read: the stale entry is skipped.
        sent.clear()
        frame = longRecommended().replace("Approve both (Recommended)", "Approve both + cache copy (Recommended)")
        vm.questionsFeed.reread(e.key)
        runBlocking { vm.questionsFeed.refreshNow() }
        val changed = vm.questionsFeed.entries.single()
        assertTrue("the card changed", e.prompt != changed.prompt)
        vm.takeAllRecommended(listOf(e))
        settle()
        assertTrue("a changed card is skipped", sent.isEmpty())
    }

    /**
     * Cheap review M1: takeAllRecommended must run entries strictly one at a time and pause while
     * an approve-all confirmation dialog is pending, so a later entry neither runs concurrently nor
     * overwrites approveAllPending before the user responds. Against the pre-fix synchronous loop
     * (315e992f2ed5), calling takeAllRecommended(listOf(first, second)) dispatches `second` in the
     * same turn while `first`'s approveAllPending is open, failing the `sent.isEmpty()` check below.
     */
    @Test fun takeAllRecommendedPausesForApproveAllConfirmationBeforeAdvancingToNextEntry() = fixture("claude", longRecommended()) {
        val normal = readEntry()
        val approveAllChoice = com.billmongan.herdrdroid.herdr.Choice("Yes, allow all edits during this session (Recommended)", "1", false)
        val approveAllPrompt = com.billmongan.herdrdroid.herdr.Prompt("Allow edits?", listOf(approveAllChoice, com.billmongan.herdrdroid.herdr.Choice("No", "2", false)), selected = "1")
        assertNotNull(com.billmongan.herdrdroid.herdr.approveAllAsk(approveAllPrompt, approveAllChoice))
        val approveAllSource = normal.source.copy(pane = normal.source.pane.copy(id = "p0", tabId = "t0", tabLabel = "p0"))
        val approveAllTarget = (normal.target as AppViewModel.CardTarget).copy(pane = approveAllSource.pane)
        vm.questionsFeed.aggregator.update(listOf(approveAllSource, normal.source))
        vm.questionsFeed.aggregator.applyRead(approveAllSource, com.billmongan.herdrdroid.questions.QuestionRead(approveAllPrompt, approveAllTarget))
        val first = checkNotNull(vm.questionsFeed.aggregator.entry(approveAllSource.key))
        assertEquals(EntryState.READY, first.state)
        val second = checkNotNull(vm.questionsFeed.aggregator.entry(normal.source.key))

        sent.clear()
        vm.takeAllRecommended(listOf(first, second))
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull("first entry must open approveAllPending", vm.approveAllPending)
        assertEquals(approveAllChoice.label, vm.approveAllPending?.choice?.label)
        assertTrue("second entry must wait until approveAllPending is resolved: sent=$sent", sent.isEmpty())

        vm.cancelApproveAll()
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && sent.isEmpty()) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(25))
            Thread.sleep(5)
        }
        assertFalse("second entry runs once approveAllPending clears", sent.isEmpty())
    }

    /**
     * Two sequential approve-all entries must each present their own confirmation in order without
     * the second overwriting the first's [AppViewModel.approveAllPending].
     */
    @Test fun takeAllRecommendedPreservesTwoSequentialApproveAllConfirmations() = fixture("claude", longRecommended()) {
        val normal = readEntry()
        val c1 = com.billmongan.herdrdroid.herdr.Choice("Yes, allow all edits during this session (Recommended)", "1", false)
        val c2 = com.billmongan.herdrdroid.herdr.Choice("Yes, always allow this command (Recommended)", "1", false)
        val p1 = com.billmongan.herdrdroid.herdr.Prompt("Allow edits?", listOf(c1, com.billmongan.herdrdroid.herdr.Choice("No", "2", false)), selected = "1")
        val p2 = com.billmongan.herdrdroid.herdr.Prompt("Allow command?", listOf(c2, com.billmongan.herdrdroid.herdr.Choice("No", "2", false)), selected = "1")
        assertNotNull(com.billmongan.herdrdroid.herdr.approveAllAsk(p1, c1))
        assertNotNull(com.billmongan.herdrdroid.herdr.approveAllAsk(p2, c2))
        val s1 = normal.source.copy(pane = normal.source.pane.copy(id = "p0a", tabId = "t0a", tabLabel = "p0a"))
        val s2 = normal.source.copy(pane = normal.source.pane.copy(id = "p0b", tabId = "t0b", tabLabel = "p0b"))
        val t1 = (normal.target as AppViewModel.CardTarget).copy(pane = s1.pane)
        val t2 = (normal.target as AppViewModel.CardTarget).copy(pane = s2.pane)
        vm.questionsFeed.aggregator.update(listOf(s1, s2, normal.source))
        vm.questionsFeed.aggregator.applyRead(s1, com.billmongan.herdrdroid.questions.QuestionRead(p1, t1))
        vm.questionsFeed.aggregator.applyRead(s2, com.billmongan.herdrdroid.questions.QuestionRead(p2, t2))
        val e1 = checkNotNull(vm.questionsFeed.aggregator.entry(s1.key))
        val e2 = checkNotNull(vm.questionsFeed.aggregator.entry(s2.key))

        vm.takeAllRecommended(listOf(e1, e2))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("first confirmation must not be overwritten by second", c1.label, vm.approveAllPending?.choice?.label)

        vm.cancelApproveAll()
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && vm.approveAllPending?.choice?.label != c2.label) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(25))
            Thread.sleep(5)
        }
        assertEquals("second confirmation must open after first is resolved", c2.label, vm.approveAllPending?.choice?.label)
        vm.cancelApproveAll()
    }

    private fun claudeExit(): String = checkNotNull(javaClass.getResource(
        "/screens/claude/captured-exit-dialog/screen.txt"
    )).readText()

    private fun claudePicker(): String = checkNotNull(javaClass.getResource(
        "/screens/claude/captured-2.1.332-model-picker/screen.ansi"
    )).readText()

    private fun longRecommended(): String = checkNotNull(javaClass.getResource(
        "/screens/claude/captured-2.1.332-single-longq/longq-60.visible.txt"
    )).readText()

    private fun longReversible(): String = checkNotNull(javaClass.getResource(
        "/screens/claude/captured-2.1.332-single-long-question/screen.txt"
    )).readText()

    private fun grokCapture(name: String): String = checkNotNull(javaClass.getResource("/captures/grok-4.7-2213/$name")).readText()

    /** 2.2.13 (the user: "won't render in herdrdroid"): the two real Grok 4.7 boxes listed in Questions, confirmed by two reads. */
    @Test fun grokPermissionRuleBoxIsAReadyQuestionAndAnswersWithEnter() = fixture("grok", grokCapture("grok-prompt-permission-rule.txt")) {
        val e = readEntry()
        assertEquals(EntryState.READY, e.state)
        assertTrue("two reads confirmed it", visibleReads >= 2)
        val prompt = checkNotNull(e.prompt)
        assertTrue(prompt.choices.any { it.label == "Yes, proceed" } && prompt.choices.any { it.label.startsWith("No, reject") })
        // 2.2.15: the agent closes its dialog on the answer (an unchanged dialog would get one more Enter).
        afterSend = "Done."
        answer(e)
        assertEquals(listOf("enter"), sent)
        assertEquals(1, cardChecks)
    }

    @Test fun grokAutoReviewBoxIsAReadyQuestionWithItsCommandClipped() = fixture("grok", grokCapture("grok-prompt-auto-review.txt")) {
        val e = readEntry()
        assertEquals(EntryState.READY, e.state)
        assertTrue("two reads confirmed it", visibleReads >= 2)
        val prompt = checkNotNull(e.prompt)
        assertTrue(prompt.clipped)
        assertTrue(prompt.choices.any { it.label == "Yes, proceed" })
    }

    @Test fun anEntryNeedsTheQuestionsViewOpen() = fixture {
        vm.screen = Screen.Home
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(vm.questionsCardTarget("p1"))
        vm.screen = Screen.Questions
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(vm.questionsCardTarget("p1"))
    }

    @Test fun leavingQuestionsDiscardsPendingStandingApproval() = fixture("grok", checkNotNull(javaClass.getResource(
        "/screens/grok/derived-2.2.8-corpus/001-grok-live-approval-status-above.txt"
    )).readText()) {
        val entry = readEntry()
        val prompt = checkNotNull(entry.prompt)
        val choice = prompt.choices.single { it.label.contains("always-approve mode") }
        vm.answerChoice("p1", prompt, choice, target = entry.target as AppViewModel.CardTarget)
        assertNotNull(vm.approveAllPending)
        assertTrue(sent.isEmpty())
        vm.screen = Screen.Home
        assertNull(vm.approveAllPending)
        vm.confirmApproveAll()
        settle()
        assertTrue(sent.isEmpty())
    }

    @Test fun aDialogClosedBetweenTheListAndTheTapSendsNothing() = fixture {
        val e = readEntry()
        frame = "Ran the command.\n› "
        answer(e)
        assertTrue(sent.isEmpty())
        assertEquals(0, cardChecks)
        // 2.2.8 (Grok lane): never "the question changed": the card shows what is on screen now.
        assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
    }

    @Test fun aScreenChangedAfterTheLastReadIsRefusedOnTheComputer() = fixture {
        val e = readEntry()
        beforeCheck = { frame = command("other") }
        answer(e)
        assertTrue(sent.isEmpty())
        assertEquals(1, cardChecks)
        assertEquals(1, cardChecksRefused)
        assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
    }

    @Test fun anOccupantChangeAfterTheListSendsNothing() = fixture {
        val e = readEntry()
        terminal = "t2"
        status(Status.NEEDS_YOU)
        val gets = paneGets
        answer(e)
        assertTrue(sent.isEmpty())
        assertEquals("never sent to the computer", 0, cardChecks)
        assertEquals("no retry: not even a fresh read", gets, paneGets)
        assertFalse("a routine refresh stays in the card", vm.notice == CARD_UPDATED_NOTE)
        assertEquals("the entry says why", "Not sent. Another agent or session is in this pane now.",
            vm.questionsFeed.entries.single().note)
        // And the list starts that pane again rather than keep the old buttons.
        runBlocking { vm.questionsFeed.refreshNow() }
        val again = vm.questionsFeed.entries.single()
        assertEquals("t2", again.source.pane.terminalId)
        assertEquals(EntryState.READY, again.state)
    }

    /** 2.2.8 (Codex's re-review 6): the check passed, then the keys failed: maybe sent, on the entry, never resent. */
    @Test fun aCardAnswerFailingAfterTheCheckIsShownAsMaybeSentAndNeverSentAgain() = fixture {
        val e = readEntry()
        failAfterSend = true
        answer(e)
        assertEquals("typed once", listOf("y"), sent)
        assertEquals("the check passed first", 1, cardChecks)
        assertEquals(CARD_MAY_HAVE_SENT, vm.questionsFeed.entries.single().note)
        assertEquals(CARD_MAY_HAVE_SENT, vm.notice)
        // No retry by itself, and a second tap on the same question right away isn't sent twice.
        failAfterSend = false
        drainUntil { !vm.answerInFlight("p1") }
        answer(e)
        assertEquals(listOf("y"), sent)
    }

    @Test fun anEntryGoesStaleOnceTheViewIsLeft() = fixture {
        val e = readEntry()
        vm.screen = Screen.Agent("p1")
        shadowOf(Looper.getMainLooper()).idle()
        vm.screen = Screen.Questions
        shadowOf(Looper.getMainLooper()).idle()
        answer(e)
        assertTrue("a new visit: the old target isn't current", sent.isEmpty())
    }

    @Test fun theEntryShowsAnsweredOnceThePaneMovesOnAndTheBadgeFollows() = fixture {
        val e = readEntry()
        assertEquals(1, vm.openQuestionCount())
        afterSend = "Running npm test…"
        answer(e)
        assertEquals(listOf("y"), sent)
        status(Status.WORKING)
        runBlocking { vm.questionsFeed.refreshNow() }
        assertEquals(EntryState.ANSWERED, vm.questionsFeed.entries.single().state)
        assertEquals(0, vm.openQuestionCount())
    }

    @Test fun aProbeTabIsExcludedByLabelAndInvalidatesAnExistingQuestion() = fixture {
        val e = readEntry()
        assertEquals(1, vm.openQuestionCount())
        status(Status.NEEDS_YOU, "probe-question")
        assertTrue(vm.pane("p1")!!.isProbe)
        assertTrue(vm.visibleQuestions().isEmpty())
        assertEquals(0, vm.openQuestionCount())
        assertNull(vm.questionsCardTarget("p1"))
        answer(e)
        assertTrue(sent.isEmpty())

        val reads = visibleReads
        runBlocking { vm.questionsFeed.refreshNow() }
        assertEquals(reads, visibleReads)

        status(Status.NEEDS_YOU, "work-probe-question")
        assertTrue(!vm.pane("p1")!!.isProbe)
        assertEquals(1, vm.openQuestionCount())
        assertNotNull(vm.questionsCardTarget("p1"))
    }

    @Test fun noPanesNeedingYouIsAnEmptyListAndNoBadge() = fixture {
        status(Status.IDLE)
        runBlocking { vm.questionsFeed.refreshNow() }
        assertTrue(vm.questionsFeed.entries.isEmpty())
        assertEquals(0, vm.openQuestionCount())
    }

    @Test fun anEntryGoesStaleAfterQuestionsToHomeToQuestions() = fixture {
        val e = readEntry()
        vm.screen = Screen.Home
        shadowOf(Looper.getMainLooper()).idle()
        vm.screen = Screen.Questions
        shadowOf(Looper.getMainLooper()).idle()
        answer(e)
        assertTrue("a new visit of the view: the old target isn't current", sent.isEmpty())
        assertEquals(0, cardChecks)
    }

    @Test fun hidingTheViewForgetsItsEntriesAndMakesTheirTargetsStale() = fixture {
        val e = readEntry()
        vm.questionsHidden()
        assertTrue(vm.questionsFeed.entries.isEmpty())
        answer(e)
        assertTrue(sent.isEmpty())
    }

    @Test fun aSentAnswerLeavesNoNoteOnTheEntry() = fixture {
        val e = readEntry()
        // 2.2.15: the agent closes its dialog on the answer (an unchanged dialog would get one more Enter).
        afterSend = "Done."
        answer(e)
        assertEquals(listOf("y"), sent)
        assertNull(note())
        assertTrue(vm.notice.orEmpty().startsWith("Sent"))
    }

    @Test fun onlyARefusalBeforeSendingIsRestatedAsAnOccupantChange() = fixture {
        val e = readEntry()
        val t = e.target as AppViewModel.CardTarget
        terminal = "t2"
        status(Status.NEEDS_YOU)
        assertEquals(OCCUPANT_REFUSAL, vm.questionsRefusal(t, "Not sent. Refresh the question or open the terminal to answer."))
        assertEquals("a maybe-sent answer is never turned into not sent", CARD_MAY_HAVE_SENT, vm.questionsRefusal(t, CARD_MAY_HAVE_SENT))
        val unsure = "Could not confirm delivery. Refresh the question before trying again."
        assertEquals(unsure, vm.questionsRefusal(t, unsure))
    }

    @Test fun everyRefusalBranchReachesTheEntry() = fixture {
        val e = readEntry()
        val p = e.prompt!!
        val notes = mutableListOf<String>()
        // Oh My Pi's Submit and Grok's privacy choice, with no target to answer through.
        vm.answerChoice("p1", p, com.billmongan.herdrdroid.herdr.Choice("Submit", com.billmongan.herdrdroid.herdr.OmpAsk.SUBMIT, false), target = null, feedback = { notes += it })
        vm.answerChoice("p1", p, com.billmongan.herdrdroid.herdr.Choice("Opt in", com.billmongan.herdrdroid.herdr.GROK_PRIVACY_IN, false), target = null, feedback = { notes += it })
        // The target is another pane's.
        vm.answerChoice("p2", p, p.choices.first(), target = e.target as AppViewModel.CardTarget, feedback = { notes += it })
        settle()
        assertEquals(listOf("The current answer field could not be verified. Wait for the card to refresh and try again.",
            "The current answer field could not be verified. Wait for the card to refresh and try again.",
            "Not sent. The question belongs to another pane."), notes)
        // No server open.
        state("current", null)
        vm.answerChoice("p1", p, p.choices.first(), target = e.target as AppViewModel.CardTarget, feedback = feedbackFor(e))
        settle()
        assertEquals("Not sent. No server is open.", note())
        assertTrue(sent.isEmpty())
    }

    @Test fun aKeyAndATypedAnswerGoThroughTheCardsCheck() = fixture {
        val e = readEntry()
        val t = e.target as AppViewModel.CardTarget
        vm.answerCardKey(t, e.prompt!!, "esc", "Pressed Esc", feedback = feedbackFor(e))
        settle()
        assertEquals(listOf("esc"), sent)
        assertEquals(1, cardChecks)
        // 2.2.17 safe-answers: unbound typed text on this Codex approval is refused, never
        // sent into the dialog; answers go as the tapped option's keys only.
        var delivered = false
        vm.answerTyped(t, e.prompt!!, null, "use the other flag", feedback = feedbackFor(e)) { delivered = true }
        settle()
        assertFalse(delivered)
        assertEquals(listOf("esc"), sent)
        assertEquals("Not sent. This question has options: tap one instead.", note())
    }

    @Test fun aWatchedServersEntryAndTheSamePaneIdOnAnotherServerHaveNoTarget() = fixture {
        val e = readEntry()
        val elsewhere = e.source.copy(serverId = "other", serverLabel = "Other", current = false)
        assertNull(vm.questionTargetFor(elsewhere))
        assertNull("listed as current but not the open server", vm.questionTargetFor(elsewhere.copy(current = true)))
        // The open server switches to another one with a pane of the same id: the old target answers nothing.
        state("current", Server(id = "fixture-q2", name = "FixtureQ2", host = "127.0.0.2", port = 1, user = "fixq", herdrPath = "/fixture/herdr"))
        answer(e)
        assertTrue(sent.isEmpty())
    }

    @Test fun aScrolledBackPaneSaysWhyAndIsNotReadEveryRound() = fixture {
        scrolled = 4
        runBlocking { vm.questionsFeed.refreshNow() }
        val e = vm.questionsFeed.entries.single()
        assertEquals(EntryState.UNREAD, e.state)
        assertTrue(e.note.orEmpty(), e.note.orEmpty().contains("scrolled back"))
        assertNull(e.target)
        val gets = paneGets
        runBlocking { vm.questionsFeed.refreshNow() }
        assertEquals("not read again before the wait", gets, paneGets)
    }

    @Test fun anOhMyPiApprovalWhileHerdrSaysWorkingIsListedAndAnswered() = fixture("omp", ompBox) {
        status(Status.WORKING)
        assertEquals(0, vm.openQuestionCount())
        runBlocking { vm.questionsFeed.refreshNow() }
        val e = vm.questionsFeed.entries.single()
        assertEquals(EntryState.READY, e.state)
        assertEquals(1, vm.openQuestionCount())
        val deny = e.prompt!!.choices.indexOfFirst { it.label == "Deny" }
        vm.answerChoice("p1", e.prompt!!, e.prompt!!.choices[deny], target = e.target as AppViewModel.CardTarget, feedback = feedbackFor(e))
        settle()
        assertEquals(listOf("down down enter"), sent)
    }

    @Test fun aWorkingOhMyPiPaneWithNoApprovalIsNotListed() = fixture("omp", "Thinking about the build…") {
        status(Status.WORKING)
        runBlocking { vm.questionsFeed.refreshNow() }
        assertTrue(vm.questionsFeed.entries.isEmpty())
        assertEquals(0, vm.openQuestionCount())
    }

    @Test fun aDialogThatKeepsChangingSaysSoWithOpenPane() = fixture {
        var n = 0
        onVisible = { frame = command("step-${n++}") }
        runBlocking { vm.questionsFeed.refreshNow() }
        val e = vm.questionsFeed.entries.single()
        assertEquals(EntryState.UNREAD, e.state)
        assertEquals(com.billmongan.herdrdroid.questions.QuestionsAggregator.KEPT_CHANGING_NOTE, e.note)
        assertNull(e.target)
    }

    @Test fun aHerdrCoreServerSaysWhyWithoutReadingThePane() = fixture(backend = Backend.CORE) {
        runBlocking { vm.questionsFeed.refreshNow() }
        val e = vm.questionsFeed.entries.single()
        assertEquals(EntryState.UNREAD, e.state)
        assertTrue(e.note.orEmpty(), e.note.orEmpty().contains("can't show the pane's screen"))
        assertEquals(0, visibleReads)
    }

    @Test fun aPaneWithNoAgentIdentitySaysWhyWithoutReadingIt() = fixture {
        terminal = null
        status(Status.NEEDS_YOU)
        runBlocking { vm.questionsFeed.refreshNow() }
        val e = vm.questionsFeed.entries.single()
        assertEquals(EntryState.UNREAD, e.state)
        assertTrue(e.note.orEmpty(), e.note.orEmpty().contains("can't tell which agent"))
        assertEquals(0, visibleReads)
        assertEquals(0, paneGets)
    }

    /** Muse's quota warning shows its highlight only in colour: read with styles, the entry answers from it. */
    @Test fun aMuseQuotaWarningKeepsItsColourHighlight() = fixture("muse", museStyled(1)) {
        runBlocking { vm.questionsFeed.refreshNow() }
        val e = vm.questionsFeed.entries.single()
        assertEquals(EntryState.READY, e.state)
        val card = e.prompt!!
        assertTrue(card.museQuota)
        val both = card.choices.first { it.label.startsWith("Both") }
        vm.answerChoice("p1", card, both, target = e.target as AppViewModel.CardTarget, feedback = feedbackFor(e))
        settle()
        assertEquals("moved from the highlight the styled read showed", listOf("down down enter"), sent)
    }

    /** A Claude dialog taller than the screen: rebuilt whole from the history, as its card is. */
    @Test fun aTallClaudeDialogIsRebuiltWhole() = fixture("claude", tallScrolled) {
        recent = tallHistory
        runBlocking { vm.questionsFeed.refreshNow() }
        val e = vm.questionsFeed.entries.single()
        assertEquals(EntryState.READY, e.state)
        val card = e.prompt!!
        assertTrue("the whole dialog, not its visible tail", !card.topOffScreen)
        assertFalse(card.terminalReview)
        assertEquals(listOf("1", "2"), card.choices.map { it.keys })
        assertNotNull(e.target)
        val command = checkNotNull(card.shownParts().command).lines()
        assertEquals("cd /home/user/scratch && python3 - <<'EOF'", command.first())
        assertEquals("EOF", command.last())
    }

    private fun fixture(agent: String = "codex", frame: String = command("alpha"), backend: Backend = Backend.TUI, test: Fixture.() -> Unit) {
        val f = Fixture(agent, frame, backend)
        try {
            f.test()
        } finally {
            f.vm.questionsFeed.hide()
            f.vm.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private class Fixture(val agent: String, var frame: String, backend: Backend) : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "fixture-q", name = "FixtureQ", host = "127.0.0.1", port = 1, user = "fixq", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        var terminal: String? = "t1"
        /** The pane's recent history (`--source recent`), when it differs from the screen. */
        var recent: String? = null
        val sent = mutableListOf<String>()
        var afterSend: String? = null
        var failAfterSend = false
        var visibleReads = 0
        /** 2.2.19: how many of the next screen reads fail, and each screen read's time limit. */
        var failVisible = 0
        val visibleLimits = mutableListOf<Long>()
        var paneGets = 0
        /** Runs at each read of the screen, for a screen that changes between reads. */
        var onVisible: (() -> Unit)? = null
        var scrolled = 0
        var cardChecks = 0
        var cardChecksRefused = 0
        var beforeCheck: (() -> Unit)? = null
        private var statusNow = Status.NEEDS_YOU

        init {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, backend, null, this))
            state("current", server)
            status(Status.NEEDS_YOU)
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            vm.screen = Screen.Questions
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun status(status: Status, label: String = agent) {
            statusNow = status
            state("panes", listOf(Pane("p1", "tab", "w1", agent, status, "", "/fixture", tabLabel = label, scrollOffset = 0, terminalId = terminal)))
        }

        fun readEntry(): QuestionEntry {
            runBlocking { vm.questionsFeed.refreshNow() }
            val e = vm.questionsFeed.entries.single()
            assertEquals(EntryState.READY, e.state)
            val target = e.target as AppViewModel.CardTarget
            assertSame("the same target the card's own checks compare", vm.questionsCardTarget("p1")?.client, target.client)
            return e
        }

        fun note(): String? = vm.questionsFeed.entries.singleOrNull()?.note

        /** As the screen does: what went wrong is shown on the entry. */
        fun feedbackFor(e: QuestionEntry): (String) -> Unit {
            val t = e.target as? AppViewModel.CardTarget
            return { vm.questionsFeed.note(e.key, vm.questionsRefusal(t, it)) }
        }

        fun settle() { drainUntil { !vm.answerInFlight("p1") }; shadowOf(Looper.getMainLooper()).idle() }

        fun answer(e: QuestionEntry, choiceIndex: Int = 0) {
            val p = e.prompt!!
            val t = e.target as AppViewModel.CardTarget
            // As the screen does: what went wrong is shown on the entry.
            vm.answerChoice("p1", p, p.choices[choiceIndex], target = t, feedback = { vm.questionsFeed.note(e.key, vm.questionsRefusal(t, it)) })
            drainUntil { !vm.answerInFlight("p1") }
            shadowOf(Looper.getMainLooper()).idle()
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

        override suspend fun bulk(command: String): ExecResult =
            if ("@@herdrdroid@@p1" in command) ok("@@herdrdroid@@p1\n" + (recent ?: frame))
            else ok("""{"result":{"panes":[$pane]}}
                |@@herdrdroid-tabs@@
                |{"result":{"tabs":[]}}
            """.trimMargin())

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (expectedConnection != null) assertSame(connection, expectedConnection)
            Regex("""(?s)'p1' '([0-9a-f]{64})' '((?:r:[0-9]+:[0-9]+:)?[0-9a-f]{64})'.*\) && (.*)$""").find(command)?.takeIf { "herdrdroid-check" in command }?.let { m ->
                cardChecks++
                beforeCheck?.invoke()
                // 2.2.8 (with the Grok lane): the guard's dialog rows (or the whole screen), as the checks on the computer compare them.
                val occupantNow = com.billmongan.herdrdroid.herdr.cardOccupantDigest(org.json.JSONObject(pane))
                if (occupantNow != m.groupValues[1] || !com.billmongan.herdrdroid.herdr.cardGuardScreenMatches(frame, m.groupValues[2], agent)) {
                    cardChecksRefused++
                    return ExecResult(com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT, com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK + "\n", "")
                }
                // The rest runs as the computer would: the passed line, then the keys, stopping at a failure.
                var out = ""
                var last = ok("")
                for (part in m.groupValues[3].split(" && ")) {
                    last = if (part.startsWith("echo ")) ok(part.removePrefix("echo ") + "\n") else immediate(part, timeoutSeconds, expectedConnection)
                    out += last.out
                    if (last.exit != 0) break
                }
                return last.copy(out = out)
            }
            return when {
                command.endsWith("'pane' 'get' 'p1'") -> { paneGets++; ok("""{"result":{"pane":$pane}}""") }
                command.contains("'pane' 'read' 'p1' '--source' 'recent'") -> ok(recent ?: frame)
                command.contains("'pane' 'read' 'p1' '--source' 'visible'") -> {
                    visibleReads++; visibleLimits += timeoutSeconds; onVisible?.invoke()
                    if (failVisible > 0) { failVisible--; ExecResult(1, "", "fixture: read lost") } else ok(frame)
                }
                command.contains("'pane' 'send-keys' 'p1' ") -> {
                    sent += command.substringAfter("'p1' ").replace("'", "")
                    afterSend?.let { frame = it }
                    if (failAfterSend) ExecResult(1, "", "fixture lost acknowledgement") else ok("")
                }
                command.contains("'pane' 'send-text' 'p1' ") -> { sent += "text:" + command.substringAfter("'p1' ").removeSurrounding("'"); ok("") }
                else -> ok("")
            }
        }

        private val pane get() = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"$agent","agent_status":"${when (statusNow) {
            Status.IDLE -> "idle"; Status.DONE -> "done"; Status.WORKING -> "working"; else -> "blocked"
        }}","cwd":"/fixture","terminal_id":${terminal?.let { "\"$it\"" } ?: "null"},"scroll":{"offset_from_bottom":$scrolled}}"""
        private fun ok(out: String) = ExecResult(0, out, "")
        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
    }

    private companion object {
        val kiroApproval = checkNotNull(QuestionsViewVm228Test::class.java.getResource(
            "/screens/kiro/derived-1.4.9/0901-default-page-label-set.txt"
        )).readText()
        val agyApproval = checkNotNull(QuestionsViewVm228Test::class.java.getResource(
            "/screens/agy/derived-2.2.8-subagent-approval/approval.txt"
        )).readText()
        val museQuota = checkNotNull(QuestionsViewVm228Test::class.java.getResource("/screens/muse/derived-2.1.0/quota-fast-full.txt")).readText()

        /** The warning read with styles: option [hi] bold and blue, the others plain (as SuccessiveCardAnswerTest draws it). */
        fun museStyled(hi: Int?): String {
            var n = 0
            return museQuota.lines().joinToString("\n") { row ->
                if (com.billmongan.herdrdroid.herdr.MUSE_QUOTA_TITLES.any { row.trimStart().startsWith(it) } && row.startsWith("  ") && !row.startsWith("    ")) {
                    n++
                    if (n == hi) "  \u001B[1;38;2;120;170;255m${row.trimStart()}\u001B[0m" else "  \u001B[38;2;230;230;230m${row.trimStart()}\u001B[0m"
                } else row
            }
        }

        // The tall Claude permission dialog of TallDialog227Test: its top scrolled off, its history whole.
        val tallScrolled = checkNotNull(QuestionsViewVm228Test::class.java.getResource("/screens/claude/derived-2.1.330-tall/scrolled-ask.txt")).readText()
        val tallHistory: String = run {
            val dashed = tallScrolled.lines().first { it.startsWith("╌") }
            val rule = "─".repeat(dashed.trimEnd().length)
            val hidden = listOf(" │ cd /home/user/scratch && python3 - <<'EOF'", " │ # capture test for a tall permission prompt") +
                (1..45).map { " │ # filler row $it" }
            (listOf("● I'll run the probe now.", "", rule, " Bash command · from the general-purpose agent",
                " Print canned probe text for prompt capture test", dashed) + hidden + tallScrolled.trimEnd('\n').lines()).joinToString("\n")
        }

        val ompBox = checkNotNull(QuestionsViewVm228Test::class.java.getResource("/screens/omp/synthetic-2.2.8-approval/approval-three.ansi")).readText()
        fun command(arg: String) = """
            Would you like to run the following command?
            ${'$'} echo $arg
            › 1. Yes, proceed (y)
              2. No, and tell Codex what to do differently (esc)
            Press enter to confirm or esc to cancel
        """.trimIndent()
    }
}
