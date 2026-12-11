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
private val JUNIE_PERMISSION_LABELS = listOf("Allow once", "Always allow", "Deny")
private const val JUNIE_REJECT_LABEL = "Or reject with a reason"

private val JUNIE_TRUST_QUESTION = Regex("""^\s*(Do you trust the contents of this project\?)\s*$""")
private val JUNIE_TRUST_ROW = Regex("""^\s*(→)?\s*(Trust this project|Trust all projects in \S.*|Keep untrusted)\s*$""")

/** Junie's permission dialog as a card, or null when the screen does not show one. */
internal fun detectJuniePermission(plain: String): Prompt? {
    val rows = plain.lines().map { it.trimEnd() }
    val question = rows.indexOfLast { JUNIE_PERMISSION_QUESTION.containsMatchIn(it) }
    if (question < 0) return null
    data class Row(val marker: String, val text: String)
    val found = mutableListOf<Row>()
    for (i in question + 1 until rows.size) {
        if (found.size >= 4) break
        if (rows[i].isBlank()) continue
        val m = JUNIE_PERMISSION_ROW.matchEntire(rows[i])
        found.add(Row(m?.groupValues?.get(1).orEmpty(), (m?.groupValues?.get(2) ?: rows[i].trim()).trim()))
    }
    if (found.size < 3) return null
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
 * Junie 26.12.1's trust prompt (fixture-trust): a question row, an optional path row, then the
 * choices with the focus marked by an arrow. The "Trust all projects in <dir>" label is dynamic;
 * its directory is part of the label, never a key.
 */
internal fun detectJunieTrust(plain: String): Prompt? {
    val rows = plain.lines().map { it.trimEnd() }
    val question = rows.indexOfLast { JUNIE_TRUST_QUESTION.containsMatchIn(it) }
    if (question < 0) return null
    data class Row(val marker: Boolean, val text: String)
    val found = mutableListOf<Row>()
    for (i in question + 1 until rows.size) {
        if (found.size >= 3) break
        if (rows[i].isBlank()) continue
        val m = JUNIE_TRUST_ROW.matchEntire(rows[i]) ?: continue
        found.add(Row(m.groupValues[1].isNotEmpty(), m.groupValues[2].trim()))
    }
    if (found.size < 3) return null
    val choices = mutableListOf<Choice>()
    var selected: String? = null
    for ((n, r) in found.withIndex()) {
        choices.add(Choice(r.text, (n + 1).toString(), pressEnter = true))
        if (r.marker) selected = (n + 1).toString()
    }
    val text = JUNIE_TRUST_QUESTION.find(rows[question])?.groupValues?.get(1) ?: return null
    return Prompt(text, choices, selected = selected ?: "1")
}

/**
 * Junie's herdr status can stick at working after a cancelled or chat-type turn. Two consecutive
 * reads with no "esc to stop" row show it idle; a working row or a permission dialog resets the
 * count. Keyed by pane id, so a pane that changes occupant starts clean.
 */
private val junieNoStopReads = java.util.concurrent.ConcurrentHashMap<String, Int>()

internal fun junieStuckWorking(paneId: String, screen: String): Boolean {
    if (junieWorking(screen) || detectJuniePermission(stripAnsi(screen)) != null ||
        detectJunieTrust(stripAnsi(screen)) != null
    ) {
        junieNoStopReads.remove(paneId)
        return false
    }
    val n = (junieNoStopReads[paneId] ?: 0) + 1
    junieNoStopReads[paneId] = n
    return n >= 2
}
