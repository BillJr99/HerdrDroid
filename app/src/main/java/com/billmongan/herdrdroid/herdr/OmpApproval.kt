package com.billmongan.herdrdroid.herdr

/**
 * 2.2.12 (the user, 2026-11-28: approving Oh My Pi's tool approval from the card "says question updated or
 * already sent" and goes through only after several tries): the approval box read whole, by its own rows.
 *
 *   ╭─ Allow tool: bash ─────────────╮
 *   │ Command: touch marker.txt      │   what it asks (a Reason row, more command rows)
 *   │ ❯ Approve                      │   the options, "❯" on the highlighted one
 *   │   Approve bash for this session│
 *   │   Deny                         │
 *   ├────────────────────────────────┤
 *   │ ↑/↓ choose · ⏎ select · … · type to deny and steer │
 *   ╰────────────────────────────────╯
 *
 * Only the box at the bottom of the screen counts (under it nothing but Oh My Pi's own status rows). The
 * card's guard is the box's rows ([Prompt.dialogRows], [cardRegion]), so the spinner, the running times,
 * a running tool's output and the "⎋ …" row around it never stop an answer; a changed command, option
 * or highlight still does. Any text typed into the box denies the tool ("type to deny and steer"), so
 * the options go only as arrows and Enter ([cardMayTypeChoice]); the card's own typed row denies on purpose.
 */
private val OMP_APPROVAL_TOP = Regex("""^╭─\s*Allow tool:\s*(\S.*?)\s*─*╮$""")
private val OMP_APPROVAL_BOTTOM = Regex("""^╰─+╯$""")
private val OMP_APPROVAL_RULE = Regex("""^├─+┤$""")
/** An option row inside the box: the highlight or two spaces, then the label. */
private val OMP_APPROVAL_OPTION = Regex("""^(❯ |  )(\S.*)$""")
/** The words Oh My Pi's approval options start with; a command's own indented rows never do. */
private val OMP_APPROVAL_LABEL = Regex("""^(Approve|Deny|Allow|Reject|Always|Never)\b.*$""")

private val OMP_TOOL_OUTPUT = Regex("""^├─+ Output ─+┤$""")
private val OMP_TOOL_FOOT = Regex("""^╰─+ .*(⏱|\bexecute\b).*╯$""")

/**
 * 2.2.32: [plain] with the rows of Oh My Pi's tool boxes left blank. A box with an "Output" rule or a
 * running or finished tool footer ("⏱", "execute") shows a tool at work: its "▶" marks the command that
 * is running, which read as a highlighted option made a question card (and its alert) out of nothing.
 * The approval box and the Ask box have neither, so they stay.
 */
internal fun ompWithoutToolBoxes(plain: String): String {
    val rows = plain.lines().toMutableList()
    var from = -1
    for (i in rows.indices) {
        val t = rows[i].trim()
        if (t.startsWith("╭") || (from < 0 && (t.startsWith("│") || t.startsWith("├")))) from = i
        else if (t.startsWith("╰") && from >= 0) {
            if (OMP_TOOL_FOOT.matches(t) || (from..i).any { OMP_TOOL_OUTPUT.matches(rows[it].trim()) })
                for (j in from..i) rows[j] = ""
            from = -1
        } else if (!t.startsWith("│") && !t.startsWith("├")) from = -1
    }
    return rows.joinToString("\n")
}

/** A box row's text without its frame: "│ ❯ Approve   │" is "❯ Approve" (its leading spaces kept). */
private fun ompBoxText(row: String): String? {
    val t = row.trim()
    if (t.length < 2 || !t.startsWith("│") || !t.endsWith("│")) return null
    return t.removePrefix("│").removeSuffix("│").removePrefix(" ").trimEnd()
}

/** The label of an option row of the box as [cardRegionRow] gives it, or null when it isn't one. */
internal fun ompApprovalOptionLabel(row: String): String? {
    val t = ompBoxText(row) ?: return null
    val m = OMP_APPROVAL_OPTION.matchEntire(t) ?: return null
    return m.groupValues[2].trim().takeIf { OMP_APPROVAL_LABEL.matches(it) }
}

private const val OMP_TYPE_HINT = "type to deny and steer"
/** Whether the hint row [row] says that typed text denies the tool: the hint whole, or (2.3.1) cut by the box's width after "type to deny". */
private fun saysTypeToDeny(row: String): Boolean = OMP_TYPE_HINT in row || row.endsWith("…") &&
    row.removeSuffix("…").substringAfterLast(" · ").trimEnd().let { it.startsWith("type to deny") && OMP_TYPE_HINT.startsWith(it) }

