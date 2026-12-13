package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.17: a Claude composer in "!" (bash) mode, and a helper's view refusing a command send. */
class ClaudeBashMode2217Test {
    private val e = "\u001B"
    private fun box(row: String) = "  ╭──────────────────────────────────────────────╮\n  │ $row" + " ".repeat(40 - row.length) + "│\n  ╰──────────────────────────────────────────────╯"

    @Test fun aBangLeadIsBashMode() {
        assertTrue(claudeBashModeComposer(box("! ls")))
        assertTrue(claudeBashModeComposer(box("!")))
        assertTrue(claudeBashModeComposer("────────────────────────\n! ls\n────────────────────────"))
        assertTrue(claudeBashModeComposer("────────────────────────\n!\n────────────────────────"))
        assertFalse(claudeBashModeComposer(box("❯ ")))
        assertFalse(claudeBashModeComposer(box("❯ hello")))
    }

    @Test fun typedBangTextIsADraft() {
        val s = box("! ls")
        assertEquals("! ls", composerDraftOf(s, "claude")?.text)
        assertEquals("! ls", paneDraftOf(s, "claude")?.text)
        assertEquals(null, composerDraftOf(box("!"), "claude"))
    }

    @Test fun theHelperViewRefusesACommand() {
        val screen = checkNotNull(javaClass.getResource("/screens/claude/subagent-view-2.1.341/subagent-view.txt")) { "fixture" }.readText()
        assertNotNull(claudeSubagentView(screen))
        // submitBangCommand's helper-view refusal is a pure decision on the viewport.
        assertEquals(true, bangCommandRefusesHelperView(screen))
    }

    @Test fun theMainViewDoesNotRefuseACommand() {
        val screen = checkNotNull(javaClass.getResource("/screens/claude/subagent-view-2.1.341/main-view.txt")) { "fixture" }.readText()
        assertEquals(false, bangCommandRefusesHelperView(screen))
    }

    @Test fun typedBangCommandMatchesSingleLineSupportedAgentOnly() {
        assertTrue(isTypedBangCommand("claude", "! ls"))
        assertTrue(isTypedBangCommand("claude", "  ! git status  "))
        assertFalse(isTypedBangCommand("claude", "hello"))
        assertFalse(isTypedBangCommand("claude", "!"))
        assertFalse(isTypedBangCommand("claude", "! "))
        assertFalse(isTypedBangCommand("claude", "! ls\npwd"))
        assertTrue(isTypedBangCommand("codex", "! ls"))
        assertFalse(isTypedBangCommand("hermes", "! ls"))
    }
}
