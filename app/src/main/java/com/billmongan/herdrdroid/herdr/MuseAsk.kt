package com.billmongan.herdrdroid.herdr

/*
 * 2.2.32: Muse Code 1.5's question dialog, as a live pane draws it over its input box:
 *
 *   ◆ Request user input Snack, Games - running (13s)
 *
 *     Which snack should we bring?
 *
 *     ⟩ 1. Apples (Recommended)          Crisp and easy to pack
 *       2. Pretzels                      Salty
 *       3. Tell Muse what to do instead  Type a direct instruction instead of answering.
 *
 *     1 of 2
 *     Enter to select · ↑/↓ to move · ←/→ to switch question · Tab for an optional note · Esc to interrupt
 *
 * With several answers allowed the rows carry "[ ]" and a "Submit answer (0 checked)" row, and Space or Enter ticks one.
 * After the last question a review lists the answers over "Submit answers" and "Interrupt turn". A digit only moves the
 * highlight, so a card moves with the arrows and presses Enter once the row is seen highlighted ([movesThenConfirms]).
 */

private val MUSE_ASK_HEAD = Regex("""^\s*\S\s+Request user input\b.*$""")
private val MUSE_ASK_ROW = Regex("""^ {1,4}(⟩ | {2})(\d{1,2})\. (\S.*)$""")
private val MUSE_ASK_STEP = Regex("""^\s*(\d{1,2}) of (\d{1,2})$""")
private val MUSE_ASK_NOTE = Regex("""^\s*Note \(optional\):\s*(.*)$""")
private val MUSE_SUBMIT_COUNT = Regex("""^(Submit answer) \(\d+ checked\)$""")
private val MUSE_REVIEW_ROW = Regex("""^ {1,4}(⟩ | {2})(\S.*)$""")
/** The rows Muse adds to every question: their labels are never longer than this. */
private val MUSE_OWN_ROW = Regex("""^(?:\[[ x]\] )?(?:None of the above|Tell Muse what to do instead)$""")
internal const val MUSE_REVIEW = "Review answers before submit"
private fun emptyMuseInput(row: String) = row == "❯" || row == "⟩" ||
    (row.startsWith("❯ ") && isPlaceholderPhrase("muse", row.drop(2)))
private val MUSE_BOX_RULE = Regex("""^\s*─{8,}\s*$""")

private val MUSE_EXPAND_RULE = Regex("""^── ctrl[+]o to expand ─{8,}$""")
private fun museBoxTop(row: String) = MUSE_BOX_RULE.matches(row) || MUSE_EXPAND_RULE.matches(row.trim())

private val MUSE_JUDGE = Regex("""◈ Reviewing approval request \((?:\d+m )?\d+s\)""")

// Muse checks a command itself before it asks the user. During a redraw the input box
// may not be visible yet. A later menu or a draft must never match this progress row.
internal fun museReviewingCommand(screen: String): Boolean {
    val plain = stripAnsi(screen)
    if ("Reviewing approval request" !in plain) return false
    if (hasRealDialogSignal(screen, "muse") || detectMuseAsk(plain) != null ||
        detectMuseTrustDialog(plain) != null || detectMuseQuotaDialog(screen) != null) return false
    val lines = plain.lines().filter(String::isNotBlank)
    val rows = lines.map(String::trim)
    val box = rows.size - 4
    val boxed = box >= 1 && museBoxTop(rows[box]) && emptyMuseInput(rows[box + 1]) &&
        MUSE_BOX_RULE.matches(rows[box + 2]) && rows.last().startsWith("muse-")
    val end = if (boxed) box else rows.size
    if (boxed && MUSE_JUDGE.matches(rows[end - 1])) return true
    var command = end - 1
    // A wrapped command fills the width of the composer rule before continuing.
    if (boxed) while (command > 0 && !rows[command].startsWith("shell command: ") &&
        lines[command - 1].trimEnd().length == rows[box + 2].length) command--
    return command > 0 && rows[command].startsWith("shell command: ") &&
        rows[command - 1].startsWith("◆ Reviewing approval request (") &&
        rows[command - 1].endsWith(" · esc to interrupt)")
}

