package com.billmongan.herdrdroid.herdr

/**
 * Buttons on one row, with a "⇆ select" or "←→ select" hint on that row or the next (1.4.9): OpenCode's
 * permission prompt ("Allow once   Always allow   Reject") and Vibe's folder trust ("Yes   No"). The
 * first button has the focus when the prompt opens (the focus is drawn only in colour), and left and
 * right move it; Esc answers a refusal.
 */
fun detectButtonRow(text: String, numberedOk: Boolean = false): Prompt? {
    val lines = text.lines().map { it.trimEnd() }.filter { it.isNotBlank() }.takeLast(14)
    // 2.2.15: Vibe 3.2.1 says "←→ navigate  Enter select" and prints the settings path under it.
    val hint = Regex("""(⇆|←→)\s*(select|navigate)""")
    fun buttons(l: String): List<String> = l.trim().trim { it in "│┃|" }.substringBefore("⇆").substringBefore("←→")
        .trim().split(Regex("""\s{3,}""")).map { it.trim() }.filter { it.isNotEmpty() }
    // Vibe 3.2.1 numbers its buttons ("1. Trust folder    2. Don't trust"); at a small size its hint is scrolled off.
    val numberedButton = Regex("""^(\d)\.\s+(\S.*)$""")
    fun numbered(b: List<String>) = b.size >= 2 && b.withIndex().all { (i, x) -> numberedButton.find(x)?.groupValues?.get(1) == "${i + 1}" }
    var at = lines.indexOfLast { hint.containsMatchIn(it) }
    if (at < 0 || at < lines.size - 7) {
        // Final review of 2.2.15 (agy finding 5): the hint-less numbered row is Vibe's dialog only ([numberedOk]);
        // two numbered columns in any other agent's output are not buttons.
        if (!numberedOk) return null
        at = lines.indexOfLast { numbered(buttons(it)) }
        if (at < 0 || at < lines.size - 4) return null
    } else if (at < lines.size - 4 && lines.drop(at + 1).none { it.contains("Setting will be saved", true) }) return null
    val here = buttons(lines[at])
    // The buttons are on the hint's row or just above it; Vibe 3.2.1 draws an empty box row between them.
    val (row, raw) = if (here.size >= 2) at to here else {
        val r = (at - 1 downTo maxOf(0, at - 2)).firstOrNull { buttons(lines[it]).size >= 2 } ?: (at - 1)
        r to (if (r >= 0) buttons(lines[r]) else emptyList())
    }
    val labels = if (numbered(raw)) raw.map { numberedButton.find(it)!!.groupValues[2].trim() } else raw
    if (labels.size !in 2..5 || labels.any { it.length > 40 || !it.first().isLetter() }) return null
    // Not when the agent went on under it (from Grok's review): an old prompt in the scrollback. Vibe 3.2.1's
    // "Setting will be saved in:" and its path under the hint are part of the dialog.
    if (agentWentOn(lines.drop(at + 1).filterNot {
            it.contains("Setting will be saved in", true) || it.trim().trim { c -> c in "│┃| " }.endsWith("trusted_folders.toml")
        })) return null
    val clean = { l: String -> l.trim().trim { it in "│┃|△ " }.trim() }
    val above = (row - 1 downTo maxOf(0, row - 10)).map { clean(lines[it]) }.filter { it.any(Char::isLetterOrDigit) }.reversed()
    val question = above.lastOrNull { it.endsWith("?") } ?: above.firstOrNull { it.contains("required", true) || it.endsWith("?") } ?: above.firstOrNull() ?: "Choose"
    val parts = questionParts(above.map { QLine(it) })
    // 2.2.15 (live Vibe 3.2.1 trust dialog, captures/hd2215-cards/vibe/trust-after-esc): Esc answers the refusal only
    // where the dialog names Esc; Vibe's trust dialog ignores it, so its refusal goes as arrows and Enter.
    val namesEsc = lines.drop(maxOf(0, row - 10)).any { Regex("""(?i)\besc\b|⎋""").containsMatchIn(it) }
    return Prompt(question, labels.mapIndexed { i, l -> Choice(l, (i + 1).toString(), false) }, "1", escRejects = namesEsc,
        parts = parts.takeIf { above.isNotEmpty() }, horizontal = true)
}

/**
 * Options answered by a letter (1.4.9): Grok's folder trust ("y  Yes, proceed" / "n  No, quit") and its plan
 * review footer ("a:approve  │  s:request changes  │  c:comment  │  …  │  q:quit plan").
 */
fun detectLetterMenu(text: String, blocked: Boolean): Prompt? {
    val lines = text.lines().map { it.trimEnd() }.filter { it.isNotBlank() }.takeLast(14)
    if (lines.isEmpty()) return null
    val foot = lines.last()
    // The plan review's own whole footer row (GROK_PLAN_FOOTER_ROW, the running filter's own rule):
    // never prose that mentions its keys, and never a partial footer (Codex's per-commit review of 573e426).
    if (GROK_PLAN_FOOTER_ROW.matches(foot)) {
        val pairs = Regex("""\b([a-z]):([a-z][a-z ]*[a-z])""").findAll(foot).map { it.groupValues[1] to it.groupValues[2] }
            .filter { (k, _) -> k in setOf("a", "s", "c", "q") }.toList()
        if (pairs.size < 2) return null
        // The plan review's key line is the last line of the screen; nothing of the agent's own comes after it.
        val heading = lines.firstOrNull { it.trimStart().startsWith("#") }?.trim()?.trimStart('#')?.trim()
        return Prompt(heading?.let { "Approve the plan: $it?" } ?: "Approve the plan?",
            pairs.map { (k, l) -> Choice(l.replaceFirstChar { it.uppercase() }, k, false) }, letterKeys = true)
    }
    val row = Regex("""^\s*([a-z])\s{2,}(\S.{0,80})$""")
    val rows = lines.withIndex().filter { row.matches(it.value) }
    if (rows.size !in 2..6) return null
    // One run, near the bottom, with the letters named in the hint under it ("Enter or y to trust · n or Esc to quit").
    if (rows.zipWithNext().any { (a, b) -> b.index != a.index + 1 } || !letterMenuTail(lines.drop(rows.last().index + 1))) return null
    val letters = rows.map { row.find(it.value)!!.groupValues[1] }
    val hint = lines.drop(rows.last().index + 1).joinToString(" ")
    if (!blocked && letters.none { Regex("""\b$it\b""").containsMatchIn(hint) }) return null
    val question = lines.take(rows.first().index).lastOrNull { it.trim().endsWith("?") }?.trim() ?: "Choose"
    return Prompt(question, rows.map { r -> row.find(r.value)!!.let { m -> Choice(m.groupValues[2].trim(), m.groupValues[1], false) } }, letterKeys = true)
}
