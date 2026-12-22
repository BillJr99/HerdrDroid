package com.billmongan.herdrdroid.herdr

/**
 * "Send immediately" on a message queued until the pane is ready (2.2.7: "if a message queues because
 * of a pane being busy it should allow me to long press the queued message and pick send
 * immediately which should background the task if possible and then send").
 *
 * The route is chosen from the pane's status and its latest screen:
 * - [SendNowRoute.NORMAL]: the agent is not working; an ordinary send with every guard.
 * - Claude Code never gets Ctrl+B from Send immediately (2.2.13): the Background button is the one place the app sends it, once per tap.
 * - [SendNowRoute.FORCE_CONFIRM]: Claude Code is working with no such hint: the 2.2.2 Force Send
 *   confirmation, since Claude takes text typed during a turn after its current step.
 *   Codex also supports confirmed steering from its verified working composer.
 * - [SendNowRoute.WAIT_FOR_IDLE]: other working agents stay queued unless their background action is supported.
 *
 * Grok and Antigravity follow the separate guarded background route in the view model.
 */
internal enum class SendNowRoute { NORMAL, FORCE_CONFIRM, WAIT_FOR_IDLE }

/** Claude Code's hint under a running command (captured 2.1.330: "     (ctrl+b to run in background)"). */
private val CLAUDE_BACKGROUND_HINT = Regex("""^\(?\s*ctrl\s*\+\s*b to run in background\s*\)?$""", RegexOption.IGNORE_CASE)

/** How far up the screen the hint is looked for: the running command sits just above the input box. */
private const val HINT_ROWS = 40

/** The screen's rows above Claude's input box, newest last (the box's own rows are typing, never a hint). */
private fun rowsAboveInput(screen: String): List<String> {
    val rows = stripAnsi(screen).lines()
    val box = rows.indexOfLast { it.trimStart().startsWith("❯") }
    return (if (box >= 0) rows.take(box) else rows).takeLast(HINT_ROWS)
}

/** A running tool's own status row just above the hint: "⎿  Running… (7s)" or a command line ending "… (7s)". */
private val RUNNING_ROW = Regex("""Running…|\((?:\d+h )?(?:\d+m )?\d+(?:\.\d+)?m?s(?: · [^()]*)?\)\s*$""")

/** The timer Claude Code 2.1.332 appends to a running command row: "(13s · 8 lines)" (2.2.13). */
private val RUN_TIMER_TAIL = Regex("""\s*\((?:\d+h )?(?:\d+m )?\d+(?:\.\d+)?m?s(?: · [^()]*)?\)\s*$""")
private val TASK_DOLLAR_ROW = Regex("""^⎿\s+\$ .+$""")
/** The timer on the row above (its leading bullet blinks, so it is dropped too) ("● Printing 50 ticks, two seconds apart · 12s"). */
private val TITLE_TIMER_TAIL = Regex("""\s*·\s*(?:\d+h )?(?:\d+m )?\d+(?:\.\d+)?m?s\s*$""")

/**
 * True when Claude Code's screen shows a running command it can move to the background with Ctrl+B:
 * the hint as Claude draws it under that command (indented, right below the command's running row),
 * never the same words in the chat's text (pre-review L5).
 */
internal fun claudeBackgroundHint(screen: String): Boolean = claudeRunningTask(screen) != null

/**
 * 2.2.13 (the user: "backgrounding a task in Claude didn't move it ... running view changed"): the identity of
 * the foreground task the hint belongs to, with every ticking number removed (the row's "(13s · 8 lines)"
 * and the title row's "· 12s"), or null when no hint shows. The key is allowed while this is unchanged,
 * however the task's own output scrolls; the check on the computer ([BACKGROUND_CHECK]) mirrors it.
 */
internal fun claudeRunningTask(screen: String): String? = claudeRunningTasks(screen).firstOrNull()

/** Every running task whose hint shows above the input box, as [claudeRunningTask] names it (2.2.13: Background is offered for exactly one). */
internal fun claudeRunningTasks(screen: String): List<String> {
    // All rows above the input box, so the row above a hint at the top of the window is still seen.
    val all = stripAnsi(screen).lines()
    val box = all.indexOfLast { it.trimStart().startsWith("❯") }
    val rows = if (box >= 0) all.take(box) else all
    val found = mutableListOf<String>()
    for (i in maxOf(0, rows.size - HINT_ROWS) until rows.size) {
        val r = rows[i]
        if (!CLAUDE_BACKGROUND_HINT.matches(r.trim()) || !r.startsWith(" ")) continue
        val aboveAt = (i - 1 downTo maxOf(0, i - 2)).firstOrNull { rows[it].isNotBlank() } ?: continue
        val above = rows[aboveAt]
        if (!RUNNING_ROW.containsMatchIn(above)) continue
        // Keep visual row boundaries in the identity; joining with spaces loses information.
        var first = aboveAt
        while (!TASK_DOLLAR_ROW.matches(rows[first].trim()) && first > 0 && aboveAt - first < 8 &&
            rows[first].startsWith("     ") && rows[first - 1].isNotBlank()) first--
        if (first < aboveAt && TASK_DOLLAR_ROW.matches(rows[first].trim())) {
            found += rows.subList(first, aboveAt).joinToString("\n") { it.trimEnd() } +
                "\n" + above.trimEnd().replace(RUN_TIMER_TAIL, "")
            continue
        }
        if (above.startsWith("     ") && RUN_TIMER_TAIL.containsMatchIn(above) && !above.contains("Running…") &&
            !TASK_DOLLAR_ROW.matches(above.trim())) return emptyList()
        val title = (aboveAt - 1 downTo 0).map { rows[it] }.firstOrNull { it.isNotBlank() }.orEmpty()
        found += above.trim().replace(RUN_TIMER_TAIL, "") + "|" + title.trim().trimStart('●', '⏺', ' ').replace(TITLE_TIMER_TAIL, "")
    }
    return found
}

