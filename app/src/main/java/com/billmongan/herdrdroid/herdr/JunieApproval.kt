package com.billmongan.herdrdroid.herdr

/**
 * Junie 26.12.1's permission dialog (card hd2217-junie, fix note 2). Real capture:
 * outputs/hd2217/junie/fixture-permission.txt, copied to captures/hd2217-junie.
 *
 * The dialog is a question row ("Allow running this command?", or "Allow viewing files?"), then the
 * choices with the focus marked by an arrow ("→ Allow once", "Always allow (<patterns>)", "Deny"),
 * then a free-text row (">  Or reject with a reason"). The hooks do not report it, so the app reads
 * the screen and shows it as a card whatever herdr says.
 */

private val JUNIE_PERMISSION_QUESTION = Regex("""^\s*(Allow (?:running this command|viewing files)\?)\s*$""")
private val JUNIE_PERMISSION_ROW = Regex("""^\s*(→|>)\s+(.+?)\s*$""")
private val JUNIE_PERMISSION_LABELS = listOf("Allow once", "Allow for session", "Always allow", "Deny")
private const val JUNIE_REJECT_LABEL = "Or reject with a reason"

private val JUNIE_TRUST_QUESTION = Regex("""^\s*(Do you trust the contents of this project\?)\s*$""")
private val JUNIE_TRUST_ROW = Regex("""^\s*(→)?\s*(Trust this project|Trust all projects in \S.*|Keep untrusted)\s*$""")

/**
 * 2.2.17 review M2: the dialog must be live at the bottom. Rows under the options (a receipt, an
 * idle prompt, newer output) mean the answer has been given and the old dialog scrolled up; a
 * trailing blank row is still the screen's edge.
 */
internal fun liveAtBottom(rows: List<String>, lastRow: Int): Boolean =
    rows.drop(lastRow + 1).all { it.isBlank() }

private val JUNIE_QUESTION_FOOTER = Regex("""^\s*enter / space to select\s*$""")
private val JUNIE_QUESTION_ESC = Regex("""^\s*esc to cancel\s*$""")
private val JUNIE_QUESTION_OPTION = Regex("""^\s*(→)?\s*○\s+(.+?)\s*$""")
private val JUNIE_QUESTION_TYPE = Regex("""^\s*>\s+(Or type your own answer…)\s*$""")

/** Junie's permission dialog as a card, or null when the screen does not show one. */
internal fun detectJuniePermission(plain: String): Prompt? {
    val rows = plain.lines().map { it.trimEnd() }
    val question = rows.indexOfLast { JUNIE_PERMISSION_QUESTION.containsMatchIn(it) }
    if (question < 0) return null
    data class Row(val at: Int, val marker: String, val text: String)
    val found = mutableListOf<Row>()
    for (i in question + 1 until rows.size) {
        if (found.size >= 4) break
        if (rows[i].isBlank()) continue
        val m = JUNIE_PERMISSION_ROW.matchEntire(rows[i])
        val rowText = (m?.groupValues?.get(2) ?: rows[i].trim()).trim()
        // Only consume a fourth row when it is the recognized rejection input; an unrelated
        // trailing row (receipt, idle prompt) stays outside `found` so liveAtBottom rejects it.
        if (found.size == 3 && !rowText.startsWith(JUNIE_REJECT_LABEL)) break
        found.add(Row(i, m?.groupValues?.get(1).orEmpty(), rowText))
    }
    if (found.size < 3) return null
    if (!liveAtBottom(rows, found.last().at)) return null
    val choices = mutableListOf<Choice>()
    var selected: String? = null
    for ((n, r) in found.take(3).withIndex()) {
        val label = r.text.substringBefore(" (").trim()
        if (label !in JUNIE_PERMISSION_LABELS) return null
        choices.add(Choice(label, (n + 1).toString(), pressEnter = true))
        if (r.marker == "→") selected = (n + 1).toString()
    }
    if (found.size >= 4 && found[3].text.startsWith(JUNIE_REJECT_LABEL)) {
        choices.add(Choice(JUNIE_REJECT_LABEL, "4", pressEnter = true))
    }
    val text = JUNIE_PERMISSION_QUESTION.find(rows[question])?.groupValues?.get(1) ?: return null
    return Prompt(text, choices, selected = selected ?: "1", selectedAssumed = selected == null, junieDialog = true)
}

/**
 * Junie 26.12.1's trust prompt (fixture-trust): a question row, an optional path row, then the
 * choices with the focus marked by an arrow. The "Trust all projects in <dir>" label is dynamic;
 * its directory is part of the label, never a key.
 */
