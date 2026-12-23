package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 2.2.33: every captured question or approval, of every agent, under a numbered list in the chat (simulated: the list is
 * put above the recorded screen), and with its rows padded to the pane's width. The card must not change.
 */
class ListAboveDialog2233Test {
    private val list = "● Pick one of these:\n  1. Alpha option\n  2. Beta option\n  3. Gamma option\n\n"

    private fun cards(change: (String) -> String): List<String> = QuestionCaptures.all().mapNotNull { c ->
        val screen = c.screen.readText()
        val card = detectPrompt(screen, true, c.agent)?.forCard() ?: return@mapNotNull null
        // A dialog whose top is above the screen has no chat over it.
        if (card.topOffScreen || card.choices.isEmpty()) return@mapNotNull null
        val now = detectPrompt(change(screen), true, c.agent)?.forCard()
        when {
            now == null -> "${c.id}: no card"
            now.choices.map { it.keys to it.label } != card.choices.map { it.keys to it.label } -> "${c.id}: options ${now.choices.map { it.label }} for ${card.choices.map { it.label }}"
            QuestionCaptures.cardText(now) != QuestionCaptures.cardText(card) -> "${c.id}: \"${QuestionCaptures.cardText(now).take(160)}\" for \"${QuestionCaptures.cardText(card).take(160)}\""
            else -> null
        }
    }

    @Test fun aListAboveADialogChangesNothing() = assertEquals("", cards { list + it }.joinToString("\n"))

    @Test fun paddedRowsChangeNothing() = assertEquals("", cards { screen ->
        val rows = screen.trimEnd('\n').split("\n")
        val width = rows.maxOf { stripAnsi(it).length }
        rows.joinToString("\n") { it + " ".repeat(width - stripAnsi(it).length) }
    }.joinToString("\n"))
}
