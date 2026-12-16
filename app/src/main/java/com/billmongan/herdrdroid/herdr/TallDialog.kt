package com.billmongan.herdrdroid.herdr

/**
 * 2.2.7 (Bill: "the top of this command is off screen that's what the card question says when it
 * can't render the whole thing ... I guess it could scroll or something to read the entire relevant
 * text"). A Claude permission dialog taller than the screen ([claudeFramedDialog] with its top off)
 * is completed from the pane's history: the app reads herdr's recent output, [TALL_DIALOG_READS]
 * lines deep in turn, and when the dialog's top rule and title are there, the card is built from
 * the whole dialog, with no note. The history is used only when it ends with exactly the screen
 * the card came from (so the visible part is the bottom of the dialog) and the rows above the screen
 * read as the same dialog's frame (title, description, dashed rule, "│" command rows): chat text
 * above the dialog, a different screen, or a stale copy of the screen's own top rows is refused, and
 * the card keeps the 2.2.4 note. The answer keys still come from the live dialog's options.
 */
internal val TALL_DIALOG_READS = listOf(200, 600, 2000)
internal const val TALL_DIALOG_MAX_LINES = 2000

/**
 * The first row of a dialog rebuilt from history (a word joiner alone, which draws as nothing): the
 * text is marked as rebuilt, so no ordinary read (one that happens to start on the input box's own
 * rule) is ever taken for one (2.2.7 review).
 */
internal const val TALL_DIALOG_MARK = "\u2060"
private val VERIFIED_TALL_ASK_MARK = "\u2060\u2060\u2060\u2060${java.util.UUID.randomUUID()}"
internal val VERIFIED_SCANNED_ASK_MARK = "\u2060\u2060\u2060\u2060\u2060${java.util.UUID.randomUUID()}"
private const val TALL_ASK_MARK = "\u2060\u2060"

private const val INVISIBLE_MARK_CHARS = "\u2060\u200B\u200C\u200D\uFEFF"

internal data class RebuiltTallDialog(val plain: String, val styled: String?)

internal fun sanitizeLivePaneText(text: String): String =
    text.lines().filterNot { line ->
        val t = line.trim()
        t.isNotEmpty() && t.all { it == '\u2060' }
    }.joinToString("\n")

/**
 * Untrusted styled terminal read boundary: keeps ANSI SGR sequences needed to distinguish
 * Claude Ask label continuations from grey descriptions and tab highlights, while dropping
 * spoofed invisible-only marker rows and stripping inline U+2060.
 */
internal fun sanitizeStyledLivePaneText(raw: String): String =
    raw.lines()
        .filterNot { line ->
            val plain = stripAnsi(line).trim()
            plain.isNotEmpty() && plain.all { it in INVISIBLE_MARK_CHARS }
        }
        .joinToString("\n") { it.replace(TAB_CURRENT_MARK.toString(), "") }

internal fun rebuiltClaudeAsk(text: String, styled: String? = null): Prompt? {
    val head = text.substringBefore('\n')
    val body = text.substringAfter('\n')
    return when (head) {
        TALL_ASK_MARK ->
            claudeReviewPreview(body, null, TALL_DIALOG_MAX_LINES)?.copy(rebuiltTallDialog = true)
        VERIFIED_TALL_ASK_MARK, VERIFIED_SCANNED_ASK_MARK -> {
            val fromScan = head == VERIFIED_SCANNED_ASK_MARK
            val styledBody = styled?.takeIf { isVerifiedTallAsk(it) }?.substringAfter('\n')
            claudeGutteredTabAsk(body, recovered = true, styled = styledBody, allowUnclippedFooter = true)
                ?.takeUnless { it.terminalReview }
                ?.copy(recoveredClaudeAsk = true, approvalIdentity = stripAnsi(body))
                ?: claudeRecoveredCheckboxAsk(body, styled = styledBody, allowUnclippedFooter = true)
                ?: claudeRecoveredSubmitReview(body)
        }
        VERIFIED_SCROLLBACK_ASK_MARK -> parseFullScrollbackAsk(text, styled)
        else -> null
    }
}

internal fun isVerifiedTallAsk(text: String): Boolean = text.substringBefore('\n').let {
    it == VERIFIED_TALL_ASK_MARK || it == VERIFIED_SCANNED_ASK_MARK || it == VERIFIED_SCROLLBACK_ASK_MARK
}

