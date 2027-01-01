package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.SuccessiveCardAnswerTest.Fixture
import com.billmongan.herdrdroid.herdr.stripAnsi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** Replay captured screens through the view model and a recording command transport. */
@RunWith(AndroidJUnit4::class)
class ControlTransportSimulationTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun capture(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()
    private fun ask(name: String) = capture("/screens/claude/captured-2214-robust/$name.ansi")
    private fun runners() = capture("/screens/claude/derived-checkbox-2.1.326/next.txt").trimEnd()

    private fun replay(initial: String, test: Fixture.() -> Unit) {
        val fixture = Fixture("claude", initial)
        try {
            fixture.test()
        } finally {
            fixture.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun terminalArrowsMoveBetweenRowsAndTabsOncePerPress() {
        val first = runners()
        val second = first.replace("❯ 1.", "  1.").replace("  2.", "❯ 2.")
        fun arrow(key: String, before: String, after: String) = replay(before) {
            readSelectedPane()
            val terminal = readTerminal()
            afterKeys = { received -> after.takeIf { received == key } }
            vm.sendTerminalKeys("p1", terminal, key)
            drainWithTime { sent.isNotEmpty() && !vm.answerInFlight("p1") }
            assertEquals(key, listOf(key), sent)
            assertEquals(key, stripAnsi(after).trim(), stripAnsi(readTerminal().text).trim())
            assertNull(vm.error)
        }
        arrow("down", first, second)
        arrow("up", second, first)
        arrow("left", ask("second"), ask("revisit"))
        arrow("right", ask("revisit"), ask("second"))
    }

    @Test fun approvalAndDenialEachReachThePaneOnceEvenIfTheOldCardIsTappedAgain() {
        for ((label, keys) in listOf("Yes" to "enter", "No" to "down enter")) {
            replay(capture("/captures/approval-receipts-2214/claude-approval.ansi").trimEnd()) {
                readSelectedPane()
                val original = displayed()
                val target = checkNotNull(vm.paneTextTarget)
                val choice = original.choices.indexOfFirst { it.label == label }
                assertTrue(label, choice >= 0)
                val receipt = if (label == "Yes") "The access check completed." else "Did not run 1 call"
                afterKeys = { received -> "$receipt\n❯ ".takeIf { received == keys } }
                answer(original, target, choice)
                assertTrue(label, vm.paneText.contains(receipt))
                answer(original, target, choice)
                assertEquals(label, listOf(keys), sent)
            }
        }
    }

    @Test fun typedAnswerSurvivesAdvancingAndReturningToTheFirstTab() = replay(ask("first")) {
        val focused = ask("custom-draft")
        afterKeys = { keys ->
            when (keys) {
                "down down" -> focused.replace("Compact ledger", "Type something.")
                "enter" -> ask("second")
                "left" -> ask("revisit")
                else -> null
            }
        }
        afterText = focused
        val card = shown()
        val edit = card.choices.single { it.label == "Type something." }
        var delivered = false
        vm.answerTyped(vm.cardTarget("p1"), card, edit, "Compact ledger") { delivered = true }
        drainWithTime { delivered && !vm.answerInFlight("p1") }
        assertEquals("Detail", shown().shownParts().tabs.single { it.current }.title)
        vm.moveToQuestion(vm.cardTarget("p1"), shown(), 0, "Layout")
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down", "text:Compact ledger", "enter", "left"), sent)
        assertEquals("Layout", shown().shownParts().tabs.single { it.current }.title)
        assertEquals("Compact ledger", shown().claudeWriteIn)
    }

    @Test fun checkboxAndSubmitSendSeparateKeysBeforeReview() = replay(runners()) {
        readSelectedPane()
        val target = checkNotNull(vm.paneTextTarget)
        val submit = frame.replace("[ ] tox", "[✓] tox")
            .replace("☐ Runners", "☒ Runners").replace("    Next", "    Submit")
        val review = capture("/screens/claude/derived-1.4.9/0109-askuserquestion-multi-select-review-and-.txt").trimEnd()
        afterKeys = { keys ->
            when (keys) {
                "down space" -> submit
                "down down down enter" -> review
                else -> null
            }
        }
        answer(displayed(), target, index = 1)
        assertEquals(listOf("down space"), sent)
        val checked = displayed()
        val row = checked.answerRows().single { it.label == "Submit" }
        vm.answerChoice("p1", checked, row, target = target)
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down space", "down down down enter"), sent)
        assertEquals("Submit answers", shown().choices.first().label)
    }
}
