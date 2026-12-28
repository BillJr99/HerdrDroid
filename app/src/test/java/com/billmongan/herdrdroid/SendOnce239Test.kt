package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class SendOnce239Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val edit = """
        Edit file src/example.kt
        - val size = 3
        + val size = 4
        shift+tab to auto-approve file edits
        Accept this file edit?
        > 1. Yes, accept this change
          2. No, reject this change
          ↑/↓ Navigate · f full diff
        esc to cancel                  Gemini Neon · high · ⚑ 1 needs you · alt+[ agents
    """.trimIndent()

    private fun run(agent: String = "agy", screen: String = edit, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, screen)
        try {
            f.readSelectedPane()
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun twoStatusRedrawsNeedOnlyOneTap() = run {
        val card = displayed()
        beforeCheck = {
            frame = if (cardChecksRefused == 0) edit.replace("high ·", "high · 1 task(s) · /tasks ·") else edit
        }
        afterSend = "> "
        answer(card)
        assertEquals(listOf("enter"), sent)
    }

    @Test fun onlyTheSubmittedRequestDisappearsAndFailureRestoresIt() = run {
        val card = displayed()
        val pane = checkNotNull(vm.pane("p1"))
        val choice = card.choices.first()
        val a = HeldAnswer("fixture", pane, card, AnswerAct.Pick(choice), choice.label)
        vm.heldAnswers["fixture" to pane.id] = a
        assertTrue(vm.submittingCard("fixture", pane, card))
        assertTrue(!vm.submittingCard("other", pane, card))
        assertTrue(!vm.submittingCard("fixture", pane, card.copy(question = "Another edit?")))
        a.phase = AnswerPhase.DROPPED
        assertTrue(!vm.submittingCard("fixture", pane, card))
    }

    @Test fun aRefusedEnterNeverRepeatsAnEarlierMove() {
        fun screen(name: String) = checkNotNull(javaClass.getResource("/captures/hd2232-render/muse/$name.ansi")).readText()
        val first = screen("two-q1")
        val second = screen("two-q1-down")
        run("muse", first) {
            foreground(true)
            afterKeys = { if (it == "down") second else "> " }
            beforeCheck = { if (sent.isNotEmpty()) frame = first }
            vm.answerChoice("p1", shown(), shown().choices[1], target = checkNotNull(vm.cardTarget("p1")))
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(1, cardChecksRefused)
            assertEquals(listOf("down"), sent)
        }
    }

    @Test fun aChangedLineAboveTheLastEightyRowsGetsNothing() = run {
        frame = edit.replace("shift+tab", "context\n".repeat(78) + "shift+tab")
        val card = shown()
        val original = frame
        beforeCheck = { frame = original.replace("size = 4", "size = 5") }
        answer(card)
        assertEquals(1, cardChecksRefused)
        assertTrue(sent.isEmpty())
    }

    @Test fun aDifferentEditWithTheSameButtonsGetsNothing() = run {
        val card = displayed()
        beforeCheck = { frame = edit.replace("size = 4", "size = 5") }
        answer(card)
        assertTrue(sent.isEmpty())
    }
}
