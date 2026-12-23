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
 * 2.2.32: a live pi confirm read without its closing rule, and maybe its hint: under pi's spacer row, "Yes"
 * and "No" (one of them marked) sit over pi's own footer, its folder row unindented, with at most the hint
 * between (pi clips a dialog taller than its space from the bottom; seen live, 1.10.0). pi's editor always
 * draws rules between its transcript and that footer, so quoted or scrolled output never has this shape.
 * Only Yes and No: pi's gates ask through ctx.ui.confirm. Returns the "No" row, or null.
 */
private fun piBareOptions(rows: List<String>): Int? {
    val no = rows.indexOfLast { it.trimEnd() == "   No" || it.trimEnd() == " → No" }
    if (no < 2 || rows[no - 2].isNotBlank()) return null
    val pair = rows[no - 1].trimEnd() to rows[no].trimEnd()
    if (pair != (" → Yes" to "   No") && pair != ("   Yes" to " → No")) return null
    val under = rows.drop(no + 1).filter { it.isNotBlank() }.let { r ->
        // 2.3.0: the hint, whole or cut at its end (a narrow pane wraps it and pi clips the rest).
        if (r.firstOrNull()?.trim()?.startsWith("↑↓") == true) r.drop(1) else r
    }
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
internal fun piCutPrompt(plain: String, blocked: Boolean = false): Prompt? {
    val rows = joinPiHint(plain).lines()
    piClippedBelow(rows)?.let { return piReview(rows, rows.lastIndex, piWithoutOptions(it)) }
    val hint = piLiveSelectHint(plain)
    var last = if (hint >= 0) hint - 1 else piBareOptions(rows) ?: return if (blocked) piClippedUnfooted(rows) else null
    while (last >= 0 && (rows[last].isBlank() || PI_SCROLL_ROW.matches(rows[last]))) last--
    var first = last
    while (first > 0 && rows[first - 1].isNotBlank()) first--
    if (first < 0 || rows.subList(first, last + 1).none { it.startsWith(" → ") }) return null
    val read = rows.take(last + 1)
    if (read.any { PI_TOP_RULE.matches(it) }) return null
    return piReview(rows, last, read.take(first)).copy(topOffScreen = true)
}

/** A card with no answer buttons for a prompt that is partly off screen, showing [shown] of it. */
private fun piReview(rows: List<String>, last: Int, shown: List<String>): Prompt {
    val title = PI_CUT_TITLE
    val text = shown.joinToString("\n") { it.removePrefix(" ").trimEnd() }.trim('\n')
    return Prompt(title, emptyList(), region = rows.take(last + 1), terminalReview = true,
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, title), QBlock(QKind.COMMAND, text))))
}

/**
 * 2.3.0 (the user: pi's approval was open for over a minute and the app showed no card): a command taller than a
 * small pane takes pi's footer off the screen with the choices (seen live, 1.10.0, at 44x22). With no footer to
 * prove the dialog by, this needs herdr to say that pi waits ([blocked]; pi's gates report it): the last rule on
 * the screen then opens a dialog (spacer row, padded title holding "?") that runs to the bottom edge.
 */
private fun piClippedUnfooted(rows: List<String>): Prompt? {
    val bottom = rows.indexOfLast { it.isNotBlank() }
    val top = rows.indexOfLast { PI_TOP_RULE.matches(it) }
    if (top < 0 || rows.getOrNull(top + 1)?.isNotBlank() != false) return null
    val dialog = rows.subList(top + 1, bottom + 1)
    if (dialog.any { it.isNotBlank() && !it.startsWith(" ") }) return null
    if (dialog.filter { it.isNotBlank() }.take(4).none { '?' in it }) return null
    return piReview(rows, bottom, piWithoutOptions(dialog))
}

/**
 * [dialog] without pi's Yes and No and what is under them: they are not part of the command, and pi's log is matched
 * against the command's rows. A hint row ends the dialog only where Yes and No stand right over it.
 */
private fun piWithoutOptions(dialog: List<String>): List<String> {
    fun option(row: String) = row.trim().removePrefix("→ ")
    val hint = dialog.indexOfLast { it.trimStart().startsWith("↑↓") }
    val over = if (hint > 0) dialog.take(hint).dropLastWhile(String::isBlank) else emptyList()
    return if (over.takeLast(2).map(::option) == listOf("Yes", "No")) over.dropLast(2).dropLastWhile(String::isBlank)
    else dialog.dropLastWhile { it.isBlank() || option(it) in setOf("Yes", "No") }
}

/**
 * The dialog rows of a pi question clipped at the bottom past its options (seen live, 1.10.0: "Yes" alone,
 * or no option at all): pi's folder row is the last row, with no stats row, and the rule nearest over it
 * opens a dialog (spacer, padded title holding "?") instead of closing the editor. An idle or working pi
 * draws nothing between the editor's closing rule and its footer, so old or quoted prompts never match.
 */
private fun piClippedBelow(rows: List<String>): List<String>? {
    val folder = rows.indexOfLast { it.isNotBlank() }
    val row = rows.getOrNull(folder) ?: return null
    if (!(row.startsWith("~") || row.startsWith("/")) || !PI_FOOTER_FOLDER.matches(row.trim())) return null
    val top = rows.subList(0, folder).indexOfLast { PI_TOP_RULE.matches(it) }
    if (top < 0 || rows[top + 1].isNotBlank()) return null
    val dialog = rows.subList(top + 1, folder)
    val title = dialog.filter { it.isNotBlank() }.take(4)
    if (title.firstOrNull()?.startsWith(" ") != true || title.none { '?' in it }) return null
    // With "No" still on screen the options are whole, so this is not a dialog clipped into them.
    if (dialog.last { it.isNotBlank() }.trim().removePrefix("→ ") == "No") return null
    return dialog.dropLastWhile { it.isBlank() || it.trim() == "→ Yes" }
}
