package com.billmongan.herdrdroid.herdr

private val VIBE_OPEN_RULE = Regex("""^[\s\u00A0]*[╭├┌]?[─━═]{20,}(?: [^─━═\s][^─━═]{0,120}? [─━═]{1,4}[╮┤┐]?)?[\s\u00A0]*$""")
private val VIBE_CLOSE_RULE = Regex("""^[\s\u00A0]*[╰└├]?[─━═]{20,}[╯┘┤]?[\s\u00A0]*$""")
private val VIBE_STATUS_FOOTER = Regex("""(?:\busage\s+[▏▎▍▌▋▊▉█▁▂▃▄▅▆▇]|\bctx\s+[▏▎▍▌▋▊▉█▁▂▃▄▅▆▇]|^~?/|^/\S+|←\s+sessions\b)""", RegexOption.IGNORE_CASE)
private val VIBE_PROMPT_ROW = Regex("""^[\s\u00A0]*>[\s\u00A0]*(.*)$""")
private val VIBE_STUCK_CARD_FOOTER = Regex("""↑↓/jk navigate.*(?:Enter select|Esc (?:reject|cancel))""", RegexOption.IGNORE_CASE)
private val CODEX_STUCK_FOOTER = Regex("""Press enter to confirm or esc to cancel|^\s*enter to submit\b|^\s*enter select\s*·\s*esc back\s*$""", RegexOption.IGNORE_CASE)
private val MUSE_STUCK_FOOTER = Regex("""^\s*Change approval defaults in /permissions\s*$""", RegexOption.IGNORE_CASE)
private val ANSI_CLEAN_REGEX = Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]|\u001B\][^\u0007\u001B]*(?:\u0007|\u001B\\)""")
private val STUCK_DOUBLE_PROMPT = Regex("""^[\s\u00A0]*>>""")
private val VIBE_PLACEHOLDERS = setOf("Send a message to steer", "Ask anything...", "Ask anything\u2026", "Type a message...")
private val HERMES_INPUT_FRAME = Regex("""^\s*╭─\s*Hermes needs your input\b.*╮\s*$""")

private data class VibeComposerRegion(
    val rawRows: List<String>,
    val plainRows: List<String>,
    val topRule: Int,
    val bottomRule: Int,
    val draft: ComposerDraft?,
)

private fun vibeComposerRegion(screen: String): VibeComposerRegion? {
    val rawRows = screen.lines().map { it.replace("\r", "") }.takeLast(48)
    val plainRows = rawRows.map { it.replace(ANSI_CLEAN_REGEX, "") }
    val bottomRule = plainRows.indices.lastOrNull { VIBE_CLOSE_RULE.matches(plainRows[it]) } ?: return null
    val under = plainRows.drop(bottomRule + 1).filter { it.isNotBlank() }
    if (under.isEmpty() || under.size > 3 || under.none { VIBE_STATUS_FOOTER.containsMatchIn(it) }) return null
    if (under.any { VIBE_STUCK_CARD_FOOTER.containsMatchIn(it) }) return null
    val topRule = (bottomRule - 1 downTo maxOf(0, bottomRule - 34)).firstOrNull { i ->
        VIBE_OPEN_RULE.matches(plainRows[i]) && !VIBE_PROMPT_ROW.matches(plainRows[i])
    } ?: return null
    val first = (topRule + 1 until bottomRule).firstOrNull { plainRows[it].isNotBlank() } ?: return null
    if (first != topRule + 1) return null
    val row = plainRows[first]
    if (STUCK_DOUBLE_PROMPT.containsMatchIn(row)) return null
    val m = VIBE_PROMPT_ROW.matchEntire(row) ?: return null
    val firstText = m.groupValues[1].trim()
    val restIndices = (first + 1 until bottomRule).toList()
    val hasContinuation = restIndices.any { plainRows[it].isNotBlank() }
    if (!hasContinuation && (firstText.isEmpty() || isVibePlaceholderRow(rawRows[first], firstText))) {
        return VibeComposerRegion(rawRows, plainRows, topRule, bottomRule, draft = null)
    }
    val lines = mutableListOf(firstText)
    for (idx in restIndices) {
        lines += plainRows[idx].trim()
    }
    val text = lines.dropLastWhile { it.isBlank() }.joinToString("\n").trim('\n')
    if (text.isBlank()) return null
    return VibeComposerRegion(rawRows, plainRows, topRule, bottomRule, ComposerDraft(text, bounded = true, menu = false))
}

private fun isVibePlaceholderRow(rawRow: String, text: String): Boolean {
    val norm = text.trim().replace(Regex("""\s+"""), " ")
    if ('\u001B' in rawRow) {
        if (isPlaceholderText(rawRow, text, "vibe")) return true
        if (norm !in VIBE_PLACEHOLDERS) return false
        val chars = styledChars(rawRow)
        val plain = chars.joinToString("") { it.ch.toString() }
        val gt = plain.indexOf('>')
        val start = if (gt >= 0) plain.indexOf(text, gt + 1) else -1
        if (gt < 0 || start < 0) return false
        val seen = chars.subList(start, start + text.length).filter { !it.ch.isWhitespace() }
        return seen.isNotEmpty() && seen.all { it.faint || it.grey || it.idx == 8 }
    }
    return isComposerHint("vibe", text) || norm in VIBE_PLACEHOLDERS
}

/**
 * Fallback composer reader for Mistral Vibe (`> ...` between two rule lines above its status line),
 * handling arbitrarily long model/mode titles in the opening rule. Returns null when empty, showing only
 * a faint placeholder, or when no Vibe composer frame sits at the bottom of the screen.
 */
internal fun vibeComposerDraft(screen: String): ComposerDraft? = vibeComposerRegion(screen)?.draft

internal fun vibePaneDraftOf(screen: String): ComposerDraft? {
    // An empty Vibe frame is a positive read. The generic fallback can select an older prompt above it.
    vibeComposerRegion(screen)?.let { return it.draft }
    val draft = composerDraftOf(screen, "vibe") ?: return null
    if ('\n' !in draft.text) {
        val target = draft.text.trim()
        val rawRows = screen.lines().map { it.replace("\r", "") }.takeLast(48)
        for (i in rawRows.indices.reversed()) {
            val plain = rawRows[i].replace(ANSI_CLEAN_REGEX, "")
            val m = VIBE_PROMPT_ROW.matchEntire(plain) ?: continue
            if (m.groupValues[1].trim() == target) {
                if (isVibePlaceholderRow(rawRows[i], target)) return null
                break
            }
        }
    }
    return draft
}

/**
 * True when [screen] shows an active, genuine question, approval, or modal dialog for [agent], so
 * real questions are never suppressed as stuck composer drafts.
 */
internal fun hasRealDialogSignal(screen: String, agent: String?): Boolean {
    val plain = stripAnsi(if (agent.equals("claude", true)) withoutClaudeStatusNotices(screen) else screen)
    if (plain.isBlank()) return false
    val outsideComposer = if (agent.equals("vibe", true)) {
        vibeComposerRegion(screen)?.let { region ->
            region.plainRows.mapIndexed { idx, row ->
                if (idx in (region.topRule + 1) until region.bottomRule) "" else row
            }.joinToString("\n")
        } ?: plain
    } else plain
    if (showsQuestionDialog(outsideComposer) || clippedDialogFooter(outsideComposer, agent)) return true
    val tail = outsideComposer.lines().map { it.trimEnd() }.filter { it.isNotBlank() }.takeLast(8)
    return when (agent?.lowercase()) {
        "vibe" -> tail.any { VIBE_STUCK_CARD_FOOTER.containsMatchIn(it) } ||
            outsideComposer.contains("User input required") && vibeScrolledAsk(outsideComposer) != null ||
            detectVibeRelease(screen) != null ||
            vibeWaitingSessionCard(outsideComposer, true) != null ||
            vibeSubagentWait(outsideComposer, true) != null
        "claude" -> claudeAskFooterStart(withoutClaudeChromeUnderDialog(plain).lines().dropLastWhile(String::isBlank)) >= 0 ||
            claudePermissionFooterAtBottom(plain) || claudeQuestionBehindDraft(plain) || unreadDialog(plain, agent)
        "codex" -> tail.any { CODEX_STUCK_FOOTER.containsMatchIn(it.trim()) } || CodexQueuedQuestion.detect(plain) != null
        "grok" -> grokAskQuestion(plain) != null || detectGrokPrivacyDialog(plain) != null || showsGrokBanner(plain) || unreadDialog(plain, agent)
        "agy" -> agySubagentApproval(plain) != null || agySubagentQuestion(plain) != null
        "muse" -> tail.any { MUSE_STUCK_FOOTER.matches(it) }
        "freehand" -> detectFreehandPicker(plain) != null
        "junie" -> detectJunieDialog(plain) != null
        "hermes" -> hermesLiveApprovalBox(plain) != null || hermesClassicClarify(plain) != null || hermesClarifyFrame(plain) != null ||
            plain.lines().any { HERMES_INPUT_FRAME.matches(it.trimEnd()) }
        // 2.3.0: a dialog takes the input box's place, so with the box on screen these words are only the transcript's.
        else -> isOpenCode(agent) && openCodeComposerMode(plain.lines().takeLast(20)) < 0 &&
            (detectOpenCodeQuestion(plain, screen) != null || detectOpenCodePermission(screen, plain) != null)
    }
}

/**
 * Returns the stuck unsent draft in [agent]'s composer on [screen], or null when the input box is
 * empty, holds only a placeholder, or an active question/approval dialog is on screen.
 */
internal fun stuckComposerDraft(screen: String, agent: String?): ComposerDraft? {
    if (screen.isBlank() || agent.isNullOrBlank()) return null
    if (hasRealDialogSignal(screen, agent)) return null
    return paneDraftOf(screen, agent)?.takeIf { it.text.isNotBlank() }
}

internal fun isStuckComposerDraft(screen: String, agent: String?): Boolean =
    stuckComposerDraft(screen, agent) != null

/**
 * Prevents unsent composer text (including numbered lists, questions, or `[y/n]` inside a draft)
 * from turning into a bogus question card when no real dialog is on screen.
 */
internal fun suppressPromptForStuckDraft(screen: String, agent: String?, prompt: Prompt?): Prompt? {
    if (prompt == null) return null
    if (selfFramed(prompt) || prompt.claudeAsk || prompt.codexQuestion || prompt.grokAsk ||
        prompt.copilotAsk || prompt.openCodeForm || prompt.vibeRelease ||
        prompt.claudeModelControl || prompt.claudeExitControl || prompt.claudeBackground ||
        prompt.kiroStartupMigration || prompt.agyApproval || prompt.horizontal ||
        hasRealDialogSignal(screen, agent)
    ) return prompt
    val draft = stuckComposerDraft(screen, agent) ?: return prompt
    return if (draft.bounded) null else prompt
}

/**
 * Fallback terminal-review card for unrenderable questions that always preserves visible terminal
 * lines whenever any screen text is available, rather than rendering an empty card.
 */
internal fun terminalReviewFallback(agent: String, visibleScreen: String?): Prompt {
    val visible = visibleScreen?.let { raw ->
        stripAnsi(raw).lines().map { it.trimEnd() }.filter { it.isNotBlank() }.takeLast(16)
    }?.takeIf { it.isNotEmpty() }
    return unreadQuestionCard(agent).copy(region = visible ?: listOf(UNREAD_SCREEN))
}

internal fun needsYouFallbackCard(
    status: Status,
    prompt: Prompt?,
    suppressed: Boolean,
    agent: String,
    codexActivityViewport: String? = null,
    visibleScreen: String? = null,
    agentId: String? = null,
): Prompt? {
    if (prompt != null) return prompt
    if (status != Status.NEEDS_YOU || suppressed) return null
    if (codexActivityViewport?.let { hasCodexInputActivity(it) || codexHooksBrowserPassive(it) } == true) return null
    if (visibleScreen != null && agentId != null && isStuckComposerDraft(visibleScreen, agentId)) return null
    return unreadWaitingCard(agent, agentId, visibleScreen)
}