/** herdr says working, or the agent's own running status row ("esc to interrupt") is on screen. */
internal fun agentWorking(status: Status, screen: String): Boolean =
    status == Status.WORKING || stripAnsi(screen).lines().takeLast(HINT_ROWS).any { isAgentStatusRow(it) }

internal fun sendNowRoute(agent: String?, status: Status, screen: String,
                          codexSteeringProven: Boolean = agent == "codex" && codexSteeringReady(screen)): SendNowRoute = when {
    !agentWorking(status, screen) -> SendNowRoute.NORMAL
    (takesInputDuringBackgroundWork(agent) || agent == "codex" && codexSteeringProven) -> SendNowRoute.FORCE_CONFIRM
    else -> SendNowRoute.WAIT_FOR_IDLE
}

/** Why Send immediately keeps a message queued for an agent that takes no input while it works. */
internal fun sendNowWaitText(agentName: String) =
    "$agentName can't take a message while it works, so this one stays queued and goes when it is ready."

private val CODEX_WORKING_ROW = Regex("""^[•◦] Working \(([0-9]+h )?([0-9]+m )?[0-9]+s • esc to interrupt\)(?: · [1-9][0-9]* background terminals? running(.*))?$""")

private fun workingClock(row: String): Boolean {
    val hint = CODEX_WORKING_ROW.matchEntire(row)?.groupValues?.get(3) ?: return false
    val full = " · /ps to view · /stop to close"
    return hint.isEmpty() || hint == full || hint == " · /ps to view" ||
        (hint.endsWith("…") && full.startsWith(hint.dropLast(1)))
}

/** Compare everything except the verified Codex working clock and its spinner. */
internal fun codexSteeringGuard(raw: String): String? {
    if ('\u0000' in raw || !codexSteeringReady(raw)) return null
    val rows = cardRows(raw)
    val at = rows.indexOfLast { workingClock(stripAnsi(it).trimEnd()) }
    if (at < 0) return null
    val payload = rows.mapIndexed { i, row -> if (i == at) "<codex-working>" + stripAnsi(row).trimEnd().substringAfter("interrupt)") else row }
        .joinToString("\n", postfix = "\n")
    return "c:${rows.lastIndex - at}:${sha256Hex(payload.toByteArray(Charsets.UTF_8))}"
}

/** Installed Codex 0.172.0 uses Enter to steer and Tab to queue during this working composer view. */
internal fun codexSteeringReady(screen: String): Boolean {
    val raw = screen.trimEnd().lines().takeLast(12)
    val rows = raw.map { stripAnsi(it).trimEnd() }
    val input = rows.indexOfLast { it.startsWith("›") }
    if (input < 1) return false
    val below = rows.getOrNull(input + 1) ?: return false
    // Codex 0.179 draws matching rules around the prompt and may show a tip under the clock.
    val ruled = below.length >= 20 && below.all { it == '─' } && rows[input - 1] == below
    if (!ruled && below.isNotBlank()) return false
    val above = rows.take(if (ruled) input - 1 else input).filter { it.isNotBlank() }
    val clock = if (ruled && above.lastOrNull()?.startsWith("  └ Tip: ") == true)
        above.getOrNull(above.lastIndex - 1) else above.lastOrNull()
    if (clock == null || !workingClock(clock)) return false
    val footer = rows.drop(input + 2).filter { it.isNotBlank() }
    if (footer.size !in 1..3 || footer.any { !it.startsWith("  ") } ||
        !footer.last().trimStart().startsWith("← for agents")) return false
    val prompt = rows[input].removePrefix("›").trimStart()
    return isComposerHint("codex", prompt) && isPlaceholderText(raw[input], prompt, "codex")
}

internal fun codexSteeringText(text: String): Boolean =
    text.isNotBlank() && text.trimStart().first() !in "/!$" &&
        text.none { it.isISOControl() } && LongText.plan(text) is LongText.Plan.Single

internal fun nativeQueuedSendAvailable(agent: String?, status: Status, screen: String,
                                       codexSteeringProven: Boolean = agent == "codex" && codexSteeringReady(screen)): Boolean =
    sendNowRoute(agent, status, screen, codexSteeringProven) != SendNowRoute.WAIT_FOR_IDLE ||
        backgroundSupport(agent, "") == null

/**
 * 2.2.32: the agents whose Enter hands a message to the turn that is running. Codex, pi, Oh My Pi, Copilot, Kiro, Vibe,
 * Muse Code and Freehand steer; OpenCode reads it at its next step; Hermes redirects the turn, or does what its own
 * busy input mode says; Claude Code queues it and then takes its send-now key ([ClaudeOffer.QueuedOnly]).
 * Not Grok: Enter waits for the turn to end there, and its send-now key cancels the turn. Not Antigravity, Junie or an agent
 * the app does not know: no steer path is proven. Their messages wait in the app's queue.
 */
private val STEERS_ON_ENTER = setOf("claude", "codex", "pi", "omp", "copilot", "kiro", "vibe", "muse", "freehand", "hermes")

internal fun steersWhileWorking(agent: String?): Boolean = agent?.lowercase() in STEERS_ON_ENTER || isOpenCode(agent)

/** 2.2.32: ordinary text. A slash or shell command, or a Codex "$" skill, is refused or misread mid-turn, so it waits. */
internal fun steerableText(agent: String?, text: String): Boolean = text.trimStart().let {
    !it.startsWith("!") && !isSlashCommand(it) && !(agent == "codex" && it.startsWith("$"))
}
