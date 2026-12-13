package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.AgentComposers
import com.billmongan.herdrdroid.herdr.detectPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** Live 2.2.14 probe viewports, cropped above the active dialog or composer and with local paths replaced. */
@RunWith(AndroidJUnit4::class)
class CrossHarnessQuestion2214Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    @Test fun codexLiveQuestionHoldsOrdinaryText() = liveDialogHolds("codex", "question")
    @Test fun grokLiveApprovalHoldsOrdinaryText() = liveDialogHolds("grok", "approval")
    @Test fun kiroLiveApprovalHoldsOrdinaryText() = liveDialogHolds("kiro", "approval")
    @Test fun copilotLiveQuestionHoldsOrdinaryText() = liveDialogHolds("copilot", "question")
    @Test fun copilotLiveApprovalHoldsOrdinaryText() = liveDialogHolds("copilot", "approval")
    @Test fun vibeLiveApprovalHoldsOrdinaryText() = liveDialogHolds("vibe", "approval")

    @Test fun codexQuestionCardSelectsDogOnce() = fixture("codex", "question") {
        readSelectedPane()
        val prompt = displayed()
        assertEquals("Which animal do you prefer?", prompt.question)
        assertEquals(listOf("Cat", "Dog", "Fox", "None of the above"), prompt.choices.map { it.label })
        answer(prompt, index = 1)
        assertEquals(listOf("down enter"), sent)
    }

    @Test fun grokApprovalCardRejectsFromTheFreshRadioSelection() = fixture("grok", "approval") {
        readSelectedPane()
        val prompt = displayed()
        val deny = prompt.choices.indexOfFirst { it.label == "No, reject (type to add feedback)" }
        assertTrue("the rejection row is available", deny >= 0)
        assertEquals("4", prompt.choices[deny].keys)
        answer(prompt, index = deny)
        assertEquals(listOf("down enter"), sent)
    }

    @Test fun kiroApprovalCardSendsOneEnterForTheSelectedOneTimeGrant() = fixture("kiro", "approval") {
        readSelectedPane()
        val prompt = displayed()
        assertEquals("Yes, single permission", prompt.choices.first().label)
        // 2.2.15: the agent closes its dialog on the answer (an unchanged dialog would get one more Enter).
        afterSend = capture("kiro", "ordinary")
        answer(prompt)
        assertEquals(listOf("enter"), sent)
    }

    @Test fun agyWriteInRequiresNativeEnterBeforeTypingAndAnotherAfterText() = fixture("agy", "question") {
        readSelectedPane()
        val prompt = displayed()
        val other = prompt.choices.single { it.label == "Write-in..." }
        afterKeys = { keys -> when {
            keys == "down down down" -> capture("agy", "write-in-focused")
            keys == "enter" && sent.size == 2 -> capture("agy", "write-in-open")
            keys == "enter" && sent.size == 4 -> capture("agy", "write-in-receipt")
            else -> null
        } }
        afterText = capture("agy", "write-in-typed")
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, other, "purple") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down down", "enter", "text:purple", "enter"), sent)
        assertTrue(vm.notice, delivered)
        assertTrue(frame.contains("purple"))
    }

    @Test fun grokApprovalCanBeRejectedThroughItsExplicitNativeDigit() =
        nativeTerminalKeys("grok", "approval", "after-approval", "4")

    @Test fun copilotApprovalCanBeRejectedThroughExplicitTerminalKeys() =
        nativeTerminalKeys("copilot", "approval", "after-approval", "down", "enter")

    @Test fun agyApprovalCanBeCancelledThroughAnExplicitTerminalKey() =
        nativeTerminalKeys("agy", "approval", "after-approval", "esc")

    @Test fun vibeApprovalCanBeRejectedThroughAnExplicitTerminalKey() =
        nativeTerminalKeys("vibe", "approval", "after-approval", "esc")

    @Test fun kiroPlanQuestionsAreConversationText() {
        assertNull(detectPrompt(capture("kiro", "plan-question"), blocked = false, agent = "kiro"))
    }

    @Test fun copilotOrdinaryComposersAreRecognizedAfterQuestionAndApproval() {
        for (name in listOf("ordinary", "after-approval")) {
            val frame = capture("copilot", name)
            assertNull(detectPrompt(frame, blocked = false, agent = "copilot"))
            assertEquals("", AgentComposers.line(frame, "copilot"))
        }
    }

    private fun liveDialogHolds(agent: String, screen: String) = fixture(agent, screen) {
        readSelectedPane()
        val pane = checkNotNull(vm.pane("p1"))
        assertTrue(vm.hasPendingQuestion(pane))
        vm.sendMessage(pane, "ordinary text")
        drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
        assertTrue("no ordinary text was sent: $sent", sent.isEmpty())
        assertTrue(vm.pendingSends.single().waiting)
    }

    private fun nativeTerminalKeys(agent: String, screen: String, after: String, vararg keys: String) =
        fixture(agent, screen) {
            val terminal = readTerminal()
            val ordinary = capture(agent, after)
            afterSend = ordinary
            vm.sendTerminalKeys("p1", terminal, *keys)
            drainUntil { sent.isNotEmpty() }
            assertEquals(listOf(keys.joinToString(" ")), sent)
            assertEquals(ordinary, frame)
        }

    private fun capture(agent: String, name: String) =
        checkNotNull(javaClass.getResource("/screens/$agent/captured-2214-cross-harness/$name.ansi"))
            .readText().trimEnd()

    private fun fixture(agent: String, name: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, capture(agent, name))
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
