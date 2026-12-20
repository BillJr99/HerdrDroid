package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.20 (Bill: "OpenCode blocked approval did not render in Chat"): a real OpenCode 2.5.x
 * "△ Permission required" dialog for a BLOCKED long chain (`set -e ... | sudo tee ...`),
 * read from a pane with `herdr pane read --source recent --format ansi` (user name replaced).
 * The buttons and the "ctrl+f fullscreen ⇆ select enter confirm" hints share one row.
 * The pane-to-card path (detectPrompt, blocked, agent opencode) must yield an answerable Chat
 * card with the safe labels, never a terminal-review-only fallback, and a plain (unstyled)
 * frame must not preselect an approving answer.
 */
class OpenCodePermission2220Test {
    private fun screen() =
        checkNotNull(javaClass.getResource("/captures/hd2220/opencode/permission-blocked-longchain.ansi")) { "fixture" }.readText()

    private fun card() = checkNotNull(detectPrompt(screen(), blocked = true, agent = "opencode")) { "blocked long-chain permission did not parse" }.forCard()

    @Test fun openCodeBlockedLongChainMakesAnAnswerableCard() {
        val p = card()
        assertFalse("blocked permission must not be terminal-review-only", p.terminalReview)
        assertTrue(p.openCodePermission)
        assertEquals("Permission required", p.question.lines().first())
        assertEquals(listOf("Allow once", "Always allow", "Reject"), p.choices.map { it.label })
    }

    @Test fun openCodeBlockedLongChainShowsTheCommand() {
        val p = card()
        assertTrue(p.question + p.parts, (p.question + p.parts).contains("mkdir"))
        assertTrue(p.question + p.parts, (p.question + p.parts).contains("groups.rs"))
    }

    @Test fun openCodeBlockedLongChainAnswersSendTheDialogKeys() {
        val p = card()
        assertEquals(listOf("enter"), menuKeys(p, p.choices.single { it.label == "Allow once" }))
        assertEquals(listOf("right", "enter"), menuKeys(p, p.choices.single { it.label == "Always allow" }))
        assertEquals(listOf("esc"), menuKeys(p, p.choices.single { it.label == "Reject" }))
    }

    @Test fun openCodeBlockedLongChainPlainFramePreselectsNothing() {
        assertNull("plain frame must not approve blindly", card().selected)
    }
}
