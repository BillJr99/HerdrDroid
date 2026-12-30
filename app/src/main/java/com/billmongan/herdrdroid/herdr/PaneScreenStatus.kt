package com.billmongan.herdrdroid.herdr

/**
 * The herdr states [Herdr.waitForChange] waits for on [p]: every state but the one herdr reports.
 * herdr's own status (2.1.2): waiting until "done" on a pane herdr already calls done, but the app
 * shows as needing you, would end at once and poll without a pause.
 */
internal fun waitUntilStates(p: Pane, herdrStatus: Status? = null): List<String> {
    val names = mapOf(Status.IDLE to "idle", Status.WORKING to "working", Status.NEEDS_YOU to "blocked", Status.DONE to "done")
    // 2.1.4: herdr's own last status when it is known ([Herdr.herdrStates]). A Claude pane promoted to
    // needs you, or a pane shown working for its background shells, would otherwise wait for the very
    // state herdr already reports, and the wait would end at once, round after round.
    return names.filterKeys { it != (herdrStatus ?: p.screenNeedsYouFrom ?: p.status) }.values.toList()
}

/** Splits a [Herdr.waitForWake] output into the pane that woke it, or null (2.1.4). */
internal fun parseWake(out: String): Herdr.Wake? {
    val line = out.lines().firstOrNull { it.startsWith("@@chg ") || it.startsWith("@@scr ") } ?: return null
    return Herdr.Wake(line.substring(6).trim(), line.startsWith("@@scr "))
}

// GNU grep needs a whole record (-z) for multiline footers and explicit Unicode properties.
// Probe the actual tools on this host. A Mac with BSD grep can use Perl instead.
internal const val SCREEN_GREP = "matcher=(env LC_ALL=C grep -Pz --); prefix='(*UTF)(*UCP)'"
internal const val SCREEN_PERL = "matcher=(perl -CSA -0777 -e 'my \$re=shift; exit(<STDIN> =~ /\$re/ ? 0 : 1)'); prefix=''"

internal fun screenMatchCommand(regex: String): String =
    "\"\${matcher[@]}\" \"\$prefix\"" + shq(regex.replace("\\d", "\\p{Nd}")) + " >/dev/null"

private val probe = screenMatchCommand("""(?im)^↑\s+\d (?:ok)$""") + " <<< 'first\n↑\u00a0١ OK'"
internal val SCREEN_MATCHER = "{ $SCREEN_GREP; $probe || { $SCREEN_PERL; $probe; }; } 2>/dev/null"

/**
 * The footer a Claude or OpenCode dialog shows, for herdr's `pane wait-output` (Rust regex syntax),
 * or null for other agents (2.1.4). Loose on purpose: a match only reads the list again, where
 * [claudeNeedsYouReason] and [openCodeNeedsYouReason] decide, and a match that shows nothing is
 * left alone for a while ([StatusPush]).
 */
internal fun screenWakeRegex(agent: String?): String? = when {
    agent == "claude" -> """(?im)Enter to select.*(?:navigate|Esc to cancel)|↑/↓ to navigate|Tab/Arrow keys to navigate|Enter to confirm · Esc to cancel|\d{1,3} awaiting input\s*$"""
    agent == "codex" -> """(?im)enter to submit (?:answer|all)|Press enter to confirm or esc to (?:cancel|go back)|^\s*shift\+← to answer\s*$|^\s*enter\s+submit\s+\^]\s+skip\s+shift\+→"""
    isOpenCode(agent) -> """(?m)(?:⇆|←→)\s+select\s+enter\s+confirm|enter\s+(?:submit|confirm|toggle)\s+esc\s+dismiss|Permission required|^\s*┃\s+Questions\s*$"""
    // 2.2.7: Hermes's approval, confirm and clarify hints, drawn only while that prompt is open.
    agent == "hermes" -> """(?m)^\s*(?:(?:type [0-9/]+, or )?↑/↓ to select, Enter to (?:confirm|lock)|type your answer and press Enter(?:[ \t]+\(\d+s\))?[ \t]*$)"""
    // 2.2.15: Vibe's permission and question dialogs (herdr reports Vibe done or idle under them).
    agent == "vibe" -> """(?m)↑↓(?:/jk)? navigate\s+Enter select"""
    else -> extraScreenWakeRegex(agent)
}

/**
 * The panes whose screens a [Herdr.waitForWake] watches (2.1.4): the ones [screenAskable] reads,
 * by herdr's own status in [herdrStates], that the app doesn't already show as needing you.
 */
