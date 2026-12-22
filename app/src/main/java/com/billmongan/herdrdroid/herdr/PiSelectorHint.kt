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
