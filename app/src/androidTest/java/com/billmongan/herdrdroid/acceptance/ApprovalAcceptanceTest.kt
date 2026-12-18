package com.billmongan.herdrdroid.acceptance

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Release acceptance row 4: Allow and Deny on each agent's approval card pick that row in the agent's own dialog, once. */
@RunWith(Parameterized::class)
internal class ApprovalAcceptanceTest(private val agent: String, private val answer: String) {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun theAnswerReachesTheAgentOnce() {
        val case = AGENT_CASES.single { it.agent == agent }
        val dialog = checkNotNull(case.approval)
        val host = RecordingHost(agent, asset(dialog.asset), "blocked")
        val menu = dialog.menu()
        val picked = mutableListOf<String>()
        host.react = { entry ->
            if (picked.isNotEmpty()) picked += "after the dialog closed: $entry"
            else menu.press(entry)?.let { picked += it; host.screen = asset(case.idle); host.status = "idle" }
        }
        val label = if (answer == "allow") dialog.pick else dialog.deny
        OpenApp(rule, host).use { app ->
            app.answer(label)
            app.settle()
            assertEquals(app.report(), listOf(label), picked.toList())
        }
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0} {1}")
        fun cases(): List<Array<String>> = AGENT_CASES.filter { it.approval != null }
            .flatMap { c -> listOf(arrayOf(c.agent, "allow"), arrayOf(c.agent, "deny")) }
    }
}
