package com.billmongan.herdrdroid.herdr

internal val PI_SELECT_FOOTER = Regex("""↑↓\s+navigate\s+enter\s+select\s+escape/ctrl\+c\s+cancel""", RegexOption.IGNORE_CASE)

/** Pi wraps its selector help at word boundaries. Keep row indices for the original pane read. */
internal fun joinPiHint(read: String): String {
    // First: arrows anywhere in the read must not stop the live prompt at the bottom from being restored.
    val screen = restorePiHint(read)
    if ("↑↓" !in screen) return screen
    val rows = screen.lines()
    val start = rows.indexOfLast { it.trimStart().startsWith("↑↓") }
    if (start < 0 || PI_SELECT_FOOTER.matches(rows[start].trim())) return screen
    var hint = rows[start].trim()
    for (end in start + 1..minOf(start + 2, rows.lastIndex)) {
        if (rows[end].isBlank()) break
        hint += " " + rows[end].trim()
        if (PI_SELECT_FOOTER.matches(hint)) {
            val joined = rows.toMutableList()
            joined[start] = hint
            for (i in start + 1..end) joined[i] = ""
            return joined.joinToString("\n")
        }
    }
    return screen
}

/**
 * 2.2.32: a live pi confirm read without its hint and closing rule: under pi's spacer row, "Yes" and "No"
 * (one of them marked) sit directly over pi's own footer, its folder row unindented. pi's editor always
 * draws rules between its transcript and that footer, so quoted or scrolled output never has this shape.
 * Only Yes and No: pi's gates ask through ctx.ui.confirm. Returns the "No" row, or null.
 */
private fun piBareOptions(rows: List<String>): Int? {
    val no = rows.indexOfLast { it.trimEnd() == "   No" || it.trimEnd() == " → No" }
    if (no < 2 || rows[no - 2].isNotBlank()) return null
    val pair = rows[no - 1].trimEnd() to rows[no].trimEnd()
    if (pair != (" → Yes" to "   No") && pair != ("   Yes" to " → No")) return null
    val under = rows.drop(no + 1).filter { it.isNotBlank() }
    val first = under.firstOrNull() ?: return null
    if (first[0] != '~' && first[0] != '/') return null
    return no.takeIf { under.size == 1 && PI_FOOTER_FOLDER.matches(first.trim()) || onlyPiFooter(under) }
}

/** Puts the hint back under a [piBareOptions] dialog whose top rule was read, for the usual parsers. */
internal fun restorePiHint(screen: String): String {
    val rows = screen.lines()
    val no = piBareOptions(rows) ?: return screen
    if (rows.subList(maxOf(0, no - TALL_QUESTION_ROWS), no).none { PI_DIALOG_RULE.matches(it) }) return screen
    return (rows.take(no + 1) + "" + "↑↓ navigate  enter select  escape/ctrl+c cancel").joinToString("\n")
}

/** Fewer dialog rows than this over the options is not a read cut inside a tall prompt. */
private const val PI_CUT_ROWS = 12

/**
 * The same dialog so tall that its top rule and question are outside the read: the read holds only the
 * dialog's own indented rows. It is shown, with its top marked as not shown, and never answered from a card.
 */
internal fun piCutPrompt(plain: String): Prompt? {
    val rows = plain.lines()
    val no = piBareOptions(rows) ?: return null
    val above = rows.subList(0, no - 1)
    val text = above.filter { it.isNotBlank() }
    if (text.size < PI_CUT_ROWS || text.any { !it.startsWith(" ") || PI_DIALOG_RULE.matches(it) }) return null
    val title = "pi asks Yes or No; the top of its question is not shown"
    val shown = above.joinToString("\n") { it.removePrefix(" ").trimEnd() }.trim('\n')
    return Prompt(title, emptyList(), region = rows.take(no + 1), terminalReview = true, topOffScreen = true,
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, title), QBlock(QKind.COMMAND, shown))))
}
