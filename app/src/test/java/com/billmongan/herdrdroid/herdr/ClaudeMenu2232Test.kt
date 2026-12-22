package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.ChatFallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.32: a four-question menu with a tab titled "Tidal 1.7" had no card. Real 2.1.354 screens with invented text. */
class ClaudeMenu2232Test {
    private fun cap(n: String) = checkNotNull(javaClass.getResource("/captures/claude-2232-multiq/$n.ansi")).readText()
    private fun card(s: String) = detectPrompt(s, blocked = true, agent = "claude", version = "2.1.354")?.forCard()
    private fun tell(n: String, s: String): String {
        val p = card(s) ?: return "$n: no prompt"
        val read = questionRead(s, p, "claude", "2.1.354", true)
        val confirm = QuestionConfirm()
        val shows = (1..3).map { confirm.decide("k", read).shows }.last()
        return "$n: confident=${ChatFallback.confident(p)} shows=$shows review=${p.terminalReview} unread=${p.unreadQuestion} clipped=${p.clipped} " +
            "topOff=${p.topOffScreen} read=${read.topped}/${read.complete} q=${p.question.take(60)} tabs=${p.shownParts().tabs.map { it.title + (if (it.done) "+" else "") + if (it.current) "*" else "" }} " +
            "choices=${p.choices.map { it.keys + ":" + it.label }}"
    }
    private fun both(n: String, edit: (String) -> String = { it }) = listOf("$n styled" to edit(cap(n)), "$n plain" to stripAnsi(edit(cap(n))))

    private val wide = listOf("q1-94", "q2-94", "q3-94", "q4-94", "q1-94-answered")
    private val narrow = listOf("q1-narrow", "q2-narrow", "q3-narrow", "q4-narrow")

    private fun check(names: List<String>, edit: (String) -> String = { it }) {
        val all = names.flatMap { both(it, edit) }.map { (n, s) -> tell(n, s) }
        assertTrue("\n" + all.joinToString("\n"), all.all { "confident=true" in it && "shows=CARD" in it && "tabs=[Harbor sweep" in it })
    }

    @Test fun everyQuestionOfTheMenuHasItsCard() = check(wide)
    @Test fun sameMenuWithoutTheFullStop() = check(wide) { it.replace("Tidal 1.7", "Tidal 1-7") }
    @Test fun everyQuestionHasItsCardOnANarrowPane() = check(narrow)
    @Test fun narrowMenuWithoutTheFullStop() = check(narrow) { it.replace("Tidal 1.7", "Tidal 1-7") }
    @Test fun aHelpersPermissionHasItsCard() {
        val all = listOf("helper-wide", "helper-tall").flatMap { both(it) }.map { (n, s) -> tell(n, s) }
        assertTrue("\n" + all.joinToString("\n"), all.all { "confident=true" in it && "shows=CARD" in it })
    }

    /** Titles that end in a mark or hold "x: y", as Claude draws them, and the Submit step that lists each title. */
    @Test fun titlesWithOtherMarksReadToo() {
        val tabs = "tabs=[Ready?"
        val all = listOf("marks-q1", "marks-q2", "marks-q3", "marks-review").flatMap { both(it) }.map { (n, s) -> tell(n, s) }
        assertTrue("\n" + all.joinToString("\n"), all.all { "confident=true" in it && "shows=CARD" in it && tabs in it && "Tidal v0.1.0" in it && "Time: start" in it })
        val review = checkNotNull(card(cap("marks-review")))
        assertEquals("Review your answers", review.question)
        assertEquals(listOf("Submit answers", "Cancel"), review.choices.map { it.label })
        assertEquals(listOf("Review your answers", "Ready?: Yes", "Tidal v0.1.0: Header", "Time: start: Now"), review.shownParts().blocks.map { it.text })
        assertEquals("Review your answers", card(cap("review-94"))?.question)
    }

    /** Prose set with two spaces after a sentence is still no tab bar: Claude draws three between its tabs. */
    @Test fun sentencesAreNoTabBar() {
        for (line in listOf("Ask  Why not?  Shape  Submit", "Ask  me first.  Then go.  Submit", "Ask  Note: read it.  Submit", "Ask  Use 1.7. Then stop  Shape  Submit"))
            assertNull(line, parseTabBar(line))
        assertEquals(listOf("Tidal 1.7", "Shape", "Submit"), parseTabBar("Ask  Tidal 1.7   Shape   Submit")?.first?.map { it.title })
    }

    /** Options off the screen are never answerable from the screen alone. */
    @Test fun aShortPaneNeverOffersACutMenu() {
        val all = listOf("q1-short", "q4-short").flatMap { both(it) }.map { (n, s) -> tell(n, s) }
        assertFalse("\n" + all.joinToString("\n"), all.any { "confident=true" in it && "shows=CARD" in it })
    }
}
