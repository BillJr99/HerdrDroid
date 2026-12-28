package com.billmongan.herdrdroid

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import android.os.Looper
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
 * 2.2.20, review of d32809ed4. M1: the "typed as plain text" verdict is read with the draft, never reused for a draft
 * whose plain text is the same but whose styles are not. M3: Force send on Oh My Pi or Copilot presses Ctrl+U first,
 * which would delete a folded paste, so it asks first and says so.
 */
@RunWith(AndroidJUnit4::class)
class PasteLabelVm2220Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val e = "\u001B"
    private val rule = "─".repeat(40)
    private val label = "[Pasted Content 1341 chars]"
    private val plainStyle = "$e[0m$e[38;2;204;211;219m$label$e[0m"
    private val realStyle = "$e[0m$e[1m$e[38;2;138;144;152m$label$e[0m"
    private fun muse(styled: String) = listOf("● done", "", rule, "$e[0m$e[38;2;90;160;255m❯ $e[0m$styled", rule, "  muse-spark-1.3 · medium").joinToString("\n")
    private val museFrame = muse(label)

    @Suppress("UNCHECKED_CAST")
    private fun SuccessiveCardAnswerTest.Fixture.setState(name: String, value: Any?) {
        val field = AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (field.get(vm) as androidx.compose.runtime.MutableState<Any?>).value = value
    }

    /** Let queued work run for a moment, without waiting for a result that must not come. */
    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(600))

    private fun withFixture(agent: String, frame: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try { f.test() } finally { f.vm.clearForTest() }
    }

    @Test fun aTypedLabelThenARealPasteWithTheSameWordsNeverKeepsTheLiteralVerdict() = withFixture("muse", museFrame) {
        status(Status.IDLE)
        ansiOverride = muse(plainStyle)
        readSelectedPane()
        assertEquals(label, vm.paneDraft?.text)
        assertTrue("typed words are named as typed", vm.paneDraft?.literalLabel == true)
        ansiOverride = muse(realStyle)
        readSelectedPane()
        assertEquals(label, vm.paneDraft?.text)
        assertFalse("a real paste never inherits 'nothing pasted is behind them'", vm.paneDraft?.literalLabel == true)
    }

    private val ompLabel = "[Pasted text #1 +4 lines]"
    private fun omp(text: String?) = "Verifier fixed.\n π > ⬢ sample-model > 📁 demo ▶──────────────────\n" +
        (if (text == null) "╰─" + " ".repeat(40) + "shift+tab to change thinking effort" else "╰─ $text")

    @Test fun forceSendOverAFoldedPasteAsksFirstAndNamesTheLoss() = withFixture("omp", omp(ompLabel)) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        assertEquals(ompLabel, vm.paneDraft?.text)
        val p = AppViewModel.PendingSend(77L, "p1", "hello there", System.currentTimeMillis(), 0, serverId = "fixture")
            .copy(waiting = true, held = "typing", bound = null)
        setState("pendingSends", listOf(p))
        vm.forceSendPending(p.id)
        settle()
        assertTrue("nothing typed, no Ctrl+U: $sent", sent.isEmpty())
        assertEquals(p.id, vm.forceLossConfirm?.id)
        vm.confirmForceLoss()
        drainWithTime { sent.isNotEmpty() }
        assertNotNull(sent.firstOrNull { "ctrl+u" in it || "prompt:hello there" in it })
        assertNull(vm.forceLossConfirm)
    }

    @Test fun cancellingTheLossQuestionSendsNothing() = withFixture("omp", omp(ompLabel)) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        val p = AppViewModel.PendingSend(77L, "p1", "hello there", System.currentTimeMillis(), 0, serverId = "fixture")
            .copy(waiting = true, held = "typing", bound = null)
        setState("pendingSends", listOf(p))
        vm.forceSendPending(p.id)
        vm.cancelForceLoss()
        settle()
        assertTrue(sent.toString(), sent.isEmpty())
        assertNull(vm.forceLossConfirm)
        assertEquals(listOf(p.id), vm.pendingSends.map { it.id })
    }

    @Test fun forceSendOverAnOrdinaryDraftStillSendsAtOnce() = withFixture("omp", omp("half typed note")) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        val p = AppViewModel.PendingSend(77L, "p1", "hello there", System.currentTimeMillis(), 0, serverId = "fixture")
            .copy(waiting = true, held = "typing", bound = null)
        setState("pendingSends", listOf(p))
        vm.forceSendPending(p.id)
        drainWithTime { sent.isNotEmpty() }
        assertNull(vm.forceLossConfirm)
        assertTrue(sent.isNotEmpty())
    }

    private fun SuccessiveCardAnswerTest.Fixture.askedAboutAFold(): AppViewModel.PendingSend {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        val p = AppViewModel.PendingSend(77L, "p1", "hello there", System.currentTimeMillis(), 0, serverId = "fixture")
            .copy(waiting = true, held = "typing", bound = null)
        setState("pendingSends", listOf(p))
        vm.forceSendPending(p.id)
        settle()
        assertEquals(p.id, vm.forceLossConfirm?.id)
        return p
    }

    // Review M1: the confirmation is the first tap's question, so it keeps the checks that tap made.
    @Test fun aConfirmAfterAnotherAgentTookThePaneSendsNothing() = withFixture("omp", omp(ompLabel)) {
        askedAboutAFold()
        liveAgent = "codex"
        status(Status.IDLE)
        vm.confirmForceLoss()
        settle()
        assertTrue("nothing goes to the new agent: $sent", sent.isEmpty())
        assertNull(vm.forceLossConfirm)
    }

    @Test fun aConfirmWhileTheAgentWorksSendsNothing() = withFixture("omp", omp(ompLabel)) {
        askedAboutAFold()
        status(Status.WORKING)
        vm.confirmForceLoss()
        settle()
        assertTrue(sent.toString(), sent.isEmpty())
    }

    @Test fun aConfirmAfterLeavingTheChatSendsNothing() = withFixture("omp", omp(ompLabel)) {
        askedAboutAFold()
        vm.screen = Screen.Home
        vm.confirmForceLoss()
        settle()
        assertTrue(sent.toString(), sent.isEmpty())
        assertNull(vm.forceLossConfirm)
    }

    // Review L1: the question reads the box at the tap, not the last card state.
    @Test fun aFoldPastedAfterTheLastReadStillAsksFirst() = withFixture("omp", omp("half typed note")) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        frame = omp(ompLabel)
        val p = AppViewModel.PendingSend(77L, "p1", "hello there", System.currentTimeMillis(), 0, serverId = "fixture")
            .copy(waiting = true, held = "typing", bound = null)
        setState("pendingSends", listOf(p))
        vm.forceSendPending(p.id)
        settle()
        assertTrue(sent.toString(), sent.isEmpty())
        assertEquals(p.id, vm.forceLossConfirm?.id)
    }

    // Review L4: a failed second read keeps the card but never keeps "typed as plain text".
    @Test fun aFailedReadKeepsTheDraftButDropsTheLiteralVerdict() = withFixture("muse", museFrame) {
        status(Status.IDLE)
        ansiOverride = muse(plainStyle)
        readSelectedPane()
        assertTrue(vm.paneDraft?.literalLabel == true)
        readFails = true
        readSelectedPane()
        if (vm.paneDraft != null) assertFalse(vm.paneDraft?.literalLabel == true)
    }
}
