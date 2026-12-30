package com.billmongan.herdrdroid.herdr

/** Native footers that can wake the status watcher when Herdr misses an open dialog. */
internal fun extraScreenWakeRegex(agent: String?): String? = when (agent?.let(::canonicalAgent)) {
    "grok" -> """(?im)(?:a:approve(?:\s*[│|]\s*q:quit plan(?:\s*[│|].*)?)?\s*$|Yes, proceed\s+y\s*$)"""
    "agy" -> """(?im)(?:Allow (?:access to|creation of) this file\?|needs approval for|has a question|CLI experience so far)"""
    "kiro" -> """(?im)^\s*(?:❯\s*)?Trust, continue\s*$"""
    "copilot" -> """(?im)Hook permission request"""
    // 2.2.32: a marked "Yes" or "No" row, or the gate's title, for a prompt clipped before its hint.
    "pi" -> """(?im)escape/ctrl\+c cancel|^\s*→ (?:Yes|No)\s*$|^ Run this shell command\?"""
    // 2.2.15: Oh My Pi's tool approval box runs while its tool does, so herdr can call the pane working.
    // 2.2.17: herdr calls Muse done while its quota warning or trust dialog is up.
    "muse" -> """(?i)You.re using your quota fast|Do you trust this workspace|Tell Muse what to do instead|Review answers before submit"""
    "omp" -> "(?m)$OMP_APPROVAL_FOOTER_PATTERN"
    // Freehand 0.1.5's picker footer; herdr reports the pane unknown, so its screen is read.
    "freehand" -> "(?m)$FREEHAND_PICKER_FOOTER_PATTERN"
    // Junie's dialogs; its hooks never report blocked, so the screen is read. Narrow panes wrap these rows (2.2.20).
    "junie" -> """(?m)^\s*(?:→\s+)?(?:Allow [a-z][a-zA-Z ]*\?\s*$|Allow once\s*$|Do you trust the contents|(?:>\s+)?Or (?:reject with|type your)|enter / space to)"""
    else -> null
}

internal fun extraScreenAskable(agent: String?): Boolean = extraScreenWakeRegex(agent) != null

/** Keep the status override tied to the native dialog, never to generic option-like output. */
internal fun extraScreenNeedsYouReason(screen: String, agent: String?): String? {
    if (!extraScreenAskable(agent)) return null
    val rows = stripAnsi(screen).trimEnd().lines().takeLast(45)
    val lower = rows.takeLast(22)
    val text = lower.joinToString(" ")
    val last = lower.lastOrNull { it.isNotBlank() }.orEmpty().trim()
    return when (agent?.let(::canonicalAgent)) {
        "grok" -> when {
            GROK_PLAN.matches(last) &&
                lower.any { it.trim() == "◆ Waiting for plan approval" } &&
                lower.any { it.contains("a approve") && it.contains("s request changes") } ->
                "a plan approval is open"
            GROK_BUILD.matches(last) && rows.filter(String::isNotBlank).takeLast(3).let { tail ->
                tail.size == 3 && GROK_TRUST_YES.matches(tail[0].trim()) && GROK_TRUST_NO.matches(tail[1].trim())
            } &&
                rows.any { it.trim() == "Do you trust the contents of this directory?" } ->
                "a folder trust dialog is open"
            // 2.2.20: an ask in a shape no parser reads; Grok's "Waiting for answers" row looks like Grok at work.
            grokAskOpen(stripAnsi(screen)) -> "an ask dialog is open"
            else -> null
        }
        "agy" -> when {
            agyFeedback(screen) != null -> "the CLI feedback survey is open"
            agySubagentApproval(screen) != null -> "a subagent approval is open"
            agySubagentQuestion(screen) != null -> "a subagent question needs attention"
            agyFileAccess(screen) != null -> "a file access or create approval is open"
            agyClippedShellCommand(screen) != null -> "a shell approval is open"
            else -> null
        }
        "muse" -> when {
            detectMuseQuotaDialog(screen) != null -> "a quota warning is open"
            detectMuseTrustDialog(stripAnsi(screen)) != null -> "a workspace trust dialog is open"
            detectMuseAsk(stripAnsi(screen)) != null -> "a question is open"
            else -> null
        }
        "kiro" -> "a workspace trust dialog is open".takeIf { hasCurrentKiroTrust(lower) }
        // The box must be live at the bottom ([copilotNeedsYouReason]); an answered dialog scrolled above
        // newer output still names its question and "esc to cancel" in the tail and must not promote.
        "copilot" -> "a hook permission dialog is open".takeIf { copilotNeedsYouReason(screen) != null }
        // 2.2.15: the box whole and live at the bottom of the screen ([ompToolApproval]), never a footer alone.
        "omp" -> "a tool approval is open".takeIf { ompToolApproval(stripAnsi(screen)) != null }
        "junie" -> when {
            detectJuniePermission(stripAnsi(screen)) != null -> "a permission dialog is open"
            detectJunieTrust(stripAnsi(screen)) != null -> "a trust dialog is open"
            detectJunieDialog(stripAnsi(screen)) != null -> "a question is open"
            else -> null
        }
        "pi" -> "a command approval is open".takeIf {
            "Run this shell command?" in text && hasPiDirectoryFooter(lower) &&
                detectPrompt(screen, blocked = false, agent = agent) != null
        }
        "freehand" -> "a question is open".takeIf { detectFreehandPicker(stripAnsi(screen)) != null }
        else -> null
    }
}

