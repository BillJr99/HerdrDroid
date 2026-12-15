package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.questions.recommendedChoice
import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.18 (card hd2218-omp-ask-render, Bill: "Omp still can't render the question in 2.2.17"):
 * oh-my-pi 19.4's single-question Ask box. Its question sits at the margin, its options ("○"/"◉")
 * are margin rows with no "❯" focus marker and there is no "Submit" row; the recommended option
 * carries "(Recommended)" and omp starts the focus there. Under the options a wrapped
 * "Recommendation:" paragraph is a note on the card, and the box's "▲ Sending your message skips
 * these questions" footer is not part of it. The older 19.1.1/19.3.0 layouts are unchanged.
 */
class OmpAsk2218Test {
    private fun screen(name: String) =
        checkNotNull(javaClass.getResource("/screens/omp/live-2026-12-15-ask-recommend/$name")) { name }.readText()

    private val question = "Which approach should we take for the cache layer?"
    private val options = listOf(
        "Keep the in-memory map (Recommended)",
        "Move to a small on-disk store",
        "Drop caching for now",
        "Other: type your own",
    )
    private val recommendation = "Recommendation: The in-memory map is the smallest change and has no new failure modes."

    private fun Prompt.choice(label: String) = choices.single { it.label == label }

    @Test fun the194BoxShowsTheQuestionOptionsAndRecommendation() {
        for (agent in listOf("omp", "pi")) {
            val p = checkNotNull(detectPrompt(screen("ask-recommendation.txt"), blocked = false, agent = agent)) { agent }
            assertNotNull(agent, p.ompAsk)
            assertEquals(agent, question, p.shownParts().heading)
            assertEquals(agent, options + OmpAsk.CANCEL_LABEL, p.choices.map { it.label })
            assertEquals(agent, "1", p.selected)
            assertEquals(agent, options[0], recommendedChoice(p)?.label)
            val texts = p.shownParts().blocks.map { it.text }
            assertTrue("$agent: $texts", texts.contains(recommendation))
            assertFalse(agent, p.choices.any { it.label.contains("Sending your message") })
            assertFalse(agent, texts.any { it.contains("Sending your message") })
        }
    }

    @Test fun the194BoxKeepsCheckedChoiceSeparateFromFocus() {
        val d = checkNotNull(OmpAsk.parse(screen("ask-recommendation.txt")))
        val q = d.questions.single()
        assertEquals(options[1], q.chosen)
        assertEquals(1, q.chosenAt)
        assertNull(q.cursor)
    }

    @Test fun the194BoxWithoutVisibleFocusUsesTerminalReview() {
        val p = checkNotNull(detectPrompt(screen("ask-recommendation.txt"), false, "omp"))
        assertTrue(p.terminalReview)
        assertTrue(p.choices.isEmpty())
        assertNull(p.selected)
        assertTrue(p.question.contains("visible focus"))
    }

    @Test fun the194BoxAnswersWithTheKeysOmpExpects() {
        val p = checkNotNull(detectPrompt(screen("ask-recommendation.txt"), false, "omp"))
        assertEquals(listOf("enter"), menuKeys(p, p.choice(options[0])))
        assertEquals(listOf("down", "enter"), menuKeys(p, p.choice(options[1])))
        assertEquals(listOf("down", "down", "enter"), menuKeys(p, p.choice(options[2])))
        // omp's one-question Ask: Enter on the empty Other row submits the checked option instead.
        assertNull(menuKeys(p, p.choice(options[3])))
        assertEquals(listOf("down", "down", "down"), moveKeys(p, p.choice(options[3])))
        assertEquals(listOf("esc"), menuKeys(p, p.choice(OmpAsk.CANCEL_LABEL)))
    }

    @Test fun the194ParserReadsTheBoxItWasGiven() {
        val d = checkNotNull(OmpAsk.parse(screen("ask-recommendation.txt")))
        assertFalse(d.numbered)
        assertEquals(1, d.total)
        assertEquals(0, d.answered)
        assertEquals(1, d.questions.size)
        assertEquals(question, d.questions.single().text)
        assertEquals(options, d.questions.single().options)
        assertEquals(0, d.questions.single().cursor)
        assertNull(d.questions.single().chosen)
        assertEquals(listOf(recommendation), d.notes)
    }

    @Test fun anOlder193BoxStillParsesTheSame() {
        val raw = checkNotNull(javaClass.getResource("/captures/hd2215/omp/30-narrow-question.txt")).readText()
        val p = checkNotNull(detectPrompt(raw, blocked = false, agent = "omp"))
        assertNotNull(p.ompAsk)
        assertEquals("Which color?", p.shownParts().heading)
        assertEquals("1", p.selected)
        assertEquals(listOf("Red", "Green", "Blue", "Other: type your own", OmpAsk.SUBMIT_LABEL,
            OmpAsk.CANCEL_LABEL), p.choices.map { it.label })
        assertEquals(listOf("down", "down", "down"), moveKeys(p, p.choice("Other: type your own")))
    }

    @Test fun aFinishedAskBoxGivesNoCard() {
        val raw = screen("ask-recommendation.txt") + "\n● Answer sent.\n"
        assertNull(OmpAsk.parse(raw))
        assertNull(detectPrompt(raw, blocked = false, agent = "omp"))
    }
}
