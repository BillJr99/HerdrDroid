package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** Native Yes and No AskUserQuestion menus, each with its own Claude tool receipt. */
@RunWith(AndroidJUnit4::class)
class YesNoClaudeMenu2214Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    @Test fun yesConfirmsTheNativeMenuAnswer() = answer("yes", "Yes", "enter")
    @Test fun noConfirmsTheNativeMenuAnswer() = answer("no", "No", "down enter")

    private fun answer(name: String, label: String, keys: String) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", capture(name, "question"))
        try {
            f.status(Status.NEEDS_YOU)
            repeat(2) { f.readSelectedPane() }
            val vm = f.vm
            val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            assertEquals(listOf("Yes", "No"), card.choices.take(2).map { it.label })
            val choice = card.choices.single { it.label == label }
            f.afterKeys = { sent -> capture(name, "receipt").takeIf { sent == keys } }
            var delivered = 0
            val target = vm.paneTextTarget
            vm.answerChoice("p1", card, choice, target = target, onDelivered = { delivered++ })
            f.drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf(keys), f.sent)
            assertEquals(1, delivered)
            assertTrue(vm.paneText.contains("→ $label"))
            assertNull(vm.cardParse("p1", vm.paneText))
            assertFalse(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
            vm.answerChoice("p1", card, choice, target = target)
            f.drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf(keys), f.sent)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun capture(answer: String, stage: String): String =
        checkNotNull(javaClass.getResource("/captures/approval-receipts-2214/claude-menu-$answer-$stage.ansi")).readText()
}
