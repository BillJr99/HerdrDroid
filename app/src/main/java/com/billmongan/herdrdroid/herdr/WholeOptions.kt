package com.billmongan.herdrdroid.herdr

/*
 * 2.2.33 (asked for: question and approval cards that are "robust and user friendly and seamless and non-refusing").
 * Two checks at the one exit of every parser ([detectPrompt]), whatever the agent:
 * - an option shows whole: rows of its text that wrapped, and that its parser left out, go under its label
 *   ("Yes, and don't ask again for commands that start with" lost the command);
 * - a dialog that is only part drawn, or that a newer one is being drawn under, gives no card. The chat reads on, and
 *   offers the keys if it stays that way.
 */

private val SGR_END = Regex("""\u001B\[[0-9;]*m""")

/**
 * [text] with its blank rows empty: one filled with spaces up to the pane's width stood for text, and the rows above it were
 * lost. The end of any other row is what the agent drew, and an approval is checked against all of it. Only when every
 * row ends in the same column do its last spaces go too: then they are the pane's fill, and say nothing.
 * OpenCode always fills its rows; its own readers, and the check before an answer, know them so.
 */
internal fun emptyBlankRows(text: String, agent: String? = null): String {
    val rows = text.split('\n')
    val filled = !agent.equals("opencode", true) && filledToOneWidth(rows)
    var any = false
    val out = rows.map { row ->
        when {
            row.isEmpty() -> row
            row.replace(SGR_END, "").isBlank() -> SGR_END.findAll(row).joinToString("") { it.value }
            filled -> withoutEndSpaces(row)
            else -> row
        }.also { if (it != row) any = true }
    }
    return if (any) out.joinToString("\n") else text
}

private const val FILLED_ROWS = 4

private fun filledToOneWidth(rows: List<String>): Boolean {
    val drawn = rows.dropLastWhile { it.isEmpty() }
    if (drawn.size < FILLED_ROWS) return false
    val plain = drawn.map { it.replace(SGR_END, "") }
    fun even(of: List<String>) = of[0].isNotEmpty() && of.any { it.endsWith(" ") } &&
        (of.all { it.length == of[0].length } || displayColumn(of[0], of[0].length).let { w -> of.all { displayColumn(it, it.length) == w } })
    return even(plain) || plain.any { '\r' in it } && even(plain.map { it.replace("\r", "") })
}

/** [row] without the spaces it ends in; the style codes and the line end among them stay. */
private fun withoutEndSpaces(row: String): String {
    var end = row.length
    var codes = ""
    var cut = false
    while (end > 0) {
        val c = row[end - 1]
        if (c == ' ' || c == '\t') { end--; cut = true; continue }
        if (c == '\r') { end--; codes = "\r$codes"; continue }
        val esc = if (c == 'm') row.lastIndexOf('\u001B', end - 1) else -1
        if (esc < 0 || !SGR_END.matches(row.substring(esc, end))) break
        codes = row.substring(esc, end) + codes
        end = esc
    }
    return if (cut) row.substring(0, end) + codes else row
}

private val NUMBERED_LABEL = Regex("""^\d{1,2}[.)]\s""")

/** Whether [under], the rows below a numbered list, hold a menu of their own: rows with a highlight, buttons, or letters. */
internal fun ownMenuUnder(under: List<String>, agent: String?, blocked: Boolean): Boolean {
    if (under.none { it.isNotBlank() }) return false
    val text = under.joinToString("\n")
    return detectUnnumberedMenu(text)?.choices?.none { NUMBERED_LABEL.containsMatchIn(it.label) } == true ||
        detectButtonRow(text, numberedOk = agent.equals("vibe", true)) != null || detectLetterMenu(text, blocked) != null
}

/** Whether [got], the rows read so far above an approval's options, starts with the heading that Codex or Antigravity draws first. */
internal fun approvalHeadAt(agent: String?, got: List<QLine>): Boolean {
    val head = got.firstOrNull()?.text ?: return false
    if (agent.equals("agy", true)) return head.trim() == "Run this command?" && got.getOrNull(1)?.text?.trimStart()?.startsWith("$ ") == true
    // A narrow pane wraps the heading over up to three rows.
    return agent.equals("codex", true) && (1..3).any { n -> isCodexApprovalHeading(got.take(n).joinToString(" ") { it.text.trim() }) }
}

