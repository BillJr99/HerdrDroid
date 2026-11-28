package com.billmongan.herdrdroid.herdr

/** An affordance exposes the harness's own next step in Terminal. It never sends a key. */
internal data class WarningGuidance(val label: String, val instruction: String)

internal fun hasVisiblePaneWarnings(agent: String?): Boolean =
    agent in VISIBLE_WARNING_AGENTS || isOpenCode(agent)

internal fun visiblePaneWarnings(agent: String?, viewport: String): List<String> {
    if (!hasVisiblePaneWarnings(agent)) return emptyList()
    val plain = stripAnsi(viewport)
    val rows = plain.lines()
    if (agent == "vibe") return vibeFooterUsage(rows.lastOrNull { it.isNotBlank() }.orEmpty())
        .filter { it.usedPercent >= 95 }.map { "Vibe usage: ${it.usedPercent.toString().removeSuffix(".0")}%." }
    val warnings = linkedSetOf<String>()
    for ((index, raw) in rows.withIndex()) {
        val row = raw.trim().trim('│', '┃').trim()
        val next = rows.getOrNull(index + 1)?.trim().orEmpty()
        when {
            agent == "claude" && CLAUDE_LOGIN.matches("$row $next".trim()) ->
                warnings.add("$row $next".trim())
            agent == "claude" && CLAUDE_LOGIN.matches(row) -> warnings.add(row)
            agent == "claude" && CLAUDE_HOOK.matches(row) -> {
                val details = rows.drop(index + 1).take(3)
                    .takeWhile { it.startsWith("     ") && it.isNotBlank() }.map(String::trim)
                warnings.add((listOf(row) + details).joinToString("\n"))
            }
            agent == "muse" && row.startsWith("⚠ Usage exhausted (last reported) · ") -> {
                val message = if (row.endsWith("/usage")) row else "$row $next"
                if (MUSE_USAGE.matches(message)) warnings.add(message)
            }
            agent == "hermes" && row == "⚠ update available" ->
                warnings.add("Hermes update available.")
            isOpenCode(agent) && OPENCODE_UPDATE.matches(row) ->
                warnings.add(row)
            agent == "omp" && OMP_RETRY.matches(row) ->
                warnings.add(row)
        }
    }
    return warnings.toList()
}

internal fun paneWarningGuidance(agent: String?, text: String): WarningGuidance? = when {
    agent == "claude" && CLAUDE_LOGIN.matches(text) ->
        WarningGuidance("Renew login", "Run /login in Claude when you are ready to sign in.")
    agent == "claude" && CLAUDE_HOOK.matches(text.lineSequence().first()) ->
        WarningGuidance("Review hooks", "Run /hooks or expand the hook output in Claude.")
    agent == "muse" && MUSE_USAGE.matches(text) ->
        WarningGuidance("Check usage", "Run /usage in Muse to see the current reset time.")
    agent == "hermes" && text == "Hermes update available." ->
        WarningGuidance("Review update", "Run hermes update in a separate shell when you are ready to update.")
    isOpenCode(agent) && OPENCODE_UPDATE.matches(text) ->
        WarningGuidance("Review update", "Run /update in OpenCode when you are ready to update.")
    agent == "omp" && OMP_RETRY.matches(text) ->
        WarningGuidance("Review retry", "Press F5 in Oh My Pi if the cancelled Ask is still on screen.")
    else -> null
}

/** An allowlist of commands whose effects start in the current harness session. */
internal fun paneWarningCommand(agent: String?, text: String): String? = when {
    agent == "claude" && CLAUDE_LOGIN.matches(text) -> "/login"
    agent == "claude" && CLAUDE_HOOK.matches(text.lineSequence().first()) -> "/hooks"
    agent == "muse" && MUSE_USAGE.matches(text) -> "/usage"
    else -> null
}

internal fun checkedWarningCommand(pane: Pane, viewport: String, warning: String): String? {
    val agent = pane.agent ?: return null
    val command = paneWarningCommand(agent, warning) ?: return null
    if (pane.scrollOffset != 0 || pane.status !in setOf(Status.IDLE, Status.DONE) ||
        warning !in visiblePaneWarnings(agent, viewport) || inputLineOf(viewport, agent) != "" ||
        composerDraftOf(viewport, agent) != null || composerFooterSaysWorking(viewport) ||
        infoPanelOn(agent, viewport) != null || dismissibleUsageFrame(agent, viewport) != null ||
        detectPrompt(viewport, blocked = false, agent = agent) != null) return null
    return command
}

private val VISIBLE_WARNING_AGENTS = setOf("claude", "muse", "vibe", "hermes", "omp")
private val CLAUDE_LOGIN = Regex("""⚠ Your login expires in \d+ (?:day|hour)s? · run /login to renew""")
private val CLAUDE_HOOK = Regex("""⎿\s*[A-Za-z][A-Za-z0-9]*:[\w.-]+ hook failed""")
private val MUSE_USAGE = Regex("""⚠ Usage exhausted \(last reported\) · .+ · resets .+ · /usage""")
private val OPENCODE_UPDATE = Regex("""(?:⚠\s*)?(?=.*(?:[Uu]pdate|[Nn]ew version))(?=.*(?:^|\s)/update(?:\s|$))(?=.*\bv?\d+\.\d+\.\d+\b).+""")
private val OMP_RETRY = Regex("""⚠\s+Ask\s+Ask input was cancelled\s+F5 to retry""")
