package com.billmongan.herdrdroid.herdr

/**
 * 2.2.15 (the user, 2026-12-04: "Make sure 2.2.15 handles all agent updates robustly by asking the user and executing the
 * update and restarting when approved"). Each harness's own update offer, what its update prints while it runs and
 * when it ends, and the documented launch that resumes the pane's own session afterwards.
 *
 * Nothing here sends anything. [AgentUpdates.offer] reads an offer from a card or a screen, [AgentUpdates.outcome]
 * reads how an update that was approved on a card is going, and [UpdateRun.step] moves one followed update on from
 * one screen read to the next. The view model sends the harness's own update choice (the card's ordinary guarded
 * answer), and the restart only through [Herdr.submitUpdateRestart], which checks the pane again on the computer.
 */
internal object AgentUpdates {
    /**
     * One harness's update. [approve] is the label of the harness's own "update now" choice on its card;
     * [start], [success] and [failure] are rows the update itself prints; [exitsToShell] is true when the harness
     * quits and runs its updater in the pane's shell (Codex), so the pane ends at a shell prompt either way.
     */
    data class Spec(
        val harness: String,
        /** The kind `herdr agent start --kind` takes, or null when herdr cannot start this harness (Vibe). */
        val herdrKind: String?,
        val executable: String,
        /** Arguments that resume the most recent session in the pane's folder. */
        val resumeLast: List<String>,
        /** Arguments that resume one session by its id, when the harness prints that id as it quits. */
        val resumeById: ((String) -> List<String>)? = null,
        /** The row the harness prints as it quits that carries the session id (group 1). */
        val resumeHint: Regex? = null,
        val approve: Regex,
        val start: Regex? = null,
        val success: List<Regex> = emptyList(),
        val failure: List<Regex> = emptyList(),
        val exitsToShell: Boolean = true,
        /**
         * True when the harness prints no reliable result line: back at the shell counts as done (Vibe exits after its
         * upgrade; Claude Code and Grok install in the background and only need the restart). A failed update simply
         * offers itself again after the restart, where it is a new card and a new approval.
         */
        val quietSuccess: Boolean = false,
        /** The harness's own quit command, typed only into its empty, idle input box (a restart-to-apply notice). */
        val quitCommand: String? = null,
    ) {
        /** The documented launch that resumes [sessionId], or the most recent session when it is null. */
        fun resumeArgs(sessionId: String?): List<String> =
            sessionId?.takeIf { SESSION_ID.matches(it) }?.let { id -> resumeById?.invoke(id) } ?: resumeLast

        /** The launch as the shell would read it, for the card ("codex resume 0199..."). */
        fun resumeCommand(sessionId: String?): String = (listOf(executable) + resumeArgs(sessionId)).joinToString(" ")
    }

    /** A session id the app types after a resume command: letters, digits and dashes only, never an option. */
    internal val SESSION_ID = Regex("""^[0-9A-Za-z][0-9A-Za-z-]{7,63}$""")

    /** A failure line any updater prints: a status, an exit code, "failed", npm's ERR!. */
    private val GENERIC_FAILURE = listOf(
        Regex("""(?i)^error:.*\bfailed\b.*$"""),
        Regex("""(?i)^.*\bfailed with (?:status|exit (?:code|status))\b.*$"""),
        Regex("""^npm (?:ERR!|error)\b.*$"""),
        Regex("""(?i)^.*\bupdate failed\b.*$"""),
    )

