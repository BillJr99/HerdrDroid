package com.billmongan.herdrdroid.acceptance

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * hd2220-menu-card-missing: a four-question Claude AskUserQuestion menu with four single-select questions
 * (3/3/3/2 options) shows its card in Chat and answers all four on a fake session.
 *
 * The fixture is the synthetic, sanitized set in `captures/hd2220-four-questions`: invented wording, the
 * reported question and option lengths, the reported menu shape and the app's 133-column dialog format. No
 * real capture text and no real menu text is copied. The fake host answers the app's keys by drawing the
 * next page, as the real agent would, and records each key.
 *
 * The answers are not synthesized: the tapped row is read from each question page, the expected answers are
 * read from the fixture's own review, and the received key stream is replayed through [Menu] to derive the
 * row each question's keys actually pick. A wrong key picks a wrong row here as it would on the agent's screen.
 */
internal class FourQuestionMenuAcceptanceTest {
    @get:Rule val rule = createEmptyComposeRule()

    /** The four tab titles, from the fixture's tab bar. */
    private val headers = listOf("xojunelid", "majuwop", "tosoqu", "zabayo")

    private val questions = listOf("q1", "q2", "q3", "q4")

    private fun screen(name: String) = asset("hd2220-four-questions/$name.txt")

    /** A numbered option row: whether the agent's menu highlights it (the "❯" row) and its label. */
    private val menuRow = Regex("""^\s*(❯)?\s*(\d+)\.\s+(.*)$""")

    /** The option rows of a question page, in the order the agent's menu shows them. */
    private fun optionRows(name: String): List<Pair<Boolean, String>> {
        val lines = screen(name).lines()
        val top = lines.indexOfFirst { it.startsWith("─") }
        val bottom = if (top < 0) lines.size
            else (top + 1 until lines.size).firstOrNull { lines[it].startsWith("─") } ?: lines.size
        return lines.subList(top + 1, bottom).mapNotNull { line ->
            menuRow.matchEntire(line.trim())?.let { (it.groupValues[1].isNotEmpty()) to it.groupValues[3].trim() }
        }
    }

    /** The row the agent's menu highlights on a question page, the one this test taps. */
    private fun tappedRow(name: String): String = optionRows(name).first { it.first }.second

    /** The answers the fixture's own review lists, the ground truth the four taps must produce. */
    private fun reviewAnswers(): List<String> = screen("review").lineSequence()
        .map { it.trim() }.filter { it.startsWith("→ ") }.map { it.removePrefix("→ ").trim() }.toList()

    @Test fun fourQuestionMenuShowsItsCardAndAnswersAllFour() {
        val host = RecordingHost("claude", screen("q1"), "blocked")
        // The received size just past each Enter: one question's key stream ends there.
        val boundaries = mutableListOf<Int>()
        host.react = { entry ->
            if (entry == "enter") {
                boundaries += host.received.size
                if (boundaries.size <= 4) {
                    host.screen = if (boundaries.size < 4) screen("q${boundaries.size + 1}") else screen("review")
                    host.status = "blocked"
                } else {
                    // The review's Submit answers: the dialog is over.
                    host.screen = screen("idle")
                    host.status = "idle"
                }
            }
        }

        val tapped = questions.map(::tappedRow)
        val expected = reviewAnswers()

        OpenApp(rule, host).use { app ->
            // The card itself, with the first question and its options, and no terminal fallback beside it.
            app.untilShown("the four-question card") {
                assertTrue("the card does not show question 1:\n${app.report()}", app.has("Question 1"))
                assertTrue("the card does not show its first option:\n${app.report()}", app.has(tapped[0]))
                assertTrue("the card does not show its question tabs:\n${app.report()}", app.has(headers[0]))
            }
            assertFalse("the terminal fallback showed while the card was up:\n${app.report()}",
                app.shows("Answer from the terminal"))

            // Answer the four pages in order; the fake host draws the next page on each Enter.
            for (i in 0 until 4) {
                app.answer(tapped[i])
                if (i < 3) {
                    app.untilShown("question ${i + 2}") {
                        assertTrue("the card does not show question ${i + 2}:\n${app.report()}", app.has("Question ${i + 2}"))
                    }
                } else {
                    app.untilShown("the review") {
                        assertTrue("the review does not list the answers:\n${app.report()}", app.has("Review your answers"))
                        for (answer in expected) {
                            assertTrue("the review does not list $answer:\n${app.report()}", app.has(answer))
                        }
                    }
                }
            }

            // Submit the review; the card goes away and the four answers reached the agent.
            app.answer("Submit answers")
            app.untilShown("the card to go away") { assertFalse(app.has("Review your answers")) }
            app.settle()

            // The taps are the rows the fixture's own review lists.
            assertEquals("the tapped rows are the fixture's answers", expected, tapped)

            // Replay the received key stream through the menu model: the row each question's keys pick.
            val keys = host.received.toList()
            val menus = questions.map { name -> Menu(optionRows(name).map { it.second }) }
            val picked = mutableListOf<String>()
            var at = 0
            for (i in 0 until 4) {
                val menu = menus[i]
                var chosen: String? = null
                for (key in keys.subList(at, boundaries[i])) chosen = menu.press(key)
                assertEquals("question ${i + 1}'s keys pick the tapped row", tapped[i], chosen)
                picked += chosen!!
                at = boundaries[i]
            }
            assertEquals("the review Submit key stream", listOf("enter"), keys.subList(at, keys.size))
            assertEquals("the four answers the agent received", expected, picked)
            assertEquals("the full key stream", List(5) { "enter" }, keys)
            assertTrue("the fake host refused a write:\n${app.report()}", host.refused.isEmpty())
            assertEquals("the fake host saw a send command it does not know:\n${app.report()}", emptyList<String>(),
                host.unknown.filter { "'p1'" in it && "send" in it })
        }
    }
}