private fun hasPiDirectoryFooter(rows: List<String>): Boolean {
    val tail = joinPiHint(rows.joinToString("\n")).lines().map(String::trim).filter(String::isNotEmpty).takeLast(4)
    return tail.size == 4 && piLiveSelectHint(tail.first()) == 0 &&
        tail[1].length >= 3 && tail[1].all { it == '─' } &&
        tail[2].startsWith("/") && tail[2] == tail[3]
}

/** OpenCode's clipped form can lose its footer at the bottom edge of a short viewport. */
internal fun hasOpenCodeClippedForm(screen: String): Boolean {
    val rows = stripAnsi(screen).trimEnd().lines().takeLast(28)
    val tail = rows.lastOrNull()
    val frame = if (tail != null && tail.none { it in "┃│" } && OPENCODE_COMMANDS.containsMatchIn(tail))
        rows.dropLast(1).dropLastWhile(String::isBlank) else rows
    val body = frame.takeLastWhile { it.trimStart().startsWith("┃") }.map { it.trimStart().removePrefix("┃").trim() }
    return body.any { it == "Questions" } && body.any { OPENCODE_TAB.matches(it) } &&
        body.any { OPENCODE_CHOICE.matches(it) } && body.none { it.contains("esc dismiss") } &&
        body.lastOrNull().orEmpty().isBlank()
}

private fun hasCurrentKiroTrust(rows: List<String>): Boolean {
    val body = rows.map(String::trim).filter(String::isNotEmpty)
    val footer = body.indexOfLast { KIRO_TRUST_FOOTER.matches(it) }
    if (footer < 3 || !KIRO_TRUST_YES.matches(body[footer - 3]) ||
        !KIRO_TRUST_NO.matches(body[footer - 2]) || !body[footer - 1].all { it == '─' }) return false
    val after = body.drop(footer + 1)
    return after.isEmpty() || (after.size <= 4 && after.first().startsWith("Revoke later by removing ") &&
        after.last().endsWith(".yaml") && after.drop(1).all { KIRO_TRUST_PATH_FRAGMENT.matches(it) })
}

