package com.billmongan.herdrdroid.herdr

internal const val QUESTION_CONTINUES_ABOVE_NOTE = "Question text continues above."
internal val VERIFIED_SCROLLBACK_ASK_MARK = "\u2060\u2060\u2060\u2060\u2060\u2060${java.util.UUID.randomUUID()}"

private val BARE_ECHO_ROW = Regex("""^\s*[❯›]\s+(?!\d{1,2}[.)\s])\S.*$""")
private val PRIOR_ASK_DONE_ROW = Regex("""^\s*●\s+Answered Claude'?s questions:?\s*$""")

internal fun isVerifiedScrollbackAsk(text: String): Boolean =
    text.substringBefore('\n') == VERIFIED_SCROLLBACK_ASK_MARK

/**
 * True when [screen] shows a Claude Ask dialog (footer present, options visible) whose top tab
 * header and top border rule scrolled off above the visible viewport.
 */
internal fun claudeAskMissingHeader(screen: String): Boolean {
    val rows = withoutClaudeChromeUnderDialog(stripUntrustedAnsi(sanitizeLivePaneText(screen))).lines()
        .map { it.trimEnd() }
        .dropLastWhile(String::isBlank)
    val footer = claudeAskFooterStart(rows)
    if (footer <= 0 || (0 until footer).any { claudeAskFooterAt(rows, it) }) return false
    val firstOpt = firstOptionRow(rows, footer)
    if (firstOpt >= footer) return false
    return rows.take(footer).none { claudeAskTab(it) } &&
        rows.take(firstOpt).none { CLAUDE_DIALOG_TOP_RULE.matches(it) }
}

/**
 * True when [cleanScreen] needs tall Claude Ask recovery, whether [detected] parsed natively or was
 * rejected by the native parser while strict visible-option Ask tail recognition succeeds.
 */
internal fun claudeTallAskNeedsRecovery(cleanScreen: String, detected: Prompt?): Boolean {
    if (detected != null) {
        return detected.topOffScreen || (detected.claudeAsk && claudeAskMissingHeader(cleanScreen))
    }
    return claudeAskMissingHeader(cleanScreen) && claudeTailAskWithVisibleOptions(cleanScreen, cleanScreen) != null
}

private fun parseAskChoices(
    title: String,
    parts: QuestionParts,
    rows: List<String>,
    body: List<IndexedValue<String>>,
    questionCount: Int,
    footer: Int,
    regionStart: Int,
    styledWindow: List<String>?,
    preview: String?,
    previewMalformed: Boolean,
    approvalIdentityText: String,
): Prompt? {
    val options = body.drop(questionCount)
    if (options.isEmpty() || previewMalformed) return null
    val hasCheckbox = options.any {
        CLAUDE_TABBED_CHECKBOX.containsMatchIn(it.value) || CLAUDE_CLIPPED_CHECKBOX.matches(it.value) ||
            CLAUDE_CLIPPED_ACTION.matches(it.value)
    }
    if (hasCheckbox) {
        if (preview != null) return null
        return parseClaudeCheckboxPrompt(
            title = title,
            parts = parts,
            window = rows,
            options = options,
            styledWindow = styledWindow,
            approvalIdentityText = approvalIdentityText,
            regionStart = regionStart,
            minParsed = 2,
        )
    }
    val rule = options.indexOfLast { CLAUDE_DIALOG_TOP_RULE.matches(it.value) }
    if (rule >= 0) {
        val built = buildClaudeAskPrompt(
            title = title,
            parts = parts,
            window = rows,
            bar = regionStart,
            footer = footer,
            options = options,
            rule = rule,
            regionStart = regionStart,
            optionRowOffset = -regionStart,
            bodyOffset = 0,
            styledWindow = styledWindow,
            preview = preview,
            previewMalformed = false,
        )
        if (!built.terminalReview && built.choices.isNotEmpty()) return built
    }
    val wrapWidth = claudeAskWrapWidth(rows)
    val parsed = parseClaudeAskOptions(options, styledWindow, 0, wrapWidth) ?: return null
    if (parsed.size < 2) return null
    val nums = parsed.mapNotNull { it.key.toIntOrNull() }
    if (nums.firstOrNull() != 1 || nums != (1..parsed.size).toList()) return null
    val focused = parsed.filter { it.focused }.singleOrNull() ?: return null
    val choices = parsed.map { opt ->
        val desc = if (isTypedAnswerChoice(opt.label)) null
        else opt.descParts.joinToString(" ").trim().takeIf { it.isNotEmpty() }
        Choice(opt.label, opt.key, false, description = desc)
    }
    val region = rows.subList(regionStart, rows.size)
    return Prompt(
        title,
        choices,
        selected = focused.key,
        parts = parts,
        claudeAsk = true,
    ).also {
        it.dialogRows = DialogRows(region.map(::cardRegionRow), parsed.map { opt -> opt.rowIndex - regionStart })
    }
}

