package com.billmongan.herdrdroid.herdr

/*
 * 2.2.15 (card hd2215-copilot-grok-freetext): typed answers for two ask dialogs that 2.2.14 could only
 * leave to Terminal, read from real captures (outputs/hd2214-captures/copilot and grok, keys.md).
 *
 * Copilot CLI's ask_user dialog: unnumbered rows ("❯ Red", "Other (type your answer)"), the footer
 * "↑/↓ select · enter accept · ctrl+d decline · esc cancel". With the highlight on Other, the row reads
 * "Other (type your answer below)" and a second input box ("❯ Type your answer...") is drawn under the
 * dialog. Enter on Other before any text submits the row highlighted before it, so the text goes first.
 *
 * Grok's ask dialog: "1 (○) Red    Prefer red" rows in a "┃" gutter, then "z (○) Type your answer here".
 * A digit selects and submits its row; "z" opens the write-in field ("z (●) ❯"), the text goes in, and
 * Enter submits it; Shift+x dismisses the dialog.
 */

/** The placeholder Copilot draws in its empty Other box; never typed as an answer (it can't be read back). */
const val COPILOT_OTHER_PLACEHOLDER = "Type your answer..."

private val COPILOT_ASK_FOOTER = Regex("""^↑/↓ select · enter accept · ctrl\+d decline · esc cancel$""")
private val COPILOT_ASK_RULE = Regex("""^─{20,}$""")
private val COPILOT_OTHER_BELOW = Regex("""^(\s*❯\s+Other) \(type your answer below\)$""")
private val COPILOT_INPUT_ROW = Regex("""^❯(?: (.*))?$""")

/**
 * The ask_user dialog as the generic parser reads it ([dialog]: the rows down to the rule under its
 * footer, the focused "Other (type your answer below)" row read as the "Other (type your answer)" row it
 * was before the move, so it is the same option), and what the Other box holds ([input]; null when no
 * box is drawn). [max]: the longest answer, in columns, that fits the box's one row.
 */
internal data class CopilotAskView(val dialog: String, val input: String?, val max: Int)

internal fun copilotAskUser(plain: String): CopilotAskView? {
    val rows = plain.lines().map { it.trimEnd() }.dropLastWhile { it.isBlank() }
    val footer = rows.indexOfLast { COPILOT_ASK_FOOTER.matches(it.trim()) }
    if (footer < 0) return null
    val under = rows.drop(footer + 1)
    if (under.isEmpty() || !COPILOT_ASK_RULE.matches(under[0].trim())) return null
    val below = (0 until footer).filter { COPILOT_OTHER_BELOW.matches(rows[it]) }
    return when (under.size) {
        // No Other box: the dialog as it is, the highlight elsewhere.
        1 -> if (below.isEmpty()) CopilotAskView(rows.joinToString("\n"), null, 0) else null
        // The box: a rule, one "❯ …" row, a rule, directly under the dialog's own rule; the focused Other row above.
        4 -> {
            if (below.size != 1 || !COPILOT_ASK_RULE.matches(under[1].trim()) || !COPILOT_ASK_RULE.matches(under[3].trim())) return null
            val box = COPILOT_INPUT_ROW.matchEntire(under[2].trim()) ?: return null
            val typed = box.groupValues[1].trim()
            val dialog = rows.take(footer + 2).mapIndexed { i, r ->
                if (i == below.single()) COPILOT_OTHER_BELOW.replace(r) { it.groupValues[1] + " (type your answer)" } else r
            }
            CopilotAskView(dialog.joinToString("\n"), if (typed == COPILOT_OTHER_PLACEHOLDER) "" else typed,
                maxOf(0, under[1].trim().length - 3))
        }
        else -> null
    }
}

private val COPILOT_ASKED_ROW = Regex("""^[●○] Ask(?:ed|ing) user\b.*$""")
private val COPILOT_RECEIPT_ROW = Regex("""^└ [^:]{1,80}: (.*)$""")

/**
 * Copilot's receipt for a typed answer: the dialog gone, and under the newest "● Asked user …" row (the
 * newest ask, answered: never an older one above an open "○ Asking user") the row "└ <field>: [text]".
 */
internal fun copilotAskReceipt(plain: String, text: String): Boolean {
    if (copilotAskUser(plain) != null) return false
    val rows = plain.lines().map { it.trim() }
    val at = rows.indexOfLast { COPILOT_ASKED_ROW.matches(it) }
    if (at < 0 || !rows[at].startsWith("● ")) return false
    val next = rows.drop(at + 1).firstOrNull { it.isNotEmpty() } ?: return false
    return COPILOT_RECEIPT_ROW.matchEntire(next)?.groupValues?.get(1)?.trim() == text
}

/** The card's key for Grok's write-in row: never a key to press ([menuKeys] gives none for it). */
const val GROK_WRITE_IN = "grok:z"
const val GROK_WRITE_IN_LABEL = "Type your answer here"

