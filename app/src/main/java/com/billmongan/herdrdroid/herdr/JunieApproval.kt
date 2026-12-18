package com.billmongan.herdrdroid.herdr

/**
 * Junie's own dialogs: its permission dialog, its trust prompt and its ask_user question (card hd2217-junie; rebuilt in
 * 2.2.20 from screens recorded on Junie 26.12.2, screens/junie/captured-2.2.20). Its hooks do not report them, so the app
 * reads the screen and shows them as a card whatever herdr says.
 *
 * A dialog counts only while it is the last thing on the screen. From there three outcomes are possible:
 * - not a live dialog: null;
 * - a live dialog read whole, with its focus seen: a card with its options;
 * - a live dialog the app can't read whole (a command cut by "tab to expand", a path split over rows, rows off the
 *   screen, no visible focus, text already typed): a card that points to the terminal and offers no answer.
 */

/** The rule Junie draws in a dialog. */
private val JUNIE_RULE = Regex("""^( {3}| {5})─{4,}\u2014?$""")
private val JUNIE_REASON = Regex("""^ {3}> """)
private const val JUNIE_REJECT_LABEL = "Or reject with a reason"
private const val JUNIE_TYPE_LABEL = "Or type your own answer…"
internal const val JUNIE_RUN_TITLE = "Allow running this command?"
private const val JUNIE_VIEW_TITLE = "Allow viewing files?"
private val JUNIE_FILE_TITLES = setOf("Allow changes in this file?", JUNIE_VIEW_TITLE)
private val JUNIE_ACTIVITY = Regex("""^ {3}[!⠀-⣿] \S""")
private val JUNIE_RUN = Regex("""^ {3}! Trying to run (.+)$""")
private val JUNIE_FILE = Regex("""^ {3}[⠀-⣿] (\p{L}+) (\S.*?)((?: [+−-]\d+)*)(?:\s{2,}(?:\d+h )?(?:\d+m )?\d+s)?$""")
private val JUNIE_COLLAPSE = Regex("""\s*▾\s+tab\s+to\s+collapse$""")

/**
 * 2.2.17 review M2: the dialog must be live at the bottom. Rows under the options (a receipt, an
 * idle prompt, newer output) mean the answer has been given and the old dialog scrolled up; a
 * trailing blank row is still the screen's edge.
 */
internal fun liveAtBottom(rows: List<String>, lastRow: Int): Boolean =
    rows.drop(lastRow + 1).all { it.isBlank() }

internal fun cells(s: String): Int = displayColumn(s, s.length)
private fun indent(s: String) = s.length - s.trimStart().length

/** [raw] without the dash Junie draws in the screen's last column as its scroll bar. */
private fun junieRows(raw: List<String>): List<String> {
    // The permission dialog's rule ends at the scroll bar's column, the question's four columns before it. A very short pane
    // shows no rule: there the bar is the one column in which several rows end with it.
    val edge = raw.lastOrNull { JUNIE_RULE.matches(it) }?.let { cells(it) + if (indent(it) == 5) 4 else 0 }
        ?: raw.filter { it.endsWith(" \u2014") }.map(::cells).groupingBy { it }.eachCount().entries.singleOrNull { it.value > 1 }?.key ?: return raw
    return raw.map { if (it.endsWith('\u2014') && cells(it) == edge && it.dropLast(1).let { t -> t.isEmpty() || t.last() == ' ' }) it.dropLast(1).trimEnd() else it }
}

/** A live dialog that is not answered from the app: the card says so, shows its rows and points to the terminal. */
internal fun dialogForTerminal(asks: String, rows: List<String>, agent: String): Prompt = Prompt(
    "$asks\n$DIALOG_NOT_WHOLE", emptyList(), terminalReview = true,
    region = rows.map(::stillRow).dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }.takeLast(24).ifEmpty { listOf(UNREAD_SCREEN) },
    junieDialog = agent == "junie", freehandPicker = agent == "freehand",
)

