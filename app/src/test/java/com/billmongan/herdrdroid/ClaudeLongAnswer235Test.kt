package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.SuccessiveCardAnswerTest.Fixture
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class ClaudeLongAnswer235Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun resource(file: String) = checkNotNull(javaClass.getResource("/longask/$file")).readText()
    private val first = resource("first.txt")
    private val typed = "Please do the last item"

    private fun fixture(screen: String, test: Fixture.(Prompt) -> Unit) {
        val f = Fixture("claude", resource("$screen.txt"))
        try {
            f.vm.submitReceiptPause = {}
            f.vm.transcriptPane = "p1"
            val state = AppViewModel::class.java.getDeclaredField("transcriptItems\$delegate").apply { isAccessible = true }.get(f.vm)
            @Suppress("UNCHECKED_CAST")
            (state as MutableState<List<Item>>).value = listOf(ToolItem("ask", "ask", "AskUserQuestion",
                "AskUserQuestion", "ask", resource("ask.json"), null, null, null, ToolState.RUNNING))
            repeat(3) { f.readSelectedPane() }
            val card = checkNotNull(f.vm.questionCardFor("p1", f.vm.cardParse("p1", f.vm.paneText), "Claude")) { screen }
            assertTrue("Reading $screen sent ${f.sent}", f.sent.isEmpty())
            f.test(card)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun Fixture.choose(card: Prompt, row: Int) {
        val target = checkNotNull(vm.cardTarget("p1"))
        val choice = card.choices.single { it.keys == row.toString() }
        if (row == 5) vm.answerTyped(target, card, choice, typed) {}
        else vm.answerChoice("p1", card, choice, target = target)
        drainWithTime { !vm.answerInFlight("p1") }
    }

    @Test fun everyChoiceAndTypedAnswerGoOnceFromEveryScreen() {
        for (screen in listOf("first", "down1", "down3", "pageup", "notifications")) {
            val reveal = when (screen) {
                "pageup" -> "ctrl+end"
                "notifications" -> "esc"
                else -> null
            }
            val start = when (screen) { "down1" -> 2; "down3" -> 4; else -> 1 }
            for (row in 1..5) fixture(screen) { card ->
                val arrows = List(kotlin.math.abs(row - start)) { if (row > start) "down" else "up" }.joinToString(" ")
                val focused = first.replace("  ❯ 1.", "    1.").replace("    $row.", "  ❯ $row.")
                afterKeys = { key ->
                    when (key) {
                        reveal -> first
                        arrows -> focused
                        "enter" -> "Done."
                        else -> null
                    }
                }
                afterTextFn = { text -> frame.replace("Type something else", text) }
                choose(card, row)
                val expected = listOfNotNull(reveal, arrows.takeIf { it.isNotEmpty() }, "text:$typed".takeIf { row == 5 }, "enter")
                assertEquals("$screen row $row, ${vm.notice}", expected, sent)
            }
        }
    }

    @Test fun notificationsClosedBeforeTheTapNeverSendsEscToTheQuestion() = fixture("notifications") { card ->
        frame = first
        afterKeys = { "Done." }
        choose(card, 1)
        assertEquals(listOf("enter"), sent)
    }

    @Test fun notificationsClosedDuringTheSendFailsTheScreenCheck() = fixture("notifications") { card ->
        beforeCheck = { frame = first }
        choose(card, 1)
        assertEquals(1, cardChecksRefused)
        assertTrue("$sent", sent.isEmpty())
    }

    @Test fun noSecondEscapeOrAnswerIfTheListStaysOrRevealsAnotherQuestion() {
        for (after in listOf(resource("notifications.txt"), first.replace("Only the shed", "Only the porch"))) {
            fixture("notifications") { card ->
                afterKeys = { after }
                choose(card, 4)
                assertEquals(listOf("esc"), sent)
            }
        }
    }
}
