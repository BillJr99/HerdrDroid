package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** Exercise the production send path with a recording command transport and simulated pane transitions. */
@RunWith(AndroidJUnit4::class)
class ChatTransportMatrixTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val agents = listOf(
        "claude", "codex", "pi", "omp", "grok", "agy", "copilot", "hermes", "opencode",
        "gemini", "cursor", "amp", "kiro", "vibe", "muse", "freehand", "junie",
    )

    private fun screen(agent: String, state: String): String {
        val file = when {
            agent == "hermes" -> "sim-$state"
            agent == "opencode" && state == "approval" -> "permission"
            agent == "claude" && state == "question" -> "multiselect-q1"
            else -> state
        }
        val resource = javaClass.getResource("/screens/$agent/sim/$file.ansi")
        if (resource != null) {
            val text = resource.readText().replace("\r", "")
            return if (agent == "hermes" && state == "idle")
                text.replace("❯ Research this topic and write me a brief", "❯ ") else text
        }
        // For agents without a screen in the simulation corpus, exercise the reported pane status.
        return when (state) {
            "question" -> "Choose a color\n❯ 1. Red\n  2. Blue"
            "approval" -> "Do you want to proceed?\n❯ 1. Yes\n  2. No"
            "working" -> "Working… (esc to interrupt)\n❯ "
            "idle" -> "❯ "
            else -> error("Unknown frame: $state")
        }
    }

    private fun verify(state: String, initial: Status) {
        for (agent in agents) {
            val message = "send $agent $state"
            val f = SendNowVm227Test.Fixture(agent, screen(agent, state))
            try {
                with(f) {
                    status(initial)
                    shown()
                    vm.sendMessage(checkNotNull(vm.pane("p1")), message)
                    drainUntil { writes.isNotEmpty() || vm.pendingSends.any { it.waiting && it.text == message } }
                    if (initial == Status.NEEDS_YOU) {
                        assertTrue("$message was typed into a dialog: $writes", writes.isEmpty())
                        assertTrue(message, vm.pendingSends.single { it.text == message }.waiting)
                        frame = screen(agent, "idle")
                        status(Status.IDLE)
                        shown()
                        drainUntil { writes.any { message in it } }
                    } else {
                        val reason = vm.pendingSends.firstOrNull { it.text == message }?.held
                        assertTrue("$message held=$reason must write before a frame change: $writes", writes.any { message in it })
                    }
                    drain(200)
                    // The fixture records the entire shell fallback for Vibe's agent prompt.
                    val recorded = writes.map {
                        if (agent == "vibe" && it.startsWith("prompt:'"))
                            it.replaceFirst("prompt:'", "prompt:").substringBefore("' 2>&1)") else it
                    }
                    // The fixture records a chained clear and prompt as one command after the first pane id.
                    val expected = if (agent == "copilot" || agent == "omp")
                        "prompt:ctrl+u' && '/fixture/herdr' 'agent' 'prompt' 'p1' '$message"
                    else "prompt:$message"
                    assertEquals(message, listOf(expected), recorded)
                }
            } finally {
                f.vm.clearForTest()
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
    }

    @Test fun idle() = verify("idle", Status.IDLE)
    @Test fun working() = verify("working", Status.WORKING)
    @Test fun afterQuestion() = verify("question", Status.NEEDS_YOU)
    @Test fun afterApproval() = verify("approval", Status.NEEDS_YOU)
}
