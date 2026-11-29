package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.12 (card hd2212-omp-ask-fix): Oh My Pi 19.1.1's html-form Ask dialog, from a live capture and
 * from real omp driven in the agent lab. Its key semantics, read from omp's own
 * packages/tui/src/html-form/dialog.ts and checked live: Up/Down move the "❯" focus only; Space sets
 * "◉" on the focused row; Enter on an option row picks that row and, with one question, submits it
 * (with more, goes on to the next question); on the Other row typed characters go into its field, the
 * radio moves to Other, and Enter submits the typed text, but Enter with the field empty submits the
 * "◉" choice; Enter on Submit submits; Esc cancels ("Ask input was cancelled").
 */
class OmpAskForm2212Test {
    private fun screen(name: String) = checkNotNull(javaClass.getResource("/screens/omp/live-2026-11-28-ask/$name")) { name }.readText()

    private val question = "There is a file named 'sample' in /home/user/project/tools/ that conflicts with the required directory. " +
        "To proceed with creating the directory, we need to remove this file. Please confirm that you want to delete this file."

    @Test fun theWholeWrappedQuestionIsTheHeadingWithItsReason() {
        for (name in listOf("stuck-wrapped-question.txt", "probe-start.txt")) {
            // herdr reported the pane idle while the box was up: the box alone makes the card.
            val p = checkNotNull(detectPrompt(screen(name), blocked = false, agent = "omp")) { name }
            assertNotNull(name, p.ompAsk)
            assertEquals(name, question, p.shownParts().heading)
            assertEquals(name, listOf("Yes, delete the file", "No, keep the file", "Other: type your own",
                OmpAsk.SUBMIT_LABEL, OmpAsk.CANCEL_LABEL), p.choices.map { it.label })
            assertEquals(name, "1", p.selected)
            val texts = p.shownParts().blocks.map { it.text }
            assertTrue(texts.toString(), texts.any { it.startsWith("Reason: This file blocks the creation of the required directory") })
        }
    }

    @Test fun enterOnAFocusedRowPicksThatRow() {
        val p = checkNotNull(detectPrompt(screen("probe-start.txt"), false, "omp"))
        assertEquals(listOf("enter"), menuKeys(p, p.choices[0]))
        assertEquals(listOf("down", "enter"), menuKeys(p, p.choices[1]))
        assertEquals(listOf("esc"), menuKeys(p, p.choices.single { it.label == OmpAsk.CANCEL_LABEL }))
    }

    @Test fun movingToOtherIsStillTheSameQuestion() {
        val start = checkNotNull(detectPrompt(screen("probe-start.txt"), false, "omp"))
        val other = start.choices.single { isTypedAnswerChoice(it.label) }
        assertEquals(listOf("down", "down"), moveKeys(start, other))
        val moved = checkNotNull(detectPrompt(screen("probe-on-other.txt"), false, "omp"))
        assertEquals("3", moved.selected)
        assertEquals(listOf<String>(), moveKeys(moved, other))
        assertTrue("the focused Other row's empty field must not read as a new question",
            cardAnswerStillFits(start.forCard(), moved.forCard()))
    }

    @Test fun anEmptyOtherIsNeverAnsweredWithEnter() {
        // With one question, Enter on an empty Other submits the pre-checked choice instead.
        val p = checkNotNull(detectPrompt(screen("probe-start.txt"), false, "omp"))
        val other = p.choices.single { isTypedAnswerChoice(it.label) }
        assertNull(menuKeys(p, other))
    }

    @Test fun aTypedOtherIsTheAnswerAndSubmitStaysInTheTerminal() {
        val p = checkNotNull(detectPrompt(screen("probe-other-typed.txt"), false, "omp"))
        val state = checkNotNull(p.ompAsk)
        assertEquals("Other: keep it for now", state.answers.single())
        assertNull(p.choices.firstOrNull { it.keys == OmpAsk.SUBMIT })
    }

    @Test fun unnumberedQuestionsParseAsTheMultiQuestionDialog() {
        val p = checkNotNull(detectPrompt(screen("lab-2q-unnumbered.txt"), false, "omp"))
        val state = checkNotNull(p.ompAsk)
        assertEquals(2, state.total)
        assertEquals(2, state.questions.size)
        assertEquals("Which color should the lab use?", p.shownParts().heading)
        val texts = p.shownParts().blocks.map { it.text }
        assertTrue(texts.toString(), texts.any { it.startsWith("Which size first?") })
        assertEquals(3, p.shownParts().tabs.size)
    }

    // ---- 2.2.12 (review of omp-ask2): the card's guard reads the box's own rows, not the header's countdown.

    private fun withCountdown(raw: String, secs: Int) = raw.replace("╭─ Ask ─", "╭─ Ask (${secs}s) ─")

    @Test fun anAskCardGuardsByItsBoxRowsSoTheHeaderCountdownIsNotAChange() {
        val raw = screen("probe-start.txt")
        val a = checkNotNull(detectPrompt(withCountdown(raw, 30), false, "omp"))
        val b = checkNotNull(detectPrompt(withCountdown(raw, 29), false, "omp"))
        assertNotNull("the Ask card has its box rows", a.dialogRows)
        assertNotNull(cardRegion(withCountdown(raw, 30), a))
        assertEquals(cardGuardScreen(withCountdown(raw, 30), a, "omp"), cardGuardScreen(withCountdown(raw, 29), b, "omp"))
        assertTrue(cardGuardScreen(withCountdown(raw, 30), a, "omp").startsWith("r:"))
    }

    @Test fun anAskCardGuardStillSeesAChangedRow() {
        val raw = screen("probe-start.txt")
        val a = checkNotNull(detectPrompt(raw, false, "omp"))
        val moved = raw.replace("❯ ◉ Yes, delete the file", "  ◉ Yes, delete the file").replace("  ○ No, keep the file", "❯ ○ No, keep the file")
        assertNotEquals(cardGuardScreen(raw, a, "omp"), cardGuardScreen(moved, a, "omp"))
    }

    @Test fun aFormCardGuardsByItsBoxRowsToo() {
        val raw = checkNotNull(javaClass.getResource("/screens/omp/live-2026-11-29-form/form-text-field.visible.txt")).readText()
        val p = checkNotNull(detectPrompt(raw, false, "omp"))
        assertNotNull(p.ompForm)
        assertNotNull(cardRegion(raw, p))
        val t = raw.replace("╭─ Ask ─", "╭─ Ask (30s) ─")
        assertEquals(cardGuardScreen(t, checkNotNull(detectPrompt(t, false, "omp")), "omp"),
            cardGuardScreen(t.replace("(30s)", "(29s)"), checkNotNull(detectPrompt(t.replace("(30s)", "(29s)"), false, "omp")), "omp"))
    }
}
