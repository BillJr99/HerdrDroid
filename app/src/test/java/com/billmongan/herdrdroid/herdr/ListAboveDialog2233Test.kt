package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 2.2.33: every captured question or approval, of every agent, under a numbered list in the chat (simulated: the list is
 * put above the recorded screen), and with its rows padded to the pane's width. The card must not change.
 */
class ListAboveDialog2233Test {
    private val list = "● Pick one of these:\n  1. Alpha option\n  2. Beta option\n  3. Gamma option\n\n"

    /** Said of a dialog that starts on the pane's first row; with chat above it there is nothing unseen. */
    private val TOP_UNSEEN = "More may stand above this in the terminal. "

    private fun cards(change: (String) -> String): List<String> = QuestionCaptures.all().mapNotNull { c ->
        val screen = c.screen.readText()
        val card = detectPrompt(screen, true, c.agent)?.forCard() ?: return@mapNotNull null
        // A dialog whose top is above the screen has no chat over it.
        if (card.topOffScreen || card.choices.isEmpty()) return@mapNotNull null
        val now = detectPrompt(change(screen), true, c.agent)?.forCard()
        when {
            now == null -> "${c.id}: no card"
            now.choices.map { it.keys to it.label } != card.choices.map { it.keys to it.label } -> "${c.id}: options ${now.choices.map { it.label }} for ${card.choices.map { it.label }}"
            QuestionCaptures.cardText(now) != QuestionCaptures.cardText(card).replace(TOP_UNSEEN, "") -> "${c.id}: \"${QuestionCaptures.cardText(now).take(160)}\" for \"${QuestionCaptures.cardText(card).take(160)}\""
            else -> null
        }
    }

    /** Claude always draws a rule between the chat and its dialog; some captures begin just under it. It is as wide as the pane, so never
     *  shorter than a row with the spaces it ends in. */
    @Test fun aListAboveADialogChangesNothing() = assertEquals("", cards { screen ->
        val top = screen.lines().map(::stripAnsi).first { it.isNotBlank() }.trim()
        val claude = Regex("""^(?:[☐☒✔]|Ask |←).*""").matches(top)
        list + (if (claude) "─".repeat(screen.lines().maxOf { stripAnsi(it).length }) + "\n" else "") + screen
    }.joinToString("\n"))

    /** One row with other spaces at its end is another command; a pane filled to its width says nothing with them. */
    @Test fun onlyAFilledPaneLosesTheSpacesAtItsRowEnds() {
        val rows = listOf("Run this command?", "$ rm old.txt  ", "", "1. Yes", "2. No")
        assertEquals(rows.joinToString("\n"), emptyBlankRows(rows.joinToString("\n")))
        val filled = rows.map { it.padEnd(30) }
        assertEquals(rows.joinToString("\n") { it.trimEnd() }, emptyBlankRows(filled.joinToString("\n")))
        assertEquals("a\n\nb ", emptyBlankRows("a\n   \nb "))
    }

    @Test fun paddedRowsChangeNothing() = assertEquals("", cards { screen ->
        val rows = screen.trimEnd('\n').split("\n")
        val width = rows.maxOf { stripAnsi(it).length }
        rows.joinToString("\n") { it + " ".repeat(width - stripAnsi(it).length) }
    }.joinToString("\n"))
}
