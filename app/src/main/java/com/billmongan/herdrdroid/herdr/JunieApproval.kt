package com.billmongan.herdrdroid.herdr

/**
 * Junie's permission dialog: a question row ("Allow running this command?", or "Allow viewing files?"), then the
 * choices with the focus marked by an arrow ("→ Allow once", "Always allow (<patterns>)", "Deny"),
 * then a free-text row (">  Or reject with a reason"). The hooks do not report it, so the app reads
 * the screen and shows it as a card whatever herdr says.
 */

private val JUNIE_PERMISSION_QUESTION = Regex("""^\s*(Allow (?:running this command|viewing files)\?)\s*$""")
private val JUNIE_PERMISSION_ROW = Regex("""^\s*(→|>)\s+(.+?)\s*$""")
private val JUNIE_PERMISSION_LABELS = listOf("Allow once", "Always allow", "Deny")
private const val JUNIE_REJECT_LABEL = "Or reject with a reason"

private val JUNIE_TRUST_QUESTION = Regex("""^\s*(Do you trust the contents of this project\?)\s*$""")
private val JUNIE_TRUST_ROW = Regex("""^\s*(→)?\s*(Trust this project|Trust all projects in \S.*|Keep untrusted)\s*$""")

/**
 * 2.2.17 review M2: the dialog must be live at the bottom. Rows under the options (a receipt, an
 * idle prompt, newer output) mean the answer has been given and the old dialog scrolled up; a
 * trailing blank row is still the screen's edge.
 */
private fun liveAtBottom(rows: List<String>, lastRow: Int): Boolean =
    rows.drop(lastRow + 1).all { it.isBlank() }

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
    return Prompt(text, choices, selected = selected ?: "1")
}

/**
 * Junie's trust prompt: a question row, an optional path row, then the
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
    return Prompt(text, choices, selected = selected ?: "1")
}