    val specs: Map<String, Spec> = listOf(
        // codex-cli 0.172: "Update now" quits the TUI; the CLI prints its exit summary ("To continue this session,
        // run codex resume <id>"), then "Updating Codex via `<cmd>`...", runs it, and prints either "🎉 Update ran
        // successfully! Please restart Codex." or "Error: `<cmd>` failed with status <status>", back at the shell.
        Spec(
            "codex", "codex", "codex",
            resumeLast = listOf("resume", "--last"),
            resumeById = { listOf("resume", it) },
            resumeHint = Regex("""^To continue this session, run codex resume ([0-9A-Za-z-]+)\.?$"""),
            approve = Regex("""^Update now\b.*"""),
            // Its first row only: a long command takes more than one (0.180).
            start = Regex("""^Updating Codex via `.*$"""),
            success = listOf(Regex("""^(?:🎉\s*)?Update ran successfully!.*$""")),
            failure = listOf(Regex("""^Error: `.+` failed with status .+$""")),
        ),
        // Mistral Vibe 3.1.5: the release dialog shows at launch; "Update now" runs `uv tool upgrade mistral-vibe` (brew as
        // a fallback) and exits (its shipped SKILL.md). Its own result text was not found, so the shell prompt decides.
        Spec(
            "vibe", null, "vibe",
            resumeLast = listOf("--continue"),
            approve = Regex("""^Update now$"""),
            quietSuccess = true,
        ),
        // Claude Code 2.1.337: the update installs in the background; its status row then says "Update installed ·
        // restart to apply". /exit quits; `claude --resume <id>` (or --continue) brings the same session back.
        Spec(
            "claude", "claude", "claude",
            resumeLast = listOf("--continue"),
            resumeById = { listOf("--resume", it) },
            approve = Regex("""^$"""),
            quietSuccess = true,
            quitCommand = "/exit",
        ),
        // Grok 1.0.100: "Update available: v<X>. Restart to apply." after a background install; /quit quits.
        Spec(
            "grok", "grok", "grok",
            resumeLast = listOf("--continue"),
            approve = Regex("""^$"""),
            quietSuccess = true,
            quitCommand = "/quit",
        ),
        // Junie 26.12.1: no update offer is known, but a restart resumes by the session id herdr
        // reports in tokens.bill_session, through the host launcher (`junie --resume`).
        Spec(
            "junie", null, "junie",
            resumeLast = listOf("--resume"),
            resumeById = { listOf("--resume", "--session-id=$it") },
            approve = Regex("""^$"""),
            quietSuccess = true,
        ),
    ).associateBy { it.harness }

    fun spec(agent: String?): Spec? = specs[ruleAgent(agent)]

    /** The harnesses whose update the app follows and restarts after: one with an approving choice
     *  (Codex, Vibe) or a restart-to-apply notice (Claude, Grok). Junie has only a restart-only spec
     *  (no offer and no notice), so it is not followed. */
    val followed: Set<String> get() = specs.filter { it.value.approve.pattern != "^$" || it.value.quitCommand != null }.keys

    /** An offer as the update card shows it: who, from which version to which, and the approving choice. */
    data class Offer(val harness: String, val from: String?, val to: String?, val approve: Choice)

    private val VERSION_STEP = Regex("""(\d+(?:\.\d+){1,3}(?:-[0-9A-Za-z.]+)?)\s+(?:→|to)\s+(\d+(?:\.\d+){1,3}(?:-[0-9A-Za-z.]+)?)""")

    /** The offer a parsed card is, or null: an update card of a followed harness with its own approving choice. */
    fun offer(agent: String?, prompt: Prompt?): Offer? {
        if (prompt == null || !prompt.updateAvailable || prompt.terminalReview) return null
        val spec = spec(agent) ?: return null
        val approve = prompt.choices.singleOrNull { spec.approve.matches(it.label) } ?: return null
        val versions = VERSION_STEP.find(prompt.question)
        return Offer(spec.harness, versions?.groupValues?.get(1), versions?.groupValues?.get(2), approve)
    }

    /** Whether [choice] on [prompt] approves [agent]'s update (the one choice that starts a followed update). */
    fun isApproval(agent: String?, prompt: Prompt, choice: Choice): Boolean = offer(agent, prompt)?.approve?.let {
        it.keys == choice.keys && it.label == choice.label
    } == true

    /**
     * An update notice in a harness's own status rows (no dialog to answer). [restartToApply] notices are answered by
     * the harness's quit command and the resume launch; the others name the harness's own update command, which the
     * app does not type (it runs in a shell): their card offers Open Terminal.
     */
    data class Notice(val harness: String, val row: String, val to: String?, val restartToApply: Boolean, val shellCommand: String?)

    private class NoticeRule(val harness: String, val pattern: Regex, val restartToApply: Boolean, val shellCommand: String?)

