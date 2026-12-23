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

/** The label of Copilot's own write-in row, the dialog's last option. */
const val COPILOT_OTHER_LABEL = "Other (type your answer)"

private const val COPILOT_FOOTER_TEXT = "↑/↓ select · enter accept · ctrl+d decline · esc cancel"
private val COPILOT_ASK_RULE = Regex("""^─{20,}$""")
private val COPILOT_INPUT_ROW = Regex("""^❯(?: (.*))?$""")
/** An option row: one space, then "❯" (highlight), "✓" (the row chosen before moving to Other) or a space, a space, the label. */
private val COPILOT_OPTION_ROW = Regex("""^ ([❯✓ ]) (\S.*)$""")
private const val COPILOT_HEAD = "Copilot needs information."

/**
 * 2.2.15: Copilot's ask_user dialog as one card ([prompt]) and what its Other box holds ([input]: null
 * when no box is drawn, "" for the "Type your answer..." placeholder, else the typed text, its wrapped
 * rows joined by single spaces).
 */
internal data class CopilotAskView(val prompt: Prompt, val input: String?)

/**
 * 2.2.15 (card hd2215-copilot-grok-freetext; review findings 1, 4, 5): the dialog read whole, from the rule
 * above "Copilot needs information." down to its footer ("↑/↓ select · enter accept · ctrl+d decline · esc
 * cancel", on one row or wrapped onto two on a narrow pane) and the rule under it, and, with the highlight
 * on Other, the input box under that (a rule, "❯ text" and its wrapped rows, a rule). The options are the
 * unnumbered rows right above the footer (" ❯ cat", "   dog", " ✓ cat"); the rows between the head and
 * them are the question (its "Animal:" field and any description). Keys "1".."n" in screen order; the
 * focused "Other (type your answer below)" row is the same "Other (type your answer)" option. The card's
 * guard is these dialog rows only ([Prompt.dialogRows]), so the "○ Asking user … 18s" clock drawn above
 * the rule, ticking every second, never refuses a step. Anything else: null (no card from here).
 */
