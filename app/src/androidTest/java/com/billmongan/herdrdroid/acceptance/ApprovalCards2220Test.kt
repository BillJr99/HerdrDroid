package com.billmongan.herdrdroid.acceptance

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

internal class ApprovalCards2220Test {
    @get:Rule val rule = createEmptyComposeRule()

    private fun checkCard(agent: String, status: String, screen: String, labels: List<String>) {
        val host = RecordingHost(agent, screen, status)
        OpenApp(rule, host).use { app ->
            app.untilShown("$agent approval choices") {
                for (label in labels) assertTrue("missing $label", app.topOf(label) != null)
            }
            assertFalse(app.shows("Answer from the terminal"))
            assertTrue("Opening an approval sent input", host.received.isEmpty())
        }
    }

    @Test fun piWorkingWithWrappedSelectorHint() {
        val border = "─".repeat(40)
        val screen = listOf(
            border, "", " Run this shell command?", " echo sample", "",
            " → Yes", "   No", "", " ↑↓ navigate  enter select",
            " escape/ctrl+c cancel", "", border, "~/demo", "↑2k ↓1k 3%/128k (auto)",
        ).joinToString("\n")
        checkCard("pi", "working", screen, listOf("Yes", "No"))
    }

    @Test fun piLongCommandApprovalAnswerReachesAgentExactlyOnceAndNeverReplays() {
        val border = "─".repeat(40)
        val screen = asset("hd230-pi/phone-07.ansi")
        val host = RecordingHost("pi", screen, "working")
        // Answering finishes the long command: the pane goes idle on a plain prompt.
        val done = listOf(border, "", "~/demo", "↑2k ↓1k 3%/128k (auto)").joinToString("\n")
        host.react = { if (it == "enter") { host.screen = done; host.status = "idle" } }
        OpenApp(rule, host).use { app ->
            app.untilShown("the long-command approval card") {
                assertTrue("no Yes row:\n${app.report()}", app.topOf("Yes") != null)
                assertTrue("no No row:\n${app.report()}", app.topOf("No") != null)
            }
            assertEquals("opening the card sent input", emptyList<String>(), host.received.toList())
            app.answer("Yes")
            assertEquals("the approval answer reaches the agent exactly once", listOf("enter"), host.received.toList())
            // Completion must not replay the answer.
            app.settle()
            assertEquals("no replay after the command completes", listOf("enter"), host.received.toList())
            assertTrue("the fake host refused a write:\n${app.report()}", host.refused.isEmpty())
        }
    }

    @Test fun openCodeBlockedWithTallPermission() {
        val rows = asset("hd2219/opencode/251-permission-wide.ansi").lines().toMutableList()
        val command = rows.indexOfLast { "git clean" in it }
        check(command >= 0)
        rows[command] = "  ┃  $ echo sample"
        rows.addAll(command + 1, List(63) { "  ┃  echo sample-$it" })
        checkCard("opencode", "blocked", rows.joinToString("\n"), listOf("Allow once", "Always allow", "Reject"))
    }
}