/** An option row: its marker, number, box or radio, and its text (group 3) from the column its wrapped rows start in. */
private val OPTION_HEAD = Regex("""^\s*([❯›>▶➤⟩→]\s*)?(\d{1,2}[.)]\s+|\d{1,2}\s+\([○●]\)\s+)?(?:\[[ xX✓✔]]\s+|[☐☒◉○●◯]\s+)?(\S.*)$""")
private val SIDE_COLUMN = Regex("""[│┃┌┐└┘├┤╭╮╰╯]""")
private val LABEL_MARK = Regex("""^(?:\d{1,2}[.)]\s+)?(?:\[[ xX✓✔]]\s+|[☐☒◉○●◯]\s+)?""")

/** Claude's note under an option on what a key does ("shift+tab to approve with this feedback"): not the option's text. */
private val KEY_NOTE = Regex("""^(?:(?:shift|ctrl|alt)\+\S+|tab|esc|enter|space) to \S""", RegexOption.IGNORE_CASE)

/** [row] without its frame: a border at its start is a space, so columns stay; one at its end goes. */
private fun unframed(row: String): String {
    val t = row.trimEnd()
    val at = t.indexOfFirst { !it.isWhitespace() }
    // A "|" at the start of a wrapped row alone is a pipe in a command, not a border.
    if (at < 0 || t[at] !in "│┃║|" || t[at] == '|' && !t.endsWith('|')) return t
    return t.substring(0, at) + " " + t.substring(at + 1).trimEnd().removeSuffix(t[at].toString()).trimEnd()
}

/** [p] with the wrapped rows of its options that [plain] shows and its parser left out, as their description. */
internal fun wholeOptions(plain: String, p: Prompt, agent: String? = null): Prompt {
    // Claude's own parsers read descriptions, previews and tabs row by row; the frame-proven ones took every row.
    if (p.terminalReview || p.claudeAsk || p.horizontal || p.compactAsk != null || p.ompAsk != null || p.openCodeQuestionFrame != null) return p
    val rows = plain.replace("\r", "").lines().map(::unframed)
    val heads = rows.map { OPTION_HEAD.matchEntire(it) }
    val at = IntArray(p.choices.size) { -1 }
    var below = rows.size
    for (i in p.choices.indices.reversed()) {
        val label = letters(p.choices[i].label.replace(LABEL_MARK, ""))
        // A row of the app's own ("Submit all answers") is on no screen.
        if (label.isEmpty()) return p
        val row = (below - 1 downTo 0).firstOrNull { r ->
            val text = letters(heads[r]?.groupValues?.get(3).orEmpty())
            text.isNotEmpty() && (text.startsWith(label) || label.startsWith(text) && text.length >= minOf(label.length, 3))
        } ?: return p
        at[i] = row
        below = row
    }
    var changed = false
    val choices = p.choices.mapIndexed { i, c ->
        val head = heads[at[i]]!!
        val col = head.groups[3]!!.range.first
        val numbered = head.groupValues[2].isNotEmpty()
        val have = letters(c.label + c.description.orEmpty())
        val left = mutableListOf<String>()
        val under = mutableListOf<String>()
        val label = letters(c.label)
        var above = letters(head.groupValues[3])
        var r = at[i] + 1
        while (r < (at.getOrNull(i + 1) ?: rows.size)) {
            val row = rows[r]
            val h = heads[r] ?: break
            val text = h.groupValues[3]
            // A blank row, a rule, a hint, another marked row, a second column, or text further left ends the option.
            if (letters(text).isEmpty() || h.groupValues[1].isNotEmpty() || h.groupValues[2].isNotEmpty() || SIDE_COLUMN.containsMatchIn(row)) break
            val start = row.indexOfFirst { !it.isWhitespace() }
            // Antigravity wraps a long option to the left edge of the screen, Hermes one column left of the option's text.
            val least = if (agent.equals("hermes", true)) col - 1 else col
            if (if (numbered) start < least && !agent.equals("agy", true) else start <= col) break
            if (isDialogFooterRow(row) || KEY_NOTE.containsMatchIn(text)) break
            // With the end of the row above it: a short row ("'for'") can also stand elsewhere in the label.
            fun notIn(shown: String) = above.takeLast(12) + letters(text) !in shown && (letters(text).length < 12 || letters(text) !in shown)
            if (notIn(have)) left += text.trim()
            if (notIn(label)) under += text.trim()
            above = letters(text)
            r++
        }
        if (left.isEmpty()) return@mapIndexed c
        changed = true
        // In the order of the screen when the description is one of these rows: the label's last words, then "(Recommended)".
        val drawn = under.joinToString(" ")
        c.copy(description = if (letters(c.description.orEmpty()) in letters(drawn)) drawn else (listOfNotNull(c.description) + left).joinToString(" "))
    }
    return if (changed) p.copy(choices = choices).withSpanOf(p) else p
}