internal fun copilotAskUser(plain: String): CopilotAskView? {
    val rows = plain.lines().map { it.trimEnd() }.dropLastWhile { it.isBlank() }
    // The footer: whole on one row, or its start on one row and the rest on the next.
    var footer = -1
    var footerEnd = -1
    for (i in rows.indices.reversed()) {
        val t = rows[i].trim()
        if (t == COPILOT_FOOTER_TEXT) { footer = i; footerEnd = i; break }
        if (i + 1 < rows.size && t.startsWith("↑/↓ select · enter accept") &&
            (t + " " + rows[i + 1].trim()) == COPILOT_FOOTER_TEXT) { footer = i; footerEnd = i + 1; break }
    }
    if (footer < 0) return null
    val under = rows.drop(footerEnd + 1)
    if (under.isEmpty() || !COPILOT_ASK_RULE.matches(under[0].trim())) return null
    var input: String? = null
    var inputRows: List<String>? = null
    var boxWidth = 0
    if (under.size > 1) {
        // The Other box: a rule, "❯ …", its wrapped rows (indented), a rule, and nothing under it.
        if (under.size < 4 || !COPILOT_ASK_RULE.matches(under[1].trim()) || !COPILOT_ASK_RULE.matches(under.last().trim())) return null
        val box = under.subList(2, under.size - 1)
        val first = COPILOT_INPUT_ROW.matchEntire(box[0].trim()) ?: return null
        if (box.drop(1).any { !it.startsWith("  ") || it.isBlank() }) return null
        // PR #31 re-review 1: the box's text as observed. Only the structure is removed: the "❯ " before the
        // first row and the two-column indent of a wrapped row. A space the user typed at the start stays
        // (" tiger" is not "tiger"); trailing blanks are not observable in a terminal row.
        val boxRows = listOf(first.groupValues[1]) + box.drop(1).map { it.removePrefix("  ") }
        val typed = boxRows.joinToString(" ")
        input = if (typed == COPILOT_OTHER_PLACEHOLDER) "" else typed
        if (input.isNotEmpty() && box.size > 1) inputRows = boxRows
        boxWidth = under[1].trim().length
    }
    // The options: the option-shaped rows right above the footer (one blank row between them in the captures).
    var lastOption = footer
    while (lastOption - 1 >= 0 && footer - lastOption < 2 && rows[lastOption - 1].isBlank()) lastOption--
    var firstOption = lastOption
    while (firstOption - 1 >= 0 && COPILOT_OPTION_ROW.matches(rows[firstOption - 1])) firstOption--
    if (firstOption == lastOption) return null
    val head = (firstOption - 1 downTo 0).firstOrNull { rows[it].trim() == COPILOT_HEAD } ?: return null
    if (head == 0 || !COPILOT_ASK_RULE.matches(rows[head - 1].trim())) return null
    val asked = (head + 1 until firstOption).map { rows[it].trim() }.filter { it.isNotEmpty() }
    if (asked.isEmpty()) return null
    val marks = (firstOption until lastOption).map { COPILOT_OPTION_ROW.matchEntire(rows[it])!! }
    val labels = marks.map { copilotOptionLabel(it.groupValues[2]) }
    val focused = marks.indices.filter { marks[it].groupValues[1] == "❯" }
    if (focused.size != 1) return null
    val other = labels.last() == COPILOT_OTHER_LABEL && marks.last().groupValues[2].trim() == "Other (type your answer below)"
    // The box is drawn exactly while the highlight is on Copilot's own Other row.
    if ((input != null) != (other && focused.single() == labels.lastIndex)) return null
    val q = asked.indexOfFirst { it.endsWith("?") }.let { if (it < 0) 0 else it }
    val question = asked.take(q + 1).joinToString(" ")
    val choices = labels.mapIndexed { i, l -> Choice(l, (i + 1).toString(), false) }
    val p = Prompt(question, choices, selected = (focused.single() + 1).toString(),
        parts = questionParts(asked.map { QLine(it) }),
        copilotAsk = true, copilotOtherInput = input, copilotOtherRows = inputRows,
        freeTextMax = if (boxWidth > 0) maxOf(0, (boxWidth - 3) * 3) else 0)
    p.dialogRows = DialogRows((head..footerEnd).map { cardRegionRow(rows[it]) }, (firstOption until lastOption).map { it - head })
    return CopilotAskView(p, input)
}

/**
 * 2.2.15 (review finding 4): Copilot's own "Other" row only: the dialog's last option with exactly that label.
 * An option the model wrote ("None of the above", "Something else") is an ordinary row, tapped as in 2.2.14.
 */
internal fun isCopilotOtherRow(p: Prompt, c: Choice?): Boolean =
    p.copilotAsk && c != null && c == p.choices.lastOrNull() && c.label == COPILOT_OTHER_LABEL

/**
 * 2.2.15 (PR #31 review 4): the row the card's Chat button opens an answer field for. On a Copilot ask only
 * Copilot's own Other row ([isCopilotOtherRow]); a row the model wrote ("None of the above") is tapped like any
 * other. Elsewhere the typed-row label ([isTypedAnswerChoice]).
 */
internal fun isCardTypedRow(p: Prompt, c: Choice): Boolean =
    when {
        p.copilotAsk -> isCopilotOtherRow(p, c)
        p.codexQueued -> c.keys == CodexQueuedQuestion.OTHER_KEYS
        else -> isTypedAnswerChoice(c.label)
    }

/**
 * 2.2.15 (PR #31 review 6): Copilot's Other box shows exactly [text]. One row: the same characters, spacing
 * included. Wrapped over rows: the rows in order, each wrap boundary either nothing (a word split) or the one
 * space the wrap took; nothing else may differ. Never a whitespace-collapsed match.
 *
 * PR #31 re-review 1: a wrap boundary cannot show whether a space was there ("away" / "India" is both
 * "away India" and "awayIndia"), so the wrapped match is allowed only for [typedHere]: the read-back right
 * after this app typed [text] into a box it had just read empty. A box that already held text before any
 * typing (a prefill) must prove the answer on one row; a wrapped prefill is never taken as the answer (the
 * caller then leaves it untouched and says the field holds text).
 */