/** Oh My Pi's approval box on [plain] as a card, or null when it isn't there whole and live. */
internal fun ompToolApproval(plain: String): Prompt? {
    val lines = plain.lines()
    val top = lines.indexOfLast { OMP_APPROVAL_TOP.matches(it.trim()) }
    if (top < 0) return null
    val tool = OMP_APPROVAL_TOP.matchEntire(lines[top].trim())!!.groupValues[1]
    val bottom = (top + 1 until lines.size).firstOrNull { lines[it].trim().startsWith("╰") } ?: return null
    if (!OMP_APPROVAL_BOTTOM.matches(lines[bottom].trim())) return null
    if (!OmpAsk.onlyStatusRows(lines.drop(bottom + 1))) return null
    val rule = (top + 1 until bottom).filter { OMP_APPROVAL_RULE.matches(lines[it].trim()) }
    if (rule.size != 1) return null
    val content = (top + 1 until rule.single()).map { ompBoxText(lines[it]) ?: return null }
    val footer = (rule.single() + 1 until bottom).map { ompBoxText(lines[it]) ?: return null }
    if (footer.none { OMP_APPROVAL_FOOTER.containsMatchIn(it) }) return null
    // The options: the run of option rows that ends the box's upper part, exactly one highlighted.
    var first = content.size
    while (first > 0 && content[first - 1].let { OMP_APPROVAL_OPTION.matchEntire(it)?.groupValues?.get(2)?.trim()?.let(OMP_APPROVAL_LABEL::matches) == true }) first--
    val options = content.drop(first)
    val asked = content.take(first).filter { it.isNotBlank() }
    // A tool with nothing to show (commit) has only a blank row above its options: the title is the question.
    if (options.size < 2) return null
    val highlighted = options.indices.filter { options[it].startsWith("❯ ") }
    if (highlighted.size > 1) return null
    val labels = options.map { it.drop(2).trim() }
    val choices = labels.mapIndexed { i, l -> Choice(l, (i + 1).toString(), false) } +
        (if (footer.any(::saysTypeToDeny)) listOf(Choice(OMP_STEER_LABEL, OMP_STEER, false)) else emptyList())
    val question = asked.joinToString(" ") { it.trim() }.ifEmpty { "Allow tool: $tool" }
    val parts = questionParts(listOf(QLine("Allow tool: $tool")) + asked.map { QLine(it.trim()) })
    return Prompt(question, choices, selected = highlighted.singleOrNull()?.let { (it + 1).toString() }, parts = parts,
        ompApproval = true).also { p ->
        val rowsAt = top + 1 + first
        p.dialogRows = DialogRows((top..bottom).map { cardRegionRow(lines[it]) }, options.indices.map { rowsAt + it - top })
    }
}

/**
 * Whether the card may type [c]'s own keys as text when no arrows can be worked out for it. Never in
 * Oh My Pi's approval box: typed text there denies the tool. 2.2.15: never in Copilot's or Grok's ask
 * dialog either (their write-in rows are typed into, never tapped).
 */
internal fun cardMayTypeChoice(p: Prompt, c: Choice): Boolean = !p.ompApproval && !p.copilotAsk && !p.grokAsk

/**
 * hd235: the one line when the whole prompt could not be found. When it was found, nothing is said about it: the card
 * simply holds the whole command, question and options.
 */
internal const val OMP_PART_NOTE = "Part of this is hidden. Open Terminal to see it all."

/**
 * 2.2.33: the rows of an approval box that hides a part of what it asks (omp 19.6): text over eight rows scrolls beside a
 * bar, and a command is drawn as its first line, cut at the box's width, with "…". Null when the box shows all of it.
 */
private fun ompCutRows(card: Prompt): Pair<List<String>, Boolean>? {
    val d = card.dialogRows?.takeIf { card.ompApproval } ?: return null
    val rows = d.rows.subList(1, d.options.firstOrNull() ?: return null).map { ompBoxText(it) ?: return null }
    val bars = rows.size >= 8 && rows.any { it.endsWith("█") } && rows.all { it.endsWith("█") || it.endsWith("│") }
    if (bars) return rows.map { it.dropLast(1).trimEnd() } to true
    return (rows to false).takeIf { rows.any { it.endsWith("…") || OMP_MORE_SEGMENTS.containsMatchIn(it) } }
}
private val OMP_MORE_SEGMENTS = Regex("""… \(\d+ (?:more|allowed) segments?\)""")

internal fun isOmpCut(card: Prompt?): Boolean = card != null && ompCutRows(card) != null

