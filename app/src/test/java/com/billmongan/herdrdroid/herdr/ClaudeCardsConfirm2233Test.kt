package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.ChatFallback
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.33: a Claude question that parses is also confirmed, so that Chat shows its card and not "Answer from the
 * terminal". Every Claude capture the inventory pins as a card, as it was captured.
 */
class ClaudeCardsConfirm2233Test {
    @Test fun everyClaudeCardIsConfirmed() = runBlocking {
        val pinned = checkNotNull(javaClass.getResource("/inventory-2215/expected.tsv")).readText().lines()
            .filter { it.split('\t').getOrNull(1) == "CARD" }.map { it.substringBefore('\t') }.toSet()
        val bad = mutableListOf<String>()
        var n = 0
        for (c in QuestionCaptures.all()) {
            if (c.agent != "claude" || c.id !in pinned) continue
            val raw = c.screen.readText()
            val card = QuestionCaptures.card(c) ?: continue
            n++
            val text = sanitizeStyledLivePaneText(raw)
            val read = questionRead(text, card, "claude", null, true)
            val confirm = QuestionConfirm()
            var up = false
            repeat(6) { up = confirm.decide("m", read).shows == CardShows.CARD }
            if (!up || !answersItself(card)) bad += "${c.id}: shown=$up answers=${answersItself(card)} topped=${read.topped} complete=${read.complete} refused=${read.refused} review=${card.terminalReview}"
        }
        println("CONFIRM $n captures, ${bad.size} not confirmed\n" + bad.joinToString("\n"))
        assertTrue("$n", n > 60)
        assertTrue("${bad.size} of $n Claude cards never come up:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
