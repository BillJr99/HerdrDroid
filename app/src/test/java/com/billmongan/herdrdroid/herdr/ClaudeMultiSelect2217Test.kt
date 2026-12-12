package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.17 (Bill: on a Claude multi-select Ask, terminal down arrow does nothing and chat shows
 * no Submit/Next). Q2 of a two-question tabbed dialog ("Hiram ideas", multiSelect, 4 options)
 * at phone width: fully visible, and top-clipped. Both must parse to the same answerable card.
 */
class ClaudeMultiSelect2217Test {
    private fun screen(name: String): String =
        checkNotNull(javaClass.getResource("/captures/claude-2217-multiselect/$name.txt")) { name }.readText()

    private fun card(name: String): Prompt =
        checkNotNull(detectPrompt(screen(name), blocked = true, agent = "claude")) { name }.forCard()

    private fun assertQ2Card(card: Prompt, selected: String, titleOnScreen: Boolean) {
        assertTrue(card.multi)
        if (titleOnScreen) {
            assertTrue(card.question.contains("which ideas should go into the Lodestone plan"))
        } else {
            assertTrue("title scrolled off, no question to keep", card.question.isEmpty())
        }
        assertEquals(
            listOf(
                "[ ] Backup before flash",
                "[ ] RX self-calibration",
                "[ ] Browser flasher",
                "[ ] RX-only tools",
                "Chat about this",
            ),
            card.choices.map { it.label },
        )
        assertEquals(
            "Save the radio's stock flash and factory calibration, and verify each image with " +
                "SHA-256, before flashing (flasher and companion app).",
            card.choices[0].description,
        )
        assertEquals(
            "RFI hunter and solar-flare (SID) monitor; receive only, but they cost firmware space " +
                "you have been saving.",
            card.choices[3].description,
        )
        val action = checkNotNull(card.claudeCheckboxAction) { "Submit/Next action missing" }
        assertEquals("Submit", action.label)
        assertEquals(card.choices.take(4) + action + card.choices.takeLast(1), card.answerRows())
        assertEquals(selected, card.selected)
    }

    @Test fun fullQ2TabParsesFourCheckboxesAndSubmit() {
        assertQ2Card(card("q2-full"), selected = "1", titleOnScreen = true)
    }

    @Test fun clippedQ2TabKeepsVisibleCheckboxesAndSubmit() {
        assertQ2Card(card("q2-clipped"), selected = "2", titleOnScreen = false)
    }

    @Test fun checkboxAndActionKeysMatchTheFocus() {
        val full = card("q2-full")
        assertEquals(listOf("down", "down", "space"), menuKeys(full, full.choices[2]))
        assertEquals(listOf("down", "down", "down", "down", "enter"), menuKeys(full, checkNotNull(full.claudeCheckboxAction)))

        val clipped = card("q2-clipped")
        assertEquals(listOf("down", "space"), menuKeys(clipped, clipped.choices[2]))
        assertEquals(listOf("down", "down", "down", "enter"), menuKeys(clipped, checkNotNull(clipped.claudeCheckboxAction)))
        assertEquals(listOf("up", "space"), menuKeys(clipped, clipped.choices[0]))
    }
}
