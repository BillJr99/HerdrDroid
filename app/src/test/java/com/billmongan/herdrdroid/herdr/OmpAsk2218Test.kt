package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.18 (card hd2218-omp-ask-render, the user: "Omp still can't render the question in 2.2.17"):
 * oh-my-pi 19.4's single-question Ask box. Its question sits at the margin, its options ("○"/"◉")
 * are margin rows with no "❯" focus marker and there is no "Submit" row. The "◉" row is checked,
 * but focus is not shown, so the parser keeps it separate from focus and uses terminal review.
 * Under the options a wrapped "Recommendation:" paragraph is a note; the "▲ Sending your message
 * skips these questions" footer is not part of it. The older 19.1.1/19.3.0 layouts are unchanged.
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

    @Test fun the194BoxWithoutVisibleFocusUsesTerminalReview() {
        for (agent in listOf("omp", "pi")) {
            val p = checkNotNull(detectPrompt(screen("ask-recommendation.txt"), blocked = false, agent = agent)) { agent }
            assertTrue(agent, p.terminalReview)
            assertTrue(agent, p.choices.isEmpty())
            assertNull(agent, p.selected)
            assertTrue(agent, p.question.contains("visible focus"))
            val region = p.region.orEmpty().joinToString(" ")
            assertTrue(agent, region.contains(question))
            assertTrue(agent, region.contains(options[1]))
            assertTrue(agent, region.contains(recommendation))
        }
    }

    @Test fun the194BoxKeepsCheckedChoiceSeparateFromFocus() {
        val d = checkNotNull(OmpAsk.parse(screen("ask-recommendation.txt")))
        val q = d.questions.single()
        assertEquals(options[1], q.chosen)
        assertEquals(1, q.chosenAt)
        assertNull(q.cursor)
    }

    @Test fun the194BoxDoesNotExposeAnswerKeysWithoutVisibleFocus() {
        val p = checkNotNull(detectPrompt(screen("ask-recommendation.txt"), false, "omp"))
        assertTrue(p.terminalReview)
        assertTrue(options.all { menuKeys(p, Choice(it, "1", false)) == null })
    }

    @Test fun the194ParserReadsTheBoxItWasGiven() {
        val d = checkNotNull(OmpAsk.parse(screen("ask-recommendation.txt")))
        assertFalse(d.numbered)
        assertEquals(1, d.total)
        assertEquals(0, d.answered)
        assertEquals(1, d.questions.size)
        assertEquals(question, d.questions.single().text)
        assertEquals(options, d.questions.single().options)
        assertNull(d.questions.single().cursor)
        assertEquals(options[1], d.questions.single().chosen)
        assertEquals(1, d.questions.single().chosenAt)
        assertEquals(listOf(recommendation), d.notes)
    }

    @Test fun aStrayFocusMarkerKeepsTheBoxInTerminalReview() {
        val raw = screen("ask-recommendation.txt").replace(
            "│ ○ Drop caching for now",
            "│ ❯ ◉ Drop caching for now",
        )
        assertNull(OmpAsk.parse(raw))
        val p = checkNotNull(detectPrompt(raw, false, "omp"))
        assertTrue(p.terminalReview)
        assertTrue(p.choices.isEmpty())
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

    @Test fun aFinishedAskBoxFollowedByAgentOutputIsNotACard() {
        val raw = screen("ask-recommendation.txt") + "\nThe answer is in place; I will continue with the cache change.\n"
        assertNull(OmpAsk.parse(raw))
        assertNull(detectPrompt(raw, blocked = false, agent = "omp"))
    }
}