internal const val DIALOG_NOT_WHOLE = "The app can't read all of this from the screen, so it offers no answer here. Open the terminal to read it and answer."

/** [row] without its spinner and running time, which change between two reads of one dialog. */
private fun stillRow(row: String): String =
    if (JUNIE_ACTIVITY.containsMatchIn(row)) row.replace(Regex("[⠀-⣿]"), "*").replace(Regex("""\s{2,}(?:\d+h )?(?:\d+m )?\d+s$"""), "") else row

/** Any of Junie's dialogs, live at the bottom of the screen: to answer, or to read in the terminal. */
internal fun detectJunieDialog(plain: String): Prompt? =
    detectJuniePermission(plain) ?: detectJunieTrust(plain) ?: detectJunieQuestion(plain)

private class JunieOption(val label: String, val at: Int, val focused: Boolean)

/**
 * The permission options in rows [from] until [to]: "Allow once", any standing ones with the pattern they allow, "Deny".
 * A long one wraps onto more rows. Null when they are not exactly that, or when a path is broken inside a word, where the
 * app can't tell whether a space belongs there. [edge]: the cells the dialog's rule ends at.
 */
private fun juniePermissionOptions(rows: List<String>, from: Int, to: Int, edge: Int): List<JunieOption>? {
    val out = mutableListOf<JunieOption>()
    fun whole(label: String) = label == "Allow once" || label == "Deny" ||
        Regex("""^(?:Allow for session|Always allow) \S.*""").matches(label) && ('(' !in label || label.endsWith(")"))
    for (i in from until to) {
        val focused = rows[i].startsWith("   → ")
        if (!focused && indent(rows[i]) != 5) return null
        val text = rows[i].drop(5).trimEnd()
        val last = out.lastOrNull()
        if (last != null && !whole(last.label)) {
            val above = rows[i - 1]
            if (focused || ' ' !in above.trim() && cells(above) >= edge - 3) return null
            out[out.lastIndex] = JunieOption(last.label + " " + text, last.at, last.focused)
        } else out.add(JunieOption(text, i, focused))
    }
    if (out.size < 2 || out.first().label != "Allow once" || out.last().label != "Deny") return null
    return out.takeIf { o -> o.all { whole(it.label) } && o.drop(1).dropLast(1).none { it.label == "Allow once" || it.label == "Deny" } }
}

/**
 * Which row has the focus, counted from 1, or null when the screen does not show exactly one. Junie marks an option with
 * "→"; its text row [typed] has no mark, but the cursor in front of its grey hint makes the gap after ">" one column wider.
 */
private fun junieFocus(options: List<Boolean>, typed: String, hint: String, extra: Boolean = false): Int? {
    val marks = options.withIndex().filter { it.value }.map { it.index + 1 } +
        listOfNotNull((options.size + 1).takeIf { typed.trimStart().startsWith(">   $hint") }, (options.size + 2).takeIf { extra })
    return marks.singleOrNull()
}

/**
 * Junie's permission dialog. From the top: the row that says what it wants to do ("! Trying to run <command>", or a
 * spinner with "Editing <file>"), a rule, the question, the options and ">  Or reject with a reason".
 *
 * 2.2.20: the command or file is part of the card and of its identity ([Prompt.approvalIdentity]), so an answer given to
 * one command never reaches another. Deny is Esc, which denies wherever the focus is (seen live).
 */
