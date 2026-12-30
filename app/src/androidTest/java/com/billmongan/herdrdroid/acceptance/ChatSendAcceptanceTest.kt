package com.billmongan.herdrdroid.acceptance

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * One uncovered pair from the release-acceptance "chat send on each agent
 * kind" line (idle pairs are captured; working/after-question/after-approval
 * are not): after a pi approval, a chat message reaches the fake host exactly
 * once and never replays. Fake host only.
 */
@RunWith(AndroidJUnit4::class)
internal class ChatSendAcceptanceTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun piAfterApprovalChatSendReachesAgentExactlyOnceAndNeverReplays() {
        val border = "─".repeat(40)
        val log = (1..15).map { " out line $it of the long command" }
        val screen = (log + listOf(
            border, "", " Run this shell command?", " python3 - <<'PY'",
            " print('still running')", "", " → Yes", "   No", "",
            " ↑↓ navigate  enter select", " escape/ctrl+c cancel", border, "~/demo", "↑2k ↓1k 3%/128k (auto)",
        )).joinToString("\n")
        val host = RecordingHost("pi", screen, "working")
        // Answering finishes the long command: the pane goes idle on a plain prompt.
        val done = listOf(border, "", "~/demo", "↑2k ↓1k 3%/128k (auto)").joinToString("\n")
        host.react = { if (it == "enter") { host.screen = done; host.status = "idle" } }
        OpenApp(rule, host).use { app ->
            app.untilShown("the long-command approval card") {
                assertTrue("no Yes row:\n${app.report()}", app.has("Yes"))
            }
            app.answer("Yes")
            app.send("hi from the test")
            app.until("the send to arrive") { host.received.any { it == "prompt:hi from the test" } }
            assertEquals(
                "the chat send reaches the agent exactly once",
                listOf("enter", "prompt:hi from the test"), host.received.toList())
            // Completion must not replay the send.
            app.settle()
            assertEquals(
                "no replay after the send completes",
                listOf("enter", "prompt:hi from the test"), host.received.toList())
            assertTrue("the fake host refused a write:\n${app.report()}", host.refused.isEmpty())
        }
    }
}