/** A rebuilt dialog: the mark, then the dialog's top rule, then its title row. */
internal fun isRebuiltDialog(rows: List<String>): Boolean =
    rows.size >= 3 && rows[0] == TALL_DIALOG_MARK && CLAUDE_DIALOG_TOP_RULE.matches(rows[1]) &&
        rows[2].isNotBlank() && !rows[2].trimStart().startsWith("│")

/**
 * The rows a Claude dialog parser looks at: the last 80, or (2.2.7) the whole of a dialog rebuilt
 * from history ([isRebuiltDialog]), up to [TALL_DIALOG_MAX_LINES].
 */
internal fun claudeDialogWindow(rows: List<String>, agent: String?): List<String> =
    if (agent.equals("claude", true) && rows.size > 80 && isRebuiltDialog(rows)) rows.takeLast(TALL_DIALOG_MAX_LINES + 1)
    else rows.takeLast(80)

private val CLAUDE_FIRST_ASK_OPTION = Regex("""^\s*[❯›]?\s*1[.)]\s+\S.*$""")

private fun screenRows(s: String) = sanitizeLivePaneText(stripUntrustedAnsi(s)).lines()
    .map { it.replace("\r", "").trimEnd() }
    .dropLastWhile { it.isBlank() }

private fun styledScreenRows(s: String): Pair<List<String>, List<String>> {
    val cleaned = sanitizeStyledLivePaneText(s)
    val rawAll = cleaned.lines().map { it.replace("\r", "").trimEnd() }
    val plainRows = stripAnsi(cleaned).lines()
        .map { it.replace("\r", "").trimEnd() }
        .dropLastWhile { it.isBlank() }
    val rawRows = if (rawAll.size >= plainRows.size) rawAll.take(plainRows.size) else plainRows
    return plainRows to rawRows
}

private fun recoveredAskFocusSafe(card: Prompt, visible: List<String>, body: List<String>, visibleStart: Int): Boolean {
    val selected = card.selected ?: return false
    if (selected == CLAUDE_CHECKBOX_ACTION) {
        val actionLabel = card.claudeCheckboxAction?.label ?: return false
        return visible.any { it.trimStart().let { r -> r == "❯ $actionLabel" || r == "› $actionLabel" } }
    }
    if (visible.any { it.startsWith("❯ $selected. ") || it.startsWith("› $selected. ") }) return true
    if (card.shownParts().tabs.any { it.current && it.submit } || selected != "1") return false
    if (visible.any { it.startsWith("❯ ") || it.startsWith("› ") }) return false
    return body.take(visibleStart).any { it.startsWith("❯ 1. ") || it.startsWith("› 1. ") }
}

/**
 * [screen] (a read whose Claude dialog has its top off) completed from [history] (a deeper recent
 * read of the same pane): [TALL_DIALOG_MARK], then the dialog from its top rule to the bottom of the
 * screen, or null when the history does not prove it.
 */
internal fun extendFramedDialog(screen: String, history: String, blocked: Boolean, version: String?): String? =
    extendFramedDialogStyled(screen, history, blocked, version)?.plain

