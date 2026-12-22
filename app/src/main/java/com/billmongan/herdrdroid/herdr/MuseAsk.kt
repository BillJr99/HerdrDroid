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
private val MUSE_ASK_NOTE = Regex("""^\s*Note \(optional\):.*$""")
private val MUSE_SUBMIT_COUNT = Regex("""^(Submit answer) \(\d+ checked\)$""")
private val MUSE_REVIEW_ROW = Regex("""^ {1,4}(⟩ | {2})(\S.*)$""")
private const val MUSE_REVIEW = "Review answers before submit"
private val MUSE_BOX_RULE = Regex("""^\s*─{8,}\s*$""")
private val MUSE_STATUS = Regex("""^\s*muse-\S+ · .*$""")

/** Whether only Muse's own input box and status row stand under the dialog, so that it is the one the keys go to. */
private fun onlyMuseBox(under: List<String>): Boolean {
    val rows = under.filter { it.isNotBlank() }.map { it.trim() }
    if (rows.isEmpty()) return true
    val box = rows.takeWhile { !MUSE_STATUS.matches(it) }
    return rows.size - box.size <= 2 && box.size <= 3 && box.all { MUSE_BOX_RULE.matches(it) || it == "❯" || it == "⟩" }
}

/** Muse's open question or its review step on [plain], or null. One the app can't read whole shows its rows and no choices. */
internal fun detectMuseAsk(plain: String): Prompt? {
    val rows = plain.lines().map { it.trimEnd() }
    val end = rows.indexOfLast { it.isNotBlank() && !MUSE_BOX_RULE.matches(it) && it.trim() != "❯" && !MUSE_STATUS.matches(it) }
    if (end < 0 || !onlyMuseBox(rows.drop(end + 1))) return null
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
            MUSE_ASK_NOTE.matches(rows[i]) -> typing = true
            // A wrapped row goes on under its own column.
            rows[i].length - rows[i].trimStart().length >= over.column - 1 -> over.note += " " + rows[i].trim()
            else -> over.label += " " + rows[i].trim()
        }
    }
    val choices = found.map { r ->
        Choice(MUSE_SUBMIT_COUNT.replace(r.label, "$1"), r.key, pressEnter = false, description = r.note.trim().ifEmpty { null })
    }
    val focus = found.singleOrNull { it.focus }
    val top = if (textEnd < textAt) first else textAt
    // An open note takes what is typed, and a list cut at the top hides options: the rows and the keys answer those.
    if (typing || focus == null || found.first().key != "1" || question.isEmpty() || found.size < 2)
        return Prompt(question.ifEmpty { "Muse asks a question." }, emptyList(), region = rows.subList(top, end + 1), museAsk = true)
    val heading = step?.let { "Question ${it.groupValues[1]} of ${it.groupValues[2]}" }
    return Prompt(question, choices, selected = focus.key, multi = choices.any { isCheckbox(it.label) }, museAsk = true,
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, question)) + listOfNotNull(heading?.takeIf { step.groupValues[2] != "1" }?.let { QBlock(QKind.TEXT, it) })))
        .also { p -> p.dialogRows = DialogRows(rows.subList(top, last + 1).map(::cardRegionRow), found.map { it.at - top }) }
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
    if (focus == null || found.none { it.label == "Submit answers" }) return Prompt(MUSE_REVIEW, emptyList(), region = rows.subList(top, end + 1), museAsk = true)
    return Prompt("$MUSE_REVIEW?", found.mapIndexed { i, r -> Choice(r.label, "${i + 1}", pressEnter = false) }, selected = "${focus + 1}", museAsk = true)
        .also { p -> p.dialogRows = DialogRows(rows.subList(top, end + 1).map(::cardRegionRow), found.map { it.at - top }) }
}
