package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.TextQuestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.3.8 (hd238-tips-card): an agent's log text that holds a brief's own "Tips for this brief (NAME):"
 * heading and one bullet is prose, never a question card. The real OpenCode permission prompt below
 * it still opens its own card.
 */
class TipsCard238Test {
    /** A made-up brief line and one bullet, in OpenCode's transcript gutter. */
    private val tips = "  ┃  Tips for this brief (sample-tips):\n" +
        "  ┃  - Close a card only with a verified note that names the evidence.\n" +
        "  ┃\n"

    private val dialog = "  ┃  △ Permission required\n" +
        "  ┃  $ sample-tool --run\n" +
        "  ┃   Allow once   Always allow   Reject       ctrl+f fullscreen  ⇆ select  enter confirm\n" +
        "  ┃\n"

    @Test fun aTipsHeadingWithOneBulletOpensNoCard() {
        assertNull(TextQuestion.onScreen(tips, "opencode"))
        assertNull(detectPrompt(tips, blocked = true, agent = "opencode"))
        assertNull(detectPrompt(tips, blocked = false, agent = "opencode"))
    }

    @Test fun thePermissionPromptBelowTheTipsStillOpensItsCard() {
        val screen = tips + dialog
        val p = checkNotNull(detectPrompt(screen, blocked = true, agent = "opencode"))
        assertTrue(p.openCodePermission)
        assertEquals("Permission required", p.question)
        assertEquals(listOf("Allow once", "Always allow", "Reject"), p.choices.map { it.label })
        assertNull(TextQuestion.onScreen(screen, "opencode"))
    }
}