/** A real question can sit above the empty input box. Check for it before clearing a stale badge. */
internal fun museWentOn(screen: String): Status? {
    if (museReviewingCommand(screen)) return Status.WORKING
    val rows = stripAnsi(screen).lines().map(String::trim).filter(String::isNotEmpty)
    val box = rows.size - 4
    if (box < 0 || !museBoxTop(rows[box]) || !emptyMuseInput(rows[box + 1]) ||
        !MUSE_BOX_RULE.matches(rows[box + 2]) || " · " !in rows.last()) return null
    if (hasRealDialogSignal(screen, "muse") || detectPrompt(screen, blocked = true, agent = "muse") != null) return null
    if (rows.take(box).takeLast(3).any { it.endsWith("esc to interrupt)") }) return Status.WORKING
    return Status.IDLE.takeIf { rows.last().startsWith("muse-") }
}

/** The last row over Muse's empty input box, or the last row of all with no box; null when more than its status is under it. */
private fun museDialogEnd(rows: List<String>): Int? {
    val box = (rows.size - 2 downTo 1).firstOrNull { emptyMuseInput(rows[it].trim()) && museBoxTop(rows[it - 1]) && MUSE_BOX_RULE.matches(rows[it + 1]) }
    if (box != null && rows.drop(box + 2).count { it.isNotBlank() } > 4) return null
    return (if (box != null) box - 2 else rows.lastIndex).downTo(0).firstOrNull { rows[it].isNotBlank() }
}

/** Muse's open question or its review step on [plain], or null. One the app can't read whole shows its rows and no choices. */
internal fun detectMuseAsk(plain: String): Prompt? {
    val rows = plain.lines().map { it.trimEnd() }
    val end = museDialogEnd(rows) ?: return null
    return museQuestion(rows, end) ?: museReview(rows, end)
}

