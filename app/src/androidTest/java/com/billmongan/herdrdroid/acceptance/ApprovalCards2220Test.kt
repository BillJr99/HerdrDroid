package com.billmongan.herdrdroid.acceptance

import androidx.compose.ui.test.junit4.createEmptyComposeRule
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

    @Test fun openCodeBlockedWithTallPermission() {
        val rows = asset("hd2219/opencode/251-permission-wide.ansi").lines().toMutableList()
        val command = rows.indexOfLast { "git clean" in it }
        check(command >= 0)
        rows[command] = "  ┃  $ echo sample"
        rows.addAll(command + 1, List(63) { "  ┃  echo sample-$it" })
        checkCard("opencode", "blocked", rows.joinToString("\n"), listOf("Allow once", "Always allow", "Reject"))
    }
}