private val GROK_PLAN = Regex("""c:comment\s*[│|]\s*y:copy plan\s*[│|]\s*a:approve(?:\s*[│|]\s*q:quit plan(?:\s*[│|].*)?)?""")
private val GROK_TRUST_YES = Regex("""Yes, proceed\s+y""")
private val GROK_BUILD = Regex("""Grok Build\s+\S+\s+\[[A-Za-z0-9][A-Za-z0-9._-]*]""")
private val GROK_TRUST_NO = Regex("""No, quit\s+n""")
private val KIRO_TRUST_FOOTER = Regex("""esc (?:to )?exit · ↑↓ (?:to )?navigate · ↵ (?:to )?select""")
private val KIRO_TRUST_PATH_FRAGMENT = Regex("""[A-Za-z0-9_./~%+\-]+""")
private val KIRO_TRUST_YES = Regex("""(?:❯\s*)?Trust, continue""")
private val KIRO_TRUST_NO = Regex("""(?:❯\s*)?Don't trust, exit""")
private val OPENCODE_TAB = Regex(""".+\s{2,}Submit""")
private val OPENCODE_CHOICE = Regex("""[1-9][0-9]*\. \S.*""")

/**
 * 2.2.17 (hd2217): a real choice prompt any agent draws on its screen, whatever herdr says. Two or
 * more choices and no fallback region, so a picker the user opened from the agent's own input (a
 * slash menu, a model control) is left alone.
 */
internal fun screenChoicePromptReason(tail: String, agent: String?): String? {
    if (isUserAgentPicker(tail, agent)) return null
    // pi's old select footer above newer output is not a live dialog ([activePiQuestion] already
    // requires it live); a screen with no select footer at all is left to the generic read below.
    if (agent.equals("pi", true) && piSelectHintStale(stripAnsi(tail))) return null
    // OpenCode's horizontal permission row ("Allow once   Always allow   Reject") is its own control;
    // [detectButtonRow] reads that shape for any agent, but another agent's screen never waits on it.
    if (!isOpenCode(agent) && isOpenCodePermissionRow(tail)) return null
    // Copilot's hook permission box is [copilotNeedsYouReason]'s to read, live at the bottom only. An
    // answered one scrolled above newer output still shows its numbered options, which the generic read
    // below would take as a live choice prompt.
    if (agent?.let(::canonicalAgent) == "copilot" && COPILOT_HOOK_PERMISSION_TITLE.containsMatchIn(stripAnsi(tail)) &&
        copilotNeedsYouReason(tail) == null
    ) return null
    val p = detectPrompt(tail, blocked = false, agent = agent) ?: return null
    if (p.choices.size < 2 || p.region != null) return null
    if (p.claudeModelControl || p.claudeExitControl || p.copilotPermissionControl) return null
    return "a choice prompt is open"
}

/** pi's select footer still on screen but no longer live under it; the old dialog is not waiting. */
private fun piSelectHintStale(plain: String): Boolean =
    joinPiHint(plain).lines().any { PI_SELECT_FOOTER.matches(it.trim()) } && piLiveSelectHint(plain) < 0

/** OpenCode's permission buttons, read as one row by [detectButtonRow]. */
private val OPENCODE_PERMISSION_ROW = Regex("""Allow once\s{2,}Always allow\s{2,}Reject""")

/** The title row of Copilot's hook permission box, the dialog [copilotNeedsYouReason] reads. */
private val COPILOT_HOOK_PERMISSION_TITLE = Regex("""Hook permission request""")

private fun isOpenCodePermissionRow(tail: String): Boolean =
    OPENCODE_PERMISSION_ROW.containsMatchIn(stripAnsi(tail))

/** A model picker the user opened from the agent's own input, not a question waiting on you. */
private fun isUserAgentPicker(tail: String, agent: String?): Boolean {
    val clean = { s: String -> s.trim().trim('│', '┃', '|', '╭', '╰', '╮', '╯', '─', ' ').trim() }
    val lines = stripAnsi(tail).lines()
    if (agent.equals("codex", true)) {
        return lines.any { clean(it) == "Select Model and Effort" } &&
            lines.takeLast(3).any { clean(it) == "enter select · esc back" }
    }
    // 2.2.17: Agy's "Switch Model" list is opened from its own input, not a question waiting on you.
    if (agent.equals("agy", true)) return lines.any { clean(it) == "Switch Model" }
    return false
}
