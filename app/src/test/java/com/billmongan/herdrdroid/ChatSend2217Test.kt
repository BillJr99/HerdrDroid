package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ui.ChatComposer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * hd2217-chat-send (the user 2026-12-12: "not always letting me send chats"):
 * a chat send either goes out or is held with a visible reason and its text
 * kept; never a silent drop. Drives the real [ChatComposer] composable
 * (typing + Send button) into [AppViewModel.sendMessage] across
 * all six agent kinds (claude, codex, grok, junie, opencode, pi) and all three
 * scenarios: after a live question card, after denying an approval, and while
 * the agent is working.
 */
@RunWith(AndroidJUnit4::class)
class ChatSend2217Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val compose = createComposeRule()

    private fun capture(path: String) = checkNotNull(javaClass.getResource(path)).readText().trimEnd()

    private data class AgentScreens(
        val empty: String,
        val question: String,
        val approval: String,
    )

    // Junie has no dedicated capture fixture in app/src/test/resources, so it uses a minimal
    // generic prompt/approval screen; the other five kinds use their own captured screens.
    private val junieEmpty = "❯ "
    private val junieApproval = "Do you want to proceed?\n❯ 1. Yes\n  2. No"

    private fun screensFor(agent: String): AgentScreens = when (agent) {
        "claude" -> AgentScreens(
            empty = capture("/captures/claude-2214-composer/ordinary-after-cancel.txt"),
            question = capture("/captures/claude-2214-composer/question.txt"),
            approval = capture("/captures/claude-2214-composer/approval.txt"),
        )
        "codex" -> AgentScreens(
            empty = capture("/screens/codex/captured-2214-cross-harness/ordinary.ansi"),
            question = capture("/screens/codex/captured-2214-cross-harness/question.ansi"),
            approval = capture("/screens/codex/captured-2026-11-13/run-command.txt"),
        )
        "grok" -> AgentScreens(
            empty = capture("/screens/grok/captured-2214-cross-harness/ordinary.ansi"),
            question = capture("/screens/grok/captured-2214-cross-harness/question.ansi"),
            approval = capture("/screens/grok/captured-2214-cross-harness/approval.ansi"),
        )
        "opencode" -> AgentScreens(
            empty = capture("/screens/opencode/live-2026-11-20-composer/empty.ansi"),
            question = capture("/screens/opencode/captured-2.3.2-dialogs/question-single-134.ansi"),
            approval = capture("/screens/opencode/captured-2.3.2-dialogs/perm-134.ansi"),
        )
        "pi" -> AgentScreens(
            empty = capture("/screens/pi/live-2026-12-04-2215/pi-idle.ansi"),
            question = capture("/screens/pi/live-2026-11-29-gate/select-three-134.txt"),
            approval = capture("/screens/pi/live-2026-11-29-gate/approval-134.txt"),
        )
        "junie" -> AgentScreens(
            empty = junieEmpty,
            question = junieApproval,
            approval = junieApproval,
        )
        else -> error("unexpected agent $agent")
    }

    private fun sendViaComposer(vm: AppViewModel, pane: Pane, text: String) {
        val questionCard = vm.questionCardFor(pane.id, vm.cardParse(pane.id, vm.paneText), pane.agentName, vm.paneText)
        val placeholder = if (questionCard != null) "Send after the question" else "Message ${pane.agentName}"
        val working = vm.shownStatus(pane) == Status.WORKING
        val mounted = mutableStateOf(true)
        compose.setContent {
            if (mounted.value) {
                var draft by remember { mutableStateOf("") }
                ChatComposer(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = placeholder,
                    canSend = draft.isNotBlank(),
                    onSend = {
                        val outgoing = draft
                        draft = ""
                        vm.sendMessage(pane, outgoing)
                    },
                    working = working,
                    steerLabel = if (questionCard == null) "Steer" else null,
                )
            }
        }
        compose.onNodeWithText(placeholder).performTextInput(text)
        // 2.2.18: the keyboard's Enter is a line break, so only the Send button sends.
        // hd2311-send: the split surface shows the label as text now (Steer while steering,
        // Send otherwise), never the old arrow-up icon.
        compose.onNodeWithText(if (working && questionCard == null) "Steer" else "Send").performClick()
        compose.waitForIdle()
        // Unmount ChatComposer before drainWithTime advances the Robolectric clock so no Compose
        // cursor-blink or frame-clock coroutine runs across clock jumps or outlives the test.
        compose.runOnUiThread { mounted.value = false }
        compose.waitForIdle()
    }

    private fun assertHeldVisibly(vm: AppViewModel, text: String, context: String) {
        assertTrue(
            "$context: expected held send with non-blank reason and kept text (pending=${vm.pendingSends})",
            vm.pendingSends.any { it.waiting && !it.held.isNullOrBlank() && it.text == text },
        )
    }

    private fun assertAfterQuestion(agent: String) {
        val screens = screensFor(agent)
        val msg = "after question for $agent"
        fixture(agent, screens.question) {
            status(Status.NEEDS_YOU)
            readSelectedPane()
            val pane = checkNotNull(vm.pane("p1"))
            assertTrue("$agent: live question must be detected", vm.hasPendingQuestion(pane))
            sendViaComposer(vm, pane, msg)
            drainUntil { vm.pendingSends.any { it.waiting } }
            assertTrue("$agent: held behind live question, nothing sent yet", sent.isEmpty())
            assertHeldVisibly(vm, msg, "$agent after-question")

            frame = screens.empty
            status(Status.IDLE)
            drainWithTime { sent.isNotEmpty() }
            assertTrue("$agent: delivered once question clears (sent=$sent)", delivered(msg))
        }
    }

    private fun assertAfterDenyingApproval(agent: String) {
        val screens = screensFor(agent)
        val msg = "after denying approval for $agent"
        fixture(agent, screens.approval) {
            status(Status.NEEDS_YOU)
            readSelectedPane()
            readSelectedPane()
            val card = checkNotNull(vm.cardParse("p1", vm.paneText)) { "$agent: approval card missing" }
            val denyIdx = card.choices.indexOfFirst {
                it.label.contains("No", ignoreCase = true) || it.label.contains("Reject", ignoreCase = true)
            }
            assertTrue("$agent: deny choice missing in ${card.choices.map { it.label }}", denyIdx >= 0)

            afterSend = screens.empty
            answer(card, index = denyIdx)
            assertTrue("$agent: deny action must send keys to pane", sent.isNotEmpty())
            sent.clear()
            status(Status.IDLE)
            readSelectedPane()

            val pane = checkNotNull(vm.pane("p1"))
            sendViaComposer(vm, pane, msg)
            drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
            if (sent.isEmpty()) {
                assertHeldVisibly(vm, msg, "$agent after-deny")
                frame = screens.empty
                drainWithTime { sent.isNotEmpty() }
            }
            assertTrue("$agent: delivered after denying approval (sent=$sent)", delivered(msg))
        }
    }

    private fun assertWhileWorking(agent: String) {
        val screens = screensFor(agent)
        val msg = "while $agent works"
        fixture(agent, screens.empty) {
            readSelectedPane()
            status(Status.WORKING)
            val pane = checkNotNull(vm.pane("p1"))
            sendViaComposer(vm, pane, msg)
            drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
            val wentOut = delivered(msg)
            val heldVisibly = vm.pendingSends.any { it.waiting && !it.held.isNullOrBlank() && it.text == msg }
            assertTrue(
                "$agent: sent or held with visible reason and kept text (sent=$sent pending=${vm.pendingSends})",
                wentOut || heldVisibly,
            )
        }
    }

    @Test fun claudeAfterQuestion() = assertAfterQuestion("claude")
    @Test fun codexAfterQuestion() = assertAfterQuestion("codex")
    @Test fun grokAfterQuestion() = assertAfterQuestion("grok")
    @Test fun junieAfterQuestion() = assertAfterQuestion("junie")
    @Test fun opencodeAfterQuestion() = assertAfterQuestion("opencode")
    @Test fun piAfterQuestion() = assertAfterQuestion("pi")

    @Test fun claudeAfterDenyingApproval() = assertAfterDenyingApproval("claude")
    @Test fun codexAfterDenyingApproval() = assertAfterDenyingApproval("codex")
    @Test fun grokAfterDenyingApproval() = assertAfterDenyingApproval("grok")
    @Test fun junieAfterDenyingApproval() = assertAfterDenyingApproval("junie")
    @Test fun opencodeAfterDenyingApproval() = assertAfterDenyingApproval("opencode")
    @Test fun piAfterDenyingApproval() = assertAfterDenyingApproval("pi")

    @Test fun claudeWhileWorking() = assertWhileWorking("claude")
    @Test fun codexWhileWorking() = assertWhileWorking("codex")
    @Test fun grokWhileWorking() = assertWhileWorking("grok")
    @Test fun junieWhileWorking() = assertWhileWorking("junie")
    @Test fun opencodeWhileWorking() = assertWhileWorking("opencode")
    @Test fun piWhileWorking() = assertWhileWorking("pi")

    private fun SuccessiveCardAnswerTest.Fixture.delivered(text: String) =
        sent == listOf("prompt:$text") || sent == listOf("text:$text", "enter")

    private fun fixture(agent: String, frame: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        f.recordPrompts = true
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            compose.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
