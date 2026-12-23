package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 2.2.33: every captured question or approval, of every agent, under a numbered list in the chat (simulated: the list is
 * put above the recorded screen), and with its rows padded to the pane's width. The card must not change.
 */
class ListAboveDialog2233Test {
    private val list = "● Pick one of these:\n  1. Alpha option\n  2. Beta option\n  3. Gamma option\n\n"

    private val MORE_ROWS = Regex("""^\s*[↑↓] \d+ more lines?\s*$""")
    private val SGR = Regex("""\u001B\[[0-9;]*m""")

    /** The columns [row] fills. Not [stripAnsi], which adds a mark of the app's own to Claude's tab row. */
    private fun columns(row: String) = row.replace("\r", "").replace(SGR, "").length

    /** Said of a dialog that starts on the pane's first row; with chat above it there is nothing unseen. */
    private val TOP_UNSEEN = "More may stand above this in the terminal. "

    private fun cards(chatAbove: Boolean, change: (String) -> String): List<String> = QuestionCaptures.all().mapNotNull { c ->
        val screen = c.screen.readText()
        val card = detectPrompt(screen, true, c.agent)?.forCard() ?: return@mapNotNull null
        // A dialog whose top is above the screen has no chat over it, and one that says it goes on ("↑ 1 more line") fills it.
        if (card.topOffScreen || card.choices.isEmpty() || screen.lines().any { MORE_ROWS.matches(stripAnsi(it)) }) return@mapNotNull null
        val now = detectPrompt(change(screen), true, c.agent)?.forCard()
        when {
            now == null -> "${c.id}: no card"
            now.choices.map { it.keys to it.label } != card.choices.map { it.keys to it.label } -> "${c.id}: options ${now.choices.map { it.label }} for ${card.choices.map { it.label }}"
            QuestionCaptures.cardText(now) != QuestionCaptures.cardText(card).let { if (chatAbove) it.replace(TOP_UNSEEN, "") else it } -> "${c.id}: \"${QuestionCaptures.cardText(now).take(160)}\" for \"${QuestionCaptures.cardText(card).take(160)}\""
            else -> null
        }
    }

    /** Claude always draws a rule between the chat and its dialog; some captures begin just under it. It is as wide as the pane, so never
     *  shorter than a row with the spaces it ends in. */
    @Test fun aListAboveADialogChangesNothing() = assertEquals("", cards(true) { screen ->
        val top = screen.lines().map(::stripAnsi).first { it.isNotBlank() }.trim()
        val claude = Regex("""^(?:[☐☒✔]|Ask |←).*""").matches(top)
        val rows = screen.trimEnd('\n').split("\n").map(::columns)
        val above = list + if (claude) "─".repeat(rows.max()) + "\n" else ""
        // A pane that fills its rows with spaces fills them all.
        val filled = rows.distinct().size == 1
        (if (filled) above.trimEnd('\n').split("\n").joinToString("\n", postfix = "\n") { it.padEnd(rows.max()) } else above) + screen
    }.joinToString("\n"))

    /** One row with other spaces at its end is another command; a pane filled to its width says nothing with them. */
    @Test fun onlyAFilledPaneLosesTheSpacesAtItsRowEnds() {
        val rows = listOf("Run this command?", "$ rm old.txt  ", "", "1. Yes", "2. No")
        assertEquals(rows.joinToString("\n"), emptyBlankRows(rows.joinToString("\n")))
        val filled = rows.map { it.padEnd(30) }
        assertEquals(rows.joinToString("\n") { it.trimEnd() }, emptyBlankRows(filled.joinToString("\n")))
        assertEquals("a\n\nb ", emptyBlankRows("a\n   \nb "))
    }

    @Test fun paddedRowsChangeNothing() = assertEquals("", cards(false) { screen ->
        val rows = screen.trimEnd('\n').split("\n")
        val width = rows.maxOf(::columns)
        rows.joinToString("\n") { it + " ".repeat(width - columns(it)) }
    }.joinToString("\n"))
}