/** [card], when its box hides a part, with the whole command when exactly one of [calls] is the one on the screen. The answers stay. */
internal fun withOmpLog(card: Prompt?, calls: List<PiCall>): Prompt? {
    if (card == null) return null
    val (rows, bars) = ompCutRows(card) ?: return card
    fun bare(s: String) = s.filterNot { it.isWhitespace() }
    val seen = bare(rows.joinToString(""))
    val from = seen.indexOf("Command:")
    val text = if (from >= 0) seen.substring(from) else seen
    val call = calls.filter { c ->
        val whole = "Command:" + bare(c.command)
        // One row is the first line, cut by the box's width too. Its start alone can fit two calls, and then neither is taken.
        if (!bars) from >= 0 && text.endsWith("…") && ("Command:" + bare(c.command.trim().lineSequence().first())).startsWith(text.removeSuffix("…"))
        else if (from >= 0) whole.startsWith(text) else text.length >= 40 && text in whole
    }.takeIf { card.dialogRows!!.rows[0].contains("Allow tool: bash ") }?.singleOrNull()?.takeIf {
        bars || text.length > "Command:".length + 24 || text.removeSuffix("…") == "Command:" + bare(it.command.trim().lineSequence().first())
    }
    val parts = card.shownParts()
    if (call == null) return card.copy(parts = parts.copy(blocks = parts.blocks + QBlock(QKind.TEXT, OMP_PART_NOTE))).withSpanOf(card)
    val reason = rows.takeWhile { !it.trimStart().startsWith("Command:") }.joinToString(" ") { it.trim() }.trim().takeIf { from > 0 }
    return card.copy(question = "Command: ${call.command}", ompCallId = call.id,
        parts = QuestionParts(emptyList(), listOfNotNull(
            QBlock(QKind.HEADING, "Allow tool: bash"), reason?.let { QBlock(QKind.TEXT, it) },
            QBlock(QKind.COMMAND, call.command)))).withSpanOf(card)
}
/** Alerts read the box without the chat log. Match the reminder to those same words. */
internal fun Prompt.reminderQuestion(): String =
    if (ompFromLog) dialogRows?.let { ompToolApproval(it.rows.joinToString("\n")) }?.question ?: question else question

internal val Prompt.ompFromLog: Boolean get() = ompCallId != null

/** Display only. A missing log can fill in later. Two known calls must agree even if the box looks identical. */
internal fun sameOmpBox(a: Prompt, b: Prompt): Boolean {
    if (!a.ompApproval || !b.ompApproval || a.choices != b.choices) return false
    if (a.ompFromLog && b.ompFromLog && (a.ompCallId != b.ompCallId || a.question != b.question)) return false
    val left = a.dialogRows ?: return false
    val right = b.dialogRows ?: return false
    return left.options == right.options && left.rows.size == right.rows.size &&
        left.rows.indices.all { it in left.options || left.rows[it] == right.rows[it] }
}

/** Preserve only the description. Keep the live selection and rows, and require the original call on a tap. */
internal fun Prompt.keepOmpCommand(previous: Prompt?): Prompt {
    if (ompFromLog || previous?.ompFromLog != true || !sameOmpBox(previous, this)) return this
    return copy(question = previous.question, parts = previous.parts, ompCallId = previous.ompCallId).withSpanOf(this)
}

/** Oh My Pi's status line over its input box: a spinner at work, "\u03c0" at rest, "\u2753" while it asks. */
private val OMP_STATUS_LINE = Regex("""^\s*([\u2800-\u28FF]|\u03C0)\s.*\S\s+\u25B6.*$""")
private val OMP_ASK_KEYS = Regex("""\u23CE select|enter select|\u2191/\u2193 choose|\u2191\u2193 (navigate|move)|(esc|\u238B) (cancel|deny|to cancel)""")

/**
 * 2.3.6: herdr can go on calling Oh My Pi blocked long after its question was answered elsewhere. Its own status line is
 * the proof that it went on: working or at rest, never the mark it shows while it asks. An approval box keeps the
 * spinner, so any trace of a box, of its keys or of a menu leaves the pane waiting; so does a screen that is not known.
 */
internal fun ompWentOn(raw: String): Status? {
    val plain = stripAnsi(raw)
    val rows = ompWithoutToolBoxes(plain).lines().filter { it.isNotBlank() }
    val box = rows.indexOfLast { it.startsWith("\u2570\u2500") && !it.trimEnd().endsWith("\u256F") }
    if (box < 1 || box != rows.size - 1) return null
    val mark = OMP_STATUS_LINE.matchEntire(rows[box - 1])?.groupValues?.get(1) ?: return null
    if (rows.any { OMP_APPROVAL_TOP.matches(it.trim()) || OMP_ASK_KEYS.containsMatchIn(it) }) return null
    if (ompToolApproval(plain) != null || detectPrompt(forPhone(plain), true, "omp") != null ||
        detectUnnumberedMenu(forPhone(rows.joinToString("\n"))) != null) return null
    return if (mark == "\u03C0") Status.IDLE else Status.WORKING
}