    private val NOTICES = listOf(
        // Claude Code 2.1.337 status row (binary string).
        NoticeRule("claude", Regex("""Update installed · restart to apply"""), true, "claude update"),
        // Grok 1.0.100 (binary string).
        NoticeRule("grok", Regex("""Update available: v(\d+(?:\.\d+){1,3}(?:-[0-9A-Za-z.]+)?)\. Restart to apply\."""), true, "grok update"),
        // Oh My Pi 19.3.0 and pi 1.7.0 banners (bundled strings).
        NoticeRule("omp", Regex("""New version v?(\d+(?:\.\d+){1,3}(?:-[0-9A-Za-z.]+)?) is available\. Run: .+"""), false, "omp update"),
        NoticeRule("pi", Regex("""New version v?(\d+(?:\.\d+){1,3}(?:-[0-9A-Za-z.]+)?) is available\. Run `pi update`"""), false, "pi update"),
        // Hermes 0.23.3 banner (hermes_cli/banner.py).
        NoticeRule("hermes", Regex("""^⚠ (?:update available|\d+ commits? behind)\b.*"""), false, "hermes update"),
    )

    /** Only the bottom rows count: a notice is part of the harness's status area, never a line in its transcript. */
    private const val NOTICE_ROWS = 8

    /** The update notice [agent]'s screen shows now, or null. */
    fun notice(agent: String?, screen: String): Notice? {
        val harness = ruleAgent(agent) ?: return null
        val rules = NOTICES.filter { it.harness == harness }.ifEmpty { return null }
        val bottom = rows(screen).filter { it.isNotBlank() }.takeLast(NOTICE_ROWS).map { it.trim().trim('│', '┃', '|').trim() }
        for (row in bottom.asReversed()) for (rule in rules) {
            val m = rule.pattern.find(row) ?: continue
            return Notice(harness, row, m.groupValues.getOrNull(1)?.takeIf { it.isNotEmpty() }, rule.restartToApply, rule.shellCommand)
        }
        return null
    }

    /** How an approved update is going, from one screen read. */
    sealed interface Outcome {
        /** Still running, or nothing to read yet. */
        object Pending : Outcome
        /** The update's own success line; [atShell] once the pane is back at its shell prompt. */
        data class Succeeded(val lines: List<String>, val atShell: Boolean, val sessionId: String?) : Outcome
        /** The update's own failure lines (or the last rows, when it quit with neither a success nor a failure line). */
        data class Failed(val lines: List<String>, val atShell: Boolean, val sessionId: String?) : Outcome
    }

    /** A shell prompt row: "user@host:~/dir$", "%", "#" at its end, or a bare "$". Never an agent's composer glyph. */
    private val SHELL_PROMPT_ROW = Regex("""^(?:\S.{0,240}[$%#]|[$%#])$""")

    private fun rows(screen: String): List<String> =
        stripAnsi(screen).replace(' ', ' ').lines().map { it.trimEnd() }.dropLastWhile { it.isBlank() }

    /** The screen ends at a shell prompt with nothing typed after it. */
    fun atShellPrompt(screen: String): Boolean = rows(screen).lastOrNull()?.trim()?.let { SHELL_PROMPT_ROW.matches(it) } == true

    /** The session id the harness printed as it quit, newest first, or null. */
    fun sessionIdOn(spec: Spec, screen: String): String? = spec.resumeHint?.let { hint ->
        rows(screen).asReversed().firstNotNullOfOrNull { hint.matchEntire(it.trim())?.groupValues?.get(1) }
    }?.takeIf { SESSION_ID.matches(it) }

    /** At most this many rows of an update's output go on the card. */
    const val MAX_LINES = 12

    /**
     * How [spec]'s update is going on [screen]. Only rows after the newest [Spec.start] row count (a failure
     * scrolled up from an earlier try never decides a later one); a harness that prints no start row is read
     * from its last [MAX_LINES] * 3 rows.
     */
    fun outcome(spec: Spec, screen: String): Outcome {
        val all = rows(screen)
        if (all.isEmpty()) return Outcome.Pending
        val startAt = spec.start?.let { s -> all.indexOfLast { s.matches(it.trim()) } } ?: -1
        if (spec.start != null && startAt < 0 && spec.exitsToShell) {
            // Its start can have scrolled away: then only a success line right above the prompt is this update's.
            val end = tail(all, all.size)
            if (atShellPrompt(screen) && end.takeLast(2).any { r -> spec.success.any { it.matches(r) } })
                return Outcome.Succeeded(end, true, sessionIdOn(spec, screen))
            // Quit to the shell without even starting the updater: a failure, with what it printed last.
            return if (atShellPrompt(screen)) Outcome.Failed(end, true, sessionIdOn(spec, screen)) else Outcome.Pending
        }
        val from = if (startAt >= 0) startAt else maxOf(0, all.size - MAX_LINES * 3)
        val region = all.subList(from, all.size).map { it.trim() }
        val shell = atShellPrompt(screen)
        val session = sessionIdOn(spec, screen)
        val failAt = region.indexOfLast { r -> spec.failure.any { it.matches(r) } || GENERIC_FAILURE.any { it.matches(r) } }
        val okAt = region.indexOfLast { r -> spec.success.any { it.matches(r) } }
        val lines = region.dropLastWhile { shell && SHELL_PROMPT_ROW.matches(it) }.filter { it.isNotBlank() }
        // No result text to show: the rows above the prompt are the harness's own transcript, not update output.
        if (spec.quietSuccess) return if (shell) Outcome.Succeeded(emptyList(), true, session) else Outcome.Pending
        return when {
            failAt >= 0 && failAt > okAt -> Outcome.Failed(lines.takeLast(MAX_LINES), shell, session)
            okAt >= 0 -> Outcome.Succeeded(lines.takeLast(MAX_LINES), shell, session)
            // Back at the shell with neither line: the update did not say it worked, so it did not.
            shell && spec.exitsToShell -> Outcome.Failed(lines.takeLast(MAX_LINES), true, session)
            else -> Outcome.Pending
        }
    }

