package com.billmongan.herdrdroid.herdr

/**
 * 2.2.15 (the user: "It still doesn't render all questions please fix 2.2.15"): Vibe's ask_user_question box on a
 * pane too short for it. Vibe then scrolls inside the box (a scroll bar of "█" in its right column) and its
 * key hint row ("↑↓/jk navigate  Enter select  Esc cancel") is below the visible part, so no parser took it
 * and the chat showed nothing. This reads the box that shows "User input required" above it: its question and
 * every option it shows, to read; the answer goes through Terminal (no keys: the hint that proves the live
 * focus is not drawn).
 */
internal fun vibeScrolledAsk(plain: String): Prompt? {
    val rows = plain.lines().map(String::trimEnd).dropLastWhile(String::isBlank)
    val bottom = rows.indexOfLast { VIBE_BOX_BOTTOM.matches(it.trim()) }
    if (bottom < 0 || rows.size - 1 - bottom > 2) return null
    val top = (bottom - 1 downTo 0).firstOrNull { VIBE_BOX_TOP.matches(rows[it].trim()) } ?: return null
    if ((maxOf(0, top - 4) until top).none { VIBE_INPUT_REQUIRED.containsMatchIn(rows[it]) }) return null
    val framed = rows.subList(top + 1, bottom).map(String::trim)
    if (framed.size < 3 || framed.any { !it.startsWith("│") || !it.endsWith("│") }) return null
    // The scroll bar column: "█" (thumb) or a blank track next to the right border.
    if (framed.none { it.dropLast(1).endsWith("█") }) return null
    // Keep the option's leading indent: [VIBE_OPTION] counts on it to tell an option row from prose,
    // and a one-space row is real (a cut box at the pane's edge).
    val body = framed.map { it.removePrefix("│").removeSuffix("│").trimEnd().removeSuffix("█").removeSuffix("▔").removeSuffix("▁").trimEnd() }
    // A hint row inside the box: the dialog is not scrolled; the ordinary parser reads it.
    if (body.any { VIBE_HINT.containsMatchIn(it) }) return null
    val firstOption = body.indexOfFirst { VIBE_OPTION.matches(it) }
    if (firstOption < 0) return null
    val question = body.take(firstOption).map(String::trim).filter(String::isNotEmpty).joinToString(" ")
    val options = mutableListOf<String>()
    for (row in body.drop(firstOption)) {
        val m = VIBE_OPTION.matchEntire(row)
        if (m != null) options += m.groupValues[1].trim()
        else if (row.isNotBlank() && options.isNotEmpty()) options[options.lastIndex] += " " + row.trim()
    }
    if (options.size < 2) return null
    val cut = question.isEmpty()
    val title = if (cut) "The start of this question is above the screen and not in the pane's history yet. The app keeps reading it." else question
    return Prompt(title, emptyList(), region = rows.subList(top, bottom + 1), terminalReview = true, topOffScreen = cut,
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.TEXT, title)) + options.map { QBlock(QKind.TEXT, it) }))
}

private val VIBE_BOX_TOP = Regex("""^┌─+┐$""")
private val VIBE_BOX_BOTTOM = Regex("""^└─+┘$""")
private val VIBE_INPUT_REQUIRED = Regex("""User input required""")
private val VIBE_HINT = Regex("""↑↓/jk navigate""")
private val VIBE_OPTION = Regex("""^\s{1,4}(?:[›❯>]\s*)?\d{1,2}\. (\S.*)$""")
