package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.12 (the user: Oh My Pi's form Ask showed as an odd card labelled "Ask" that did not look like a
 * question): a form with one text field, from a live capture. Keys, from omp 19.1.1's html-form
 * dialog.ts and its single-line input: typed characters go in at the cursor, which starts at the
 * beginning of the value; Ctrl+E then Ctrl+U empty the field; Enter in the field submits the one-field
 * form; Esc hands the keys to the composer (it does not cancel), where a message and Enter skip the form.
 */
class OmpForm2212Test {
    private fun res(name: String) = checkNotNull(javaClass.getResource("/screens/omp/live-2026-11-29-form/$name")) { name }.readText()
    private val value = "REVIEW READY omp corpus-final2 SHIP|BLOCK"

    @Test fun theFormIsAQuestionCardWithItsFieldAndValue() {
        for (name in listOf("form-text-field.visible.txt", "form-text-field.visible.ansi", "form-text-field.recent.txt")) {
            val p = checkNotNull(detectPrompt(res(name), blocked = false, agent = "omp")) { name }
            assertEquals(name, "Message for claude pane", p.shownParts().heading)
            assertEquals(name, listOf("Submit as shown", "Type a new message", "Skip (send a reply instead)"), p.choices.map { it.label })
            assertTrue(name, p.shownParts().blocks.any { it.text == "message: $value" })
            assertEquals(name, "omp-form:edit", p.selected)
        }
    }

    /** The form proves its own box whole, so its card shows after the usual two reads, never "could not be read". */
    @Test fun theFormCardShowsAfterTwoReadsAndIsNeverUnread() {
        val text = res("form-text-field.visible.txt")
        val p = checkNotNull(detectPrompt(text, blocked = false, agent = "omp"))
        assertNotNull(p.ompForm)
        val r = questionRead(text, p, "omp", null, false)
        assertTrue(r.topped && r.complete && !r.refused)
        val gate = QuestionConfirm()
        assertEquals(CardShows.CARD, (1..2).map { gate.decide("k", r).shows }.last())
    }

    @Test fun theEmptyBoxOfAnEarlierAskIsNotASecondQuestion() {
        val plain = stripAnsi(res("form-text-field.visible.txt"))
        assertTrue(plain.contains("╭─── ? Ask"))
        // Only the live form, read once; without it, the empty box alone is no card.
        val withoutForm = plain.lines().let { l -> l.subList(0, l.indexOfLast { it.startsWith("╭─ Ask") }) }.joinToString("\n")
        val p = detectPrompt(withoutForm, blocked = false, agent = "omp")
        assertTrue("${p?.question}", p == null || p.choices.isEmpty())
    }

    @Test fun submitIsEnterAndTheRestIsTyped() {
        val p = checkNotNull(detectPrompt(res("form-text-field.visible.txt"), false, "omp"))
        assertEquals(listOf("enter"), menuKeys(p, p.choices.single { it.keys == "omp-form:submit" }))
        for (c in p.choices.filter { it.keys != "omp-form:submit" }) {
            assertNull(c.label, menuKeys(p, c))
            assertTrue(c.label, isTypedAnswerChoice(c.label))
        }
        // A value that fills its row may go on past the edge: no Submit as shown, the rest still works.
        val long = res("form-text-field.visible.txt").lines().joinToString("\n") { row ->
            if (!row.contains(value)) row else {
                val inner = row.substringAfter("│   │ ").substringBeforeLast("│")
                "│   │ " + value + "x".repeat(inner.length - value.length - 1) + " │"
            }
        }
        val clipped = checkNotNull(detectPrompt(long, false, "omp"))
        assertTrue(clipped.shownParts().blocks.any { it.text.startsWith("message: $value") && it.text.contains("past the edge") })
        assertTrue(clipped.choices.none { it.keys == "omp-form:submit" })
    }
}