internal fun detectJuniePermission(plain: String): Prompt? {
    val raw = plain.lines().map { it.trimEnd() }
    val rows = junieRows(raw)
    val last = rows.indexOfLast { it.isNotBlank() }
    val reason = (last downTo maxOf(1, last - 6)).firstOrNull { JUNIE_REASON.containsMatchIn(rows[it]) } ?: return null
    if (rows[reason - 1].trim().removePrefix("→").trim() != "Deny" || (reason + 1..last).any { indent(rows[it]) < 5 }) return null
    var top = reason
    while (top > 0 && rows[top - 1].isNotBlank()) top--
    fun above(from: Int): Int { var i = from - 1; while (i >= 0 && rows[i].isBlank()) i--; return i }
    val titleEnd = above(top)
    var titleTop = titleEnd
    while (titleTop > 0 && rows[titleTop - 1].isNotBlank() && !JUNIE_RULE.matches(rows[titleTop - 1])) titleTop--
    val title = if (titleEnd < 0) "" else rows.subList(titleTop, titleEnd + 1).joinToString(" ") { it.trim() }
    val asked = title.takeIf { it.startsWith("Allow ") && it.endsWith("?") }
    val rule = if (asked == null) -1 else above(titleTop).takeIf { it >= 0 && JUNIE_RULE.matches(rows[it]) } ?: -1
    val workEnd = if (rule < 0) -1 else above(rule)
    var work = workEnd
    while (work >= 0 && !JUNIE_ACTIVITY.containsMatchIn(rows[work])) work = if (rows[work].isBlank() || indent(rows[work]) >= 5) work - 1 else -1
    fun forTerminal() = dialogForTerminal(asked ?: "Junie asks for your approval.",
        rows.subList(if (work >= 0) work else if (asked != null) titleTop else top, last + 1), "junie")
    if (asked == null || work < 0) return forTerminal()
    val options = juniePermissionOptions(rows, top, reason, cells(rows[rule])) ?: return forTerminal()
    val typed = rows.subList(reason, last + 1).joinToString(" ") { it.trim() }
    if (!Regex("""^> {2,3}$JUNIE_REJECT_LABEL$""").matches(typed)) return forTerminal()
    val focus = junieFocus(options.map { it.focused }, typed, JUNIE_REJECT_LABEL) ?: return forTerminal()
    val block = rows.subList(work, workEnd + 1)
    if (block.any { '▸' in it }) return forTerminal()
    var spinning = false
    val what = if (asked == JUNIE_RUN_TITLE) {
        val first = JUNIE_RUN.find(block.first())?.groupValues?.get(1) ?: return forTerminal()
        // Rows as drawn: a wrapped row and a new line of the command look the same on the screen.
        val drawn = (listOf(first) + block.drop(1).map { it.drop(5) }).joinToString("\n")
        val whole = drawn.replace(JUNIE_COLLAPSE, "")
        if (whole.isBlank() || whole == drawn && whole.endsWith("…")) return forTerminal()
        whole
    } else {
        val m = JUNIE_FILE.matchEntire(block.singleOrNull().orEmpty())?.takeIf { asked in JUNIE_FILE_TITLES } ?: return forTerminal()
        val (verb, file, count) = m.destructured
        if ('…' in file) return forTerminal()
        val patterns = options.flatMap { o -> Regex(""""([^"]+)"""").findAll(o.label).map { it.groupValues[1] } }
        // The row over the rule names one file, and the options name the file they allow: they have to agree, and the verb with
        // the question. A narrow pane names the file without its folder; the option that allows exactly this file has both.
        val path = patterns.filter { it == file || it.endsWith("/$file") }.distinct().singleOrNull() ?: return forTerminal()
        if ((verb == "Reading") != (asked == JUNIE_VIEW_TITLE)) return forTerminal()
        spinning = true
        "$verb $path$count"
    }
    val choices = options.mapIndexed { n, o -> Choice(o.label, (n + 1).toString(), pressEnter = true) } +
        Choice(JUNIE_REJECT_LABEL, (options.size + 1).toString(), pressEnter = true)
    return Prompt(asked, choices, selected = focus.toString(), escRejects = true, junieDialog = true,
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, asked), QBlock(QKind.COMMAND, what))),
        approvalIdentity = (listOf(what, asked) + options.map { it.label }).joinToString("\n")).also {
        // The spinner over a file's dialog changes many times a second, so the check on the computer compares the rows from
        // the question down, and only when they name the file themselves.
        if (spinning) it.dialogRows = DialogRows(raw.subList(titleTop, last + 1).map(::cardRegionRow), (options.map { o -> o.at } + reason).map { at -> at - titleTop })
    }
}

