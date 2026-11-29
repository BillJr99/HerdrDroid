package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.12: the Hermes pane captured idle after a finished turn, its composer showing Hermes's gold
 * italic example prompt ("Research this topic and write me a brief") after "❯" in the "Bot Chat" box
 * (screens/hermes/captured-2.2.12-idle-example, demo names). A placeholder or a finished idle screen is
 * no question on any agent; the real Hermes clarify and approval captured at the same version still are.
 */
class HermesIdlePlaceholder2212Test {
    private fun screen(path: String) = checkNotNull(javaClass.getResource("/screens/$path")) { path }.readText()
    private fun idle(name: String) = screen("hermes/captured-2.2.12-idle-example/$name")

    @Test fun theIdleHermesScreenIsNoQuestion() {
        for (name in listOf("agent-visible.txt", "agent-visible.ansi", "agent-recent.txt")) {
            val s = idle(name)
            val p = detectPrompt(s, blocked = false, agent = "hermes")
            assertNull("$name: ${p?.question}", p)
            val c = assertNotNullComposer(s, name)
            assertFalse("$name: not waiting", c.waiting)
            assertFalse("$name: not busy", c.busy)
            assertFalse(name, hermesScreenWaiting(s))
            assertNull(name, hermesWaitingScreen(s))
            assertFalse(name, showsQuestionDialog(stripAnsi(s)))
        }
    }

    private fun assertNotNullComposer(s: String, name: String): HermesComposer =
        checkNotNull(hermesComposer(s)) { "$name: Hermes's composer is found" }

    @Test fun theItalicExamplePromptIsAPlaceholderNotADraft() {
        val s = idle("agent-visible.ansi")
        assertTrue(s.contains("\u001B[3m\u001B[38;5;136mResearch this topic and write me a brief"))
        assertEquals("", inputLineOf(s, "hermes"))
        assertNull(composerDraftOf(s, "hermes"))
        // The same words typed in the default colour are a draft.
        val typed = s.replace("\u001B[3m\u001B[38;5;136mResearch this topic and write me a brief", "\u001B[0mResearch this topic and write me a brief")
        assertEquals("Research this topic and write me a brief", composerDraftOf(typed, "hermes")?.text)
    }

    @Test fun anIdleHermesPaneStaysIdle() {
        val pane = Pane(id = "w1:p1", tabId = "w1:t1", workspaceId = "w1", agent = "hermes", status = Status.IDLE, title = "", cwd = "/home/demo", tabLabel = "hermes")
        assertEquals(Status.IDLE, markHermesScreen(pane, idle("agent-visible.ansi")).status)
        assertEquals(Status.IDLE, markScreenNeedsYou(listOf(pane), mapOf(pane.id to idle("agent-visible.ansi"))).single().status)
    }

    @Test fun everyAgentsEmptyComposerIsNoQuestion() {
        for (agent in listOf("claude", "codex", "agy", "grok", "hermes", "copilot", "pi", "omp", "kiro", "vibe", "muse", "opencode")) {
            val s = screen("$agent/live-2026-11-20-composer/empty.ansi")
            assertNull("$agent styled", detectPrompt(s, blocked = false, agent = agent))
            assertNull("$agent plain", detectPrompt(stripAnsi(s), blocked = false, agent = agent))
        }
    }

    @Test fun aRealHermesQuestionAndApprovalStillRender() {
        for (ext in listOf("txt", "ansi")) {
            val q = checkNotNull(detectPrompt(idle("pane-clarify-134.visible.$ext"), blocked = false, agent = "hermes")) { "clarify $ext" }
            assertEquals("Which color do you pick?", q.question)
            assertEquals(listOf("1", "2", "3", "4"), q.choices.map { it.keys })
            assertEquals("Other", q.choices.last().label)
            assertTrue(q.hermesClarify)
            val a = detectPrompt(idle("pane-approve-134.visible.$ext"), blocked = false, agent = "hermes")
            assertNotNull("approval $ext", a)
            assertEquals("approval $ext", listOf("Allow once", "Allow for this session", "Add to permanent allowlist", "Deny"),
                a!!.choices.map { it.label })
        }
    }
}