internal fun screenWatchPanes(list: List<Pane>, herdrStates: Map<String, Status>): List<Pane> =
    screenAskable(list.map { p -> herdrStates[p.id]?.let { p.copy(status = it) } ?: p })
        .filter { s -> list.firstOrNull { it.id == s.id }?.status != Status.NEEDS_YOU }

/**
 * The panes whose screen [Herdr.panes] reads for a dialog herdr didn't report: Claude panes not
 * already waiting, and OpenCode panes herdr calls done or idle (2.1.2).
 */
/** 2.2.13: the agents whose own update prompt the pane list marks ("Update waiting"). */
internal val UPDATE_AGENTS = setOf("codex", "vibe")

/** 2.2.13: Codex and Vibe panes herdr already calls blocked: read only to tell an update prompt from other asks. */
internal fun updateReadable(list: List<Pane>): List<Pane> =
    list.filter { it.agent in UPDATE_AGENTS && !it.isProbe && it.status == Status.NEEDS_YOU }

internal fun screenAskable(list: List<Pane>): List<Pane> = list.filter {
    (it.agent == "claude" && it.status != Status.NEEDS_YOU) ||
        (it.agent == "codex" && !it.isProbe && it.status != Status.NEEDS_YOU) ||
        (isOpenCode(it.agent) && it.status in setOf(Status.DONE, Status.IDLE)) ||
        // 2.2.17 review M1: any agent's pane, not only those with a wake regex. A pane without a
        // wake regex is still read, so its screen can promote it; the wake regex only decides when
        // the watcher is woken to read.
        (!it.isProbe && !it.agent.isNullOrBlank() && !isOpenCode(it.agent) && (it.scrollOffset ?: 0) == 0 &&
            it.status in setOf(Status.DONE, Status.IDLE, Status.WORKING)) ||
        (it.agent == "vibe" && !it.isProbe && it.status != Status.NEEDS_YOU) ||
        // Freehand 0.1.5: herdr reports unknown, so its screen decides working, idle or a picker.
        (it.agent.equals("freehand", true) && !it.isProbe && it.status != Status.NEEDS_YOU) ||
        // Junie 26.12.1: herdr reports working/idle, but its approval dialog is invisible to the
        // hooks, so the screen is read for a dialog and for a pane herdr calls unknown.
        (it.agent.equals("junie", true) && !it.isProbe && it.status != Status.NEEDS_YOU) ||
        // 2.2.7: herdr can call Hermes done or idle through a whole turn and through an approval.
        (it.agent == "hermes" && it.status != Status.NEEDS_YOU) ||
        // 2.2.15: the Hermes Telegram pane has no agent herdr knows; its prompt blocks are read from its screen.
        (!it.isProbe && (it.scrollOffset ?: 0) == 0 && it.sendStatus != Status.NEEDS_YOU && HermesTelegramScreen.identified(it))
}

/**
 * [list] with each [screenAskable] pane whose screen tail in [tails] shows it needs you marked
 * NEEDS_YOU. A Claude pane is promoted as before; an OpenCode pane only for display and alerts,
 * keeping herdr's status in [Pane.screenNeedsYouFrom] for the send route (2.1.2).
 */