internal fun copilotBoxHolds(p: Prompt, text: String, typedHere: Boolean = false): Boolean {
    val input = p.copilotOtherInput ?: return false
    if (input.isEmpty() || text.isEmpty()) return false
    val rows = p.copilotOtherRows?.takeIf { it.size > 1 } ?: return input == text
    if (!typedHere) return false
    fun from(i: Int, at: Int): Boolean {
        val row = rows[i]
        if (row.isEmpty() || !text.startsWith(row, at)) return false
        val end = at + row.length
        if (i == rows.lastIndex) return end == text.length
        return from(i + 1, end) || (text.startsWith(" ", end) && from(i + 1, end + 1))
    }
    return from(0, 0)
}

/** An option row's label as the card shows it ("❯ " or "✓ " dropped; the focused "(type your answer below)" as Other). */
internal fun copilotOptionLabel(row: String): String {
    val t = row.trim().removePrefix("❯").removePrefix("✓").trim()
    return if (t == "Other (type your answer below)") COPILOT_OTHER_LABEL else t
}

private val COPILOT_ASKED_ROW = Regex("""^[●○✗] Ask(?:ed|ing) user\b.*$""")
private val COPILOT_RECEIPT_ROW = Regex("""^(\s*)└ [^:]{1,80}: (.*)$""")

/** Text compared as typed and as read back: runs of whitespace as one space, ends trimmed. */
internal fun freeTextNorm(s: String): String = s.trim().replace(Regex("""\s+"""), " ")

/**
 * Copilot's receipt for a typed answer: the dialog gone, and under the newest "● Asked user …" row (the
 * newest ask, answered: never an older one above an open "○ Asking user") the row "└ <field>: [text]",
 * its wrapped rows (indented deeper than the "└") joined back on.
 */
internal fun copilotAskReceipt(plain: String, text: String): Boolean {
    if (copilotAskUser(plain) != null) return false
    val rows = plain.lines().map { it.trimEnd() }
    val at = rows.indexOfLast { COPILOT_ASKED_ROW.matches(it.trim()) }
    if (at < 0 || !rows[at].trim().startsWith("● ")) return false
    val r = (at + 1 until rows.size).firstOrNull { rows[it].isNotBlank() } ?: return false
    val m = COPILOT_RECEIPT_ROW.matchEntire(rows[r]) ?: return false
    val indent = m.groupValues[1].length
    val parts = mutableListOf(m.groupValues[2])
    var i = r + 1
    while (i < rows.size && rows[i].isNotBlank() && rows[i].length - rows[i].trimStart().length > indent) { parts += rows[i]; i++ }
    return freeTextNorm(parts.joinToString(" ")) == freeTextNorm(text)
}

/** The card's key for Grok's write-in row: never a key to press ([menuKeys] gives none for it). */
const val GROK_WRITE_IN = "grok:z"
const val GROK_WRITE_IN_LABEL = "Type your answer here"
/**
 * The write-in row as the card shows it (review finding 6): a label [isTypedAnswerChoice] already takes as a
 * typed row, so no other harness's "Type your answer here" row changes meaning.
 */
const val GROK_WRITE_IN_CARD_LABEL = "Type your answer…"

