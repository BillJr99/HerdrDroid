package com.billmongan.herdrdroid.herdr

/**
 * Claude Code's passing status notices (2.2.19, the user: "Update installed printed in the terminal seems to throw it off
 * of rendering questions"): the update notice and a failed update, the context warning, a failed MCP server and the
 * IDE row. Claude Code draws them right-aligned over or under its input area, so over, inside or under a dialog.
 */
private val CLAUDE_STATUS_NOTICE = Regex(
    """^\s*(?:[✔✓] Update installed · (?:/restart|Restart) to (?:apply|update)|""" +
        """[✗✘] Auto-update failed · Try claude doctor(?: or npm i -g @?[\w./-]+)?|Context left until auto-compact: \d+%|""" +
        """\d+ MCP servers? failed · /mcp|◯ IDE connected(?: ⧉ In \S+)?)\s*$""",
)

// Optional session feedback can wrap between the title and the four shortcuts.
private val SESSION_FEEDBACK = Regex(
    """How is Claude doing this session\?(?:\s*\(optional\))?\s+""" +
        """1[.:)]?\s+Bad[\s·│|]+2[.:)]?\s+Fine[\s·│|]+3[.:)]?\s+Good[\s·│|]+0[.:)]?\s+Dismiss"""
)

internal fun withoutClaudeSurvey(text: String): String {
    if ("Dismiss" !in text) return text
    val rows = text.split('\n')
    val end = rows.indexOfLast { "Dismiss" in it && stripAnsi(it).trimEnd().endsWith("Dismiss") }
    if (end < 0) return text
    for (start in end downTo maxOf(0, end - 6)) {
        if ("How" !in rows[start]) continue
        val block = rows.subList(start, end + 1).joinToString(" ") { stripAnsi(it).trim() }
        if (SESSION_FEEDBACK.matches(block)) return (rows.take(start) + rows.drop(end + 1)).joinToString("\n")
    }
    return text
}

/** [text] without Claude Code's status notices ([CLAUDE_STATUS_NOTICE]), matched without styling. */
internal fun withoutClaudeStatusNotices(text: String): String {
    val rows = text.split("\n")
    val kept = rows.filterNot { CLAUDE_STATUS_NOTICE.matches(stripAnsi(it).replace("\r", "")) }
    return if (kept.size == rows.size) text else kept.joinToString("\n")
}

/**
 * The hint row under Claude Code 2.1.329's permission dialogs: "Esc to cancel", "Esc to cancel · Tab
 * to amend" (2.1.4, captured against a mock API; "ctrl+e to explain" from the program). Claude draws
 * nothing under an open dialog, so this row last on screen means the dialog is open now.
 */
private val CLAUDE_PERMISSION_FOOTER_LEAD = Regex("""^Esc to cancel$""", RegexOption.IGNORE_CASE)

/**
 * 2.2.3 (the user: "Claude tab herdrdroid failed to parse that yes/no question"): the hint row read by
 * its structure, so later chips keep working: "Esc to cancel" first, then any number of " · " chips
 * that are each a key hint ([HINT_SEGMENT]: "Tab to amend", "ctrl+e to explain", Claude Code
 * 2.1.330's "ctrl+x ctrl+k twice to stop background agents"). 2.1.4 took only the first two chips.
 */
internal fun isClaudePermissionFooter(row: String): Boolean {
    val chips = row.trim().trim('│', '┃', '|').trim().split(Regex("""\s+·\s+"""))
    if (CLAUDE_PERMISSION_FOOTER_LEAD.matches(chips.first())) return chips.drop(1).all { HINT_SEGMENT.containsMatchIn(it.trim()) }
    // 2.2.19: Claude Code 2.1.352 puts Esc last: "tab to amend · ctrl+x ctrl+k twice to … · esc to cancel".
    return CLAUDE_PERMISSION_FOOTER_LEAD.matches(chips.last()) && chips.any { CLAUDE_PERMISSION_CHIP.matches(it) } &&
        chips.all { HINT_SEGMENT.containsMatchIn(it.trim()) }
}

/** A hint only a permission dialog has, so an Ask's "enter to select · esc to cancel" is never taken for one (2.2.19). */
private val CLAUDE_PERMISSION_CHIP = Regex("""^(?:tab to amend|ctrl\+e to explain)$""", RegexOption.IGNORE_CASE)
/** How many rows a narrow pane can wrap the permission hint row over. */
private const val CLAUDE_FOOTER_ROWS = 4
private val CLAUDE_CLIPPED_ABOVE = Regex("""^↑ [1-9][0-9]* more lines?$""")
/** Claude's "↑ 11 more lines", as [canonicalClaudePermissionTail] keeps it on the hint row. */
internal val CLAUDE_CLIP_CHIP = Regex("""· ↑ [1-9][0-9]* more lines?$""")

/**
 * 2.2.19 (the user: a long Bash permission was unreadable in Chat and Terminal): Claude Code 2.1.352 draws a permission
 * taller than its pane with "↑ 11 more lines" between its options and its hint row, the hint row with Esc last, and
 * in a narrow pane over several rows. [rows] with that tail as the one row the parsers know, Esc first and the
 * clip count as its last hint; the same list when there is no such tail.
 */
internal fun canonicalClaudePermissionTail(rows: List<String>): List<String> {
    val plain = rows.map { stripAnsi(it).replace("\r", "").trim() }
    var end = plain.size - 1
    var rules = 0
    while (end >= 0 && (plain[end].isEmpty() || rules < 2 && CLAUDE_CLOSING_RULE.matches(plain[end]))) {
        if (plain[end].isNotEmpty()) rules++
        end--
    }
    if (end < 0) return rows
    val start = (maxOf(0, end - CLAUDE_FOOTER_ROWS + 1)..end).firstOrNull { s ->
        (s..end).none { plain[it].isEmpty() } && isClaudePermissionFooter(plain.subList(s, end + 1).joinToString(" "))
    } ?: return rows
    val above = (start - 1 downTo 0).firstOrNull { plain[it].isNotEmpty() }
    val clip = above?.takeIf { CLAUDE_CLIPPED_ABOVE.matches(plain[it]) }
    val chips = plain.subList(start, end + 1).joinToString(" ").split(Regex("""\s+·\s+"""))
    if (clip == null && start == end && CLAUDE_PERMISSION_FOOTER_LEAD.matches(chips.first())) return rows
    val count = listOfNotNull(clip?.let { plain[it] })
    val others = chips.filterNot(CLAUDE_PERMISSION_FOOTER_LEAD::matches)
    // Never wider than the pane: the parsers measure a dialog's rules and its wrapped rows against its widest row.
    val pane = rows.maxOf { stripAnsi(it).trimEnd().length }
    val hints = listOf(others, others.filter(CLAUDE_PERMISSION_CHIP::matches), emptyList())
        .map { listOf("Esc to cancel") + it + count }.let { forms -> forms.firstOrNull { it.joinToString(" · ").length < pane } ?: forms.last() }
    return rows.take(clip ?: start) + (" " + hints.joinToString(" · ")) + rows.drop(end + 1)
}