private fun museQuestion(rows: List<String>, end: Int): Prompt? {
    // The key hints wrap in a narrow pane: joined from the blank row over them, they end with the way out.
    val hintAt = (end downTo maxOf(0, end - 8)).takeWhile { rows[it].isNotBlank() }.lastOrNull() ?: return null
    val block = rows.subList(hintAt, end + 1).map { it.trim() }
    val step = MUSE_ASK_STEP.matchEntire(block.first())
    val hint = (if (step == null) block else block.drop(1)).joinToString(" ")
    if (!hint.startsWith("Enter to ") || "↑/↓ to move" !in hint || !hint.endsWith("Esc to interrupt")) return null
    val last = (hintAt - 1 downTo 0).firstOrNull { rows[it].isNotBlank() } ?: return null
    var first = last
    while (first > 0 && rows[first - 1].isNotBlank()) first--
    val head = (first - 1 downTo 0).firstOrNull { MUSE_ASK_HEAD.matches(rows[it]) }
    // With no header on the screen, the question is the paragraph right over the options.
    val textEnd = (first - 1 downTo 0).firstOrNull { rows[it].isNotBlank() } ?: -1
    var textAt = head?.plus(1) ?: (textEnd downTo 0).takeWhile { rows[it].isNotBlank() }.lastOrNull() ?: first
    while (textAt < textEnd && rows[textAt].isBlank()) textAt++
    val question = if (textEnd < textAt) "" else rows.subList(textAt, textEnd + 1).joinToString("\n") { it.trim() }
        .split(Regex("""\n{2,}""")).joinToString("\n\n") { it.replace('\n', ' ') }

    class Row(val at: Int, val key: String, val focus: Boolean, var label: String, var note: String, val column: Int)
    val found = mutableListOf<Row>()
    var typing = false
    var drawnNote: String? = null
    val width = rows.filter(MUSE_BOX_RULE::matches).maxOfOrNull { it.length } ?: rows.maxOf { it.length }
    for (i in first..last) {
        val m = MUSE_ASK_ROW.matchEntire(rows[i])
        val over = found.lastOrNull()
        when {
            m != null && m.groupValues[2].toInt() == (over?.key?.toInt() ?: (m.groupValues[2].toInt() - 1)) + 1 -> {
                val gap = Regex(""" {2,}(?=\S)""").find(m.groupValues[3])
                val label = if (gap == null) m.groupValues[3] else m.groupValues[3].take(gap.range.first)
                found += Row(i, m.groupValues[2], m.groupValues[1] == "⟩ ", label, gap?.let { m.groupValues[3].drop(it.range.last + 1) }.orEmpty(),
                    if (gap == null) Int.MAX_VALUE else rows[i].length - m.groupValues[3].length + gap.range.last + 1)
            }
            over == null -> return null
            MUSE_ASK_NOTE.matchEntire(rows[i]) != null -> {
                typing = true
                drawnNote = MUSE_ASK_NOTE.matchEntire(rows[i])!!.groupValues[1].trim()
            }
            // In a narrow pane a description stands under its label. The label itself goes on there only when its next word
            // had no room left. Not told by colour: the read before an answer has none, and must give the same card.
            over.column == Int.MAX_VALUE && over.note.isEmpty() && !MUSE_OWN_ROW.matches(over.label) && rows[i - 1].length + 1 + rows[i].trim().substringBefore(' ').length >= width ->
                over.label += " " + rows[i].trim()
            else -> over.note += " " + rows[i].trim()
        }
    }
    val choices = found.map { r ->
        Choice(MUSE_SUBMIT_COUNT.replace(r.label, "$1"), r.key, pressEnter = false, description = r.note.trim().ifEmpty { null })
    }
    val focus = found.singleOrNull { it.focus }
    val top = if (textEnd < textAt) first else textAt
    // A list cut at the top hides options: the rows and the keys answer those. An open note keeps the
    // highlight, so a read-back can check the note stands with the picked one (2.3.8); the card still
    // shows no buttons while the note takes the keys.
    val noteAllowed = hint.contains("Tab for an optional note")
    if (typing || focus == null || found.first().key != "1" || question.isEmpty() || found.size < 2)
        return Prompt(question.ifEmpty { "Muse asks a question." }, emptyList(), selected = if (typing) focus?.key else null,
            region = rows.subList(top, end + 1), museAsk = true,
            noteWithChoice = noteAllowed, noteText = drawnNote)
            .also { it.noteMax = (width - 8).coerceAtLeast(20) }
    val place = step?.takeIf { it.groupValues[2] != "1" }?.let { QBlock(QKind.TEXT, "Question ${it.groupValues[1]} of ${it.groupValues[2]}") }
    return Prompt(question, choices, selected = focus.key, multi = choices.any { isCheckbox(it.label) }, museAsk = true,
        noteWithChoice = noteAllowed, noteText = drawnNote,
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, question)) + listOfNotNull(place)))
        .also { p ->
            p.noteMax = (width - 8).coerceAtLeast(20)
            p.dialogRows = DialogRows(rows.subList(top, last + 1).map(::cardRegionRow), found.map { it.at - top })
        }
}

private fun museReview(rows: List<String>, end: Int): Prompt? {
    val top = (end downTo maxOf(0, end - 40)).takeWhile { rows[it].isNotBlank() }.lastOrNull() ?: return null
    if (!rows[top].trim().startsWith(MUSE_REVIEW)) return null
    val body = (top + 1..end).dropWhile { !MUSE_REVIEW_ROW.matches(rows[it]) || rows[it].length - rows[it].trimStart().length < 3 && "⟩" !in rows[it] }
    class Row(val at: Int, val focus: Boolean, var label: String)
    val found = mutableListOf<Row>()
    for (i in body) {
        val m = MUSE_REVIEW_ROW.matchEntire(rows[i])
        if (m != null) found += Row(i, m.groupValues[1] == "⟩ ", m.groupValues[2]) else (found.lastOrNull() ?: return null).label += " " + rows[i].trim()
    }
    val focus = found.indices.singleOrNull { found[it].focus }
    // Still being drawn, or not the review as it is known.
    if (focus == null || found.none { it.label == "Submit answers" }) return null
    return Prompt("$MUSE_REVIEW?", found.mapIndexed { i, r -> Choice(r.label, "${i + 1}", pressEnter = false) }, selected = "${focus + 1}", museAsk = true)
        .also { p -> p.dialogRows = DialogRows(rows.subList(top, end + 1).map(::cardRegionRow), found.map { it.at - top }) }
}