private val GROK_ASK_BOTTOM = Regex("""^(?:Tab:next answer\s+│\s+Esc:scrollback(?:\s+│\s+\S.*)?|Enter:submit\s+│\s+Esc:back)$""")
/** The footer row: "[1/2] " on a multi-question ask, "←/→ question" in Grok 1.0.106+, "y copy" on a wide pane; Enter selects (not the last question), submits or edits. */
private val GROK_ASK_FOOTER = Regex("""^(?:\[([1-9])/([1-9])]\s+)?↑/↓ navigate(?: · ←/→ question)?(?: · y copy)?\s+Enter:(?:submit|edit|select)$""")
private val GROK_ASK_GUTTER = Regex("""^\s*┃""")
private val GROK_ASK_OPTION = Regex("""^([1-9]) \(([○●])\) (\S.*)$""")
private val GROK_ASK_WRITE_IN = Regex("""^z \(([○●])\) (.*)$""")
private val GROK_WAITING_ROW = Regex("""^◆ Waiting for answers:""")
private val GROK_ASK_RADIO = Regex("""\([○●]\)""")
/** Any of the ask dialog's own bottom rows, also in its scrollback mode ("Tab:question …"). */
private val GROK_ASK_ANY_BOTTOM = Regex("""^Tab:next answer\b|Shift\+x:dismiss|Enter:submit\s+│\s+Esc:back|^Tab:question\b""")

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
    val foot = GROK_ASK_FOOTER.matchEntire(inner(footer)) ?: return null
    val step = foot.groupValues[1].takeIf { it.isNotEmpty() }?.let { it.toInt() to foot.groupValues[2].toInt() }
    if (step != null && (step.second < 2 || step.first > step.second)) return null
    val writeAt = texts[texts.size - 2]
    val write = GROK_ASK_WRITE_IN.matchEntire(inner(writeAt)) ?: return null
    // Grok pins the write-in and windows wrapped narrow option lists above it (tall-44x21 shows
    // option 1 wrapped while options 2-4 are off screen). Only an unsplit 1..n block is answerable;
    // wrapped rows fall through to grokAskReview so every visible row remains readable.
    var first = writeAt
    while (first > top && GROK_ASK_OPTION.matches(inner(first - 1))) first--
    val optionRows = (first until writeAt).filter { GROK_ASK_OPTION.matches(inner(it)) }
    if (optionRows.firstOrNull() != first) return null
    val options = optionRows.map { GROK_ASK_OPTION.matchEntire(inner(it))!! }
    if (options.map { it.groupValues[1] } != (1..options.size).map(Int::toString)) return null
    val question = texts.filter { it < first }
    if (question.isEmpty()) return null
    // Review finding 3: a second question's rows (an option, a write-in row, a radio) above this one's options,
    // or a second write-in row: the digit's target can't be told, so no card keys.
    if (question.any { i -> inner(i).let { GROK_ASK_OPTION.matches(it) || it.startsWith("z (") || GROK_ASK_RADIO.containsMatchIn(it) } }) return null
    if ((top until end).count { inner(it).startsWith("z (") } != 1) return null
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
    } + Choice(GROK_WRITE_IN_CARD_LABEL, GROK_WRITE_IN, false)
    val zCol = rows[writeAt].indexOf("z (")
    val max = if (zCol < 0) 0 else maxOf(0, rows[footer].length - (zCol + "z (●) ❯ ".length) - 1)
    val qFirst = question.first()
    val asked = question.joinToString(" ") { inner(it) }
    return Prompt(step?.let { "Question ${it.first}/${it.second}: $asked" } ?: asked, choices, selected = focused.singleOrNull(),
        numberKeys = true, grokAsk = true, grokWriteIn = field, grokStep = step, freeTextMax = max).also {
        it.dialogRows = DialogRows((qFirst..footer).map { i -> cardRegionRow(rows[i]) }, optionRows.map { i -> i - qFirst })
    }
}

/**
 * 2.2.15 (the user: "It still doesn't render all questions"): Grok's ask dialog that [grokAskQuestion] can't key
 * (a narrow pane wraps option descriptions and Grok then shows only a window of the options, a multi-select
 * "[ ]" list, a second highlight): its question and every row it shows, to read, answered in Terminal. Never
 * a card read from the rows above the dialog (before this, such a screen fell to the generic parser, which
 * took the user's own numbered prompt above it for the options).
 * 2.2.33: also the dialog left with Esc, still open under Grok's scrollback: its number keys work only after Tab.
 */