internal fun extendFramedDialogStyled(screen: String, history: String, blocked: Boolean, version: String?): RebuiltTallDialog? {
    val cleanScreen = sanitizeStyledLivePaneText(screen)
    val detected = detectPrompt(cleanScreen, blocked, "claude", version)
    if (!claudeTallAskNeedsRecovery(cleanScreen, detected)) return null
    val base = detected ?: claudeTailAskWithVisibleOptions(cleanScreen, cleanScreen) ?: return null
    val (b, _) = styledScreenRows(screen)
    val (d, dRaw) = styledScreenRows(history)
    if (b.isEmpty() || d.size <= b.size || d.takeLast(b.size) != b) {
        if (base.terminalReview || base.claudeAsk) {
            extendTallClaudeAskFromScrollback(screen, history)?.let { return it }
        }
        return null
    }
    val start = d.size - b.size
    // The screen's own top rows again right above it are a redraw left in the history.
    val k = minOf(3, b.size, start)
    if (k >= 2 && d.subList(start - k, start) == b.subList(0, k)) return null
    if (base.terminalReview || base.claudeAsk) {
        val startTab = (start - 1 downTo 0).firstOrNull { claudeAskTab(d[it]) || claudeAskFooterAt(d, it) }
            ?.takeIf { claudeAskTab(d[it]) }
        if (startTab != null) {
            val body = d.drop(startTab)
            val bodyRaw = dRaw.drop(startTab)
            val bodyFooter = claudeAskFooterStart(body)
            val footerLimit = if (bodyFooter >= 0) bodyFooter else body.size
            if (body.size > TALL_DIALOG_MAX_LINES || (0 until footerLimit).any { claudeAskFooterAt(body, it) }) return null
            val plainVerified = (listOf(VERIFIED_TALL_ASK_MARK) + body).joinToString("\n")
            val styledVerified = (listOf(VERIFIED_TALL_ASK_MARK) + bodyRaw).joinToString("\n")
            val card = rebuiltClaudeAsk(plainVerified, styled = styledVerified)
            if (card != null && recoveredAskFocusSafe(card, b, body, start - startTab))
                return RebuiltTallDialog(plainVerified, styledVerified)
            extendTallClaudeAskFromScrollback(screen, history)?.let { return it }
            // The earlier rows must contain the first option of this dialog, not a stray tab label.
            if (bodyFooter < 0) return null
            val leadingOptions = if (claudeClippedCheckboxRows(b) != null) body.take(bodyFooter)
                else d.subList(startTab + 1, start)
            if (leadingOptions.none { CLAUDE_FIRST_ASK_OPTION.matches(it) }) return null
            val candidate = (listOf(TALL_ASK_MARK) + body).joinToString("\n")
            return candidate.takeIf { rebuiltClaudeAsk(it) != null }?.let { RebuiltTallDialog(it, null) }
        }
        return extendTallClaudeAskFromScrollback(screen, history)
    }
    if (base.choices.isEmpty()) return null
    // The nearest top rule above the screen; the parser then proves every row from it down.
    val top = (start - 1 downTo 0).firstOrNull { CLAUDE_DIALOG_TOP_RULE.matches(d[it]) } ?: return null
    val candidate = (listOf(TALL_DIALOG_MARK) + d.drop(top)).joinToString("\n")
    val whole = detectPrompt(candidate, blocked, "claude", version) ?: return null
    if (whole.topOffScreen || !tallDialogFits(whole, base)) return null
    return RebuiltTallDialog(candidate, null)
}

/**
 * 2.2.15: herdr 0.9.5's styled history read (`--source recent --format ansi`) of a Claude pane held only the
 * screen in every tall-question capture, while the plain read of the same moment (`--format text`) still held
 * the rows above it, the dialog's top among them (captures/hd2215-tall: 4 of 16). The plain rows above, then
 * the styled rows, when the styled read is exactly the bottom of the plain one; else [styled] unchanged.
 */
internal fun mergeHistoryReads(styled: String, plain: String): String {
    val (sPlain, sRaw) = styledScreenRows(styled)
    val p = screenRows(plain)
    if (sPlain.isEmpty() || p.size <= sPlain.size) return styled
    val bare = sPlain.map { it.replace(TAB_CURRENT_MARK.toString(), "") }
    if (p.takeLast(bare.size) != bare) return styled
    return (p.dropLast(bare.size) + sRaw).joinToString("\n")
}

/**
 * [screen] with its tall Claude dialog completed from history when that can be proven, else
 * [screen] unchanged (its card keeps [CLAUDE_TOP_OFF_NOTE]). [read] returns the pane's recent output
 * of that many lines, or null when it can't be read.
 */
internal suspend fun completeTallDialog(screen: String, blocked: Boolean, version: String?, read: suspend (Int) -> String?): String =
    completeTallDialogStyled(screen, blocked, version, read = read)?.plain ?: screen

