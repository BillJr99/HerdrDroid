package com.billmongan.herdrdroid.herdr

/**
 * 2.2.17: Claude Code 2.1.339's multi-question tab bar, "Ask  Colour ✔   Shape   Submit": no box glyphs, no
 * arrows, a tick after an answered tab, the current tab in reverse video.
 */
private val PLAIN_TAB_ITEM = Regex("""\S+(?: \S+)*""")
private const val PLAIN_TAB_MAX = 6
private const val PLAIN_TITLE_MAX = 25
/** A mark that ends a sentence: at the end of the text, or before a space. The full stop in "Tidal 1.7" is none. */
private val SENTENCE_MARK = Regex("""[.?!:](?:\s|$)""")
/** The blanks Claude draws between two tabs (each tab's own margin and one between). Prose has at most two after a sentence. */
private const val PLAIN_TAB_GAP = 3

/** Any SGR that turns reverse video on, alone or combined ("ESC[7m", "ESC[1;7m"). */
internal val SGR_REVERSE = Regex("\u001B\\[(?:[0-9]+;)*7(?:;[0-9]+)*m")

internal fun plainAskBar(row: String): Boolean = parsePlainAskBar(row.replace(TAB_CURRENT_MARK.toString(), "")) != null

/**
 * A row the generic consumers may treat as the dialog's tab bar: any box-glyph bar, or a plain
 * 2.2.17 bar with the Ask dialog's top rule on the row above it. A prose line such as
 * "Ask  Before edits  Submit" parses as a plain bar but has no rule, so it must not displace a
 * genuine bar or stand in for one (delta review of the first review's M2).
 */
internal fun liveTabBarAt(rows: List<String>, at: Int, cleanRow: (String) -> String): Boolean {
    val bar = cleanRow(rows[at])
    if (parseTabBar(bar) == null) return false
    return !plainAskBar(bar) || (at > 0 && CLAUDE_DIALOG_TOP_RULE.matches(rows[at - 1]))
}

/** A row that parses as a tab bar but is no live bar: prose shaped like a plain 2.2.17 bar. */
internal fun proseBarAt(rows: List<String>, at: Int, cleanRow: (String) -> String): Boolean =
    parseTabBar(cleanRow(rows[at])) != null && !liveTabBarAt(rows, at, cleanRow)

/** The last row of [rows] that is a live tab bar, or -1. */
internal fun lastLiveTabBar(rows: List<String>, cleanRow: (String) -> String): Int =
    rows.withIndex().lastOrNull { (i, _) -> liveTabBarAt(rows, i, cleanRow) }?.index ?: -1

/**
 * The tabs of a plain bar, each with its start in the trimmed row; null when it is no such bar: it starts "Ask  ",
 * ends in an exact "Submit", has one to five questions, and no title is long or reads as a sentence.
 * 2.2.32: a title may hold a mark ("Tidal 1.7"; before, one such title cost the whole menu its cards), and end in one
 * ("Ready?") when the row has Claude's own gaps between its tabs.
 */
internal fun parsePlainAskBar(row: String): List<Pair<QTab, Int>>? {
    val t = row.trim()
    if (!t.startsWith("Ask  ")) return null
    val items = PLAIN_TAB_ITEM.findAll(t).toList().drop(1)
    if (items.size !in 2..PLAIN_TAB_MAX || items.last().value != "Submit" || items.dropLast(1).any { it.value == "Submit" }) return null
    val drawn = items.zipWithNext().all { (a, b) -> b.range.first - a.range.last > PLAIN_TAB_GAP }
    return items.map { m ->
        val sub = m.value == "Submit"
        val title = m.value.trimEnd('✔', '✓', ' ')
        QTab(title, done = !sub && title != m.value, current = false, submit = sub) to m.range.first
    }.takeIf { tabs -> tabs.all { (q, _) -> q.title.isNotEmpty() && q.title.length <= PLAIN_TITLE_MAX && (drawn || !SENTENCE_MARK.containsMatchIn(q.title)) } }
}

/** How many rows under its first a wrapped tab bar may take: five questions and "Submit" in a pane 40 columns wide. */
private const val WRAPPED_BAR_ROWS = 3

private fun barStart(row: String) = row.trimStart().let { it.startsWith("Ask  ") || it.startsWith("←  ") }

private fun wholeBar(row: String): Boolean =
    if (row.trimStart().startsWith("←")) row.trimEnd().endsWith("→") && parseTabBar(row) != null else parsePlainAskBar(row) != null

/**
 * 2.2.19 (captured from Claude Code 2.1.351 at 60 columns): a bar too wide for the pane wraps, and its last
 * tabs go to the next row ("Ask  Main hold   0913 deps   Flash   Stale cards" over "   Submit"). Neither row
 * was a bar on its own, so a four-question dialog on a phone-width pane had no card at all. A row under the
 * dialog's top rule that starts "Ask  " and becomes a whole plain bar with the next row joined to it is
 * joined, and the next row is left blank, so every other row keeps its index ([cardRows] does the same, so
 * the parser's rows are found where they are). Styles are kept; any other screen comes back unchanged.
 */
