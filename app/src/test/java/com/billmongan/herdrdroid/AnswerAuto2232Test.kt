package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.OmpAsk
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.isTypedAnswerChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * 2.2.32 (the user: "It just told me the answer to the question wasn't sent and the question was still there"): what
 * stops an answer for a moment is waited out, and what really ends it still does. Captured screens; the timing is simulated.
 */
@RunWith(AndroidJUnit4::class)
class AnswerAuto2232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun res(n: String) = checkNotNull(javaClass.getResource(n)) { n }.readText()
    private val permission = res("/reverify-2219/perm-before.visible.ansi")
    private val menu = res("/captures/hd2232/typed-answer/c1-0open.ansi")
    private val nextMenu = res("/captures/hd2232/typed-answer/c2-0open.ansi")
    private val ompAsk = res("/screens/omp/live-2026-11-24-ask/ask-open-other.ansi")
    private val done = "● Done.\n\n❯ "

    private fun on(agent: String, frame: String, body: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try {
            f.foreground(true)
            f.status(Status.NEEDS_YOU)
            repeat(3) { f.readSelectedPane() }
            f.body()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.card(): Prompt =
        checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Agent"))
    private fun SuccessiveCardAnswerTest.Fixture.held() = vm.heldAnswer("fixture", "p1")
    private fun SuccessiveCardAnswerTest.Fixture.give(p: Prompt, act: AnswerAct) =
        vm.giveCardAnswer("p1", vm.pane("p1"), p, act, "answer")
    private fun SuccessiveCardAnswerTest.Fixture.ends() = drainWithTime { held().let { it == null || it.phase == AnswerPhase.DROPPED } }
    /** The app's own waits move the clock at once; [step] runs after each with its count. */
    private fun SuccessiveCardAnswerTest.Fixture.waits(step: (Int) -> Unit = {}) {
        var n = 0
        val pass: suspend (Long) -> Unit = { ms -> ShadowSystemClock.advanceBy(Duration.ofMillis(ms)); step(++n) }
        vm.heldAnswerPause = pass
        vm.submitReceiptPause = pass
    }
    private fun SuccessiveCardAnswerTest.Fixture.link(to: Link) {
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("link\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Link>).value = to
    }

    // ---- passing: the app goes on by itself ----

    /** The screen moved at the check, over and over, with the same question up. */
    @Test fun aScreenThatKeepsMovingStillTakesTheAnswer() = on("claude", menu) {
        waits()
        var checks = 0
        beforeCheck = { frame = if (checks++ < 6) "$menu\n moved $checks" .replace("Esc to cancel", "Esc  to cancel") else menu }
        onPaneGet = { if (sent.isEmpty()) frame = menu }
        afterSend = done
        val p = card()
        give(p, AnswerAct.Pick(p.choices.first()))
        ends()
        assertNull("${held()?.note}", held())
        assertEquals(1, sent.size)
    }

    @Test fun readsThatShowNothingForAWhileAreWaitedOut() = on("claude", menu) {
        var pauses = 0
        waits { if (++pauses == 2) frame = menu }
        val p = card()
        frame = ""
        afterSend = done
        give(p, AnswerAct.Pick(p.choices.first()))
        ends()
        assertNull("${held()?.note}", held())
        assertEquals(1, sent.size)
    }

    /** A step of a form given with no link goes when the link is back. */
    @Test fun aStepGivenWithoutALinkGoesWhenItIsBack() = on("claude", menu) {
        val p = card()
        link(Link.RECONNECTING)
        give(p, AnswerAct.Pick(p.choices.first()))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("${held()?.note}", AnswerPhase.HELD, held()?.phase)
        assertEquals(emptyList<String>(), sent)
        afterSend = nextMenu
        swapConnection(); reconnected()
        ends()
        assertNull("${held()?.note}", held())
        assertEquals(1, sent.size)
    }

    // ---- what the keys did is read, never guessed ----

    /** The keys went, their acknowledgement was lost, and the next question is up. */
    @Test fun aLostAcknowledgementIsSettledByTheScreen() = on("claude", menu) {
        waits()
        val p = card()
        afterSend = nextMenu
        failAfterSend = true
        give(p, AnswerAct.Pick(p.choices.first()))
        ends()
        assertNull("${held()?.note}", held())
        assertEquals("the next question gets no key", 1, sent.size)
    }

    /** The keys went and the same question stays: one honest note, no second Enter. */
    @Test fun aLostAnswerIsNeverSentAgainByTheApp() = on("claude", permission) {
        waits()
        failAfterSend = true
        val p = card()
        give(p, AnswerAct.Pick(p.choices.first()))
        ends()
        assertEquals(AnswerPhase.DROPPED, held()?.phase)
        assertTrue("${held()?.note}", "can't tell" in held()?.note.orEmpty())
        assertEquals(listOf("enter"), sent)
    }

    // ---- a real stop still stops ----

    @Test fun anotherQuestionGetsNoKey() = on("claude", menu) {
        waits()
        val p = card()
        frame = nextMenu
        give(p, AnswerAct.Pick(p.choices.first()))
        ends()
        assertEquals(AnswerPhase.DROPPED, held()?.phase)
        assertEquals(emptyList<String>(), sent)
        // 2.3.0: the note stays while the agent waits, and goes by itself with the question.
        val pane = checkNotNull(vm.pane("p1"))
        vm.questionClosed("fixture", pane.copy(status = com.billmongan.herdrdroid.herdr.Status.NEEDS_YOU), "Done.")
        assertNotNull(held())
        vm.questionClosed("fixture", pane.copy(status = com.billmongan.herdrdroid.herdr.Status.WORKING), "Done.")
        assertNull(held())
    }

    @Test fun aClosedQuestionGetsNoKeyAndNeverWaitsForAnother() = on("claude", menu) {
        waits()
        val p = card()
        frame = done
        give(p, AnswerAct.Pick(p.choices.first()))
        ends()
        // 2.3.0: nothing is left to do, so no held row: a toast says why.
        drainWithTime { vm.toast != null }
        assertNull(held())
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun anotherAgentInThePaneGetsNoKey() = on("claude", menu) {
        waits()
        val p = card()
        val pane = checkNotNull(vm.pane("p1"))
        terminal = "t2"
        status(Status.NEEDS_YOU)
        vm.giveCardAnswer("p1", pane, p, AnswerAct.Pick(p.choices.first()), "answer")
        ends()
        assertNull(held())
        assertEquals(OCCUPANT_REFUSAL, vm.toast)
        assertEquals(emptyList<String>(), sent)
    }

    /** Submit must not overtake a tick that still waits. */
    @Test fun submitWaitsForTheAnswerBeforeIt() = on("omp", ompAsk) {
        val p = shown()
        link(Link.RECONNECTING)
        val option = p.choices.first()
        give(p, AnswerAct.Pick(option))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("${held()?.note}", AnswerPhase.HELD, held()?.phase)
        give(p, AnswerAct.Pick(p.choices.single { it.keys == OmpAsk.SUBMIT }))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the option is still the one that goes", AnswerAct.Pick(option), held()?.act)
        assertNotNull(vm.notice)
        assertEquals(emptyList<String>(), sent)
    }

    /** Text that is not whole on the screen gets no Enter, however long the app looks. */
    @Test fun textThatNeverShowsWholeGetsNoEnter() = on("claude", menu) {
        waits()
        val p = card()
        val row = p.choices.single { isTypedAnswerChoice(it.label) }
        afterKeys = { k -> if ("down" in k) res("/captures/hd2232/typed-answer/c1-1focus.ansi") else null }
        afterTextFn = { res("/captures/hd2232/typed-answer/c1-2typed.ansi").replace("count both of them", "count both") }
        give(p, AnswerAct.Typed(row, "it was a separate allotment, because the shop's plan changed for a week, so please count both of them"))
        ends()
        assertEquals(AnswerPhase.DROPPED, held()?.phase)
        assertFalse("$sent", sent.any { "enter" in it })
        assertEquals("typed once", 1, sent.count { it.startsWith("text:") })
    }
}