internal fun grokAskReview(plain: String): Prompt? {
    val rows = plain.lines().map { it.trimEnd() }.dropLastWhile { it.isBlank() }
    if (rows.size < 6 || !GROK_ASK_BOTTOM.matches(rows.last().trim()) && !rows.last().trim().startsWith("Tab:question ")) return null
    var end = rows.size - 1
    while (end > 0 && rows.size - 1 - end < 3 && rows[end - 1].isBlank()) end--
    var top = end
    while (top > 0 && GROK_ASK_GUTTER.containsMatchIn(rows[top - 1])) top--
    if (top == end) return null
    val inner = (top until end).map { rows[it].trimStart().removePrefix("┃").trim() }.filter(String::isNotEmpty)
    if (inner.size < 3 || GROK_ASK_FOOTER.matchEntire(inner.last()) == null) return null
    val body = inner.dropLast(1)
    val firstOption = body.indexOfFirst { GROK_ASK_ROW.containsMatchIn(it) }
    if (firstOption < 0) return null
    val cut = firstOption == 0
    val question = if (cut) CLIPPED_TOP_UNAVAILABLE_NOTE else body.take(firstOption).joinToString(" ")
    // Wrapped description rows join the option above them.
    val options = mutableListOf<String>()
    for (row in body.drop(firstOption)) {
        if (GROK_ASK_ROW.containsMatchIn(row)) options += row.replace(GROK_ASK_ROW, "").replace(Regex("""\s{2,}"""), " - ")
        else if (options.isNotEmpty()) options[options.lastIndex] += " " + row
    }
    val (choices, selected) = if (cut) parseVisibleBottomChoices(rows.subList(top, end)) else (emptyList<Choice>() to null)
    return Prompt(
        question,
        choices,
        selected = selected,
        region = rows.subList(top, end),
        terminalReview = choices.isEmpty(),
        topOffScreen = cut,
        numberKeys = choices.isNotEmpty(),
        grokAsk = choices.isNotEmpty(),
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.TEXT, question)) + options.map { QBlock(QKind.TEXT, it) }),
    )
}

/** An option or write-in row of Grok's ask dialog, radio or checkbox: "1 (○) ", "z [ ] ". */
private val GROK_ASK_ROW = Regex("""^(?:[1-9]|z) (?:\([○●]\)|\[[ x✓]])\s+""")

/**
 * Grok's receipt for a submitted answer (review finding 7): the dialog gone and no new one: no ask dialog at
 * all, no "◆ Waiting for answers" row and none of the dialog's bottom rows (its scrollback mode included).
 */
internal fun grokAskAnswered(plain: String): Boolean {
    if (grokAskQuestion(plain) != null) return false
    val rows = plain.lines().map { it.trim() }
    if (rows.any { GROK_WAITING_ROW.containsMatchIn(it) || GROK_ASK_ANY_BOTTOM.containsMatchIn(it) }) return false
    // Codex's review 4: positive evidence, not just an absence: Grok's own input bar is back as the
    // screen's last row (a blank or unrecognised redraw is not a receipt).
    return rows.lastOrNull { it.isNotEmpty() }?.let { GROK_MAIN_BOTTOM.containsMatchIn(it) } == true
}

/**
 * 2.2.20: an ask dialog is open at the bottom of Grok's screen, whatever its options look like: its bottom row is the
 * last row, with the dialog's "┃" gutter right over it. The "◆ Waiting for answers" row above it counts as Grok
 * running, so a dialog with rows no parser knows was taken for Grok at work.
 */
internal fun grokAskOpen(plain: String): Boolean {
    val rows = plain.lines().filter { it.isNotBlank() }
    return rows.size >= 4 && GROK_ASK_ANY_BOTTOM.containsMatchIn(rows.last().trim()) && GROK_ASK_GUTTER.containsMatchIn(rows[rows.size - 2])
}

/** Grok's main bottom row, under its input box ("Shift+Tab:mode │ ..."), in the captures after a submit. */
private val GROK_MAIN_BOTTOM = Regex("""^Shift\+Tab:mode\b""")

/**
 * Codex's review 1: a Copilot ask_user dialog is on screen ("Copilot needs information." with its
 * "↑/↓ select · enter accept" footer start under it) but [copilotAskUser] did not take it.
 */
internal fun copilotAskShapeUnread(plain: String): Boolean {
    val rows = plain.lines().map { it.trim() }
    val head = rows.indexOfLast { it == COPILOT_HEAD }
    return head >= 0 && rows.drop(head + 1).any { it.startsWith("↑/↓ select · enter accept") }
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
