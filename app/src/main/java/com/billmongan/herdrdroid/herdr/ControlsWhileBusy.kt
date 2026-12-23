package com.billmongan.herdrdroid.herdr

/** 2.2.33: what a pane control changes. A pane keeps one waiting choice per control; a newer one replaces it. */
enum class PaneControl { MODE, APPROVALS, THINKING, MODEL, SESSION }

/** The control an agent's own [command] changes: "/effort high" is thinking, "/model opus" is the model. */
fun controlOfCommand(command: String): PaneControl =
    if (Regex("""^/(effort|reasoning|thinking)\b|--reasoning=""").containsMatchIn(command)) PaneControl.THINKING else PaneControl.MODEL

/**
 * 2.2.33: whether [agent] takes a change of [control] while its turn runs, so the app makes it at once. Each "true" was seen
 * in a throwaway session of the version named, with the turn still running afterwards. Everything else waits for the turn to
 * end: the agent refuses it, keeps it for later, ends the turn over it, or could not be tried.
 */
fun takesWhileWorking(agent: String?, control: PaneControl, command: String? = null): Boolean {
    if (control == PaneControl.SESSION) return false
    return when (footerAgent(agent)) {
        // Claude Code 2.1.355: Shift+Tab, /effort, /model and its list. Codex 0.179.0: /permissions and /model, with
        // --reasoning, and its list. Grok 1.0.116: /auto-review, /effort, /model.
        "claude", "codex", "grok" -> true
        // Antigravity 1.6.1: Shift+Tab, /effort and the /model list. Vibe 3.2.3: Shift+Tab and the /model list.
        "agy", "antigravity", "vibe" -> true
        // OpenCode 2.5.1: Shift+Tab and the /models list. Muse Code 1.5.1: /effort and the /model list.
        "opencode", "muse" -> true
        // pi 1.10.0: /thinking and /model.
        "pi" -> true
        // Oh My Pi 19.6.1: /effort and /model. Its /plan ended the running turn.
        "omp" -> control == PaneControl.THINKING || control == PaneControl.MODEL
        // Hermes (its source): "/model NAME" runs at once. The bare list and /reasoning are kept until the turn ends.
        "hermes" -> control == PaneControl.MODEL && command?.trim()?.contains(' ') == true
        // Freehand 0.1.5 answers "runs once the model is done". Kiro, Copilot and Junie could not be tried at work.
        else -> false
    }
}

/** The heading of an agent's own list ("Select model", "Switch Model", "Choose model", pi's "Model Name: ..."). */
private val AGENT_LIST_ROW = Regex("""(?i)^[\s│┃|/]*(?:(?:select|choose|switch|change|search)\s+(?:an?\s+|the\s+)?(?:models?|efforts?|variant|sessions?)\b.{0,30}|model name:.*)$""")

/**
 * 2.2.33: the agent's own list of models, levels or sessions that is open on [text], as its heading and rows, or null. The
 * heading must belong to the open menu: right above its first row, with no question between, or (pi) right under its last.
 * An older list further up the screen never makes a permission look like one.
 */
internal fun agentListOn(text: String, agent: String?): List<String>? {
    val menu = detectPrompt(text, blocked = true, agent = agent)?.takeIf { it.choices.size >= 2 } ?: detectUnnumberedMenu(text) ?: return null
    val labels = menu.choices.map { it.label }
    // Claude's own reader checks the whole frame, heading and key hints included.
    if (menu.claudeModelControl) return listOf(menu.question) + labels
    fun squeezed(l: String) = l.trim().replace(Regex("""\s+"""), " ")
    val rows = text.lines().filter { it.isNotBlank() }.map(::squeezed)
    // A label joins its row's columns with a dot, so its first one marks the row; one such row is enough.
    val names = labels.map { squeezed(it.substringBefore(" · ")).take(24) }.filter { it.length > 2 }
    val drawn = rows.indices.filter { i -> names.any { it in rows[i] } }
    val last = drawn.lastOrNull() ?: return null
    var first = last
    for (i in drawn.reversed()) if (first - i <= 3) first = i
    val above = (first - 1 downTo maxOf(0, first - 5)).takeWhile { !rows[it].trimEnd(' ', '│', '┃', '|').endsWith("?") }
        .firstOrNull { AGENT_LIST_ROW.containsMatchIn(rows[it]) }
    val heading = above ?: (last + 1..minOf(rows.lastIndex, last + 3)).firstOrNull { AGENT_LIST_ROW.containsMatchIn(rows[it]) } ?: return null
    return listOf(rows[heading]) + labels
}
