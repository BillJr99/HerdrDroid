package com.billmongan.herdrdroid.herdr

private val SUBAGENT_ANSI_SEQ = Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]|\u001B\][^\u0007\u001B]*(?:\u0007|\u001B\\)""")
private val SUBAGENT_AGENT_LIST_ROW = Regex("""^ {2}[●◯○◉✓✔✗✘] \S.*$""")
private val SUBAGENT_AGENT_LIST_MORE = Regex("""^ {2}[↓↑] \d+ more\s*$""")
private val SUBAGENT_INPUT_LEAD = Regex("""^[\s\u00A0│┃|]*[>❯›»][\s\u00A0]*""")
private val SUBAGENT_LIST_RULE = Regex("""^[\s\u00A0╭╰├└┌]*[─━═]{20,}""")
private val SUBAGENT_BOX_RULE = Regex("""^[\s\u00A0]*[╭┌╰└├]?[─━═]{10,}[╮┐╯┘┤]?[\s\u00A0]*$""")
private val SUBAGENT_TITLED_RULE = Regex("""^[\s\u00A0]*[╭├┌]?[─━═]{4,} [^─━═\s][^─━═]{0,80}? [─━═]{1,}[╮┤┐]?[\s\u00A0]*$""")
private val SUBAGENT_PLACEHOLDER = Regex("""^[\s\u00A0│┃|]*[❯>!][\s\u00A0]*Message @([^\s….]+)(?:…|\.{1,3})?$""")
private val BASH_MODE_LINE = Regex("""^!([\s\u00A0].*)?$""")

private fun isBoxRule(row: String): Boolean = SUBAGENT_BOX_RULE.matches(row) || SUBAGENT_TITLED_RULE.matches(row)

/**
 * [rows] without the list of the session and its background helpers that Claude Code 2.1.329
 * draws under its input box and status row (2.1.1: with it, the box looked too far from the
 * bottom to be the composer, and a typed draft showed no card). Only a trailing block is taken
 * off: list rows and blank rows, the first of them "  ● ", no prompt glyph, right under a short
 * footer (at most three rows) that sits under a box rule. Anything else is left as it is.
 */
internal fun withoutClaudeAgentList(rows: List<String>): List<String> {
    val plain = rows.map { it.replace(SUBAGENT_ANSI_SEQ, "") }
    var start = plain.size
    while (start > 0 && (plain[start - 1].isBlank() || SUBAGENT_AGENT_LIST_ROW.matches(plain[start - 1]) || SUBAGENT_AGENT_LIST_MORE.matches(plain[start - 1]))) start--
    val block = plain.subList(start, plain.size)
    val listed = block.filter { it.isNotBlank() }
    if (listed.isEmpty() || !listed.first().startsWith("  ● ")) return rows
    if (listed.any { SUBAGENT_INPUT_LEAD.containsMatchIn(it) }) return rows
    // The footer between the box's closing rule and the list: one to three rows.
    val footerRows = (start - 1 downTo maxOf(0, start - 4)).takeWhile { !SUBAGENT_LIST_RULE.containsMatchIn(plain[it]) }
    val ruleAt = (footerRows.lastOrNull() ?: start) - 1
    if (footerRows.isEmpty() || footerRows.size > 3 || ruleAt < 0 || !SUBAGENT_LIST_RULE.containsMatchIn(plain[ruleAt])) return rows
    return rows.subList(0, start)
}

/** 2.2.17: true when a deliberate "!" command send must be refused because a helper's view is showing. */
internal fun bangCommandRefusesHelperView(viewport: String): Boolean = claudeSubagentView(viewport) != null

/**
 * 2.2.17: the name of the helper (subagent) whose view Claude Code is showing instead of the main
 * session, or null for the main session. Two signs, either one enough: the composer's placeholder
 * reads "Message @<name>" (any lead glyph), or the agent list under the box has its filled "●" row on
 * something other than "main" while a "◯ main" row is there. A titled box rule alone is not a sign.
 */
internal fun claudeSubagentView(screen: String): String? {
    val rows = screen.lines().map { it.replace("\r", "") }
    val plain = rows.map { it.replace(SUBAGENT_ANSI_SEQ, "") }
    // Sign 1: the composer box's own placeholder names the helper (never scrollback above it).
    for (r in composerBoxRows(plain)) {
        val m = SUBAGENT_PLACEHOLDER.matchEntire(r)
        if (m != null) return m.groupValues[1]
    }
    // Sign 2: the trailing agent list under the box has its filled "●" row on something other than
    // main, while a "◯ main" row is there. The list is the same trailing block [withoutClaudeAgentList]
    // reads: list rows and blank rows under a short footer and a rule, so a filled "●" anywhere else
    // on the screen (an earlier reply, a task list) is not this sign.
    var start = plain.size
    while (start > 0 && (plain[start - 1].isBlank() || SUBAGENT_AGENT_LIST_ROW.matches(plain[start - 1]) || SUBAGENT_AGENT_LIST_MORE.matches(plain[start - 1]))) start--
    val block = plain.subList(start, plain.size).filter { it.isNotBlank() }
    if (block.isEmpty() || !block.any { SUBAGENT_AGENT_LIST_ROW.matches(it) }) return null
    if (block.any { SUBAGENT_INPUT_LEAD.containsMatchIn(it) }) return null
    val footerRows = (start - 1 downTo maxOf(0, start - 4)).takeWhile { !SUBAGENT_LIST_RULE.containsMatchIn(plain[it]) }
    val ruleAt = (footerRows.lastOrNull() ?: start) - 1
    if (footerRows.isEmpty() || footerRows.size > 3 || ruleAt < 0 || !SUBAGENT_LIST_RULE.containsMatchIn(plain[ruleAt])) return null
    val list = block.filter { SUBAGENT_AGENT_LIST_ROW.matches(it) }
    if (list.none { it.trimStart().startsWith("◯ main") }) return null
    val filled = list.firstOrNull { it.trimStart().startsWith("● ") } ?: return null
    val name = filled.trimStart().removePrefix("● ").trim().substringBefore(' ').trim()
    if (name.isEmpty() || name.equals("main", ignoreCase = true)) return null
    return name
}

private fun stripBoxFrame(row: String): String {
    var t = row.trim()
    if (t.isNotEmpty() && t.first() in "│┃|") t = t.drop(1)
    if (t.isNotEmpty() && t.last() in "│┃|") t = t.dropLast(1)
    return t.trim()
}

/** Content rows inside the bottom-most Claude composer box (plain or titled top rule), whose top is at most [up] rows above its end. */
private fun composerBoxRows(plain: List<String>, up: Int = 12): List<String> {
    val rows = withoutClaudeAgentList(plain).takeLast(48)
    val close = rows.indexOfLast { isBoxRule(it) }
    if (close < 2) return emptyList()
    val under = rows.drop(close + 1)
    if (under.count { it.isNotBlank() } > 5) return emptyList()
    if (under.any { SUBAGENT_INPUT_LEAD.containsMatchIn(it) }) return emptyList()
    val open = (close - 1 downTo maxOf(0, close - up)).firstOrNull { isBoxRule(rows[it]) } ?: return emptyList()
    return (open + 1 until close).map { stripBoxFrame(rows[it]) }.filter { it.isNotEmpty() }
}

/** The trimmed first content row of a bottom-most Claude composer box if it starts with "!", else null. */
private fun claudeBashModeLine(screen: String): String? {
    val plain = screen.lines().map { it.replace("\r", "").replace(SUBAGENT_ANSI_SEQ, "") }
    val first = composerBoxRows(plain, up = 48).firstOrNull() ?: return null
    return first.takeIf { BASH_MODE_LINE.matches(it) }
}

/** 2.2.17: true when a Claude Code composer box is in "!" (bash) mode (empty or with typed text). */
internal fun claudeBashModeComposer(screen: String): Boolean = claudeBashModeLine(screen) != null

/** True when [screen] shows Claude's box in "!" mode with nothing typed: a message leaves that mode first, or it runs as a command. */
internal fun claudeEmptyBashMode(agent: String?, screen: String?): Boolean =
    agent.equals("claude", true) && !screen.isNullOrBlank() && claudeBashModeComposer(screen) && claudeBashModeDraft(screen) == null

/** 2.2.33: true when [line], the box's first row, is its only one and shows Claude's own hint behind the "!" ([shellModeHint]). */
private fun claudeBashModeHint(screen: String, line: String): Boolean {
    val raw = screen.lines().map { it.replace("\r", "") }
    val plain = raw.map { it.replace(SUBAGENT_ANSI_SEQ, "") }
    val i = (plain.size - 2 downTo 1).firstOrNull { stripBoxFrame(plain[it]) == line && isBoxRule(plain[it - 1]) && isBoxRule(plain[it + 1]) } ?: return false
    return shellModeHint("claude", line.removePrefix("!").trim(), raw[i], raw[i - 1])
}

/** 2.2.17: non-empty "! <cmd>" draft inside a Claude Code bash-mode composer box; null when empty or placeholder. */
internal fun claudeBashModeDraft(screen: String): ComposerDraft? {
    val line = claudeBashModeLine(screen) ?: return null
    if (SUBAGENT_PLACEHOLDER.matches(line) || claudeBashModeHint(screen, line)) return null
    if (line.removePrefix("!").trim().isEmpty()) {
        // 2.2.20: a command whose first row is empty is still typed text.
        val rows = composerBoxRows(screen.lines().map { it.replace("\r", "").replace(SUBAGENT_ANSI_SEQ, "") }, up = 48)
        return if (rows.size > 1) ComposerDraft(rows.joinToString("\n"), bounded = true, menu = false) else null
    }
    return ComposerDraft(line, bounded = true, menu = false)
}

/**
 * A row of Claude's own spinner while a turn runs: "✶ Crafting… (11s · ↓ 166 tokens)", "✻ Crafting… (thinking)".
 * "Waiting for 1 background agent to finish" has no "…". At the left edge: the text of a message is indented.
 */
internal val CLAUDE_SPINNER_ROW = Regex("""^[*·✢✳✶✻✽]\s+\S.*…(?:\s+\(.*|\s*)$""")
/** Where a message or a tool call starts: nothing above the newest one is the spinner. Your own rows do not count, for queued ones stand under it. */
private val CLAUDE_ENTRY_ROW = Regex("""^[●⏺]\s""")

/** 2.2.20: Claude Code is running a turn (its footer offers to interrupt, or its spinner shows), whatever herdr's status says. */
internal fun claudeBusy(screen: String): Boolean {
    if (claudeTurnRunning(screen) || composerFooterSaysWorking(screen, "claude")) return true
    val plain = stripAnsi(screen).lines()
    val box = claudeBoxRegion(screen) ?: return false
    return plain.take(box.first).filter { it.isNotBlank() }.takeLast(40).takeLastWhile { !CLAUDE_ENTRY_ROW.containsMatchIn(it) }.any { CLAUDE_SPINNER_ROW.matches(it) }
}

/** The rows from the rule above Claude's one-row input box to the rule under it, for a check of the box alone; null when there is none. */
internal fun claudeBoxRegion(screen: String): IntRange? {
    val plain = screen.split('\n').map { it.replace("\r", "").replace(SUBAGENT_ANSI_SEQ, "") }
    val row = (plain.size - 2 downTo 1).firstOrNull {
        (SUBAGENT_INPUT_LEAD.containsMatchIn(plain[it]) || BASH_MODE_LINE.matches(plain[it].trim())) &&
            isBoxRule(plain[it - 1]) && isBoxRule(plain[it + 1])
    } ?: return null
    return row - 1..row + 1
}