/**
 * Parses a full tall Claude Ask dialog recovered from scrollback (`VERIFIED_SCROLLBACK_ASK_MARK` prefix
 * optional), supporting both `☐ Header` / tab-bar openings and rule-only openings, with either `│`
 * guttered or wrapped plain-text question lines.
 */
internal fun parseFullScrollbackAsk(text: String, styled: String? = null): Prompt? {
    val cleanPlain = if (isVerifiedScrollbackAsk(text)) text.substringAfter('\n') else text
    val cleanStyled = styled?.let { if (isVerifiedScrollbackAsk(it)) it.substringAfter('\n') else it }
    val rawInput = cleanPlain.lines().map { it.trimEnd() }.dropLastWhile(String::isBlank)
    val window = rawInput.takeLast(TALL_DIALOG_MAX_LINES)
    val footer = claudeAskFooterStart(window)
    if (footer <= 0 || (0 until footer).any { claudeAskFooterAt(window, it) }) return null

    val hasScroll = CLAUDE_SCROLL_INDICATOR.matches(window[footer - 1].trim())
    val contentEnd = if (hasScroll) footer - 1 else footer
    val extracted = extractClaudeAskPreview(window)
    val rows = extracted.rows

    var idx = 0
    while (idx < contentEnd && rows[idx].isBlank()) idx++
    var ruleStart = -1
    if (idx < contentEnd && CLAUDE_DIALOG_TOP_RULE.matches(rows[idx])) {
        ruleStart = idx
        idx++
        while (idx < contentEnd && rows[idx].isBlank()) idx++
    }
    if (idx >= contentEnd) return null

    var tabs = emptyList<QTab>()
    val regionStart: Int
    val parsedBar = parseTabBar(rows[idx])
    val singleTitle = if (parsedBar == null) {
        CLAUDE_SINGLE_TAB.matchEntire(rows[idx].trim())?.groupValues?.get(1)?.trim()
    } else null
    if (parsedBar != null) {
        val (barTabs, inlineQuestion) = parsedBar
        if (inlineQuestion.isNotEmpty() || barTabs.count { it.submit } != 1 || !barTabs.last().submit ||
            !rows[idx].trim().startsWith("←") || !rows[idx].trim().endsWith("→") ||
            rows[idx].count { it == TAB_CURRENT_MARK } != 1 || barTabs.none { it.current && !it.submit }
        ) return null
        tabs = barTabs
        regionStart = idx
        idx++
    } else if (singleTitle != null) {
        tabs = listOf(QTab(singleTitle, done = false, current = true))
        regionStart = idx
        idx++
    } else if (ruleStart >= 0) {
        regionStart = ruleStart
    } else {
        return null
    }

    val body = rows.subList(idx, contentEnd).withIndex()
        .map { IndexedValue(idx + it.index, it.value) }
        .filter { it.value.isNotBlank() }
    if (body.isEmpty()) return null
    val question = if (body.first().value.startsWith("│ ") || body.first().value.trimEnd() == "│") {
        body.takeWhile { it.value.startsWith("│ ") || it.value.trimEnd() == "│" }
    } else {
        body.takeWhile {
            !CLAUDE_TABBED_CHOICE.matches(it.value) && !CLAUDE_DIALOG_TOP_RULE.matches(it.value) &&
                !CLAUDE_TABBED_CHECKBOX.containsMatchIn(it.value) && !CLAUDE_CLIPPED_ACTION.matches(it.value) &&
                !CLAUDE_SINGLE_DESCRIPTION.matches(it.value)
        }
    }
    if (question.isEmpty() || question.any { BARE_ECHO_ROW.matches(it.value) }) return null
    val lines = claudeAskQuestionLines(question)
    val title = lines.joinToString(" ") { it.text }.trim()
    if (title.isBlank()) return null
    val parts = questionParts(lines).copy(tabs = tabs)
    val styledWindow = alignStyledWindow(cleanStyled, rows)
    val built = parseAskChoices(
        title = title,
        parts = parts,
        rows = rows,
        body = body,
        questionCount = question.size,
        footer = footer,
        regionStart = regionStart,
        styledWindow = styledWindow,
        preview = extracted.preview,
        previewMalformed = extracted.malformed,
        approvalIdentityText = cleanPlain,
    ) ?: return null
    return built.copy(
        topOffScreen = false,
        terminalReview = false,
        recoveredClaudeAsk = true,
        approvalIdentity = stripAnsi(cleanPlain),
    ).withSpanOf(built)
}