internal fun detectJunieTrust(plain: String): Prompt? {
    val rows = plain.lines().map { it.trimEnd() }
    val question = rows.indexOfLast { JUNIE_TRUST_QUESTION.containsMatchIn(it) }
    if (question < 0) return null
    data class Row(val at: Int, val marker: Boolean, val text: String)
    val found = mutableListOf<Row>()
    var skippedPath = false
    for (i in question + 1 until rows.size) {
        if (found.size >= 3) break
        val trimmed = rows[i].trim()
        if (trimmed.isEmpty()) continue
        val m = JUNIE_TRUST_ROW.matchEntire(rows[i])
        if (m == null) {
            if (found.isEmpty() && !skippedPath && (trimmed.startsWith("/") || trimmed.startsWith("~"))) {
                skippedPath = true
                continue
            }
            return null
        }
        found.add(Row(i, m.groupValues[1].isNotEmpty(), m.groupValues[2].trim()))
    }
    if (found.size < 3) return null
    val trailing = rows.drop(found.last().at + 1).map { it.trim() }.filter { it.isNotEmpty() }
    val onlyTrustNote = trailing.isEmpty() || (
        trailing.size <= 2 &&
            trailing.first().startsWith("! Trusting a project ") &&
            (trailing.size == 1 || trailing[1].startsWith("If it is not trusted,"))
        )
    if (!onlyTrustNote) return null
    val choices = mutableListOf<Choice>()
    var selected: String? = null
    for ((n, r) in found.withIndex()) {
        choices.add(Choice(r.text, (n + 1).toString(), pressEnter = true))
        if (r.marker) selected = (n + 1).toString()
    }
    val text = JUNIE_TRUST_QUESTION.find(rows[question])?.groupValues?.get(1) ?: return null
    return Prompt(text, choices, selected = selected ?: "1", selectedAssumed = selected == null, junieDialog = true)
}

/**
 * Junie 26.12.1's own ask_user question (fixture-question-single): a prose line, the question,
 * then "○ Label" rows with an indented description, then "> Or type your own answer…", a rule,
 * "Chat about this" and the footer "enter / space to select" / "esc to cancel". The focus row
 * starts with "→". "Chat about this" is not offered. Multi-select is not captured and not parsed.
 *
 * 2.2.18 (Bill, 2026-12-15: "Junie had a phantom question card"): the footer and "esc to cancel"
 * must be the last non-blank rows of the screen, as for the permission dialog ([liveAtBottom]). An
 * answered picker stays in scrollback with both rows, so without this a card showed for a question
 * Junie had already left and was working past.
 */
internal fun detectJunieQuestion(plain: String): Prompt? {
    val rows = plain.lines().map { it.trimEnd() }
    val footer = rows.indexOfLast { JUNIE_QUESTION_FOOTER.containsMatchIn(it) }
    if (footer < 0) return null
    val esc = rows.indexOfLast { JUNIE_QUESTION_ESC.containsMatchIn(it) }
    if (esc < 0) return null
    // The footer closes the picker, so both rows belong to it and the last one is the screen's edge.
    if (!liveAtBottom(rows, maxOf(footer, esc))) return null
    // 2.2.18: anchor to the live picker. Junie can ask twice in one pane, so an older answered
    // picker's "○" rows are still in scrollback; scanning the whole screen merged both pickers'
    // options and took the older question. Walk up from the footer through the contiguous option
    // block that ends there, and stop at the first non-option row above it.
    data class Opt(val marker: Boolean, val label: String, val desc: String?)
    val opts = mutableListOf<Opt>()
    var firstOption = -1
    var i = footer - 1
    while (i >= 0) {
        val m = JUNIE_QUESTION_OPTION.matchEntire(rows[i])
        if (m != null) {
            firstOption = i
            val desc = rows.getOrNull(i + 1)?.takeIf { it.startsWith("       ") && it.isNotBlank() }?.trim()
            opts.add(0, Opt(m.groupValues[1].isNotEmpty(), m.groupValues[2].trim(), desc))
            i--
            continue
        }
        // A description row belongs to the option directly above it, so it is part of the block only
        // when that row is an option. Anything else above the block is the picker's own framing (its
        // prose, rule or typed row) or an older picker's rows, and the block ends here.
        val descriptionOfOption = i > 0 && JUNIE_QUESTION_OPTION.matchEntire(rows[i - 1]) != null
        if (!descriptionOfOption && firstOption >= 0) break
        i--
    }
    if (opts.size !in 2..20) return null
    val question = ((firstOption - 1) downTo 0)
        .map { rows[it].trim() }
        .firstOrNull { it.endsWith("?") && it.isNotEmpty() }
        ?: rows.take(firstOption).lastOrNull { it.isNotBlank() }?.trim()
        ?: "Choose one"
    val choices = mutableListOf<Choice>()
    var selected: String? = null
    for ((n, o) in opts.withIndex()) {
        choices.add(Choice(o.label, (n + 1).toString(), pressEnter = true, description = o.desc))
        if (o.marker) selected = (n + 1).toString()
    }
    // The typed row sits under the option block, before the footer; take the nearest one.
    val typeAt = (firstOption + 1 until footer).firstOrNull { JUNIE_QUESTION_TYPE.matchEntire(rows[it]) != null }
    if (typeAt != null) {
        val label = JUNIE_QUESTION_TYPE.matchEntire(rows[typeAt])!!.groupValues[1]
        choices.add(Choice(label, (opts.size + 1).toString(), pressEnter = true))
    }
    return Prompt(question, choices, selected = selected ?: "1", selectedAssumed = selected == null, junieDialog = true)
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
    if (junieWorking(screen) || detectJuniePermission(stripAnsi(screen)) != null ||
        detectJunieTrust(stripAnsi(screen)) != null || detectJunieQuestion(stripAnsi(screen)) != null
    ) {
        junieNoStopReads.remove(pane.id)
        return false
    }
    val occupant = Occupant.of(pane)
    val prev = junieNoStopReads[pane.id]
    val n = (if (prev?.first == occupant) prev.second else 0) + 1
    junieNoStopReads[pane.id] = occupant to n
    return n >= 2
}