internal fun markScreenNeedsYou(list: List<Pane>, tails: Map<String, String>): List<Pane> {
    val askable = screenAskable(list).map { it.id }.toSet()
    return list.map { p ->
        // 2.2.0: herdr's "blocked" on OpenCode with its normal input box on screen and no dialog
        // (after an error, or after /new) is not a question: shown idle, sends unchanged.
        if (isOpenCode(p.agent) && p.status == Status.NEEDS_YOU) {
            val t = tails[p.id]
            if (t != null && openCodeStaleBlocked(t)) {
                com.billmongan.herdrdroid.diag.DiagLog.log("prompt", "${p.id}: herdr says blocked, but OpenCode shows its input box and no dialog; showing it as idle, sends unchanged")
                return@map p.copy(openCodeStaleBlock = true)
            }
            return@map p
        }
        // 2.2.13: herdr already calls it blocked: only the update mark is read from its screen.
        if (p.status == Status.NEEDS_YOU && p.agent in UPDATE_AGENTS && !p.isProbe) {
            val t = tails[p.id] ?: return@map p
            val update = (if (p.agent == "codex") codexNeedsYouReason(t) else vibeNeedsYouReason(t)) == UPDATE_PROMPT_OPEN
            return@map if (update) p.copy(updatePrompt = true) else p
        }
        // 2.3.6: herdr can keep "blocked" after an answer given elsewhere: only what is shown changes, sends do not.
        if (p.status == Status.NEEDS_YOU && (p.scrollOffset ?: 0) == 0 && p.agent.equals("omp", true)) {
            tails[p.id]?.let(::ompWentOn)?.let {
                com.billmongan.herdrdroid.diag.DiagLog.log("prompt", "${p.id}: herdr says blocked, but omp's own status line says $it; sends unchanged")
                return@map p.copy(goneOn = it)
            }
        }
        if (p.status == Status.NEEDS_YOU && p.agent.equals("muse", true) && !p.isProbe && (p.scrollOffset ?: 0) == 0) {
            return@map p.copy(goneOn = tails[p.id]?.let(::museWentOn))
        }
        val tail = tails[p.id]?.takeIf { p.id in askable }
        if (p.agent.equals("freehand", true)) {
            val t = tail ?: return@map p
            val picker = detectFreehandPicker(stripAnsi(t))
            val sharedWhy = if (picker == null) screenChoicePromptReason(t, p.agent) else null
            return@map when {
                picker != null || sharedWhy != null -> p.copy(status = Status.NEEDS_YOU, screenNeedsYouFrom = p.status)
                composerFooterSaysWorking(t, p.agent) -> p.copy(status = Status.WORKING)
                p.status == Status.UNKNOWN -> p.copy(status = Status.IDLE)
                else -> p
            }
        }
        if (p.agent.equals("junie", true)) {
            val t = tail ?: return@map p
            val junieDialog = detectJunieDialog(stripAnsi(t)) != null
            val sharedWhy = if (!junieDialog) screenChoicePromptReason(t, p.agent) else null
            if (junieDialog || sharedWhy != null) {
                // A dialog is a live read: clear the stuck-working miss count here too, not only
                // inside junieStuckWorking (which this branch returns before reaching).
                junieNoteDialog(p.id)
                com.billmongan.herdrdroid.diag.DiagLog.log("prompt", "${p.id}: Junie shows ${sharedWhy ?: "a permission or trust dialog"} while herdr says ${p.status.name.lowercase()}; showing it as needs you")
                return@map p.copy(status = Status.NEEDS_YOU, screenNeedsYouFrom = p.status)
            }
            // Herdr status is primary; the screen decides only when herdr does not know the pane, and
            // when a cancelled or chat-type turn leaves herdr at working with no Junie working row.
            if (p.status == Status.UNKNOWN) {
                return@map p.copy(status = if (junieWorking(t)) Status.WORKING else Status.IDLE)
            }
            if (p.status == Status.WORKING && junieStuckWorking(p, t)) {
                return@map p.copy(status = Status.IDLE)
            }
            return@map p
        }
        if (p.agent == "hermes") return@map if (tail == null) p else markHermesScreen(p, tail)
        if (p.agent.isNullOrBlank() && HermesTelegramScreen.identified(p)) {
            // 2.2.18: a live block with a read-only note (Telegram only, no generation, no real terminal) is
            // still a prompt waiting on the user, so it marks the pane too, not only one with buttons.
            if (tail.isNullOrBlank()) return@map p
            val prompt = HermesTelegramPrompt.detect(tail)
            if (prompt != null) return@map p.copy(status = Status.NEEDS_YOU, screenNeedsYouFrom = p.sendStatus,
                telegramHeading = prompt.shownParts().heading)
            // Only undo our own promotion, never a blocked status from the server.
            return@map if (p.screenNeedsYouFrom == null) p else
                p.copy(status = p.sendStatus, screenNeedsYouFrom = null, telegramHeading = null)
        }
        val agentWhy = when {
            tail == null -> null
            p.agent == "claude" -> claudeNeedsYouReason(tail)
            p.agent == "codex" -> codexNeedsYouReason(tail)
            p.agent == "copilot" -> copilotNeedsYouReason(tail) ?: extraScreenNeedsYouReason(tail, p.agent)
            p.agent == "vibe" -> vibeNeedsYouReason(tail)
            isOpenCode(p.agent) -> openCodeNeedsYouReason(tail)
            p.agent == "pi" -> activePiQuestion(tail, null)?.let { "a tool approval is open" }
                ?: extraScreenNeedsYouReason(tail, p.agent)
            else -> extraScreenNeedsYouReason(tail, p.agent)
        }
        // 2.2.17 (hd2217): the shared rule, after every per-agent reason. Any askable pane whose screen
        // tail holds a real choice prompt (two or more choices, no fallback region, not a picker the
        // user opened) is shown as needs you whatever herdr says, preserving herdr's original status
        // for the send route.
        val sharedWhy = if (agentWhy == null) tail?.let { screenChoicePromptReason(it, p.agent) } else null
        val why = agentWhy ?: sharedWhy
        when {
            why == null -> p
            sharedWhy != null || isOpenCode(p.agent) || p.agent == "codex" || extraScreenAskable(p.agent) -> {
                com.billmongan.herdrdroid.diag.DiagLog.log("prompt", "${p.id}: $why while herdr says ${p.status.name.lowercase()}; showing it as needs you, sends unchanged")
                p.copy(status = Status.NEEDS_YOU, screenNeedsYouFrom = p.status, updatePrompt = why == UPDATE_PROMPT_OPEN)
            }
            else -> {
                com.billmongan.herdrdroid.diag.DiagLog.log("prompt", "${p.id}: $why while herdr says ${p.status.name.lowercase()}; treating it as needs you")
                p.copy(status = Status.NEEDS_YOU, updatePrompt = why == UPDATE_PROMPT_OPEN)
            }
        }
    }
}