internal suspend fun completeTallDialogStyled(
    screen: String, blocked: Boolean, version: String?,
    /** 2.2.15: the pending AskUserQuestion call from Claude's log, used when the history lacks the dialog's top. */
    ask: LoggedAsk? = null,
    /** 2.2.16: pending tool_use (e.g. Bash) from Claude's log, used when scrollback lacks the dialog's top. */
    tool: LoggedToolUse? = null,
    read: suspend (Int) -> String?,
): RebuiltTallDialog? {
    val cleanScreen = sanitizeStyledLivePaneText(screen)
    val base = detectPrompt(cleanScreen, blocked, "claude", version)
    if (!claudeTallAskNeedsRecovery(cleanScreen, base)) return null
    for (n in TALL_DIALOG_READS) {
        // A failed read is not "no more history": the log is not used in its place.
        val history = read(n) ?: return null
        if (history.isBlank()) break
        extendFramedDialogStyled(screen, history, blocked, version)?.let { return it }
        // The pane has no more history than this.
        if (screenRows(history).size < n - 1) break
    }
    if (ask != null) {
        val drawn = claudeAskLogHistory(screen, ask)
        if (drawn != null) {
            extendFramedDialogStyled(screen, drawn, blocked, version)?.let { return it }
        }
    }
    if (tool != null) {
        val drawn = claudeToolLogHistory(screen, tool) ?: return null
        return extendFramedDialogStyled(screen, drawn, blocked, version)
    }
    return null
}

/**
 * 2.2.7: [shown], a whole tall dialog, and [fresh], a read of the same dialog with its top off: the
 * same options and question, the same text under the command, and [fresh]'s command the bottom
 * lines of [shown]'s. Used where a card is checked against the live screen before an answer goes in.
 */
internal fun tallDialogFits(shown: Prompt, fresh: Prompt): Boolean {
    if (shown.topOffScreen || !fresh.topOffScreen || shown.choices.isEmpty()) return false
    val a = shown.shownParts()
    val b = fresh.shownParts()
    val whole = a.command ?: return false
    val seen = b.command ?: return false
    // Row by row the screen is the history's bottom; a top row that continues a wrapped line reads as
    // a line of its own on the screen alone, so the command is compared without its line breaks.
    if (!whole.replace("\n", "").endsWith(seen.replace("\n", ""))) return false
    if (a.heading != b.heading || a.tabs != b.tabs) return false
    // The screen's text (without its note) in the same order in the whole dialog, which adds at most its title and description.
    val shownText = a.details
    val seenText = b.details.filter { it != CLAUDE_TOP_OFF_NOTE && it != CLAUDE_TITLE_OFF_NOTE }
    if (shownText.size - seenText.size !in 0..3) return false
    var at = 0
    for (t in shownText) if (at < seenText.size && (t == seenText[at] || (at == 0 && t.endsWith(" " + seenText[at])))) at++
    if (at != seenText.size) return false
    fun bare(p: Prompt) = p.copy(selected = null, question = "", parts = null, region = null,
        topOffScreen = false, rebuiltTallDialog = false)
    return bare(shown) == bare(fresh)
}

/** Matches a completed full-text dialog against its visible clipped bottom viewport. */
internal fun clippedTailMatches(full: Prompt, clipped: Prompt): Boolean {
    if (full.choices.isEmpty() || clipped.choices.isEmpty()) return false
    if (full.choices.map { it.keys to it.label } != clipped.choices.map { it.keys to it.label }) return false
    val a = full.shownParts()
    val b = clipped.shownParts()
    val tailCmd = b.command?.replace(Regex("\\s+"), "")
    if (!tailCmd.isNullOrEmpty()) {
        val fullCmd = a.command?.replace(Regex("\\s+"), "") ?: return false
        return fullCmd.endsWith(tailCmd)
    }
    val seenText = b.details.filter {
        it.isNotBlank() && it != CLIPPED_TOP_UNAVAILABLE_NOTE && it != QUESTION_CONTINUES_ABOVE_NOTE
    }
    val fullAll = (listOfNotNull(a.heading) + a.details + a.blocks.map { it.text }).joinToString("\n").replace(Regex("\\s+"), " ")
    if (seenText.isEmpty()) return full.question.isNotBlank()
    val needle = seenText.last().replace(Regex("\\s+"), " ").trim()
    return needle.isNotEmpty() && fullAll.contains(needle)
}

internal fun normalizedForFit(p: Prompt): Prompt {
    val base = if ((p.topOffScreen || p.rebuiltTallDialog) && p.choices.isNotEmpty()) p.copy(selected = null, region = null)
        else p.copy(selected = null)
    return withoutVolatileRows(base)
}

