package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.ChatFallback
import org.junit.Assert.assertFalse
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

    private val wide = listOf("q1-94", "q2-94-unanswered", "q2-94", "q3-94", "q4-94", "q1-94-answered")
    private val narrow = listOf("q1-narrow", "q2-narrow", "q3-narrow", "q4-narrow")

    private fun check(names: List<String>, edit: (String) -> String = { it }) {
        val all = names.flatMap { both(it, edit) }.map { (n, s) -> tell(n, s) }
        assertTrue("\n" + all.joinToString("\n"), all.all { "confident=true" in it && "shows=CARD" in it && "tabs=[Harbor sweep" in it })
    }

    @Test fun everyQuestionOfTheMenuHasItsCard() = check(wide)
    @Test fun sameMenuWithoutTheFullStop() = check(wide) { it.replace("Tidal 1.7 ", "Tidal 17  ") }
    @Test fun everyQuestionHasItsCardOnANarrowPane() = check(narrow)
    @Test fun narrowMenuWithoutTheFullStop() = check(narrow) { it.replace("Tidal 1.7 ", "Tidal 17  ") }
    @Test fun aHelpersPermissionHasItsCard() {
        val all = listOf("helper-wide", "helper-tall").flatMap { both(it) }.map { (n, s) -> tell(n, s) }
        assertTrue("\n" + all.joinToString("\n"), all.all { "confident=true" in it && "shows=CARD" in it })
    }

    /** Options off the screen are never answerable from the screen alone. */
    @Test fun aShortPaneNeverOffersACutMenu() {
        val all = listOf("q1-short", "q2-short", "q3-short", "q4-short").flatMap { both(it) }.map { (n, s) -> tell(n, s) }
        val cut = all.filter { !it.startsWith("q3") && !it.startsWith("q2") }
        assertFalse("\n" + all.joinToString("\n"), cut.any { "confident=true" in it && "shows=CARD" in it })
    }
}
