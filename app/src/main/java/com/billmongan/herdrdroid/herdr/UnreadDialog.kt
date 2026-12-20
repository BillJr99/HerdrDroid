package com.billmongan.herdrdroid.herdr

/*
 * 2.2.20: a dialog that is open now, that no parser could read. An agent that waits behind one gets an alert and the
 * card that leads to its terminal, never silence. Ask only once [detectPrompt] has returned nothing.
 */

/** "Esc to cancel", "Esc to go back": a dialog's way out. Claude's running row says "esc to interrupt", its input box "esc to clear". */
private val DIALOG_ESC_HINT = Regex("""^esc to (?!interrupt\b|clear\b|stop\b|undo\b)\S.{0,30}$""", RegexOption.IGNORE_CASE)
private val DIALOG_KEY_HINT = Regex("""^\S{1,20}(?: \S{1,12}){0,3} to \S.{0,60}$""")
private val DIALOG_NUMBERED = Regex("""^\s*[❯›]?\s*(\d{1,2})\. \S""")
private val DIALOG_FOCUS = Regex("""^\s*[❯›]\s*\S""")
private val DIALOG_RULE = Regex("""^\s*─{20,}\s*$""")
private val DIALOG_PANEL_TOP = Regex("""^▔{20,}\s*$""")
/** How far over its key hints a dialog's options are looked for. */
private const val DIALOG_ROWS = 60

/**
 * Whether [screen] ends in an open dialog of [agent] that the app can't read. The dialog has to be the last thing drawn:
 * one in the scrollback, or quoted by the agent, has the agent's input box or newer output under it.
 */
internal fun unreadDialog(screen: String, agent: String?): Boolean = when (agent?.let(::canonicalAgent)) {
    "copilot" -> copilotAskShapeUnread(stripAnsi(screen))
    "claude" -> unreadClaudeDialog(stripAnsi(withoutClaudeChromeUnderDialog(withoutClaudeStatusNotices(screen))).replace("\r", "").lines())
    "grok" -> grokAskOpen(stripAnsi(screen))
    else -> false
}

/** Claude's last option, highlighted: it has a rule of its own above it. */
private val CHAT_ABOUT_THIS = Regex("""^❯\s*(?:\d{1,2}\.\s+)?Chat about this$""")

/** Claude's key hints as the last rows (a narrow pane wraps them over up to three), under options numbered in order. */
private fun unreadClaudeDialog(all: List<String>): Boolean {
    val drawn = all.map { it.trimEnd() }
    val rows = drawn.dropLastWhile { it.isBlank() || CLAUDE_CLOSING_RULE.matches(it) }
    // Rows between two rules that start at the "❯" are a draft in the input box, whatever was pasted there.
    val over = rows.indexOfLast(DIALOG_RULE::matches)
    if (over >= 0 && drawn.drop(rows.size).any(DIALOG_RULE::matches) && rows.getOrElse(over + 1) { "" }.startsWith("❯") &&
        !CHAT_ABOUT_THIS.matches(rows[over + 1])) return false
    val hint = (1..minOf(3, rows.size)).firstOrNull { n ->
        val chips = rows.takeLast(n).joinToString(" ") { it.trim() }.split(" · ").map { it.trim() }
        chips.any(DIALOG_ESC_HINT::matches) && chips.all { DIALOG_ESC_HINT.matches(it) || DIALOG_KEY_HINT.matches(it) }
    } ?: return false
    val body = rows.dropLast(hint).takeLast(DIALOG_ROWS)
    // The panel /login opens, as /model's: the user opened it, so it is no question.
    val panel = body.indexOfLast(DIALOG_PANEL_TOP::matches)
    if (panel >= 0 && body.drop(panel + 1).firstOrNull(String::isNotBlank)?.trim() == "Login") return false
    var below: Int? = null
    var focused = false
    for (i in body.indices.reversed()) {
        val row = body[i]
        val number = DIALOG_NUMBERED.find(row)?.groupValues?.get(1)?.toInt()
        if (number != null) {
            if (below == number + 1) return true
            below = number
        } else if (DIALOG_FOCUS.containsMatchIn(row)) {
            // The input box, not a dialog's highlight: what stands over it is the chat.
            if (DIALOG_RULE.matches(body.getOrElse(i - 1) { "" }) && DIALOG_RULE.matches(body.getOrElse(i + 1) { "" })) return false
            focused = focused || row.trim().drop(1).trim() != "Chat about this"
        } else if (DIALOG_PANEL_TOP.matches(row) || focused && DIALOG_RULE.matches(row)) return false
    }
    return false
}

/**
 * The one place that decides that a question will stay unread, fed every full read of one wait in turn: two reads in
 * a row end in the same open dialog, and neither gave a card. One read may have caught it half drawn.
 */
internal class UnreadReads {
    private var rows: List<String>? = null

    /** One read: its [screen] and the [card] parsed from it. True once the question is proven unreadable. */
    fun onRead(screen: String, agent: String?, card: Prompt?): Boolean {
        val now = if (card != null || !unreadDialog(screen, agent)) null
            else stripAnsi(screen).replace("\r", "").lines().filter { it.isNotBlank() }.takeLast(30).map { volatileFreeRow(it.trimEnd()) }
        return (now != null && now == rows).also { rows = now }
    }
}