private const val JUNIE_TRUST_TITLE = "Do you trust the contents of this project?"
private const val JUNIE_TRUST_NOTE = "! Trusting a project loads its MCP servers, skills, commands and Junie configuration " +
    "If it is not trusted, the files will remain available, but the project configuration will not be loaded."
private fun packed(s: String) = s.filterNot(Char::isWhitespace)

/**
 * Junie's trust prompt: the question, the folder, the options and a note under them. 2.2.20: the folder is on the card
 * and in its identity; a pane too narrow or too short to show all of it points to the terminal.
 */
internal fun detectJunieTrust(plain: String): Prompt? {
    val rows = plain.lines().map { it.trimEnd() }
    val top = rows.indexOfLast { it.trim().startsWith("Do you trust the") }
    if (top < 0) return null
    var at = top
    var title = ""
    while (at < rows.size && title.length < JUNIE_TRUST_TITLE.length && rows[at].isNotBlank()) title = (title + " " + rows[at++].trim()).trim()
    if (title != JUNIE_TRUST_TITLE) return null
    fun option(i: Int) = rows[i].trim().removePrefix("→").trim().startsWith("Trust this project")
    val pathTop = at
    while (at < rows.size && rows[at].isNotBlank() && !option(at)) at++
    val path = rows.subList(pathTop, at).map { it.trim() }
    if (path.isNotEmpty() && !path.first().startsWith("/") && !path.first().startsWith("~")) return null
    while (at < rows.size && rows[at].isBlank()) at++
    val optionsTop = at
    while (at < rows.size && rows[at].isNotBlank()) at++
    val drawn = rows.subList(optionsTop, at)
    while (at < rows.size && rows[at].isBlank()) at++
    // Only Junie's own note, as far as the pane shows it, may stand under the options.
    if (!packed(JUNIE_TRUST_NOTE).startsWith(packed(rows.drop(at).joinToString("")))) return null
    if (drawn.isEmpty() && path.isEmpty() || drawn.isNotEmpty() && !option(optionsTop)) return null
    val last = rows.indexOfLast { it.isNotBlank() }
    val forTerminal = dialogForTerminal(title, rows.subList(top, last + 1), "junie")
    val labels = mutableListOf<Pair<String, Boolean>>()
    for (row in drawn) {
        val text = row.trim().removePrefix("→").trim()
        if (labels.lastOrNull()?.first == "Trust all projects in") labels[labels.lastIndex] = "Trust all projects in $text" to labels.last().second
        else labels.add(text to row.trim().startsWith("→"))
    }
    val folder = path.joinToString("\n")
    val all = labels.getOrNull(1)?.first.orEmpty().removePrefix("Trust all projects in ")
    if (path.isEmpty() || labels.size != 3 || labels[0].first != "Trust this project" || labels[2].first != "Keep untrusted" ||
        all.isEmpty() || !packed(folder).startsWith(packed(all))) return forTerminal
    val focus = labels.withIndex().singleOrNull { it.value.second } ?: return forTerminal
    return Prompt(title, labels.mapIndexed { n, l -> Choice(l.first, (n + 1).toString(), pressEnter = true) },
        selected = (focus.index + 1).toString(), junieDialog = true,
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, title), QBlock(QKind.COMMAND, folder))),
        approvalIdentity = (listOf(title, folder) + labels.map { it.first }).joinToString("\n"))
}

/** The row of tabs over one of several questions ("Size ✓   Shape   Summary"). */
private val JUNIE_TABS = Regex("""^ {5}\S.* {2,}Summary$""")
private val JUNIE_QUESTION_OPTION = Regex("""^(?: {3}→| {4}) ○ (\S.*)$""")