/**
 * Completes a tall Claude Ask dialog whose header/top scrolled off [screen] using [history]
 * (`herdr pane read --source recent`), returning null when history lacks a contiguous dialog start.
 */
internal fun extendTallClaudeAskFromScrollback(
    screen: String,
    history: String,
): RebuiltTallDialog? {
    val cleanScreen = sanitizeStyledLivePaneText(screen)
    val cleanHistory = sanitizeStyledLivePaneText(history)
    val bRawAll = cleanScreen.lines().map { it.replace("\r", "").trimEnd() }
    val bAll = stripAnsi(cleanScreen).lines().map { it.replace("\r", "").trimEnd() }.dropLastWhile(String::isBlank)
    val dRawAll = cleanHistory.lines().map { it.replace("\r", "").trimEnd() }
    val dAll = stripAnsi(cleanHistory).lines().map { it.replace("\r", "").trimEnd() }.dropLastWhile(String::isBlank)
    if (bAll.isEmpty() || dAll.size <= bAll.size || dRawAll.size < dAll.size || bRawAll.size < bAll.size) return null

    var visible = bAll
    var start = -1
    var endIdx = dAll.size
    if (dAll.takeLast(visible.size) == visible) {
        start = dAll.size - visible.size
    } else {
        // Match only when the live screen (minus trailing chrome under its footer) still sits at the
        // very bottom of scrollback after stripping matching trailing chrome, never an older dialog.
        val bAsk = withoutClaudeChromeUnderDialog(visible.joinToString("\n")).lines().dropLastWhile(String::isBlank)
        val dAsk = withoutClaudeChromeUnderDialog(dAll.joinToString("\n")).lines().dropLastWhile(String::isBlank)
        val bFooter = claudeAskFooterStart(bAsk)
        if (bFooter > 0 && dAsk.size > bAsk.size && dAll.take(dAsk.size) == dAsk && dAsk.takeLast(bAsk.size) == bAsk) {
            visible = bAsk
            endIdx = dAsk.size
            start = dAsk.size - bAsk.size
        }
    }
    if (start <= 0) return null
    val dupCheck = minOf(3, visible.size, start)
    if (dupCheck >= 2 && dAll.subList(start - dupCheck, start) == visible.take(dupCheck)) return null

    var dialogStart = -1
    for (i in start - 1 downTo 0) {
        val row = dAll[i]
        if (claudeAskFooterAt(dAll, i) || PRIOR_ASK_DONE_ROW.matches(row) || BARE_ECHO_ROW.matches(row)) {
            return null
        }
        if (claudeAskTab(row)) {
            dialogStart = i
            break
        }
        if (CLAUDE_DIALOG_TOP_RULE.matches(row)) {
            val nextNonBlank = (i + 1 until start).firstOrNull { dAll[it].isNotBlank() }
            dialogStart = if (nextNonBlank != null && claudeAskTab(dAll[nextNonBlank])) nextNonBlank else i
            break
        }
    }
    if (dialogStart < 0 || endIdx - dialogStart > TALL_DIALOG_MAX_LINES) return null

    val body = dAll.subList(dialogStart, endIdx)
    val bodyRaw = dRawAll.subList(dialogStart, endIdx)
    val plainMarked = (listOf(VERIFIED_SCROLLBACK_ASK_MARK) + body).joinToString("\n")
    val styledMarked = (listOf(VERIFIED_SCROLLBACK_ASK_MARK) + bodyRaw).joinToString("\n")
    val card = parseFullScrollbackAsk(plainMarked, styledMarked) ?: return null
    val selected = card.selected ?: return null
    val optionSplitAboveLive = body.take(start - dialogStart).any {
        CLAUDE_TABBED_CHOICE.matches(it) || CLAUDE_CLIPPED_CHECKBOX.matches(it)
    }
    if (optionSplitAboveLive && !(selected == "1" && !visible.any { it.startsWith("❯ ") || it.startsWith("› ") })) {
        return null
    }
    val focusOnLive = if (selected == CLAUDE_CHECKBOX_ACTION) {
        val actionLabel = card.claudeCheckboxAction?.label
        actionLabel != null && visible.any { it.trimStart().let { r -> r == "❯ $actionLabel" || r == "› $actionLabel" } }
    } else {
        visible.any { it.startsWith("❯ $selected. ") || it.startsWith("› $selected. ") } ||
            (selected == "1" && !visible.any { it.startsWith("❯ ") || it.startsWith("› ") } &&
                body.take(start - dialogStart).any { it.startsWith("❯ 1. ") || it.startsWith("› 1. ") })
    }
    if (!focusOnLive) return null
    return RebuiltTallDialog(plainMarked, styledMarked)
}

