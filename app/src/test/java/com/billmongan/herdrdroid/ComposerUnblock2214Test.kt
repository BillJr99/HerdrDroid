package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.PaneDispatch
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.14 (card hd2214-question-card-render, the user 2026-12-04: "HerdrDroid still says 'updated' and refuses
 * input even though no question is active"; the Terminal view refused him too). Ordinary input is never held
 * behind a question that is not on screen, and a busy lane or a tall-Ask scan makes input wait, not fail.
 * Every test here uses only APIs that existed before the fix, so each one also runs against the old code
 * (where each fails) as the before/after proof.
 */
@RunWith(AndroidJUnit4::class)
class ComposerUnblock2214Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    // Real Claude Code 2.1.336 screens from the 2.2.14 probe (the working folder shortened):
    // the empty composer after an Ask was cancelled and an ordinary turn ran, and a live Ask.
    private val afterCancel = capture("ordinary-after-cancel.txt")
    private val liveAsk = capture("question.txt")

    @Test fun staleNeedsYouWithTheComposerBackIsNotAQuestionAndChatTextSendsAtOnce() = fixture("claude", afterCancel) {
        // herdr still reports the pane blocked; the screen shows no dialog and the empty composer.
        readSelectedPane()
        assertNull(detectPrompt(frame, false, "claude"))
        val pane = checkNotNull(vm.pane("p1"))
        assertEquals(Status.NEEDS_YOU, pane.status)
        assertFalse("a stale blocked status alone is not a pending question", vm.hasPendingQuestion(pane))
        vm.sendMessage(pane, "hello after the question")
        drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
        assertEquals("sent once, as an ordinary message", listOf("text:hello after the question", "enter"), sent)
        assertTrue(vm.pendingSends.none { it.waiting })
    }

    @Test fun aLiveDialogStillHoldsAnOrdinaryMessageAndNeverTypesIntoIt() = fixture("claude", liveAsk) {
        readSelectedPane()
        val pane = checkNotNull(vm.pane("p1"))
        assertTrue(vm.hasPendingQuestion(pane))
        vm.sendMessage(pane, "not into the dialog")
        drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
        assertTrue("nothing typed into a live Ask: $sent", sent.isEmpty())
        assertTrue(vm.pendingSends.single().waiting)
    }

    @Test fun aHeldMessageGoesOnceTheDialogClosesEvenIfHerdrStillSaysBlocked() = fixture("claude", liveAsk) {
        readSelectedPane()
        vm.sendMessage(checkNotNull(vm.pane("p1")), "after the dialog")
        drainUntil { vm.pendingSends.any { it.waiting } }
        assertTrue(sent.isEmpty())
        // Answered at the computer; herdr's status lags behind (still blocked).
        frame = afterCancel
        drainWithTime { sent.isNotEmpty() }
        assertEquals("delivered once, by the quiet retry", listOf("text:after the dialog", "enter"), sent)
        drainWithTime { vm.pendingSends.none { it.waiting } }
        assertEquals(2, sent.size)
    }

    @Test fun aCardTapWaitsForABusyLaneAndSendsOnce() = fixture("claude", liveAsk) {
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.cardTarget("p1"))
        val dispatch = vmField("paneDispatch") as PaneDispatch
        // A held-send check (or a tall-Ask scan) holds the pane's lane as the user taps.
        val release = checkNotNull(dispatch.tryAcquire("fixture" to "p1"))
        try {
            vm.answerChoice("p1", card, card.choices.first(), target = target)
            shadowOf(Looper.getMainLooper()).idle()
            assertNotEquals("Another input is already being sent to this pane.", vm.notice)
            assertTrue("the answer waits for the lane", vm.answerInFlight("p1"))
            // A second tap of the same card while it waits is never a second send.
            vm.answerChoice("p1", card, card.choices.first(), target = target)
            assertTrue(sent.isEmpty())
        } finally {
            release()
        }
        drainUntil { sent.isNotEmpty() }
        assertEquals("one Enter on the highlighted first row", listOf("enter"), sent)
        // 2.2.14 (codex's readback): a Claude Ask answer settles when the dialog moves on; here it closes.
        frame = afterCancel
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals("still one Enter", listOf("enter"), sent)
    }

    // The user, 2026-12-04: "Even yes no questions are failing". A Yes or No tap on a real Claude approval is never
    // refused by a busy lane (a held-send check, or a tall-Ask scan, which holds the same lane); it waits,
    // then goes exactly once. And a tap after the lane frees goes at once.
    @Test fun yesOnAnApprovalWaitsForABusyLaneAndGoesOnce() = yesNo(0)
    @Test fun noOnAnApprovalWaitsForABusyLaneAndGoesOnce() = yesNo(1)

    private fun yesNo(index: Int) = fixture("claude", capture("approval.txt")) {
        readSelectedPane()
        // 2.2.15: the agent closes its dialog on the answer (an unchanged dialog would get one more Enter).
        afterSend = capture("ordinary-after-cancel.txt")
        val card = displayed()
        assertEquals(listOf("Yes", "No"), card.choices.map { it.label })
        val target = checkNotNull(vm.cardTarget("p1"))
        val dispatch = vmField("paneDispatch") as PaneDispatch
        val release = checkNotNull(dispatch.tryAcquire("fixture" to "p1"))
        try {
            vm.answerChoice("p1", card, card.choices[index], target = target)
            shadowOf(Looper.getMainLooper()).idle()
            assertNotEquals("Another input is already being sent to this pane.", vm.notice)
            assertTrue(vm.answerInFlight("p1"))
            vm.answerChoice("p1", card, card.choices[index], target = target) // a second tap: no second send
            assertTrue(sent.isEmpty())
        } finally {
            release()
        }
        drainUntil { !vm.answerInFlight("p1") }
        assertEquals("exactly one write for ${card.choices[index].label}: $sent", 1, sent.size)
        assertTrue(sent.single().endsWith("enter"))
        assertEquals(index == 1, sent.single().contains("down"))
        assertNotEquals("Another input is already being sent to this pane.", vm.notice)
    }

    @Test fun yesAfterTheLaneFreesGoesAtOnceExactlyOnce() = afterLane(0)
    @Test fun noAfterTheLaneFreesGoesAtOnceExactlyOnce() = afterLane(1)

    private fun afterLane(index: Int) = fixture("claude", capture("approval.txt")) {
        readSelectedPane()
        // 2.2.15: the agent closes its dialog on the answer (an unchanged dialog would get one more Enter).
        afterSend = capture("ordinary-after-cancel.txt")
        val card = displayed()
        // The lane was busy and is free again (the scan or check ended) before the tap.
        val dispatch = vmField("paneDispatch") as PaneDispatch
        checkNotNull(dispatch.tryAcquire("fixture" to "p1")).invoke()
        vm.answerChoice("p1", card, card.choices[index], target = checkNotNull(vm.cardTarget("p1")))
        drainUntil { !vm.answerInFlight("p1") }
        assertEquals("exactly one write: $sent", 1, sent.size)
        assertTrue(sent.single().endsWith("enter"))
        assertEquals(index == 1, sent.single().contains("down"))
    }

    private fun capture(name: String) = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/$name")).readText().trimEnd()

    private fun SuccessiveCardAnswerTest.Fixture.vmField(name: String): Any? =
        AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }.get(vm)

    private fun fixture(agent: String, frame: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