internal fun unwrapClaudeAskBarRows(rows: List<String>): List<String> {
    var out: MutableList<String>? = withClaudeAskTopRule(rows)
    for (i in 1 until rows.size - 1) {
        val plain = stripAnsi(rows[i]).trimEnd()
        if (!barStart(plain) || wholeBar(plain)) continue
        if (!CLAUDE_DIALOG_TOP_RULE.matches(stripAnsi(rows[i - 1]))) continue
        // 2.2.33: up to three more rows, and the older bar between arrows too.
        var text = plain
        var styled = rows[i].trimEnd()
        for (n in 1..WRAPPED_BAR_ROWS) {
            val next = rows.getOrNull(i + n)?.let { stripAnsi(it).trim() }.orEmpty()
            if (next.isEmpty()) break
            // A box glyph starts a tab; other words on the next row go on with the last title.
            val gap = if (plain.trimStart().startsWith("Ask")) "   " else if (next.first() in "☐☒✔✓→") "  " else " "
            text += gap + next
            styled += gap + rows[i + n].trimStart()
            if (!wholeBar(text)) continue
            val o = out ?: rows.toMutableList().also { out = it }
            o[i] = styled
            for (k in 1..n) o[i + k] = ""
            break
        }
    }
    return out ?: rows
}

/**
 * 2.2.32: a menu one row taller than its pane loses only its top rule ("↑ 1 more line" over the footer, the tab bar on
 * the screen's first row). Every option shows, yet the multi-select had no card, nor had any question under a wrapped
 * bar. The rule goes back in the bar's place and the bar in the row under it (its second half, or the blank row), so
 * every other row keeps its index. Null when more is off the screen, or the first row is no such bar.
 */
private fun withClaudeAskTopRule(rows: List<String>): MutableList<String>? {
    if (rows.size < 6 || !stripAnsi(rows[0]).trimStart().startsWith("Ask  ")) return null
    val plain = rows.map { stripAnsi(it).trimEnd() }
    val clip = claudeAskFooterStart(plain) - 1
    if (clip < 2 || plain[clip].trim() != "↑ 1 more line") return null
    val whole = parsePlainAskBar(plain[0]) != null
    // A single choice under a whole bar is read as it is ([claudeGutteredTabAsk]).
    if (whole && (plain[1].isNotEmpty() || plain.none(CLAUDE_CLIPPED_CHECKBOX::matches))) return null
    if (!whole && parsePlainAskBar(plain[0] + "   " + plain[1].trim()) == null) return null
    return rows.toMutableList().also {
        it[0] = "─".repeat(maxOf(20, plain.maxOf(String::length)))
        it[1] = if (whole) rows[0] else rows[0].trimEnd() + "   " + rows[1].trimStart()
        it[clip] = ""
    }
}

/** [unwrapClaudeAskBarRows] over a whole screen's text. */
internal fun unwrapClaudeAskBar(text: String): String {
    val rows = text.split("\n")
    val joined = unwrapClaudeAskBarRows(rows)
    return if (joined === rows) text else joined.joinToString("\n")
}

/**
 * What Claude's question parsers read of a screen: no status notices or agent list under the dialog, and its tab bar on
 * one row. The bar is joined again at the end: a footer under other rows hides that only its top rule is missing (2.2.33).
 */
internal fun claudeDialogText(text: String): String =
    unwrapClaudeAskBar(withoutClaudeChromeUnderDialog(withoutClaudeStatusNotices(unwrapClaudeAskBar(text))))

/** [plain] with [TAB_CURRENT_MARK] before the one tab drawn in reverse video from its first letter, else null. */
internal fun markPlainCurrentTab(chars: List<Styled>, plain: String): String? {
    val tabs = parsePlainAskBar(plain) ?: return null
    val indent = plain.length - plain.trimStart().length
    val lit = chars.indices.filter { chars[it].reverse && !chars[it].ch.isWhitespace() }
    if (lit.isEmpty() || chars.subList(lit.first(), lit.last() + 1).any { !it.reverse }) return null
    val tab = tabs.singleOrNull { it.second + indent == lit.first() } ?: return null
    val rawEnd = tab.second + indent + tab.first.title.length + if (tab.first.done) 2 else 0
    if (lit.last() >= rawEnd) return null
    return plain.substring(0, lit.first()) + TAB_CURRENT_MARK + plain.substring(lit.first())
}

/** [parseTabBar]'s plain bar: its tabs, the one starting at [markAt] current, else the first unanswered. */
internal fun plainTabsOf(row: String, markAt: Int?): List<QTab>? {
    val plain = parsePlainAskBar(row) ?: return null
    var tabs = plain.mapIndexed { i, (q, at) -> q.copy(current = at == markAt) }
    if (tabs.none { it.current }) {
        val c = tabs.indexOfFirst { !it.done && !it.submit }.takeIf { it >= 0 } ?: tabs.lastIndex
        tabs = tabs.mapIndexed { i, q -> if (i == c) q.copy(current = true) else q }
    }
    return tabs
}

internal fun Prompt.maskClaudeWriteIn(key: String): Prompt {
    val checkbox = claudeCheckboxAction != null
    return copy(
        claudeWriteIn = null, claudeWriteInFocused = false, claudeWriteInMax = 0,
        // 2.2.17: the empty field reads "Type something else" in Claude Code 2.1.339, a typed one "Type something.".
        choices = if (checkbox) choices.map { if (it.keys == key) it.copy(label = "[ ] Type something") else it }
            else choices.map { if (it.keys == key && isClaudeTypeSomethingLabel(it.label)) it.copy(label = "Type something.") else it },
        parts = if (checkbox) parts?.let { body -> body.copy(tabs = body.tabs.map { if (it.current) it.copy(done = false) else it }) }
            else parts,
    )
}
