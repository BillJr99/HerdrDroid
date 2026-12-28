package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.17 (the user: on a Claude multi-select Ask, terminal down arrow does nothing and chat shows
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
        val clipped = card("q2-clipped")
        assertQ2Card(clipped, selected = "2", titleOnScreen = false)
        assertFalse(
            "clipped multi-select must not be terminalReview so PromptCard draws toggles and Submit",
            clipped.terminalReview,
        )
    }

    @Test fun clippedCheckboxWithTypedOptionStaysTerminalReview() {
        val frame = listOf(
            "│ wrapped heading fragment",
            "❯ 1. [ ] Option 4.1",
            "  2. [ ] Option 4.2",
            "  3. [ ] Type something",
            "     Submit",
            "────────────────────────────────────────────────────",
            "  4. Chat about this",
            "",
            "Enter to select · Tab/Arrow keys to navigate · Esc to cancel",
        )
        assertNull(
            "clipped checkbox dialog with a checkbox Type something row stays a terminal review",
            claudeClippedCheckboxCard(frame),
        )
    }

    @Test fun focusedSubmitClippedMultiSelectIsNotAReview() {
        val frame = listOf(
            "│ Choose which deployment targets to enable now.",
            "  1. [ ] Alpha",
            "  2. [x] Beta",
            "❯ Next",
            "────────────────────────────────────────────────────",
            "  3. Chat about this",
            "",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        )
        val frameText = frame.joinToString("\n")
        val parsed = checkNotNull(withLoggedAskReview(detectPrompt(frameText, blocked = true, agent = "claude"), frameText, null))
        assertFalse(
            "a clipped multi-select with focused Next must be an answerable card, not a terminal review",
            parsed.terminalReview,
        )
        assertTrue(parsed.question.contains("Choose which deployment targets to enable now."))
        assertTrue(parsed.multi)
        assertEquals(CLAUDE_CHECKBOX_ACTION, parsed.selected)
        val action = checkNotNull(parsed.claudeCheckboxAction)
        assertEquals("Next", action.label)
        assertEquals(listOf("enter"), menuKeys(parsed, action))
        assertEquals(listOf("up", "space"), menuKeys(parsed, parsed.choices[1]))
        val rowFocused = frame.mapIndexed { i, row ->
            when (i) {
                3 -> "  Next"
                1 -> "❯$row"
                else -> row
            }
        }
        val rowCard = checkNotNull(claudeClippedCheckboxCard(rowFocused))
        assertFalse("row focus keeps the clipped-checkbox card answerable", rowCard.terminalReview)
        assertEquals("1", rowCard.selected)

        // With the question completely scrolled off (no heading row above option 1) and Submit focused,
        // detectPrompt must still return an answerable multi-select card, never a terminal review.
        val headless = listOf(
            "  1. [ ] Alpha",
            "  2. [x] Beta",
            "❯ Submit",
            "────────────────────────────────────────────────────",
            "  3. Chat about this",
            "",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        )
        val headlessParsed = checkNotNull(detectPrompt(headless.joinToString("\n"), blocked = true, agent = "claude"))
        assertFalse("headless clipped multi-select with focused Submit must not fall back to terminalReview",
            headlessParsed.terminalReview)
        assertTrue(headlessParsed.multi)
        assertEquals(CLAUDE_CHECKBOX_ACTION, headlessParsed.selected)
        val submitAction = checkNotNull(headlessParsed.claudeCheckboxAction)
        assertEquals("Submit", submitAction.label)
        assertEquals(listOf("enter"), menuKeys(headlessParsed, submitAction))
        assertEquals(listOf("up", "space"), menuKeys(headlessParsed, headlessParsed.choices[1]))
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

    @Test fun clippedMultiSelectConfirmsInTwoReads() {
        val raw = screen("q2-clipped")
        val clipped = checkNotNull(withLoggedAskReview(card("q2-clipped"), raw, null)).forCard()
        val read = questionRead(raw, clipped, "claude", null, blocked = true)
        assertTrue("clipped checkbox card must be topped even after withLoggedAskReview", read.topped)
        assertTrue("clipped checkbox card must be complete even after withLoggedAskReview", read.complete)
        val confirm = QuestionConfirm()
        assertEquals(CardShows.READING, confirm.decide("s|p1", read).shows)
        assertEquals(CardShows.CARD, confirm.decide("s|p1", read).shows)
    }
}