/**
 * 2.2.18 (Bill: "I can't always respond to question cards"): [p] with the rows that move by themselves
 * while a question waits made constant, so a tap is not refused because a timer ticked between the
 * card's read and the tap's read. Only these change: an agent's running-status row ("✻ Cogitating…
 * (12s · esc to interrupt)") becomes one placeholder; a spinner or highlight mark at a row's start
 * becomes a space; a duration that is a parenthesis's whole text, or its head before " · " ("(12s)",
 * "(1m 3s · ↓ 2k tokens)"), becomes "(#s". The options' labels and keys, a command block, the
 * highlighted option and every other character stay exact, so a different question never matches.
 */
internal fun withoutVolatileRows(p: Prompt): Prompt {
    val parts = p.shownParts()
    return p.copy(
        question = volatileFree(p.question),
        region = p.region?.map(::volatileFreeRow),
        parts = parts.copy(
            tabs = parts.tabs.map { it.copy(title = volatileFree(it.title)) },
            blocks = parts.blocks.map { if (it.kind == QKind.COMMAND) it else it.copy(text = volatileFree(it.text)) },
        ),
    )
}

private val VOLATILE_DURATION = Regex("""\((?:\d+h ?)?(?:\d+m ?)?\d+(?:\.\d+)?s(?=\)| · )""")
private val VOLATILE_LEAD = Regex("""^(\s*[│┃║]?\s*)[❯›▶➤⠀-⣿◐◓◑◒✻✶✳✢✽✺](?=\s)""")
private const val VOLATILE_STATUS = "⁠status⁠"

internal fun volatileFreeRow(row: String): String =
    if (isAgentStatusRow(row)) VOLATILE_STATUS
    else VOLATILE_DURATION.replace(VOLATILE_LEAD.replace(row) { it.groupValues[1] + " " }, "(#s")

internal fun volatileFree(text: String): String = text.split('\n').joinToString("\n", transform = ::volatileFreeRow)

private const val TALL_CLIPPED_MARK = "\u2060\u2060\u2060"
private const val LIVE_APPROVAL_MARK = "\u2060\u2060\u2061"

internal fun isLiveApprovalReconstruction(text: String): Boolean = text.startsWith(LIVE_APPROVAL_MARK)

internal fun isClippedDialogViewport(screen: String, agent: String?): Boolean =
    clippedDialogFooter(screen, agent) && screenRows(screen).none { clippedDialogHeading(it, agent) }

/** Extra scrollback must have a proven native start before the live viewport. */
internal suspend fun completeClippedDialog(
    screen: String, blocked: Boolean, agent: String?, version: String?, read: suspend (Int) -> String?,
): String {
    val visible = screenRows(screen)
    if (visible.isEmpty() || !isClippedDialogViewport(screen, agent)) return screen
    val parsed = detectPrompt(screen, blocked, agent, version)
    if (parsed?.rebuiltTallDialog == true) return screen
    for (n in TALL_DIALOG_READS) {
        val history = read(n) ?: return screen
        val rows = screenRows(history)
        val start = rows.size - visible.size
        if (start > 0 && rows.takeLast(visible.size) == visible) {
            // An earlier copy of the visible prefix is a redraw, not an extension.
            val k = minOf(3, start, visible.size)
            val duplicate = k >= 2 && rows.subList(start - k, start) == visible.take(k)
            val head = (start - 1 downTo 0).firstOrNull { clippedDialogHeading(rows[it], agent) }
            if (!duplicate && head != null) {
                val before = rows.subList(head, start)
                val hasPriorFooter = before.indices.any { i ->
                    clippedDialogFooter(before.subList(maxOf(0, i - 24), i + 1).joinToString("\n"), agent)
                }
                if (!hasPriorFooter && !agentWentOn(before.drop(1))) {
                    val restored = rows.drop(head).joinToString("\n")
                    val actionable = "$LIVE_APPROVAL_MARK${visible.size}\n$restored"
                    if (rebuiltLiveApproval(actionable, blocked, agent, version) != null) return actionable
                    val candidate = "$TALL_CLIPPED_MARK\n$restored"
                    if (rebuiltClippedDialog(candidate, blocked, agent, version) != null) return candidate
                }
            }
        }
        if (rows.size < n - 1) return screen
    }
    return screen
}

private val LIVE_APPROVAL_OPTION = Regex("""^\s*([❯›>])?\s*(\d{1,2})[.)]\s+(.+)$""")