/**
 * Junie's own ask_user question: the question, "○ Label" rows with their description under them, ">  Or type your own
 * answer…", a rule, "Chat about this" and the key hints. "Chat about this" is not offered.
 *
 * 2.2.18 (Bill, 2026-12-15: "Junie had a phantom question card"): the key hints must be the last rows of the screen, so an
 * answered picker in the scrollback is no card. 2.2.20: the question is the text block right over the options, never an
 * older chat row; several answers ("[ ]" rows) and the review step are left to the terminal.
 */
internal fun detectJunieQuestion(plain: String): Prompt? {
    val rows = junieRows(plain.lines().map { it.trimEnd() })
    val last = rows.indexOfLast { it.isNotBlank() }
    if (last < 0) return null
    /** The block of rows with text that ends at or above [from], and the row over it. */
    fun block(from: Int): IntRange {
        var end = from
        while (end >= 0 && rows[end].isBlank()) end--
        var top = end
        while (top > 0 && rows[top - 1].isNotBlank()) top--
        return if (end < 0) IntRange.EMPTY else top..end
    }
    fun text(r: IntRange) = r.joinToString(" ") { rows[it].trim() }
    val hints = block(last)
    if (!Regex("""(?:^|.* )enter / space to select esc to cancel$""").matches(text(hints))) return null
    val foot = block(hints.first - 1)
    if (foot.none { rows[it].trim().removePrefix("→").trim() == "Chat about this" }) return null
    val rule = foot.firstOrNull { JUNIE_RULE.matches(rows[it]) } ?: return dialogForTerminal("Junie asks a question.", rows.take(last + 1), "junie")
    val optionsAt = block(foot.first - 1)
    val asked = if (optionsAt.isEmpty()) optionsAt else block(optionsAt.first - 1)
    val question = text(asked)
    fun forTerminal() = dialogForTerminal(question.takeIf { it.isNotEmpty() && asked.all { r -> indent(rows[r]) == 5 } } ?: "Junie asks a question.",
        rows.subList(if (asked.isEmpty()) 0 else asked.first, last + 1), "junie")
    // The question has to start on the screen: a blank row over it shows that it does.
    if (asked.isEmpty() || asked.first == 0 || asked.any { indent(rows[it]) != 5 }) return forTerminal()
    val typed = (foot.first until rule).joinToString(" ") { rows[it].trim() }
    val chat = (rule + 1..foot.last).joinToString(" ") { rows[it].trim() }
    if (!Regex("""^> {2,3}$JUNIE_TYPE_LABEL$""").matches(typed) || chat.removePrefix("→ ") != "Chat about this") return forTerminal()
    class Opt(val focused: Boolean, val label: String, val about: MutableList<String> = mutableListOf())
    val options = mutableListOf<Opt>()
    for (i in optionsAt) {
        val m = JUNIE_QUESTION_OPTION.matchEntire(rows[i])
        if (m != null) options.add(Opt(rows[i].startsWith("   →"), m.groupValues[1]))
        else (options.lastOrNull()?.takeIf { indent(rows[i]) >= 7 } ?: return forTerminal()).about.add(rows[i].trim())
    }
    if (options.size !in 2..20) return forTerminal()
    val focus = junieFocus(options.map { it.focused }, typed, JUNIE_TYPE_LABEL, extra = chat.startsWith("→")) ?: return forTerminal()
    val choices = options.mapIndexed { n, o -> Choice(o.label, (n + 1).toString(), pressEnter = true, description = o.about.joinToString(" ").ifEmpty { null }) } +
        Choice(JUNIE_TYPE_LABEL, (options.size + 1).toString(), pressEnter = true)
    // The paragraphs over the question belong to it: "Shall I continue?" alone does not say with what. With several questions
    // they start under the row of tabs; with one, what Junie said since your last message and the dialog's own first
    // paragraph look the same, so all of it is taken.
    val over = mutableListOf<String>()
    var next = block(asked.first - 1)
    var started = false
    while (!next.isEmpty() && !started) {
        started = JUNIE_TABS.matches(rows[next.last]) || next.any { indent(rows[it]) < 5 }
        if (!started) { over.add(0, text(next)); next = block(next.first - 1) }
    }
    val details = listOfNotNull("More may stand above this in the terminal.".takeIf { !started }) + over
    return Prompt(question, choices, selected = focus.toString(), junieDialog = true,
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, question)) + details.map { QBlock(QKind.TEXT, it) }))
}

