package com.billmongan.herdrdroid.herdr

/*
 * 2.3.0 (the user: two agents "had questions that didn't render"): Grok 1.0.116 keeps several sessions in one pane. One
 * in the background asks for approval while another works on screen: its window title says "⚠ Action required", herdr
 * calls the pane blocked, and the screen shows no question. "Show it" walks Grok's own dashboard to the first session
 * that waits, one key at a time, each only on a screen that reads as expected, here and again on the computer right
 * before the key. None of these keys answers anything: the card that follows does that.
 */

/** A key "Show it" may press: only on a screen that has every [need] pattern and no [not] pattern. */
internal data class GrokKey(val key: String, val need: List<String>, val not: List<String> = emptyList())

internal sealed interface GrokStep {
    data class Press(val press: GrokKey) : GrokStep
    /** A session's question is on screen: the ordinary card takes over. */
    data object Asking : GrokStep
    data class Stop(val why: String) : GrokStep
}

internal object GrokDashboard {
    /** A numbered radio row, or the unnumbered one: a Grok question or approval is open in the session shown. */
    private const val RADIO = """(?m)^\s*┃\s*(\d{1,2}\s+)?\([○●]\)"""
    /** Grok's header over a session ("… [Dashboard]"). */
    private const val SESSION = """\[Dashboard\]"""
    private const val BOARD = """\+ New Agent"""
    private const val AWAITING = """(?m)^[\s▏]*▾ Awaiting \d+"""
    private const val IN_LIST = """Tab:input"""
    private const val IN_BOX = """Tab:list"""
    private const val OPEN = """Enter:open"""
    /** The selected row is a waiting one: the mark "▏" on it and on the "Pending:" row under it. */
    private const val PICKED = """(?m)^\s*▏.*\n\s*▏\s+Pending:"""
    private val COUNT = Regex("""(?m)^[\s▏]*▾ [A-Z][A-Za-z ]+? (\d{1,6}) ─""")

    const val OPEN_DASHBOARD = """ctrl+\"""
    const val NEXT_SESSION = "ctrl+]"

    private fun has(screen: String, pattern: String) = Regex(pattern).containsMatchIn(screen)

    fun asks(screen: String): Boolean = has(screen, RADIO)

    fun isDashboard(screen: String): Boolean = has(screen, BOARD) && (has(screen, IN_LIST) || has(screen, IN_BOX))

    /** The sessions the dashboard counts in its group headers. */
    fun sessions(screen: String): Int = COUNT.findAll(screen).sumOf { it.groupValues[1].toInt() }

    /**
     * Whether the way to the first waiting row is up. Grok marks a selected session with "▏" but a selected group header
     * only by its colour, so on a header the walk goes on the way it went ([was]); else it would circle around that header.
     */
    fun rising(screen: String, was: Boolean): Boolean {
        val rows = screen.lines()
        val head = rows.indexOfFirst { has(it, AWAITING) }
        val picked = rows.indexOfFirst { it.trimStart().startsWith("▏") }
        return if (head < 0 || picked < 0) was else picked > head + 2
    }

    /** What to do next toward the waiting session, from the plain live [screen]; [up] is the way there ([rising]). */
    fun next(screen: String, up: Boolean = rising(screen, false)): GrokStep {
        // A question that is open comes first, whatever stands around it: no key goes to a screen that asks.
        if (asks(screen)) return GrokStep.Asking
        if (isDashboard(screen)) {
            if (!has(screen, AWAITING)) return GrokStep.Stop("Grok's dashboard lists no session that waits")
            if (has(screen, IN_BOX)) return press("tab", BOARD, IN_BOX, AWAITING)
            if (has(screen, PICKED) && has(screen, OPEN)) return press("enter", BOARD, IN_LIST, OPEN, PICKED)
            // The first waiting row is under its header; the selection goes toward it one row at a time.
            return press(if (up) "up" else "down", BOARD, IN_LIST, AWAITING)
        }
        if (has(screen, SESSION)) return GrokStep.Press(GrokKey(OPEN_DASHBOARD, listOf(SESSION), listOf(RADIO)))
        return GrokStep.Stop("the screen doesn't read as Grok's")
    }

    /** The key back from the session "Show it" opened. */
    val back = GrokKey(NEXT_SESSION, listOf(SESSION))

    private fun press(key: String, vararg need: String) = GrokStep.Press(GrokKey(key, need.toList(), listOf(RADIO)))
}

/** Run on the computer right before a key: the pane is at its bottom and its screen matches the key's patterns. */
internal val GROK_SCREEN_CHECK = """
    import json, re, subprocess, sys
    herdr, pane, rules = sys.argv[1:4]
    rules = json.loads(rules)
    record = json.loads(subprocess.check_output([herdr, 'pane', 'get', pane], timeout=5))['result']['pane']
    screen = subprocess.check_output([herdr, 'pane', 'read', pane, '--source', 'visible'], timeout=5).decode('utf-8', 'replace')
    screen = screen.replace('\r', '')
    ok = (record.get('scroll') or {}).get('offset_from_bottom') == 0 and \
        all(re.search(p, screen) for p in rules['need']) and not any(re.search(p, screen) for p in rules['not'])
    if not ok:
        sys.exit(3)
""".trimIndent()