private val BOX_BOTTOM = Regex("""^\s*[╰└][─━]""")
private val GROK_WRITE_ROW = Regex("""^\s*┃\s*z \([○●]\)""")
private val OMP_ASK_TOP = Regex("""^╭─ Ask\b.*─""")

/** Whether [p] was read from a dialog that is not all there: rows of it, or of the next one, would pass for options. */
internal fun partDrawn(plain: String, p: Prompt, agent: String?): Boolean {
    if (p.terminalReview || p.choices.isEmpty()) return false
    val rows = plain.lines()
    // Grok's and Oh My Pi's own readers take these whole or not at all; the general reader joins or splits their rows.
    if (agent.equals("grok", true) && !p.grokAsk && rows.takeLast(16).any(GROK_WRITE_ROW::containsMatchIn)) return true
    if (agent.equals("omp", true) && p.ompAsk == null && p.ompForm == null && rows.takeLast(60).indexOfLast(OMP_ASK_TOP::containsMatchIn).let { top ->
            top >= 0 && rows.takeLast(60).drop(top).any { it.trim().trim('│').trim().removePrefix("❯").trim() == "Submit" } }) return true
    // A framed dialog closed, and the heading of another is drawn under it.
    val last = letters(p.choices.last().label.replace(LABEL_MARK, "")).take(12)
    val at = rows.indexOfLast { last.isNotEmpty() && last in letters(it) }
    if (at < 0 || rows[at].trimStart().firstOrNull() != '│') return false
    val closed = (at + 1 until rows.size).firstOrNull { BOX_BOTTOM.containsMatchIn(rows[it]) } ?: return false
    return rows.drop(closed + 1).any { it.trimStart().startsWith("│") && isDialogHeaderRow(it) }
}

private val MENU_ROW = Regex("""^(\s*)([❯›>⟩▸→▶➤]\s*)?(?:(\d{1,2})(?:[.)]\s+|\s+\([○●]\)\s+|\s{2,})|([◉○●◯])\s+)?(\S.*)$""")
private val YES_ROW = Regex("""^\s*y\s{2,}Yes\b.*""")
private val NO_ROW = Regex("""^\s*n\s{2,}No\b.*""")

/**
 * Whether [rows] (with text only) end on a menu, though its key hints are not drawn: a highlighted option with another
 * option beside it, close to the last row. For a pane that herdr calls working; the caller has checked that no input box
 * shows. A list in a message has no highlight. An unnumbered menu must be indented, as an echoed message is not.
 */
internal fun endsOnMenu(rows: List<String>, agent: String?): Boolean {
    val tail = rows.takeLast(24).map(::unframed)
    if (tail.zipWithNext().any { (a, b) -> YES_ROW.matches(a) && NO_ROW.matches(b) } && tail.takeLast(4).any(NO_ROW::matches)) return true
    class Row(val i: Int, val pointed: Boolean, val number: Int?, val radio: Boolean, val col: Int, val indent: Int)
    val all = tail.mapIndexedNotNull { i, r ->
        val m = MENU_ROW.matchEntire(r) ?: return@mapIndexedNotNull null
        Row(i, m.groupValues[2].isNotBlank(), m.groupValues[3].toIntOrNull(), m.groupValues[4].isNotEmpty(), m.groups[5]!!.range.first, m.groupValues[1].length)
    }
    val on = all.lastOrNull { it.pointed } ?: return all.count { it.number != null && Regex("""\d\s+\([○●]\)""").containsMatchIn(tail[it.i]) }.let { it >= 2 } &&
        all.last { it.number != null }.i >= tail.size - 4
    val beside = when {
        on.number != null -> all.filter { it.number == on.number - 1 && it.i < on.i || it.number == on.number + 1 && it.i > on.i }
        on.radio -> all.filter { it.i != on.i && it.radio && it.col == on.col }
        on.indent == 0 || agent.equals("claude", true) -> emptyList()
        else -> all.filter { it.i != on.i && !it.pointed && it.number == null && it.col == on.col && kotlin.math.abs(it.i - on.i) <= 6 }
    }
    // The first option alone, right under its question: the rest is still to be drawn.
    // Claude and Codex draw a sent message the same way, Codex always with its input box under it.
    if (beside.isEmpty()) return on.number == 1 && on.i == tail.lastIndex &&
        (!agent.equals("claude", true) || tail.getOrNull(on.i - 1)?.trimEnd()?.endsWith("?") == true)
    val end = (all.filter { on.number != null && it.number != null || on.radio && it.radio } + beside + on).maxOf { it.i }
    return tail.lastIndex - end <= 8
}
