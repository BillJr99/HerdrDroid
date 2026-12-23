package com.billmongan.herdrdroid.herdr

/*
 * 2.2.32: a menu that no parser reads, on a pane that herdr reports as working. Without this the chat showed nothing for
 * it. It only offers the terminal's keys, never a card: two of the dialog's own key hints near the bottom, no input box
 * under them, and a highlighted or numbered option close over them.
 */

private const val HINT_KEY = """(?:enter|esc|tab|space|return|⏎|⎋|↑/?↓|↑↓|⇆|←/→|ctrl\+\w)"""
private const val HINT_DOES =
    """(?:select|confirm|submit|dismiss|cancel|toggle|navigate|move|skip|deny|choose|continue|switch|add|go back|close)"""
private val MENU_HINT = Regex("$HINT_KEY(?: to| again to|:)? ?$HINT_DOES", RegexOption.IGNORE_CASE)
private val MENU_FOCUS = Regex("""^[\s│┃║|]*(?:[❯›>⟩▸→▶]\s*(?:\d{1,2}[.)]?\s|[○◉●☐☑\[])|[❯›⟩▸→▶]\s\S).*""")
private val MENU_NUMBER = Regex("""^[\s│┃║|]*(?:[❯›>⟩▸→▶]\s*)?(\d{1,2})[.)]\s.*""")
private val MENU_INPUT = Regex("""^[\s│┃║|]*[❯›>⟩](?:\s.*)?$""")
private const val HERMES_ASKS = "Hermes Agent needs your input ─"
private val OMP_ASKS = Regex("""^╭─ Ask(?: · .*)? ─+╮$""")
private val OMP_SUBMIT = Regex("""^│ [❯ ] Submit +│$""")
private const val CLAUDE_KEY_ASK = "Do you want to use this API key?"

/** Whether [screen] ends on an open menu, read from its own rows alone. */
internal fun showsOpenMenu(screen: String, agent: String?): Boolean {
    fun inner(row: String) = row.trim { it.isWhitespace() || it in "│┃║|" }
    val rows = stripAnsi(screen).replace("\r", "").lines().filter { inner(it).isNotEmpty() }.takeLast(60)
    if (agent.equals("hermes", true) && rows.takeLast(24).any { HERMES_ASKS in it }) return true
    // These three draw no key hints.
    if (agent.equals("claude", true) && rows.takeLast(8).any { it.trim() == CLAUDE_KEY_ASK }) return true
    if (agent.equals("omp", true)) rows.takeLast(40).map { it.trim() }.let { all ->
        val ask = all.indexOfLast(OMP_ASKS::matches)
        if (ask >= 0 && all.drop(ask).any(OMP_SUBMIT::matches)) return true
        // 2.2.33: the box is taller than the screen, so its title is above it.
        val submit = all.indexOfLast(OMP_SUBMIT::matches)
        if (submit >= 0 && all.drop(submit + 1).any { it.startsWith("╰─") }) return true
    }
    if (ownDialogRow(rows, agent)) return true
    // Muse draws its input box under its question, and its hints alone fill a narrow pane.
    if (agent.equals("muse", true) && rows.takeLast(12).joinToString(" ", transform = ::inner).replace(Regex("""\s+"""), " ")
            .let { "to switch question" in it || "question · Tab" in it || "Tab for an optional note" in it }) return true
    if (agent.equals("opencode", true) && formOffScreen(rows)) return true
    // The hints wrap in a narrow pane, so each row is read with the next one.
    val foot = rows.indices.reversed().take(8)
        .firstOrNull { MENU_HINT.findAll(rows.subList(it, minOf(it + 2, rows.size)).joinToString(" ", transform = ::inner)).count() >= 2 }
        ?: return !inputBoxShows(screen, rows, agent) && endsOnMenu(rows, agent)
    // So does Copilot, for a typed answer.
    val boxed = agent.equals("muse", true) || agent.equals("copilot", true) && "enter accept" in rows[foot]
    if (!boxed && rows.drop(foot + 1).any(MENU_INPUT::matches)) return false
    val above = rows.subList(maxOf(0, foot - 40), foot)
    val last = above.indexOfLast { MENU_FOCUS.matches(it) || MENU_NUMBER.matches(it) }
    if (last < 0 || above.size - last > 9) return false
    val menu = above.subList(maxOf(0, last - 30), last + 1)
    val numbers = menu.mapNotNull { MENU_NUMBER.matchEntire(it)?.groupValues?.get(1)?.toInt() }
    return menu.any(MENU_FOCUS::matches) || 1 in numbers && 2 in numbers
}

