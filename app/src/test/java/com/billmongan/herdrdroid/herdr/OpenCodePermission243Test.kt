package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodePermission243Test {
    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/fixtures/$name-243.ansi")).readText()

    @Test fun clippedPermissionFooterKeepsAllThreeActionsInChat() {
        val screen = fixture("opencode-narrow-visible")
        for (agent in listOf("opencode", "opencode-ursinus")) {
            val card = checkNotNull(detectPrompt(screen, blocked = true, agent = agent))
            assertTrue(agent, card.openCodePermission)
            assertFalse("$agent should show the captured permission in Chat", card.terminalReview)
            assertEquals(listOf("Allow once", "Always allow", "Reject"), card.choices.map { it.label })
            assertEquals("1", card.selected)
            assertEquals(listOf("enter"), menuKeys(card, card.choices[0]))
            assertEquals(listOf("right", "enter"), menuKeys(card, card.choices[1]))
            assertEquals(listOf("esc"), menuKeys(card, card.choices[2]))
        }
    }

    @Test fun expandedPermissionUsesTheVisibleRejectButton() {
        val screen = fixture("opencode-fullscreen-visible")
        val card = checkNotNull(detectPrompt(screen, blocked = true, agent = "opencode"))
        assertFalse(card.terminalReview)
        assertEquals(listOf("right", "right", "enter"), menuKeys(card, card.choices.last()))
    }

    @Test fun anInteriorOrIncompleteHintStaysInTerminalReview() {
        val screen = stripAnsi(fixture("opencode-narrow-visible"))
        val badFrames = listOf(
            screen.replace("confir", "confir "),
            screen.replace("confir", "confi"),
            screen.replace("Reject", "Rejec"),
        )
        for (bad in badFrames) {
            val card = checkNotNull(detectPrompt(bad, blocked = true, agent = "opencode"))
            assertTrue(card.terminalReview)
            assertTrue(card.choices.isEmpty())
        }
    }

    @Test fun twoButtonsNeedAUniqueMatchToTheStyledFrame() {
        val screen = fixture("opencode-narrow-visible").lineSequence().joinToString("\n") { row ->
            if ("fullscreen" in row) stripAnsi(row) + "m" else row.replace("  Always allow", "")
        }
        val card = checkNotNull(detectPrompt(screen, blocked = true, agent = "opencode"))
        assertEquals(listOf("Allow once", "Reject"), card.choices.map { it.label })
        assertEquals("1", card.selected)
        val noStyle = checkNotNull(detectPrompt(stripAnsi(screen), true, "opencode"))
        assertNull(noStyle.selected)
        assertNull(menuKeys(noStyle, noStyle.choices.first()))
    }

}
