package com.billmongan.herdrdroid.herdr

internal val PI_SELECT_FOOTER = Regex("""↑↓\s+navigate\s+enter\s+select\s+escape/ctrl\+c\s+cancel""", RegexOption.IGNORE_CASE)

/** The rule over a pi dialog starts at column 0; pi pads its text, so a rule in a command's plain text never does. */
internal val PI_TOP_RULE = Regex("""^─{3,}\s*$""")

/** The "(3/12)" row under a scrolled select. */
private val PI_SCROLL_ROW = Regex("""\s*\(\d+/\d+\)\s*""")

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
    if (rows.subList(maxOf(0, no - TALL_QUESTION_ROWS), no).none { PI_TOP_RULE.matches(it) }) return screen
    return (rows.take(no + 1) + "" + "↑↓ navigate  enter select  escape/ctrl+c cancel").joinToString("\n")
}

/**
 * A dialog so tall (or a pane so short) that its top rule is outside the read, with or without its hint:
 * no rule over the options starts at column 0. It is shown, with its top marked as not shown, and never
 * answered from a card. Rows need not be padded: pi passes a command's cursor escapes and backspaces
 * through (seen live, 1.10.0). A command that uses them to draw a rule at column 0 cannot be told from
 * the dialog's own.
 */
internal fun piCutPrompt(plain: String): Prompt? {
    val rows = joinPiHint(plain).lines()
    val hint = piLiveSelectHint(plain)
    var last = if (hint >= 0) hint - 1 else piBareOptions(rows) ?: return null
    while (last >= 0 && (rows[last].isBlank() || PI_SCROLL_ROW.matches(rows[last]))) last--
    var first = last
    while (first > 0 && rows[first - 1].isNotBlank()) first--
    if (first < 0 || rows.subList(first, last + 1).none { it.startsWith(" → ") }) return null
    val read = rows.take(last + 1)
    if (read.any { PI_TOP_RULE.matches(it) }) return null
    val title = "pi asks for an answer; the top of its question is not shown"
    val shown = read.take(first).joinToString("\n") { it.removePrefix(" ").trimEnd() }.trim('\n')
    return Prompt(title, emptyList(), region = rows.take(last + 1), terminalReview = true, topOffScreen = true,
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, title), QBlock(QKind.COMMAND, shown))))
}
