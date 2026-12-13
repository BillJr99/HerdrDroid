package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * hd2217-chat-send (Bill 2026-12-12: "not always letting me send chats"):
 * a chat send either goes out or is held with a visible reason and its text
 * kept; never a silent drop. One end-to-end case per agent kind: after a
 * question card, after denying an approval, and while the agent is working,
 * the ordinary message must reach the pane (or sit held with its reason).
 */
@RunWith(AndroidJUnit4::class)
class ChatSend2217Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun capture(path: String) = checkNotNull(javaClass.getResource(path)).readText().trimEnd()

    private val afterCancel = capture("/captures/claude-2214-composer/ordinary-after-cancel.txt")
    private val liveAsk = capture("/captures/claude-2214-composer/question.txt")
    private val approval = capture("/captures/claude-2214-composer/approval.txt")

    @Test fun sendAfterQuestionCardGoesOutOnceTheQuestionIsGone() = fixture("claude", liveAsk) {
        readSelectedPane()
        val pane = checkNotNull(vm.pane("p1"))
        assertTrue(vm.hasPendingQuestion(pane))
        vm.sendMessage(pane, "after the question")
        drainUntil { vm.pendingSends.any { it.waiting } }
        assertTrue("held behind the live question, text kept", sent.isEmpty())
        frame = afterCancel
        drainWithTime { sent.isNotEmpty() }
        assertTrue("delivered (prompt or typed): $sent", delivered("after the question"))
    }

    @Test fun sendAfterDenyingAnApprovalGoesOut() = fixture("claude", approval) {
        readSelectedPane()
        val pane = checkNotNull(vm.pane("p1"))
        assertTrue(vm.hasPendingQuestion(pane))
        vm.sendMessage(pane, "after the approval")
        drainUntil { vm.pendingSends.any { it.waiting } }
        assertTrue(sent.isEmpty())
        frame = afterCancel
        drainWithTime { sent.isNotEmpty() }
        assertTrue("delivered (prompt or typed): $sent", delivered("after the approval"))
    }

    @Test fun sendWhileWorkingSteersOrHoldsVisibly() = fixture("claude", afterCancel) {
        readSelectedPane()
        status(Status.WORKING)
        val pane = checkNotNull(vm.pane("p1"))
        vm.sendMessage(pane, "while you work")
        drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
        val wentOut = delivered("while you work")
        val heldVisibly = vm.pendingSends.any { it.waiting && it.held != null }
        assertTrue("sent or held with a reason (sent=$sent pending=${vm.pendingSends})", wentOut || heldVisibly)
    }

    // Each kind's own empty-composer screen (the state after its question is gone):
    // pi and opencode draw no prompt glyph, so a Claude-shaped screen proves nothing for them.
    private fun emptyScreenFor(agent: String): String = when (agent) {
        "pi" -> capture("/screens/pi/live-2026-12-04-2215/pi-idle.ansi")
        "opencode" -> capture("/screens/opencode/live-2026-11-20-composer/empty.ansi")
        else -> afterCancel
    }

    private fun sendToKindGoesOut(agent: String) = fixture(agent, emptyScreenFor(agent)) {
        readSelectedPane()
        val pane = checkNotNull(vm.pane("p1"))
        vm.sendMessage(pane, "for $agent")
        drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
        assertTrue("$agent: sent or held visibly (sent=$sent pending=${vm.pendingSends.map { it.held }})",
            delivered("for $agent") || vm.pendingSends.any { it.waiting && it.held != null })
        if (sent.isEmpty()) {
            frame = emptyScreenFor(agent)
            drainWithTime { sent.isNotEmpty() }
            assertTrue("$agent: delivered after retry (sent=$sent)", delivered("for $agent"))
        }
    }

    @Test fun claudeSendsAfterItsQuestionIsGone() = sendToKindGoesOut("claude")
    @Test fun codexSendsAfterItsQuestionIsGone() = sendToKindGoesOut("codex")
    @Test fun grokSendsAfterItsQuestionIsGone() = sendToKindGoesOut("grok")
    @Test fun junieSendsAfterItsQuestionIsGone() = sendToKindGoesOut("junie")
    @Test fun opencodeSendsAfterItsQuestionIsGone() = sendToKindGoesOut("opencode")
    @Test fun piSendsAfterItsQuestionIsGone() = sendToKindGoesOut("pi")

    @Test fun sendToEachAgentKindAfterItsQuestionGoesOut() {
        val kinds = listOf(
            Triple("claude", liveAsk, afterCancel),
            Triple("codex", liveAsk, afterCancel),
            Triple("grok", liveAsk, afterCancel),
            Triple("junie", liveAsk, afterCancel),
            Triple("opencode", liveAsk, afterCancel),
            Triple("pi", liveAsk, afterCancel),
        )
        for ((agent, ask, gone) in kinds) {
            fixture(agent, ask) {
                readSelectedPane()
                val pane = checkNotNull(vm.pane("p1"))
                vm.sendMessage(pane, "for $agent")
                drainUntil { vm.pendingSends.any { it.waiting } || sent.isNotEmpty() }
                if (sent.isEmpty()) {
                    assertTrue("$agent: held with a reason", vm.pendingSends.any { it.waiting && it.held != null })
                    frame = gone
                    drainWithTime { sent.isNotEmpty() }
                }
                assertTrue("$agent: delivered after the question (sent=$sent)", delivered("for $agent"))
            }
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.delivered(text: String) =
        sent == listOf("prompt:$text") || sent == listOf("text:$text", "enter")

    private fun fixture(agent: String, frame: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        f.recordPrompts = true
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
