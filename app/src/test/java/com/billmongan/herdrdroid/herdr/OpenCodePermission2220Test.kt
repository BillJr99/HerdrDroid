package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.20 (the user: "OpenCode blocked approval did not render in Chat"): sanitized plain layout (gutters,
 * no ANSI styles) of a real OpenCode 2.5.x "△ Permission required" dialog for a BLOCKED long chain
 * (`set -e`, then `mkdir`/`cp` wrapped over several rows). The buttons and the
 * "ctrl+f fullscreen ⇆ select enter confirm" hints share one row. The pane-to-card path
 * (detectPrompt, blocked, agent opencode) must yield an answerable Chat card with the safe labels,
 * never a terminal-review-only fallback. A plain frame carries no focus read, so it must not
 * preselect an approving answer and its approving keys must stay unavailable (no blind approval);
 * only Esc (reject) answers it. The styled focus path (Enter, Right) is covered on the styled
 * 2.5.1 capture, which carries the highlight.
 */
class OpenCodePermission2220Test {
    private fun screen() =
        checkNotNull(javaClass.getResource("/captures/hd2220/opencode/permission-blocked-longchain.ansi")) { "fixture" }.readText()

    private fun styledScreen() =
        checkNotNull(javaClass.getResource("/captures/hd2219/opencode/251-permission-wide.ansi")) { "styled 251 wide" }.readText()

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

    @Test fun openCodeBlockedLongChainPlainFrameApprovesNothingBlindly() {
        val p = card()
        assertNull("plain frame must not preselect an answer", p.selected)
        assertNull("no Enter without a focus read", menuKeys(p, p.choices.single { it.label == "Allow once" }))
        assertNull("no Right without a focus read", menuKeys(p, p.choices.single { it.label == "Always allow" }))
        assertEquals("Esc still rejects", listOf("esc"), menuKeys(p, p.choices.single { it.label == "Reject" }))
    }

    @Test fun openCodeStyledPermissionAnswersSendTheDialogKeys() {
        val p = checkNotNull(detectPrompt(styledScreen(), blocked = true, agent = "opencode")) { "styled 251 wide did not parse" }.forCard()
        assertEquals("1", p.selected)
        assertEquals(listOf("enter"), menuKeys(p, p.choices.single { it.label == "Allow once" }))
        assertEquals(listOf("right", "enter"), menuKeys(p, p.choices.single { it.label == "Always allow" }))
        assertEquals(listOf("esc"), menuKeys(p, p.choices.single { it.label == "Reject" }))
    }
}