/** Only native approvals with every action and the unique focus visible can borrow history. */
internal fun rebuiltLiveApproval(text: String, blocked: Boolean, agent: String?, version: String?): Prompt? {
    val marker = text.substringBefore('\n')
    if (!marker.startsWith(LIVE_APPROVAL_MARK)) return null
    val count = marker.removePrefix(LIVE_APPROVAL_MARK).toIntOrNull() ?: return null
    val body = text.substringAfter('\n')
    val rows = screenRows(body)
    if (count !in 2 until rows.size || rows.size > TALL_DIALOG_MAX_LINES) return null
    val validTitle = clippedDialogHeading(rows.first(), agent)
    if (!validTitle || !clippedDialogFooter(body, agent)) return null
    val live = rows.takeLast(count).map { rowBody(it).second }
    val starts = live.mapIndexedNotNull { index, row ->
        LIVE_APPROVAL_OPTION.matchEntire(row)?.let { index to it }
    }
    val focused = starts.singleOrNull { it.second.groupValues[1].isNotEmpty() }?.second?.groupValues?.get(2) ?: return null
    val parsed = detectPrompt(body, blocked, agent, version) ?: return null
    if (parsed.terminalReview || parsed.historyReviewOnly || parsed.selected != focused ||
        parsed.choices.size < 2 || parsed.choices.size != starts.size) return null
    if (parsed.choices.withIndex().any { (i, choice) ->
            val (at, first) = starts[i]
            val next = starts.getOrNull(i + 1)?.first ?: live.size
            choice.keys != first.groupValues[2] ||
                !liveApprovalLabelMatches(choice.label, first.groupValues[3], live.subList(at + 1, next))
        }) return null
    val command = parsed.shownParts().blocks.firstOrNull { it.kind == QKind.COMMAND } ?: return null
    val beforeOptions = rows.take(rows.size - count + starts.first().first)
    if (command.text.isBlank() || rows.dropLast(count).size < 2 ||
        beforeOptions.any { LIVE_APPROVAL_ABBREVIATION.containsMatchIn(rowBody(it).second) } ||
        command.text.lineSequence().any { LIVE_APPROVAL_ABBREVIATION.containsMatchIn(it.trimEnd()) }) return null
    return parsed.copy(recoveredClippedApproval = true, approvalIdentity = rows.joinToString("\n"))
}

private val LIVE_APPROVAL_ABBREVIATION = Regex(
    """\[(?:…|\.\.\.)\s*\d+\s+lines?]|(?:…|\.\.\.)$""",
    RegexOption.IGNORE_CASE,
)

/** The already parsed label may wrap, but every continuation must be present in the live viewport. */
private fun liveApprovalLabelMatches(expected: String, first: String, continuations: List<String>): Boolean {
    var actual = first
    for (part in continuations) {
        if (expected == actual) return true
        if (part.isBlank() || !expected.startsWith("$actual ")) return false
        actual += " $part"
    }
    return expected == actual
}

/** Restores the full clipped dialog from verified scrollback and keeps sequential answer choices when present. */
internal fun rebuiltClippedDialog(text: String, blocked: Boolean, agent: String?, version: String?): Prompt? {
    if (text.substringBefore('\n') != TALL_CLIPPED_MARK) return null
    val body = text.substringAfter('\n')
    val rows = screenRows(body)
    if (rows.size !in 2..TALL_DIALOG_MAX_LINES || !clippedDialogHeading(rows.first(), agent) ||
        !clippedDialogFooter(body, agent)) return null
    val parsed = detectPrompt(body, blocked, agent, version)
    val parsedChoices = parsed?.choices?.takeIf { it.isNotEmpty() }
    val (fallbackChoices, fallbackSelected) = parseVisibleBottomChoices(rows)
    val finalChoices = parsedChoices ?: fallbackChoices
    val finalSelected = parsed?.selected ?: fallbackSelected
    val heading = rowBody(rows.first()).second
    val parts = parsed?.parts?.takeIf { !parsed.terminalReview && !parsed.topOffScreen }
        ?: QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, heading),
            QBlock(QKind.TEXT, rows.drop(1).joinToString("\n") { rowBody(it).second })))
    return Prompt(
        parsed?.question ?: heading,
        finalChoices,
        selected = finalSelected,
        region = rows,
        terminalReview = finalChoices.isEmpty(),
        rebuiltTallDialog = true,
        parts = if (finalChoices.isNotEmpty()) parts else parts,
    )
}
