package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * 2.2.17: Claude Code 2.1.339's plain tab bar ("Ask  Colour   Shape   Submit") in the dialogs the real
 * captures (tabbar-q1.ansi, tabbar-q2.ansi) do not cover: a tall dialog that scrolled, the Submit review
 * step, and a multi-select. The fixtures named `simulated-*` in captures/hd2217/claude are NOT real
 * captures: they are built from the real ones (same SGR, margins, rule and footer) with the extra rows
 * Claude Code's documented layouts add, and exist only because a throwaway real capture was not taken.
 */
class PlainBarVariants2217Test {
    private fun cap(n: String) = checkNotNull(javaClass.getResource("/captures/hd2217/claude/$n.ansi")) { n }.readText().replace("\r", "")

    @Test fun tallPlainBarDialogRecoversFromScrollback() {
        val visible = cap("simulated-tall-plainbar-visible")
        val full = cap("simulated-tall-plainbar-full")
        val base = detectPrompt(visible, blocked = true, agent = "claude")
        assertTrue("clipped plain-bar Ask needs recovery: $base", claudeTallAskNeedsRecovery(stripAnsi(visible), base))
        val history = "  Earlier assistant output above the question.\n$full"
        val rebuilt = checkNotNull(runBlocking {
            completeTallDialogStyled(visible, blocked = true, version = null, ask = null, tool = null) { n ->
                history.lines().takeLast(n).joinToString("\n")
            }
        })
        assertTrue(isVerifiedTallAsk(rebuilt.plain))
        val card = checkNotNull(detectPrompt(rebuilt.plain, blocked = true, agent = "claude")).forCard()
        assertTrue(card.claudeAsk)
        assertFalse(card.topOffScreen)
        assertTrue(card.question.contains("Pick a colour?"))
        assertEquals(listOf("Red", "Blue", "Green", "Amber", "Violet", "Teal", "Coral", "Slate", "Type something else"), card.choices.map { it.label })
        assertEquals("6", card.selected)
        assertEquals(listOf("Colour", "Shape", "Submit"), card.shownParts().tabs.map { it.title })
        assertEquals(listOf(true, false, false), card.shownParts().tabs.map { it.current })
    }

    @Test fun submitReviewStepOfAPlainBarIsACard() {
        val raw = cap("simulated-submit-plainbar")
        val card = checkNotNull(detectPrompt(raw, blocked = true, agent = "claude")).forCard()
        assertEquals(listOf("Submit answers", "Cancel"), card.choices.map { it.label })
        assertEquals("1", card.selected)
        assertEquals(listOf("enter"), menuKeys(card, card.choices[0]))
        assertEquals(listOf("down", "enter"), menuKeys(card, card.choices[1]))
        val tabs = card.shownParts().tabs
        assertEquals(listOf("Colour", "Shape", "Submit"), tabs.map { it.title })
        assertEquals(listOf(false, false, true), tabs.map { it.current })
        assertEquals(listOf(true, true, false), tabs.map { it.done })
        assertTrue(card.question, card.question.contains("Review your answers") || card.shownParts().blocks.any { it.text.contains("Review your answers") })
    }

    @Test fun multiSelectOfAPlainBarIsACheckboxCard() {
        for ((name, labels, sel) in listOf(
            Triple("simulated-checkbox-plainbar", listOf("[ ] Name", "[ ] Summary", "[ ] Example", "[ ] Type something else", "Next"), "1"),
            Triple("simulated-checkbox-plainbar-checked", listOf("[✔] Name", "[ ] Summary", "[ ] Example", "[ ] Type something else", "Next"), "2"),
        )) {
            val p = checkNotNull(detectPrompt(cap(name), blocked = true, agent = "claude")) { name }
            assertNotNull("$name checkbox action", p.claudeCheckboxAction)
            val card = p.forCard()
            assertEquals(name, labels, card.choices.map { it.label })
            assertEquals(name, sel, card.selected)
            assertEquals(name, listOf("Colour", "Shape", "Submit"), card.shownParts().tabs.map { it.title })
            assertTrue(name, card.question.contains("Which fields should appear?"))
        }
    }
}
