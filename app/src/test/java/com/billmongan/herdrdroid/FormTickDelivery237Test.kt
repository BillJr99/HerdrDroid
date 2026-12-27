package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class FormTickDelivery237Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun capture(path: String) = checkNotNull(javaClass.getResource("/$path.ansi")).readText()

    private fun exercise(agent: String, loseSecond: Boolean) {
        val muse = agent == "muse"
        val forms = "screens/opencode/captured-2.3.2-dialogs"
        val start = if (muse) stripAnsi(capture("captures/hd2232-render/muse/two-q2"))
            else capture("$forms/question-tab2-60")
        val review = if (muse) capture("captures/hd2232-render/muse/two-review")
            else capture("$forms/question-submit-60").replaceFirst("(not answered)", "Red")
                .replaceFirst("(not answered)", "Spring, Summer, Autumn")
        val f = SuccessiveCardAnswerTest.Fixture(agent, start)
        try {
            with(f) {
                foreground(true)
                status(Status.NEEDS_YOU)
                repeat(3) { readSelectedPane() }
                fun prompt() = checkNotNull(detectPrompt(frame, true, agent))
                val p = prompt()
                var focus = 1
                var checked = 0
                fun redraw(): String {
                    if (muse) {
                        var text = start.replace("⟩ 1.", "  1.").replace("  $focus. ", "⟩ $focus. ")
                            .replace("0 checked", "$checked checked")
                        repeat(checked) { text = text.replaceFirst("[ ]", "[x]") }
                        return text
                    }
                    // The digit's foreground colour marks the active OpenCode row.
                    var row = 0
                    return start.lines().joinToString("\n") { line ->
                        if ("[ ]" !in line) line else {
                            row++
                            val active = "38;2;250;178;131m"
                            val dim = "38;2;128;128;128m"
                            val digit = "\u001b[48;2;20;20;20m$row."
                            line.replace((if (row == 1) active else dim) + digit,
                                (if (row == focus) active else dim) + digit)
                                .replace("[ ]", if (row <= checked) "[✓]" else "[ ]")
                        }
                    }
                }
                afterKeys = { keys ->
                    when {
                        keys == "tab" || muse && keys == "enter" -> review
                        frame == review -> "Done"
                        else -> {
                            if (keys.startsWith("down")) focus += keys.split(" ").size
                            else if (!loseSecond || checked != 1) checked++
                            redraw()
                        }
                    }
                }
                val rows = p.choices.take(3) + p.choices.filter { p.isTickSubmit(it) }
                for (row in rows) vm.giveCardAnswer("p1", vm.pane("p1"), p, AnswerAct.Pick(row), row.label)
                val card = vm.tickCards.values.single()
                drainWithTime { card.display.sending.isEmpty() }
                val toggle = if (muse) "space" else "enter"
                val firstTwo = listOf(toggle, "down", toggle)
                if (loseSecond) {
                    assertEquals(firstTwo, sent)
                    assertNotNull(card.display.note)
                    return
                }
                assertNull("keys=$sent", card.display.note)
                val three = firstTwo + listOf("down", toggle)
                if (!muse) {
                    assertEquals(three, sent)
                    vm.moveToQuestion(vm.cardTarget("p1"), prompt(), 2, "Submit")
                    drainWithTime { !vm.answerInFlight("p1") }
                    assertEquals(three + "tab", sent)
                    val confirm = prompt()
                    vm.giveCardAnswer("p1", vm.pane("p1"), confirm, AnswerAct.Pick(confirm.choices.single()), "Submit answers")
                }
                drainWithTime { vm.tickCards.isEmpty() && !vm.answerInFlight("p1") }
                assertEquals(three + listOf(if (muse) "down down" else "tab", "enter"), sent)
                assertNull(card.display.note)
                assertFalse(detectPrompt(frame, true, agent)?.queuesTicks() == true)
            }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun museTicksThenSubmits() = exercise("muse", false)
    @Test fun openCodeTicksThenReviewsAndConfirms() = exercise("opencode", false)
    @Test fun museStopsOnLostSecondTick() = exercise("muse", true)
    @Test fun openCodeStopsOnLostSecondTick() = exercise("opencode", true)
}