private val JUNIE_DID = Regex("""^ {5}(Ran|Edited|Created|Read|Viewed|Asked question) (\S.*?)(?: \+\d+)?(?: -\d+)?(?: ▸)?$""")
private val JUNIE_PROMPT = Regex("""^ {3}> \S""")
private val JUNIE_SAYS_REJECTED = Regex("""\b(?:command|execution|tool|edit|edits|creation|changes?|request|approval)\b.*\b(?:was|were|been) (?:rejected|declined|denied)\b|\btool rejected\b""")

/**
 * What Junie itself says when an answer to [card] did not count, or null. Seen live on 26.12.2: for about the first 25
 * seconds of a turn a key can deny the request or cancel the question, whichever option had the focus, and Junie's row
 * for the request ("Ran ls docs") reads the same either way. Only what it writes under that row tells: its reply, or
 * "✕ Task was interrupted" right there.
 */
internal fun junieRejection(card: Prompt, screen: String): String? {
    val target = packed(card.parts?.command?.removePrefix("Editing ")?.removePrefix("Reading ")?.replace(Regex("""( [+−-]\d+)+$"""), "") ?: card.question)
    val rows = stripAnsi(screen).lines().map { it.trimEnd().removeSuffix(" \u2014").trimEnd() }
    val at = rows.indexOfLast { row ->
        val (verb, rest) = JUNIE_DID.matchEntire(row)?.destructured ?: return@indexOfLast false
        val done = packed(if (verb == "Asked question") rest.trim('"') else rest)
        if (done.endsWith("…")) done.length > 8 && target.startsWith(done.dropLast(1)) else done == target || target.endsWith("/$done")
    }
    if (at < 0) return null
    val under = rows.drop(at + 1).takeWhile { !JUNIE_PROMPT.containsMatchIn(it) }
    if (under.firstOrNull { it.isNotBlank() }?.trim() == "✕ Task was interrupted") return "Task was interrupted"
    if (card.parts?.command == null) return null
    // A sentence counts once it is whole; its rows wrap with the pane.
    return under.joinToString("\n") { it.trim() }.split(Regex("""\n\s*\n|\n(?=• )|(?<=\.)\s""")).map { it.replace('\n', ' ').trim() }
        .firstOrNull { it.endsWith(".") && JUNIE_SAYS_REJECTED.containsMatchIn(it) }
}

/**
 * Junie's herdr status can stick at working after a cancelled or chat-type turn. Two consecutive
 * reads with no "esc to stop" row show it idle; a working row or a permission dialog resets the
 * count. Keyed by pane id and occupant, so a pane that changes occupant starts clean.
 */
private val junieNoStopReads = java.util.concurrent.ConcurrentHashMap<String, Pair<Occupant, Int>>()

internal fun junieNoteDialog(paneId: String) {
    junieNoStopReads.remove(paneId)
}

internal fun junieStuckWorking(pane: Pane, screen: String): Boolean {
    if (junieWorking(screen) || detectJunieDialog(stripAnsi(screen)) != null) {
        junieNoStopReads.remove(pane.id)
        return false
    }
    val occupant = Occupant.of(pane)
    val prev = junieNoStopReads[pane.id]
    val n = (if (prev?.first == occupant) prev.second else 0) + 1
    junieNoStopReads[pane.id] = occupant to n
    return n >= 2
}
