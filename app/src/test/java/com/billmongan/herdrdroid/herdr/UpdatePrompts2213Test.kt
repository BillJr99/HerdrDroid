package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.13 (the user, 2026-12-02: "make sure herdrdroid correctly parses update requests from agent terminal views and
 * lets me respond to them as cards"). codex-0.172-update.ansi is codex-cli 0.172.0's own screen, read from its pane
 * on 2026-12-02 (only the dialog was on screen). Vibe's release dialog is the 2.2.11 derived capture.
 */
class UpdatePrompts2213Test {
    private fun res(p: String) = checkNotNull(javaClass.getResource(p)).readText().replace("\r", "")
    private val codex = res("/screens/update-2.2.13/codex-0.172-update.ansi")
    private val vibe = res("/screens/vibe/derived-2.2.11/release.ansi")

    @Test fun codexUpdateIsACardWithItsThreeOptions() {
        val p = checkNotNull(detectPrompt(stripAnsi(codex), blocked = true, agent = "codex"))
        assertTrue(p.question, p.question.startsWith("Update available · 0.172.0 to 0.173.0"))
        assertEquals(listOf("1", "2", "3"), p.choices.map { it.keys })
        assertTrue(p.choices[0].label.startsWith("Update now (runs `sh -c"))
        assertEquals(listOf("Skip", "Skip until next version"), p.choices.drop(1).map { it.label })
        assertEquals("1", p.selected)
        assertTrue(p.updateAvailable)
    }

    @Test fun codexUpdateMarksThePaneBlockedOnAnUpdate() {
        assertEquals("an update prompt is open", codexNeedsYouReason(codex))
    }

    @Test fun vibeReleaseIsAnUpdateCardWithArrowKeyedButtons() {
        val p = checkNotNull(detectPrompt(vibe, blocked = true, agent = "vibe"))
        assertTrue(p.vibeRelease)
        assertTrue(p.updateAvailable)
        assertEquals(listOf("Update now", "Continue with current version"), p.choices.map { it.label })
        assertTrue(p.horizontal)
        assertEquals("an update prompt is open", vibeNeedsYouReason(vibe))
    }

    private fun pane(agent: String, status: Status) =
        Pane(id = "p1", tabId = "t", workspaceId = "w", agent = agent, status = status, title = agent, cwd = "/w", tabLabel = agent)

    @Test fun aPaneHerdrCallsBlockedIsMarkedUpdateWaitingFromItsScreen() {
        val blocked = pane("codex", Status.NEEDS_YOU)
        assertEquals(listOf(blocked), updateReadable(listOf(blocked, pane("claude", Status.NEEDS_YOU))))
        val marked = markScreenNeedsYou(listOf(blocked), mapOf("p1" to codex)).single()
        assertTrue(marked.updatePrompt)
        assertEquals(Status.NEEDS_YOU, marked.status)
        assertFalse(markScreenNeedsYou(listOf(blocked), mapOf("p1" to "Allow command?\n")).single().updatePrompt)
        // herdr says idle: the screen alone marks it, with the update label.
        val idle = markScreenNeedsYou(listOf(pane("vibe", Status.IDLE)), mapOf("p1" to vibe)).single()
        assertEquals(Status.NEEDS_YOU, idle.status)
        assertTrue(idle.updatePrompt)
    }

    @Test fun ordinaryCodexAndVibeScreensAreNotUpdates() {
        val prose = "Update available · 0.172.0 → 0.173.0 was mentioned in chat\n› 1. not a dialog\n"
        assertNull(detectPrompt(prose, blocked = false, agent = "codex"))
        assertNull(codexNeedsYouReason(prose))
        assertNull(vibeNeedsYouReason("A new Vibe release is available, the docs said.\n"))
    }
}
