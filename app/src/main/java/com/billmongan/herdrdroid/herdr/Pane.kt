package com.billmongan.herdrdroid.herdr

enum class Status { NEEDS_YOU, WORKING, DONE, IDLE, UNKNOWN }

data class Pane(
    val id: String,
    val tabId: String,
    val workspaceId: String,
    val agent: String?,
    val status: Status,
    val title: String,
    val cwd: String,
    /** herdr's own window has this pane in front, so someone may be typing in it at the computer. */
    val focused: Boolean = false,
    /** The label of the tab the pane is in ("claude", "opencode-2", …). */
    val tabLabel: String = "",
    /**
     * How many rows the pane is scrolled back from the bottom at the computer (herdr's
     * `scroll.offset_from_bottom`); 0 at the bottom, null when herdr doesn't say (1.3.1).
     */
    val scrollOffset: Int? = null,
    val sessionId: String? = null,
    val terminalId: String? = null,
    val backgroundBusy: Boolean = false,
    /**
     * What herdr itself said (done or idle) when the app marks an OpenCode pane as needing you
     * because its screen shows a permission dialog (2.1.2). herdr skips screen detection for
     * OpenCode, so [status] then says NEEDS_YOU for the drawer, the list and the alert only:
     * sends keep the route herdr's own status picks ([sendStatus]), and herdr waits use it too.
     */
    val screenNeedsYouFrom: Status? = null,
    /**
     * herdr calls this OpenCode pane blocked, but its screen shows OpenCode's normal input box and
     * no question or permission dialog (2.2.0): after a failed turn (llmproxy with no free model,
     * for one) herdr keeps the pane blocked until the next turn. [status] stays herdr's, so every
     * send keeps its guards; only the display shows the pane as idle ([com.billmongan.herdrdroid.AppViewModel.shownStatus]).
     */
    val openCodeStaleBlock: Boolean = false,
    /**
     * 2.3.6: what the agent's own status line says ([Status.WORKING] or [Status.IDLE]) while herdr still calls this pane
     * blocked, after its question was answered elsewhere ([ompWentOn]). [status] stays herdr's, so every send keeps its
     * guards; only the shown status, the count and the alert follow this.
     */
    val goneOn: Status? = null,
    val quotaReading: PaneQuotaReading? = null,
    /** 2.2.32: the server listed its holds with this pane, so no [quotaHold] means it has none. */
    val holdsRead: Boolean = false,
    /** 2.2.13: the pane's screen shows the agent's own update prompt (Codex, Vibe); shown as "Update waiting". */
    val updatePrompt: Boolean = false,
    /**
     * 2.2.17: herdr says working but the screen has not changed for 10 minutes ([StaleStatus]).
     * Display only: [status] stays herdr's own, so sends and waits use it unchanged.
     */
    val stale: Boolean = false,
    val quotaHold: PaneQuotaHold? = null,
    /** The server tab name when a pane nickname replaces it in the display. */
    val serverTabLabel: String? = null,
    /** 2.2.32: the session log file herdr names for agents it knows by a path (pi), not by an id. */
    val sessionLog: String? = null,
    /** 2.2.32: the sessions herdr named for this pane, oldest first; set only on the copy a chat read is made with. */
    val chain: List<String> = emptyList(),
    val stateChangeSeq: Long? = null,
    /** Display only. The Telegram parser supplies the kind and number, never message or command text. */
    val telegramHeading: String? = null,
) {
    /** The session herdr names for this pane: its id, or the one a pi or Oh My Pi log's file name ends in. */
    val namedSession: String? get() =
        sessionId ?: sessionLog?.substringAfterLast('/')?.removeSuffix(".jsonl")?.substringAfterLast('_', "")?.ifBlank { null }

    /** Disposable probes use a reserved tab label, independent of pane titles and agent output. */
    val isProbe: Boolean get() = tabLabel.startsWith("probe-")

    /** The status that picks how a message goes out: herdr's own, not the screen's (2.1.2). */
    val sendStatus: Status get() = screenNeedsYouFrom ?: status

    val agentName: String
        // 2.2.7: a named launch of OpenCode is OpenCode, with its name kept so two can be told apart.
        get() = if (isOpenCode(agent) && agent!!.lowercase() != "opencode") "OpenCode (${agent.substringAfter('-')})" else when (agent?.lowercase()) {
            null, "" -> if (HermesTelegramScreen.identified(this)) "Hermes Telegram" else title.ifBlank { "Shell" }
            "claude" -> "Claude"
            "codex" -> "Codex"
            "hermes" -> "Hermes"
            "opencode" -> "OpenCode"
            "agy", "antigravity" -> "Antigravity"
            "grok" -> "Grok"
            "pi" -> "pi"
            "omp" -> "Oh My Pi"
            "copilot" -> "Copilot"
            "gemini" -> "Gemini"
            "kiro" -> "Kiro"
            "vibe" -> "Vibe"
            "muse" -> "Muse"
            "freehand" -> "Freehand"
            "junie" -> "Junie"
            else -> agent.replaceFirstChar { it.uppercase() }
        }

    val tabName: String get() = tabLabel.trim().ifBlank { agentName }
    val initial: String get() = agentName.take(1).uppercase()
    val folder: String get() = cwd.trimEnd('/').substringAfterLast('/')
}