private val GROK_ASK_BOTTOM = Regex("""^(?:Tab:next answer\s+│\s+Esc:scrollback\s+│\s+Shift\+x:dismiss(?:\s+│\s+\S.*)?|Enter:submit\s+│\s+Esc:back)$""")
private val GROK_ASK_FOOTER = Regex("""^↑/↓ navigate · y copy\s+Enter:(?:submit|edit)$""")
private val GROK_ASK_GUTTER = Regex("""^\s*┃""")
private val GROK_ASK_OPTION = Regex("""^([1-9]) \(([○●])\) (\S.*)$""")
private val GROK_ASK_WRITE_IN = Regex("""^z \(([○●])\) (.*)$""")
private val GROK_WAITING_ROW = Regex("""^◆ Waiting for answers:""")

/**
 * Grok's ask dialog, whole: the "┃" gutter from the question down to its "↑/↓ navigate · y copy" footer,
 * then its bottom row, the screen's last. Options are its numbered rows (keys "1".."9", a digit answers
 * at once); the write-in row is [GROK_WRITE_IN], its field in [Prompt.grokWriteIn]. Anything else in the
 * gutter, a second highlight, or a write-in row in a state not seen in a capture: null (no card keys).
 */
internal fun grokAskQuestion(plain: String): Prompt? {
    val rows = plain.lines().map { it.trimEnd() }.dropLastWhile { it.isBlank() }
    if (rows.size < 6 || !GROK_ASK_BOTTOM.matches(rows.last().trim())) return null
    // The gutter ends at most two blank rows above the bottom row (one in the captures).
    var end = rows.size - 1
    while (end > 0 && rows.size - 1 - end < 3 && rows[end - 1].isBlank()) end--
    var top = end
    while (top > 0 && GROK_ASK_GUTTER.containsMatchIn(rows[top - 1])) top--
    if (top == end) return null
    fun inner(i: Int) = rows[i].trimStart().removePrefix("┃").trim()
    val texts = (top until end).filter { inner(it).isNotEmpty() }
    if (texts.size < 4) return null
    val footer = texts.last()
    if (!GROK_ASK_FOOTER.matches(inner(footer))) return null
    val writeAt = texts[texts.size - 2]
    val write = GROK_ASK_WRITE_IN.matchEntire(inner(writeAt)) ?: return null
    // The options: the rows right above the write-in row, numbered 1..n in order, with no gap.
    var first = writeAt
    while (first - 1 >= top && GROK_ASK_OPTION.matches(inner(first - 1))) first--
    val optionRows = (first until writeAt).toList()
    if (optionRows.isEmpty()) return null
    val options = optionRows.map { GROK_ASK_OPTION.matchEntire(inner(it))!! }
    if (options.map { it.groupValues[1] } != (1..options.size).map(Int::toString)) return null
    val question = texts.filter { it < first }
    if (question.isEmpty()) return null
    val writeFocused = write.groupValues[1] == "●"
    val writeText = write.groupValues[2]
    val field: String? = when {
        writeText == GROK_WRITE_IN_LABEL -> null
        writeFocused && writeText == "❯" -> ""
        writeFocused && writeText.startsWith("❯ ") -> writeText.removePrefix("❯ ").trim()
        else -> return null
    }
    val focused = options.filter { it.groupValues[2] == "●" }.map { it.groupValues[1] } + listOfNotNull(GROK_WRITE_IN.takeIf { writeFocused })
    if (focused.size > 1) return null
    val choices = options.map { m ->
        val parts = m.groupValues[3].split(Regex("""\s{2,}"""), limit = 2)
        Choice(parts[0].trim(), m.groupValues[1], false, description = parts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() })
    } + Choice(GROK_WRITE_IN_LABEL, GROK_WRITE_IN, false)
    val zCol = rows[writeAt].indexOf("z (")
    val max = if (zCol < 0) 0 else maxOf(0, rows[footer].length - (zCol + "z (●) ❯ ".length) - 1)
    val qFirst = question.first()
    return Prompt(question.joinToString(" ") { inner(it) }, choices, selected = focused.singleOrNull(),
        numberKeys = true, grokAsk = true, grokWriteIn = field, freeTextMax = max).also {
        it.dialogRows = DialogRows((qFirst..footer).map { i -> cardRegionRow(rows[i]) }, optionRows.map { i -> i - qFirst })
    }
}

/** Grok's receipt for a submitted answer: no ask dialog for [question] and no "◆ Waiting for answers" row left. */
internal fun grokAskAnswered(plain: String, question: String): Boolean {
    if (grokAskQuestion(plain)?.question == question) return false
    return plain.lines().none { GROK_WAITING_ROW.containsMatchIn(it.trim()) }
}

/** Whether [text] fits a one-row field of [max] columns (non-ASCII counted as two columns, to be safe). */
internal fun freeTextFits(text: String, max: Int): Boolean {
    if (max <= 0) return false
    var cols = 0
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        cols += if (cp in 0x20..0x7E) 1 else 2
        i += Character.charCount(cp)
    }
    return cols <= max
}
