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

    /** With the keyboard open after a message: does a finger drag move the chat, and does it stay? */
    @Test fun keyboardOpenDrag() {
        for (agent in listOf("claude", "pi")) {
            val d = AGENT_CASES.single { it.agent == agent }.approval!!
            OpenApp(rule, RecordingHost(agent, asset(d.asset), "blocked")).use { app ->
                app.untilShown("the card") { checkNotNull(app.topOf(d.pick)) }
                app.settle(1_500)
                for (keyboard in listOf("before", "open", "hidden")) {
                    if (keyboard == "open") { app.send("Report this when you are done"); app.settle(6_000) }
                    if (keyboard == "hidden") { app.hideKeyboard(); app.settle(2_000) }
                    for (part in listOf(0.35f, 0.8f, 0.35f)) println("KEYBOARD $agent $keyboard " + app.dragProbe(d.pick, part))
                }
            }
        }
    }
}