/**
 * Fallback when neither scrollback nor Claude's session log contains the top of a tall Ask dialog,
 * while options `1..N` and a focus highlight are visible on screen: renders the visible question tail
 * with [QUESTION_CONTINUES_ABOVE_NOTE] and keeps every visible option answerable in Chat view.
 */
internal fun claudeTailAskWithVisibleOptions(plain: String, styled: String? = null): Prompt? {
    val cleanPlain = stripUntrustedAnsi(sanitizeLivePaneText(plain))
    val window = withoutClaudeChromeUnderDialog(cleanPlain).lines()
        .map { it.trimEnd() }
        .dropLastWhile(String::isBlank)
    val footer = claudeAskFooterStart(window)
    if (footer <= 0 || (0 until footer).any { claudeAskFooterAt(window, it) }) return null
    if (window.take(footer).any { claudeAskTab(it) }) return null
    if (window.subList(footer, window.size).any { "Tab/Arrow keys" in it }) return null

    // 2.2.19: the compact view hides options, so the visible ones alone are never offered as the answers.
    if (CLAUDE_COMPACT_ASK_INDICATOR.matches(window[footer - 1].trim())) return null
    val hasScroll = CLAUDE_SCROLL_INDICATOR.matches(window[footer - 1].trim())
    val contentEnd = if (hasScroll) footer - 1 else footer
    val extracted = extractClaudeAskPreview(window)
    val rows = extracted.rows
    val firstOpt = (0 until contentEnd).firstOrNull {
        CLAUDE_TABBED_CHOICE.matches(rows[it]) || CLAUDE_CLIPPED_CHECKBOX.matches(rows[it])
    } ?: return null
    if ((0 until firstOpt).any { BARE_ECHO_ROW.matches(rows[it]) }) return null

    val body = rows.subList(0, contentEnd).withIndex().filter { it.value.isNotBlank() }
    val question = body.takeWhile {
        it.index < firstOpt && !CLAUDE_DIALOG_TOP_RULE.matches(it.value)
    }
    val tailLines = claudeAskQuestionLines(question)
    val tailText = tailLines.joinToString(" ") { it.text }.trim()
    val tailBlocks = questionParts(tailLines).blocks.filter { it.text.isNotBlank() }
    val parts = QuestionParts(
        tabs = emptyList(),
        blocks = listOf(QBlock(QKind.TEXT, QUESTION_CONTINUES_ABOVE_NOTE)) + tailBlocks,
    )
    val title = tailText.ifBlank { QUESTION_CONTINUES_ABOVE_NOTE }
    val styledWindow = alignStyledWindow(styled, rows)
    val firstRegionIdx = body.firstOrNull()?.index ?: firstOpt
    val built = parseAskChoices(
        title = title,
        parts = parts,
        rows = rows,
        body = body,
        questionCount = question.size,
        footer = footer,
        regionStart = firstRegionIdx,
        styledWindow = styledWindow,
        preview = extracted.preview,
        previewMalformed = extracted.malformed,
        approvalIdentityText = cleanPlain,
    ) ?: return null
    return built.copy(
        topOffScreen = true,
        terminalReview = false,
        region = rows,
    ).withSpanOf(built)
}