    private fun tail(all: List<String>, n: Int) = all.takeLast(n).map { it.trim() }
        .dropLastWhile { SHELL_PROMPT_ROW.matches(it) }.filter { it.isNotBlank() }.takeLast(MAX_LINES)
}

/** Where a followed update is. */
internal enum class UpdatePhase {
    /** The update choice went in; the update runs. */
    UPDATING,
    /** It finished well and the pane is at its shell prompt: the resume launch goes next. */
    NEEDS_RESTART,
    /** The resume launch went; waiting for the agent to be ready. */
    RESTARTING,
    /** The agent is back in the pane, ready for input. */
    BACK,
    /** The update failed: its lines, with Retry and Open Terminal. */
    FAILED,
    /** No result within [UpdateRun.UPDATE_TIMEOUT_MS]: never a silent wait. */
    STALLED,
    /** The resume launch failed or the agent did not come back within [UpdateRun.RESTART_TIMEOUT_MS]. */
    RESTART_FAILED,
}

/**
 * One approved update, followed from the approval to the agent being back. Bound to the pane and its terminal: a
 * read of another terminal (the pane was closed and reused) ends the follow with a failure instead of acting on it.
 */
internal data class UpdateRun(
    val server: String,
    val paneId: String,
    val terminalId: String?,
    val harness: String,
    val agentName: String,
    val from: String?,
    val to: String?,
    val phase: UpdatePhase,
    val startedAt: Long,
    val phaseAt: Long,
    /** The update's own output (success or failure lines), or the last rows when nothing else was seen. */
    val lines: List<String> = emptyList(),
    /** The session id the harness printed as it quit, for the resume launch. */
    val sessionId: String? = null,
    /** What the card says about this phase. */
    val note: String? = null,
    /** How many times Retry was tapped. */
    val attempt: Int = 1,
) {
    val spec: AgentUpdates.Spec get() = checkNotNull(AgentUpdates.spec(harness))
    val restartCommand: String get() = spec.resumeCommand(sessionId)
    val finished: Boolean get() = phase == UpdatePhase.BACK
    val needsYou: Boolean get() = phase == UpdatePhase.FAILED || phase == UpdatePhase.STALLED || phase == UpdatePhase.RESTART_FAILED

    private fun to(phase: UpdatePhase, now: Long, note: String?, lines: List<String> = this.lines, sessionId: String? = this.sessionId) =
        copy(phase = phase, phaseAt = now, note = note, lines = lines, sessionId = sessionId)

    /**
     * The next state from one read of the pane: [screen] (its visible rows), herdr's [agent] and [status] for it,
     * and the [terminal] it reports. A read of another terminal fails the follow; nothing else is inferred from it.
     */
    fun step(screen: String, agent: String?, status: Status, terminal: String?, now: Long): UpdateRun {
        if (terminalId != null && terminal != null && terminal != terminalId)
            return if (phase == UpdatePhase.BACK) this else to(UpdatePhase.FAILED, now, "The pane now shows another terminal. Nothing more was sent.")
        return when (phase) {
            UpdatePhase.UPDATING -> when (val o = AgentUpdates.outcome(spec, screen)) {
                is AgentUpdates.Outcome.Failed -> to(UpdatePhase.FAILED, now,
                    if (o.lines.isEmpty()) "$agentName quit without saying whether the update worked." else "The update failed.",
                    o.lines, o.sessionId ?: sessionId)
                // herdr may still name the agent for a moment after it quit: the shell prompt on screen decides, and
                // the restart itself is refused by herdr unless the pane is at its interactive shell prompt.
                is AgentUpdates.Outcome.Succeeded -> if (o.atShell && status != Status.WORKING)
                    to(UpdatePhase.NEEDS_RESTART, now, "Updated. Restarting $agentName on its session.", o.lines, o.sessionId ?: sessionId)
                else copy(lines = o.lines, note = "Updated. Waiting for the shell prompt to restart $agentName.")
                AgentUpdates.Outcome.Pending -> when {
                    spec.quitCommand != null && now - startedAt > RESTART_TIMEOUT_MS ->
                        to(UpdatePhase.STALLED, now, "$agentName did not quit within ${RESTART_TIMEOUT_MS / 1000} seconds.", lastRows(screen))
                    now - startedAt > UPDATE_TIMEOUT_MS ->
                        to(UpdatePhase.STALLED, now, "No result from the update after ${UPDATE_TIMEOUT_MS / 60_000} minutes.", lastRows(screen))
                    else -> this
                }
            }
            UpdatePhase.RESTARTING -> when {
                ruleAgent(agent) == harness && status != Status.WORKING && status != Status.UNKNOWN && !AgentUpdates.atShellPrompt(screen) ->
                    to(UpdatePhase.BACK, now, "$agentName is back on its session.")
                now - phaseAt > RESTART_TIMEOUT_MS ->
                    to(UpdatePhase.RESTART_FAILED, now, "$agentName did not come back within ${RESTART_TIMEOUT_MS / 1000} seconds.", lastRows(screen))
                else -> this
            }
            else -> this
        }
    }

    /** The resume launch went (or herdr said the agent started); the next reads look for the agent. */
    fun restarting(now: Long) = to(UpdatePhase.RESTARTING, now, "Restarting $agentName with ${restartCommand}.")

    /** The resume launch was refused or failed: [why], with the last rows. */
    fun restartFailed(now: Long, why: String, screen: String) = to(UpdatePhase.RESTART_FAILED, now, why, lastRows(screen))

    /**
     * Retry after a failure: the pane must be at its shell prompt, where the resume launch brings the agent back
     * and the agent offers its update again (a new card, a new approval). Returns null when Retry cannot go.
     */
    fun retry(screen: String, now: Long): UpdateRun? {
        if (!needsYou || !AgentUpdates.atShellPrompt(screen)) return null
        return copy(phase = UpdatePhase.NEEDS_RESTART, phaseAt = now, attempt = attempt + 1,
            note = "Restarting $agentName so it can offer the update again.",
            sessionId = AgentUpdates.sessionIdOn(spec, screen) ?: sessionId)
    }

    private fun lastRows(screen: String): List<String> = stripAnsi(screen).lines().map { it.trim() }
        .dropLastWhile { it.isBlank() }.filter { it.isNotBlank() }.takeLast(AgentUpdates.MAX_LINES)

    companion object {
        const val UPDATE_TIMEOUT_MS = 10 * 60_000L
        const val RESTART_TIMEOUT_MS = 120_000L

        fun start(server: String, pane: Pane, offer: AgentUpdates.Offer, now: Long) = UpdateRun(
            server, pane.id, pane.terminalId, offer.harness, pane.agentName, offer.from, offer.to,
            UpdatePhase.UPDATING, now, now,
            sessionId = pane.sessionId?.takeIf { AgentUpdates.SESSION_ID.matches(it) },
            note = "Updating ${pane.agentName}" + (offer.to?.let { " to $it" } ?: "") + ".",
        )

        /** A restart-to-apply notice: the quit command went; the restart follows at the shell prompt. */
        fun startRestart(server: String, pane: Pane, notice: AgentUpdates.Notice, now: Long) = UpdateRun(
            server, pane.id, pane.terminalId, notice.harness, pane.agentName, null, notice.to,
            UpdatePhase.UPDATING, now, now,
            sessionId = pane.sessionId?.takeIf { AgentUpdates.SESSION_ID.matches(it) },
            note = "Quitting ${pane.agentName} to apply its update.",
        )
    }
}
