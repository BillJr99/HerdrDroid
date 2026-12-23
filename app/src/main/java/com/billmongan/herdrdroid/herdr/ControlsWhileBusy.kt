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

/** What an agent draws between that heading and its rows: rules, a search row, Kiro's table header. */
private val AGENT_LIST_TOP = Regex("""(?i)^[\s│┃|─━═╭╮╰╯├┤]*$|^[\s│┃|]*(?:/\s+)?search(?:\s+models?)?\s*[:…]?[\s│┃|]*$|^\s*model\s{2,}credit usage\b.*$""")
/** What pi draws between its rows and the "Model Name" under them: the count. */
private val AGENT_LIST_COUNT = Regex("""^\s*\(\d+/\d+\)\s*$""")
/** A row's marker and number, which its label can leave out. */
private val ROW_MARK = Regex("""^[\s│┃|]*(?:[❯›▶➤⟩→>]\s+)?(?:✓\s+)?(?:\d+[.)]\s+)?""")
private val COLUMN = Regex("""\s{2,}| · """)
/** An answer to a question, never a model, level or session. */
private val ANSWER = Regex("""(?i)^(?:yes|no|allow|deny|approve|reject|accept|decline|proceed)\b.*""")

/**
 * 2.2.33: the agent's own list of models, levels or sessions that is open on [text], as its heading and rows, or null. The
 * heading must be the menu's own: over its first row, or (pi) under its last, with nothing between them but what these lists
 * draw there. An older list further up the screen never makes a permission look like one.
 */
internal fun agentListOn(text: String, agent: String?): List<String>? {
    val menu = detectPrompt(text, blocked = true, agent = agent)?.takeIf { it.choices.size >= 2 } ?: detectUnnumberedMenu(text) ?: return null
    val labels = menu.choices.map { it.label }
    if (labels.any { ANSWER.matches(it.replace(ROW_MARK, "")) }) return null
    // Claude's own reader checks the whole frame, heading and key hints included.
    if (menu.claudeModelControl) return listOf(menu.question) + labels
    val rows = text.lines().filter { it.isNotBlank() }
    // A row is one of the menu's when its first column is a label's.
    fun name(l: String) = l.replace(ROW_MARK, "").trim().split(COLUMN, 2).first().trim(' ', '│', '┃', '|')
    val names = labels.map(::name).filter { it.isNotEmpty() }.toSet()
    val drawn = rows.indices.filter { name(rows[it]) in names }
    // The lowest rows that stand together: a footer can name the chosen model again.
    val groups = drawn.fold(mutableListOf<MutableList<Int>>()) { g, i -> if (g.isNotEmpty() && i - g.last().last() <= 3) g.last() += i else g += mutableListOf(i); g }
    val group = groups.lastOrNull { g -> g.map { name(rows[it]) }.toSet().size >= 2 } ?: return null
    val first = group.first()
    val last = group.last()
    val above = (first - 1 downTo 0).firstOrNull { !AGENT_LIST_TOP.matches(rows[it]) }
    val below = (last + 1..rows.lastIndex).firstOrNull { !AGENT_LIST_COUNT.matches(rows[it]) }
    val heading = listOfNotNull(above, below).map { rows[it].trim().trimEnd(' ', '│', '┃', '|') }.firstOrNull(AGENT_LIST_ROW::containsMatchIn) ?: return null
    return listOf(heading) + labels
}
