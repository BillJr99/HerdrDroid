package com.billmongan.herdrdroid.acceptance

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Release acceptance row 1: a message typed in Chat reaches each agent kind exactly once when the agent is idle,
 * while it works, after its question is answered and after its approval is given. While a dialog is open the message
 * waits, visibly, and none of it is typed into the dialog.
 */
@RunWith(Parameterized::class)
internal class ChatSendAcceptanceTest(private val agent: String, private val state: String) {
    @get:Rule val rule = createEmptyComposeRule()
    private val case = AGENT_CASES.single { it.agent == agent }
    private val message = "Report the $state check for $agent"

    @Test fun theMessageReachesTheAgentOnce() {
        val dialog = when (state) { "question" -> case.question; "approval" -> case.approval; else -> null }
        val host = when {
            dialog != null -> RecordingHost(agent, asset(dialog.asset), "blocked")
            state == "working" -> RecordingHost(agent, asset(case.working), "working")
            else -> RecordingHost(agent, asset(case.idle), "idle")
        }
        val menu = dialog?.menu()
        val picked = mutableListOf<String>()
        host.react = { entry ->
            if (message in entry) {
                assertTrue("a message was typed into an open dialog", dialog == null || picked.isNotEmpty())
                host.screen = asset(case.working); host.status = "working"
            } else if (menu != null && picked.isEmpty()) menu.press(entry)?.let {
                picked += it
                host.screen = asset(case.idle); host.status = "idle"
            }
        }
        OpenApp(rule, host).use { app ->
            fun delivered() = host.received.count { message in it }
            fun held() = app.vm.pendingSends.any { it.text == message && !it.held.isNullOrBlank() }
            if (dialog != null) app.untilShown("the card") { assertTrue(app.has(dialog.pick)) }
            app.send(message)
            if (dialog != null) {
                app.settle()
                assertEquals("nothing goes while the dialog is open\n${app.report()}", emptyList<String>(), host.received.toList())
                assertTrue("the waiting message is not shown\n${app.report()}", app.has(message))
                app.answer(dialog.pick, dialog.asks)
                assertEquals(app.report(), listOf(dialog.pick), picked.toList())
            } else if (state == "working") {
                app.until("the message to go out or be held with a reason") { delivered() > 0 || held() }
                if (delivered() == 0) app.untilShown("the held message") { assertTrue(app.has(message)) }
                if (delivered() == 0) { host.screen = asset(case.idle); host.status = "idle" }
            }
            app.until("the message to reach the agent", 60_000) { delivered() > 0 }
            app.settle()
            assertEquals("delivered once\n${app.report()}", 1, delivered())
            assertEquals("unknown commands\n${app.report()}", emptyList<String>(), host.unknown.filter { "'p1'" in it && "send" in it })
        }
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0} {1}")
        fun cases(): List<Array<String>> = AGENT_CASES.flatMap { c ->
            listOfNotNull("idle", "working", "question".takeIf { c.question != null }, "approval".takeIf { c.approval != null })
                .map { arrayOf(c.agent, it) }
        }
    }
}
