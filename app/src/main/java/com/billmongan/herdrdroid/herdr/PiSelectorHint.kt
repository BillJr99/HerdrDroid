package com.billmongan.herdrdroid.herdr

internal val PI_SELECT_FOOTER = Regex("""↑↓\s+navigate\s+enter\s+select\s+escape/ctrl\+c\s+cancel""", RegexOption.IGNORE_CASE)

/** Pi wraps its selector help at word boundaries. Keep row indices for the original pane read. */
internal fun joinPiHint(screen: String): String {
    if ("↑↓" !in screen) return restorePiHint(screen)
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
 * 2.2.32: a live pi confirm read without its hint and closing rule: under its dialog's rule, "Yes" and
 * "No" (one of them marked) sit directly over pi's folder row, with at most the stats row after it. pi's
 * editor always draws rules between its transcript and that row, so quoted or scrolled output never has
 * this shape. The hint is put back under the options so the usual parsers and answer checks read it.
 */
internal fun restorePiHint(screen: String): String {
    val rows = screen.lines()
    val text = rows.indices.filter { rows[it].isNotBlank() }
    fun row(back: Int) = text.getOrNull(text.size - back)?.let { rows[it].trim() }.orEmpty()
    val under = if (PI_FOOTER_STATS.matches(row(1)) || PI_FOOTER_STATS_CUT.matches(row(1))) 2 else 1
    if (!PI_FOOTER_FOLDER.matches(row(under))) return screen
    val yes = row(under + 2)
    val no = row(under + 1)
    if (!(yes == "→ Yes" && no == "No" || yes == "Yes" && no == "→ No")) return screen
    val last = text[text.size - under - 1]
    if (text[text.size - under - 2] != last - 1) return screen
    if (rows.subList(maxOf(0, last - TALL_QUESTION_ROWS), last).none { PI_DIALOG_RULE.matches(it) }) return screen
    return (rows.take(last + 1) + "" + "↑↓ navigate  enter select  escape/ctrl+c cancel").joinToString("\n")
}