/**
 * 2.2.7: a Hermes pane by its own composer ([hermesComposer]), re-read with every list read so
 * neither mark outlasts the screen that showed it. A prompt owning its input (an approval, a
 * confirm, a clarify question, a password) shows it as needing you for the list, the drawer and
 * the alert, with herdr's status kept for the send route as for OpenCode ([Pane.screenNeedsYouFrom]).
 * The live spinner on its composer's top rule, the "☤" state icon or the footer's "ctrl+c stop"
 * shows a running turn as working, so messages wait as they do for any working agent.
 */
internal fun markHermesScreen(p: Pane, tail: String): Pane {
    val composer = hermesComposer(tail)
    if (composer == null) {
        val plain = stripAnsi(tail)
        return if (hermesClassicClarify(plain) != null || hermesClarifyFrame(plain)?.card?.terminalReview == false)
            p.copy(status = Status.NEEDS_YOU, screenNeedsYouFrom = p.status) else p
    }
    return when {
        composer.waiting -> {
            com.billmongan.herdrdroid.diag.DiagLog.log("prompt", "${p.id}: Hermes shows a prompt (${composer.icon}) while herdr says ${p.status.name.lowercase()}; showing it as needs you, sends unchanged")
            p.copy(status = Status.NEEDS_YOU, screenNeedsYouFrom = p.status)
        }
        composer.busy && p.status != Status.WORKING -> {
            com.billmongan.herdrdroid.diag.DiagLog.log("prompt", "${p.id}: Hermes shows a running turn while herdr says ${p.status.name.lowercase()}; showing it as working")
            p.copy(status = Status.WORKING)
        }
        else -> p
    }
}

/**
 * Why an OpenCode pane herdr calls done or idle needs you, from the bottom of its screen, or null
 * (2.1.2): its permission dialog is open, as the chat card would read it (the same checks as
 * [detectPrompt]: no background drawer, no composer under it, no question dialog first).
 */
internal fun openCodeNeedsYouReason(tail: String): String? {
    val plain = openCodeGettingStartedColumn(stripAnsi(tail))
    if (openCodeBackgroundDrawer("opencode", plain) || openCodeComposerMode(plain.lines()) >= 0) return null
    // 2.1.2: OpenCode's own question dialog (the "question" tool) needs you as much as a permission.
    if (detectOpenCodeQuestion(plain, tail) != null || clippedOpenCodeForm(plain) != null ||
        clippedOpenCodeQuestion(plain) != null || hasOpenCodeClippedForm(plain)) return "a question dialog is open"
    return detectOpenCodePermission(tail, plain)?.let { "a permission dialog is open" }
}

/**
 * Whether an OpenCode screen herdr calls blocked shows nothing that waits for you (2.2.0): OpenCode's
 * normal input box with its model row and commands footer at the bottom, no background drawer, and
 * no question, permission or web-search dialog as the chat card would read it.
 */
internal fun openCodeStaleBlocked(tail: String): Boolean {
    val plain = stripAnsi(tail)
    if (openCodeBackgroundDrawer("opencode", plain) || openCodeComposerMode(plain.lines()) < 0) return false
    return detectOpenCodeQuestion(plain) == null && detectOpenCodePermission(tail, plain) == null &&
        detectPrompt(tail, blocked = false, agent = "opencode") == null
}
