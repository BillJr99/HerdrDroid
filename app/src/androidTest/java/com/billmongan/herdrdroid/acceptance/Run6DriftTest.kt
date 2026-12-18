package com.billmongan.herdrdroid.acceptance

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import org.junit.Rule
import org.junit.Test

internal class Run6DriftTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun drift(agent: String, d: Dialog) {
        val host = RecordingHost(agent, asset(d.asset), "blocked")
        OpenApp(rule, host).use { app ->
            app.untilShown("the card") { checkNotNull(app.topOf(d.pick)) }
            app.send("Report this when you are done")
            app.settle()
            println("DRIFT $agent " + app.run6Drift(d.pick).lines().joinToString("\nDRIFT $agent "))
        }
    }
    @Test fun claude() = drift("claude", AGENT_CASES.single { it.agent == "claude" }.question!!)
    @Test fun codex() = drift("codex", AGENT_CASES.single { it.agent == "codex" }.question!!)
    @Test fun grok() = drift("grok", AGENT_CASES.single { it.agent == "grok" }.approval!!)

    /** Row 1's own steps at the bottom of the chat with the keyboard open: what does each drag do to the list? */
    @Test fun keyboardOpenDrag() {
        for (agent in listOf("claude", "pi")) for (from in listOf(0.5f, 0.1f)) {
            val d = AGENT_CASES.single { it.agent == agent }.approval!!
            OpenApp(rule, RecordingHost(agent, asset(d.asset), "blocked")).use { app ->
                app.untilShown("the card") { checkNotNull(app.topOf(d.pick)) }
                app.settle(1_500)
                app.send("Report this when you are done")
                app.until("the message to wait") { app.vm.pendingSends.isNotEmpty() }
                repeat(6) { println("KEYBOARD $agent from $from no $it " + app.dragProbe(d.pick, 0.35f, from)) }
            }
        }
    }
}