/**
 * 2.2.33: dialogs with no pointer and no list of numbers, or whose key hints are one row of their own words: that row, as
 * the agent draws it or wrapped in a narrow pane, among the last rows and with no input row under it.
 */
private val OWN_ROWS = mapOf(
    "agy" to Regex("""^ctrl\+k approve · alt\+j manage$"""),
    "codex" to Regex("""^option \d+/\d+ \|.*|^tab to add notes \| enter to submit answer$"""),
    "grok" to Regex("""^a:approve s:request changes\b.*"""),
    "hermes" to Regex(""".*\bto select, Enter to lock\b.*"""),
    "junie" to Regex("""^> Or (?:type your own|reject with a reason).*"""),
    "opencode" to Regex("""^\d{1,2}\. Type your own answer$"""),
    "vibe" to Regex("""^(?:.* )?←→ navigate Enter select$|^1\. Trust folder 2\. Don't trust$"""),
)
private val FRAME = Regex("""[│┃║╭╮╰╯┌┐└┘├┤─━═▔▁▌▐█\s]+""")
private const val QUOTA_FAST = "You're using your quota fast"
private fun ownDialogRow(rows: List<String>, agent: String?): Boolean {
    val key = agent?.lowercase()
    val tail = rows.map { it.replace(FRAME, " ").trim() }.filter { it.isNotEmpty() }.takeLast(28)
    // Muse's quota menu highlights no row at first, and its title can be above the screen.
    if (key == "muse") return tail.any { it == QUOTA_FAST || it.startsWith("Switch to Spark \u2014") } && tail.takeLast(8).any { it == "Keep going" }
    val own = OWN_ROWS[key] ?: return false
    val last = tail.takeLast(14)
    val end = last.indices.lastOrNull { e -> (0..2).any { n -> e >= n && own.matches(last.subList(e - n, e + 1).joinToString(" ")) } } ?: return false
    return last.drop(end + 1).none { Regex("""^[❯›>⟩](?:\s.*)?$""").matches(it) }
}

/** OpenCode's question runs off the bottom of the screen: its bar goes down to the last row, with two options or more beside it. */
private fun formOffScreen(rows: List<String>): Boolean {
    val form = rows.takeLastWhile { it.trimStart().startsWith("┃") }
    val numbers = form.mapNotNull { MENU_NUMBER.matchEntire(it)?.groupValues?.get(1)?.toInt() }
    return numbers.zipWithNext().any { (a, b) -> b == a + 1 }
}

/** An input box or prompt row at the bottom: the agent takes a message, so rows above it are its chat. */
private fun inputBoxShows(screen: String, rows: List<String>, agent: String?): Boolean =
    composerBoxStart(screen, agent) != null || paneBoxEmpty(screen, agent) ||
        rows.takeLast(5).withIndex().any { (i, r) -> INPUT_ONLY.matches(r) || i > 0 && BOX_RULE.matches(rows.takeLast(5)[i - 1]) && MENU_INPUT.matches(r) }
private val INPUT_ONLY = Regex("""^[\s│┃║|]*[❯›>⟩][\s│┃║|]*$""")
private val BOX_RULE = Regex("""^\s*[╭┌]?[─━═]{10,}.*$""")
