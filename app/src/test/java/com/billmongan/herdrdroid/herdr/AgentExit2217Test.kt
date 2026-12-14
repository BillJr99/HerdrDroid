package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.17 (card hd2217-agent-exited): a pane whose agent quit to a shell. The banner may show only when herdr now
 * reports no agent for a pane that had one and the screen ends at a shell prompt, and Restart sends the per-agent
 * resume launch from its registry, never free text.
 */
class AgentExit2217Test {
    private fun screen(name: String) =
        checkNotNull(javaClass.getResource("/captures/hd2217-agent-exited/$name")).readText()

    private fun pane(agent: String?, status: Status = Status.IDLE, terminalId: String? = "t1", session: String? = null) = Pane(
        id = "w1:p1", tabId = "w1:t1", workspaceId = "w1", agent = agent,
        status = status, title = agent?.let { "$it fixture" } ?: "fixture", cwd = "/fixture",
        tabLabel = "tab", scrollOffset = 0, sessionId = session, terminalId = terminalId,
    )

    // Real-shaped shell prompts after an agent quit (names and paths replaced).

    @Test fun copilotQuittingToAShellIsDetected() {
        val exit = detectAgentExit(pane("copilot"), null, Status.IDLE, "t1", screen("fixture-copilot-shell.txt"))
        assertNotNull(exit)
        assertEquals("copilot", exit!!.agent)
        assertEquals("Copilot", exit.agentName)
    }

    @Test fun junieQuittingToAShellIsDetected() {
        val exit = detectAgentExit(pane("junie", session = "0199abcdef"), null, Status.DONE, "t1", screen("fixture-junie-shell.txt"))
        assertNotNull(exit)
        assertEquals("junie", exit!!.agent)
        assertEquals("0199abcdef", exit.sessionId)
    }

    @Test fun herdrSayingShellCountsAsNoAgent() {
        assertNotNull(detectAgentExit(pane("copilot"), "shell", Status.UNKNOWN, "t1", screen("fixture-copilot-shell.txt")))
    }

    @Test fun aPaneThatNeverHadAnAgentHasNoBanner() {
        assertNull(detectAgentExit(pane(null), null, Status.IDLE, "t1", screen("fixture-copilot-shell.txt")))
    }

    @Test fun anAgentStillRunningIsNotAnExit() {
        assertNull(detectAgentExit(pane("copilot"), "copilot", Status.IDLE, "t1", screen("fixture-copilot-shell.txt")))
    }

    @Test fun aWorkingOrWaitingPaneIsNotAnExit() {
        assertNull(detectAgentExit(pane("copilot"), null, Status.WORKING, "t1", screen("fixture-copilot-shell.txt")))
        assertNull(detectAgentExit(pane("copilot"), null, Status.NEEDS_YOU, "t1", screen("fixture-copilot-shell.txt")))
    }

    @Test fun anotherTerminalInThePaneIsNotTheSameAgentLeaving() {
        assertNull(detectAgentExit(pane("copilot"), null, Status.IDLE, "t2", screen("fixture-copilot-shell.txt")))
    }

    @Test fun aScreenThatIsNotAShellPromptIsNotAnExit() {
        assertNull(detectAgentExit(pane("copilot"), null, Status.IDLE, "t1", null))
        assertNull(detectAgentExit(pane("copilot"), null, Status.IDLE, "t1", ""))
        assertNull(detectAgentExit(pane("copilot"), null, Status.IDLE, "t1", "still drawing…\n"))
    }

    // The restart registry: each agent's own documented resume launch, and nothing else.

    @Test fun copilotRestartsWithItsOwnResumeFlag() {
        val last = resumeLaunch("copilot", null)
        assertNotNull(last)
        assertEquals("copilot", last!!.kind)
        assertEquals(listOf("--resume"), last.args)
        val byId = resumeLaunch("copilot", "0199abcdef-1234")
        assertEquals(listOf("--resume", "0199abcdef-1234"), byId!!.args)
    }

    @Test fun junieRestartsWithItsOwnResumeFlag() {
        val last = resumeLaunch("junie", null)
        assertNotNull(last)
        assertNull(last!!.kind)
        assertEquals("junie", last.executable)
        assertEquals(listOf("--resume"), last.args)
        val byId = resumeLaunch("junie", "0199abcdef-1234")
        assertEquals(listOf("--resume", "--session-id=0199abcdef-1234"), byId!!.args)
    }

    @Test fun aFreeTextSessionIdIsNeverTyped() {
        // Too short or starting with an option is refused, so the safe most-recent launch goes instead.
        assertEquals(listOf("--resume"), resumeLaunch("copilot", "--rm-rf")!!.args)
        assertEquals(listOf("--resume"), resumeLaunch("copilot", "x")!!.args)
        assertEquals(listOf("--resume", "--session-id=0199abcdef-1234"), resumeLaunch("junie", "0199abcdef-1234")!!.args)
    }

    // Prune gating (agy M1): only a complete inventory may drop exited-pane state.

    private fun banner(): AgentExitBanner = AgentExitBanner(
        scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
        foreground = { true },
        acquire = { null },
        closing = { false },
        send = { _, _, _, _, _, _, _, _ -> Herdr.UpdateRestart.Started },
        read = {},
    )

    @Test fun partialPollDoesNotPruneExitedState() {
        val b = banner()
        b.remember("srv|w1:p1", pane("copilot"))
        b.remember("srv|w1:p1", pane(null))
        // An omitted pane on a partial poll must keep its exited state.
        b.prune("srv", emptySet(), complete = false)
        assertTrue(b.hasLastAgent("srv|w1:p1"))
        // A complete poll without the pane prunes it.
        b.prune("srv", emptySet(), complete = true)
        assertEquals(false, b.hasLastAgent("srv|w1:p1"))
    }

    @Test fun anAgentWithNoKnownResumeLaunchOffersNone() {
        assertNull(resumeLaunch("gemini", null))
        assertNull(resumeLaunch("kiro", null))
        assertNull(resumeLaunch(null, null))
    }
}
