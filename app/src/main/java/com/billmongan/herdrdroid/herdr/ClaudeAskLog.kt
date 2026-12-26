package com.billmongan.herdrdroid.herdr

import org.json.JSONObject

/*
 * 2.2.15 (the user: "It still says the beginning of the question is too tall to render in 2.2.14 please fix and
 * automate rendering in 2.2.15"). Claude Code (2.1.336) draws a tall AskUserQuestion inside its own frame:
 * the question's top is cut off with "↑ N more lines" and is never drawn anywhere, and the pane's
 * history usually holds no copy of it (Claude redraws the whole screen; herdr keeps the screen only).
 * The question still sits in Claude's own session log as the pending AskUserQuestion tool call, word for
 * word. When the visible part of the dialog is provably the bottom of exactly one logged question (its
 * text ends with the rows shown in the dialog's "│" gutter, and every option row shown matches the logged
 * option with the same number, through the last one and Claude's "Type something" row), the rows above
 * the screen are drawn from the log and the dialog goes through the same proof as one read from history
 * ([extendFramedDialogStyled]). Nothing is ever answered from the log alone: the keys still come from the
 * live dialog's own rows and highlight.
 */

/** One question of a logged AskUserQuestion call. */
data class LoggedQuestion(
    val header: String?,
    val question: String,
    val multi: Boolean,
    val labels: List<String>,
    /** Each option's description, in step with [labels] (empty when the call gave none). */
    val descriptions: List<String> = emptyList(),
)

/** The input of a Claude AskUserQuestion call as its session log recorded it. */
internal data class LoggedAsk(val questions: List<LoggedQuestion>) {
    companion object {
        /** [input] is the tool call's JSON input ({"questions": [...]}); null when it is not one. */
        fun parse(input: String?): LoggedAsk? {
            val qs = runCatching { JSONObject(input ?: return null).optJSONArray("questions") }.getOrNull() ?: return null
            val list = (0 until qs.length()).map { i ->
                val q = qs.optJSONObject(i) ?: return null
                val opts = q.optJSONArray("options") ?: return null
                val labels = (0 until opts.length()).map { j ->
                    opts.optJSONObject(j)?.optString("label")?.takeIf(String::isNotBlank) ?: return null
                }
                val descriptions = (0 until opts.length()).map { j -> opts.optJSONObject(j)?.optString("description").orEmpty() }
                val text = q.optString("question").takeIf(String::isNotBlank) ?: return null
                if (labels.size < 2) return null
                LoggedQuestion(q.optString("header").takeIf(String::isNotBlank), text, q.optBoolean("multiSelect"), labels, descriptions)
            }
            return list.takeIf { it.isNotEmpty() }?.let(::LoggedAsk)
        }
    }
}

// 2.2.19: Claude Code 2.1.351 and later indent the highlight ("  ❯ 3. Label"); 2.1.352 marks the last row before
// hidden options with an arrow ("  ↓ 4. Label").
private val LOG_OPTION_ROW = Regex("""^\s*([❯›]|\s)\s*(?:[↑↓]\s)?(\d{1,2})\.\s+(?:\[[ xX✓✔]]\s+)?(\S.*)$""")
private val WS = Regex("""\s+""")

private fun squash(s: String) = s.replace(WS, " ").trim()

private data class ShownLogOpt(
    val mark: String,
    val num: Int,
    val label: String,
    val truncatedByEllipsis: Boolean,
    val rowLength: Int,
)

private fun parseLiveTruncatedLabel(raw: String): Pair<String, Boolean> {
    val s = squash(raw)
    val byEllipsis = s.endsWith("…") || s.endsWith("...")
    return s.removeSuffix("…").removeSuffix("...").trimEnd() to byEllipsis
}

private fun withoutLogPreviewBox(rows: List<String>, from: Int, to: Int): Pair<List<String>, Int?> {
    val start = (from until to).firstOrNull { i ->
        val col = rows[i].indexOf('┌')
        col >= 15 && rows[i].take(col).let { it.isNotBlank() && !it.trimStart().startsWith("│") } &&
            rows[i].substring(col).trimEnd().matches(Regex("""┌─+┐"""))
    } ?: return rows to null
    val col = rows[start].indexOf('┌')
    val end = (start + 1 until to).firstOrNull { i ->
        rows[i].length > col && rows[i].substring(col).trimEnd().matches(Regex("""└─+┘"""))
    } ?: return rows to null
    return rows.mapIndexed { i, r -> if (i in start..end && r.length >= col) r.take(col).trimEnd() else r } to col
}

private fun logLabelMatchesLive(
    loggedRaw: String,
    liveLabel: String,
    truncatedByEllipsis: Boolean,
    rowLength: Int = 0,
    wrapWidth: Int = 0,
): Boolean {
    val logged = squash(loggedRaw)
    if (liveLabel.isEmpty()) return false
    if (logged == liveLabel) return true
    if (!logged.startsWith(liveLabel)) return false
    if (truncatedByEllipsis) return true
    if (wrapWidth >= 20 && rowLength > 0 && logged.length > liveLabel.length) {
        val remainder = logged.substring(liveLabel.length)
        if (remainder.startsWith(" ")) {
            val nextWord = remainder.trimStart().substringBefore(' ')
            if (nextWord.isNotEmpty() && rowLength + 1 + nextWord.length >= wrapWidth) return true
        } else if (rowLength >= wrapWidth - 1) {
            return true
        }
    }
    return false
}

/**
 * The rows Claude draws above [screen] for the logged question it shows, followed by [screen] itself
 * (styled), as a history read would give them; null when the screen is not provably the bottom of exactly
 * one question of [ask].
 */
internal fun claudeAskLogHistory(screen: String, ask: LoggedAsk): String? {
    val cleaned = sanitizeStyledLivePaneText(screen)
    val rawRows = cleaned.lines().map { it.replace("\r", "").trimEnd() }
    val plain = stripAnsi(cleaned).lines().map { it.replace("\r", "").trimEnd() }
    if (plain.size != rawRows.size) return null
    val rows = plain.dropLastWhile(String::isBlank)
    if (rows.isEmpty()) return null
    val footer = claudeAskFooterStart(withoutClaudeChromeUnderDialog(rows.joinToString("\n")).lines())
    if (footer <= 0) return null
    val firstOption = firstOptionRow(rows, footer)
    if (firstOption >= footer) return null
    // The dialog's top is off: no tab row, no question start, no rule row in the shown part.
    if ((0 until footer).any { claudeAskTab(rows[it]) || CLAUDE_DIALOG_TOP_RULE.matches(rows[it]) && it < firstOption }) return null
    // What is shown above the first numbered option: the question's last rows (in Claude's "│" gutter or
    // plain), or the wrapped label and description rows of an option whose numbered row is off screen.
    val leadEnd = if (CLAUDE_SCROLL_INDICATOR.matches(rows[footer - 1].trim())) firstOption else firstOption
    val lead = rows.take(leadEnd).dropLastWhile(String::isBlank)
    val nonBlankLead = lead.filter(String::isNotBlank)
    val guttered = nonBlankLead.isNotEmpty() && nonBlankLead.all { it.trimStart().startsWith("│") }
    val continuation = nonBlankLead.isNotEmpty() && !guttered && lead.all { it.isBlank() || it.startsWith("   ") }
    val shownTail = if (continuation) "" else squash(lead.joinToString(" ") { it.trimStart().removePrefix("│").trim() })
    val leadText = if (continuation) squash(lead.joinToString(" ")) else ""
    // Numbered option rows (with their wrapped label rows and descriptions under them) up to "Type something".
    val wrapWidth = claudeAskWrapWidth(rows)
    val shown = mutableListOf<ShownLogOpt>()
    for (i in firstOption until footer) {
        val m = LOG_OPTION_ROW.matchEntire(rows[i]) ?: continue
        val (clean, byEllipsis) = parseLiveTruncatedLabel(m.groupValues[3])
        shown += ShownLogOpt("", m.groupValues[2].toInt(), clean, byEllipsis, rows[i].trimEnd().length)
    }
    if (shown.isEmpty()) return null
    val numbers = shown.map { it.num }
    if (numbers != (numbers.first()..numbers.last()).toList()) return null
    val firstShown = numbers.first()
    // The question's tail sits right above option 1; an option's continuation right above a later one.
    if (continuation != (firstShown > 1)) return null
    val checkbox = (firstOption until footer).any { CLAUDE_TABBED_CHECKBOX_ROW.containsMatchIn(rows[it]) }
    val candidates = ask.questions.withIndex().filter { (_, q) ->
        val n = q.labels.size
        // Every logged option shown with its number, then "Type something" right after the last one.
        val last = shown.firstOrNull { it.num == n + 1 } ?: return@filter false
        if (!isClaudeTypeSomethingLabel(last.label)) return@filter false
        // Past "Type something" only Claude's own "Chat about this" row (numbered n + 2 below the rule).
        if (shown.any { it.num > n + 2 || it.num == n + 2 && it.label != "Chat about this" }) return@filter false
        if (q.multi != checkbox) return@filter false
        shown.filter { it.num <= n }.all { opt ->
            logLabelMatchesLive(q.labels[opt.num - 1], opt.label, opt.truncatedByEllipsis, opt.rowLength, wrapWidth)
        } && (shownTail.isEmpty() || squash(q.question).endsWith(shownTail)) &&
            (!continuation || squash(optionText(q, firstShown - 2)).let { it.endsWith(leadText) && it.length > leadText.length })
    }
    val (index, q) = candidates.singleOrNull() ?: return null
    // An off-screen checkbox's state is not in the log: such a dialog is never drawn from it.
    if (continuation && q.multi) return null
    val whole = squash(q.question)
    val hidden = whole.substring(0, whole.length - shownTail.length).trim()
    val width = (rows.maxOf { it.length }).coerceAtLeast(20)
    val above = mutableListOf<String>()
    above += "\u001B[2m" + "─".repeat(width) + "\u001B[0m"
    above += if (ask.questions.size == 1) {
        val header = q.header?.take(25)?.trim()?.takeIf(String::isNotEmpty) ?: "Question"
        " ☐ $header"
    } else {
        val tabs = ask.questions.mapIndexed { i, it ->
            val title = it.header?.take(25)?.trim()?.takeIf(String::isNotEmpty) ?: "Q${i + 1}"
            if (i == index) "\u001B[38;2;0;0;0m\u001B[48;2;177;185;249m ☐ $title \u001B[0m" else " ☐ $title "
        }
        "\u001B[38;2;153;153;153m←\u001B[0m " + tabs.joinToString(" ") + " ✔ Submit  →"
    }
    above += ""
    val gutterWidth = (width - 2).coerceAtLeast(10)
    val plainQuestion = lead.isNotEmpty() && !guttered && !continuation
    if (hidden.isNotEmpty()) wrapWords(hidden, gutterWidth).forEach {
        above += if (plainQuestion) "\u001B[1m$it\u001B[0m" else "\u001B[2m│\u001B[0m \u001B[1m$it\u001B[0m"
    }
    if (lead.isEmpty() || continuation) above += ""
    if (continuation) {
        // Options 1 .. k-2 whole, then option k-1 up to where the screen's rows continue it.
        val indent = " ".repeat(lead.first { it.isNotBlank() }.takeWhile { it == ' ' }.length)
        // Claude keeps a highlight on one row. With none on screen it is on an off-screen option, known only
        // when exactly one option is off screen.
        val focusShown = (firstOption until footer).any { rows[it].trimStart().let { r -> r.startsWith("❯") || r.startsWith("›") } }
        if (!focusShown && firstShown - 1 != 1) return null
        fun mark(k: Int) = if (!focusShown && k == 1) "❯ " else "  "
        for (k in 1 until firstShown - 1) {
            above += "${mark(k)}$k. ${q.labels[k - 1]}"
            q.descriptions.getOrNull(k - 1)?.takeIf(String::isNotBlank)?.let { above += "$indent\u001B[2m$it\u001B[0m" }
        }
        val k = firstShown - 1
        val label = squash(q.labels[k - 1])
        val full = squash(optionText(q, k - 1))
        val cut = full.substring(0, full.length - leadText.length).trim()
        if (cut.length < label.length) {
            // The label itself wraps onto the screen: its start, as the numbered row.
            if (!label.startsWith(cut)) return null
            above += "${mark(k)}$k. $cut"
        } else {
            above += "${mark(k)}$k. ${q.labels[k - 1]}"
            val descPart = cut.removePrefix(label).trim()
            if (descPart.isNotEmpty()) above += "$indent\u001B[2m$descPart\u001B[0m"
        }
    }
    return (above + rawRows).joinToString("\n")
}

/** Option [i]'s label and description as one text (0-based). */
private fun optionText(q: LoggedQuestion, i: Int): String =
    q.labels.getOrNull(i).orEmpty() + " " + q.descriptions.getOrNull(i).orEmpty()

private val CLAUDE_TABBED_CHECKBOX_ROW = Regex("""^\s*[❯›]?\s*\d{1,2}\. \[[ xX✓✔]]""")

internal fun firstOptionRow(rows: List<String>, footer: Int): Int =
    (0 until footer).firstOrNull { LOG_OPTION_ROW.matches(rows[it]) } ?: footer

private fun wrapWords(text: String, width: Int): List<String> {
    val out = mutableListOf<String>()
    var line = StringBuilder()
    for (word in text.split(' ')) {
        if (line.isNotEmpty() && line.length + 1 + word.length > width) { out += line.toString(); line = StringBuilder() }
        if (line.isNotEmpty()) line.append(' ')
        line.append(word)
    }
    if (line.isNotEmpty()) out += line.toString()
    return out
}

/**
 * A read-only card for a Claude question whose screen shows only part of it in a shape the log completion
 * above does not take (a checkbox list whose off-screen boxes may be ticked, a narrow preview layout that
 * Claude draws over its own option rows): the whole question and every option from the log, to read; no keys,
 * Show terminal to answer. Only when the screen is a live Ask (its footer at the bottom) and what it shows of
 * the question's text, or of its option labels, belongs to exactly one logged question.
 */
/** Input of a pending Claude tool_use call extracted from the session JSONL via Transcript. */
internal data class LoggedToolUse(
    val name: String,
    val command: String?,
    val description: String? = null,
    val diffText: String? = null,
) {
    companion object {
        fun fromToolItem(
            name: String,
            input: String?,
            diffOld: String?,
            diffNew: String?,
            patch: String?,
        ): LoggedToolUse? {
            val obj = input?.let { runCatching { JSONObject(it) }.getOrNull() }
            val cmd = obj?.let {
                (it.opt("command") as? String) ?: (it.opt("cmd") as? String) ?: (it.opt("input") as? String)
            }?.takeIf(String::isNotBlank)
                ?: input?.takeIf { !it.trimStart().startsWith("{") && it.isNotBlank() }
            val desc = (obj?.opt("description") as? String)?.takeIf(String::isNotBlank)
            val diff = when {
                !patch.isNullOrBlank() -> patch
                !diffOld.isNullOrBlank() || !diffNew.isNullOrBlank() -> listOfNotNull(diffOld, diffNew).joinToString("\n")
                else -> null
            }
            if (cmd == null && diff == null) return null
            return LoggedToolUse(name = name, command = cmd, description = desc, diffText = diff)
        }
    }
}

private val TOOL_OPTION_ONE_ROW = Regex("""^\s*[❯›]?\s*1\.\s+\S""")

/**
 * Reconstructs the missing top of a clipped Claude tool approval (`Bash command`, `Edit file`) from
 * [tool] when the tool kind and the visible command/diff tail strictly match the live screen.
 * Returns null on any mismatch or clipped tool payload so stale log items never corrupt a prompt.
 */
internal fun claudeToolLogHistory(screen: String, tool: LoggedToolUse): String? {
    val cleaned = sanitizeStyledLivePaneText(screen)
    val rawRows = cleaned.lines().map { it.replace("\r", "").trimEnd() }
    val plain = stripAnsi(cleaned).lines().map { it.replace("\r", "").trimEnd() }.dropLastWhile(String::isBlank)
    if (plain.isEmpty() || rawRows.size < plain.size) return null
    val header = (plain.lastIndex downTo 0).firstOrNull { plain[it].trim().startsWith("Do you want to ") } ?: return null
    val at = (header + 1 until plain.size).firstOrNull { TOOL_OPTION_ONE_ROW.containsMatchIn(plain[it]) } ?: return null
    val framed = claudeFramedDialog(plain, at) ?: return null
    if (!framed.topOffScreen) return null

    val isEdit = plain[header].trim().startsWith("Do you want to make this edit")
    val low = tool.name.lowercase().substringAfterLast("__").substringAfterLast(".")
    if (isEdit) {
        if (low !in setOf("edit", "multiedit", "write", "apply_patch", "patch")) return null
        return null // Edit line numbers differ from raw JSONL old/new; scrollback handles diffs.
    }
    if (low !in setOf("bash", "shell", "execute", "sh", "run")) return null
    val fullCmd = tool.command?.trimEnd()?.takeIf(String::isNotEmpty) ?: return null
    val visibleCmd = framed.lines.filter { it.cmd }.map { it.text.trimEnd() }.filter(String::isNotEmpty)
    if (visibleCmd.isEmpty()) return null

    val fullNorm = fullCmd.replace(Regex("""\s+"""), "")
    val visNorm = visibleCmd.joinToString("").replace(Regex("""\s+"""), "")
    if (visNorm.isEmpty() || !fullNorm.endsWith(visNorm)) return null

    val width = (plain.maxOfOrNull { it.length } ?: 60).coerceAtLeast(40)
    val dashedRule = Regex("""^ ?╌{20,}\s*$""")
    val gutterRow = Regex("""^ {0,2}│(?: (.*))?$""")
    val below = (header - 1 downTo 0).firstOrNull { dashedRule.matches(plain[it]) } ?: return null
    var j = below - 1
    while (j >= 0 && gutterRow.matches(plain[j])) j--
    val hasDashedAboveCmd = j >= 0 && dashedRule.matches(plain[j])
    val above = mutableListOf<String>()
    above += "─".repeat(width)
    if (hasDashedAboveCmd) {
        val existingTop = (0 until j).map { plain[it].trim() }.filter { it.isNotEmpty() }
        if (existingTop.firstOrNull() != "Bash command") {
            above += "Bash command"
            if (existingTop.isEmpty()) {
                tool.description?.lines()?.firstOrNull { it.isNotBlank() }?.let { above += it.trim() }
            }
        }
    } else {
        above += "Bash command"
        tool.description?.lines()?.firstOrNull { it.isNotBlank() }?.let { above += it.trim() }
        above += "╌".repeat(width)
        // 2.2.19: the command up to the first row on screen, which can continue a wrapped line: nothing shows twice.
        var left = fullNorm.length - visNorm.length
        val cut = fullCmd.indexOfFirst { !it.isWhitespace() && left-- == 0 }.let { if (it < 0) fullCmd.length else it }
        fullCmd.take(cut).trimEnd().takeIf { it.isNotEmpty() }?.lines()?.forEach { above += gutterRows(it.trimEnd(), width) }
    }
    return (above + rawRows).joinToString("\n")
}

/**
 * [line] as the gutter rows Claude draws in a pane [width] wide. A row that fills the frame goes on in the next one
 * ([claudeFramedDialog]), so a last piece that fills it is closed by an empty row (2.2.19).
 */
private fun gutterRows(line: String, width: Int): List<String> {
    val room = width - 3
    val out = mutableListOf<String>()
    var rest = line
    while (rest.length > room) {
        val n = if (rest[room - 1].isWhitespace()) room - 1 else room
        out += " │ " + rest.take(n)
        rest = rest.drop(n)
    }
    out += " │ $rest"
    if (rest.length >= room - 1) out += " │"
    return out
}

/** A spinner and its tool output above the question do not replace its missing header. */
internal fun claudeAskActivity(row: String): Boolean = CLAUDE_SPINNER_ROW.matches(row) || row.trimStart().startsWith("⎿ ")

/** True when a live Claude Ask viewport lost its top header or scrolled inside the dialog frame. */
internal fun claudeAskTopClipped(askRows: List<String>, askFooter: Int): Boolean {
    if (askFooter <= 0 || askRows.take(askFooter).any(::claudeAskTab)) return false
    if (CLAUDE_SCROLL_INDICATOR.matches(askRows[askFooter - 1].trim())) return true
    val firstOpt = firstOptionRow(askRows, askFooter)
    if (firstOpt == 0) return true
    val first = askRows.take(askFooter).firstOrNull { it.isNotBlank() && !claudeAskActivity(it) } ?: return false
    return first.trimStart().startsWith("│") || first.startsWith("   ")
}

internal fun claudeAskLogReview(screen: String, ask: LoggedAsk?): Prompt? {
    ask ?: return null
    val rows = withoutClaudeChromeUnderDialog(stripUntrustedAnsi(sanitizeLivePaneText(screen))).lines()
        .map { it.trimEnd() }.dropLastWhile(String::isBlank)
    val footer = claudeAskFooterStart(rows)
    if (footer <= 0 || (0 until footer).any { claudeAskFooterAt(rows, it) }) return null
    val firstOpt = firstOptionRow(rows, footer)
    val (cleanRows, previewCol) = if (firstOpt < footer) {
        withoutLogPreviewBox(rows, maxOf(0, firstOpt - 4), footer)
    } else rows to null
    val effectiveWrapWidth = previewCol?.let { (it - 2).coerceAtLeast(20) } ?: claudeAskWrapWidth(cleanRows)
    val styledClean = alignStyledWindow(screen, rows)?.let { sRows ->
        if (previewCol != null) withoutLogPreviewBox(sRows, maxOf(0, firstOpt - 4), footer).first else sRows
    }
    val hasGreyAnsi = hasClaudeGreyAnsi(styledClean)
    val gutterTail = squash(cleanRows.take(firstOpt)
        .takeWhile { it.trimStart().startsWith("│") || it.isBlank() }
        .joinToString(" ") { it.trimStart().removePrefix("│").trim() })
    val shownOpts = buildList {
        var i = 0
        while (i < footer) {
            val m = LOG_OPTION_ROW.matchEntire(cleanRows[i])
            if (m == null) { i++; continue }
            var currentLabel = squash(m.groupValues[3])
            var lastRowLen = cleanRows[i].trimEnd().length
            var j = i + 1
            while (j < footer && LOG_OPTION_ROW.matchEntire(cleanRows[j]) == null) {
                val r = cleanRows[j]
                val t = r.trim()
                if (t.isEmpty() || !r.startsWith("   ") || CLAUDE_DIALOG_TOP_RULE.matches(r) ||
                    CLAUDE_CLIPPED_ACTION.matches(t) || CLAUDE_SINGLE_CLIP_COUNT.matches(t) ||
                    claudeAskFooterAt(cleanRows, j) || t.startsWith("ctrl+g ") || t.startsWith("Notes:")) break
                if (!isClaudeLabelContinuation(
                        plainRow = r,
                        styledRow = styledClean?.getOrNull(j),
                        hasAnsi = hasGreyAnsi,
                        currentLabel = currentLabel,
                        inDescription = false,
                        prevRowLen = lastRowLen,
                        wrapWidth = effectiveWrapWidth,
                    )) break
                currentLabel = "$currentLabel $t"
                lastRowLen = r.trimEnd().length
                j++
            }
            val (clean, byEllipsis) = parseLiveTruncatedLabel(currentLabel)
            add(ShownLogOpt(m.groupValues[1].trim(), m.groupValues[2].toInt(), clean, byEllipsis, lastRowLen))
            i = j
        }
    }
    val wrapWidth = effectiveWrapWidth
    val leadRows = cleanRows.take(firstOpt).filter { !CLAUDE_DIALOG_TOP_RULE.matches(it) && !claudeAskTab(it) }
    val isOptionContinuation = gutterTail.isEmpty() && shownOpts.firstOrNull()?.num?.let { it > 1 } == true &&
        leadRows.all { it.isBlank() || it.startsWith("   ") }
    // 2.2.19: the compact view may show one option and only the last word of the question.
    val compact = CLAUDE_COMPACT_ASK_INDICATOR.matches(rows[footer - 1].trim())
    val plainLead = if (gutterTail.length >= 12 || isOptionContinuation || compact) "" else squash(leadRows.joinToString(" "))
    val qTail = if (gutterTail.length >= 12 || compact) gutterTail else plainLead
    val nonMetaShown = shownOpts.filterNot { opt -> isClaudeTypeSomethingLabel(opt.label) || opt.label == "Chat about this" }
    val matches = ask.questions.withIndex().filter { (_, q) ->
        if (qTail.isNotEmpty() && !squash(q.question).endsWith(qTail)) return@filter false
        if (nonMetaShown.isNotEmpty() && !nonMetaShown.all { opt ->
                val logged = q.labels.getOrNull(opt.num - 1) ?: return@all false
                logLabelMatchesLive(logged, opt.label, opt.truncatedByEllipsis, opt.rowLength, wrapWidth)
            }) return@filter false
        qTail.length >= 12 && squash(q.question).endsWith(qTail) ||
            ((shownOpts.size >= 2 || compact) && nonMetaShown.isNotEmpty())
    }
    val (index, q) = matches.singleOrNull() ?: return null
    val heading = listOfNotNull(q.header).map { QBlock(QKind.HEADING, it) }
    val tabs = if (ask.questions.size > 1) {
        ask.questions.mapIndexed { i, it ->
            QTab(it.header?.take(25)?.trim()?.takeIf(String::isNotEmpty) ?: "Q${i + 1}", done = false, current = i == index)
        } + QTab("Submit", done = false, current = false, submit = true)
    } else emptyList()
    val nums = shownOpts.map { it.num }
    val focusList = shownOpts.filter { it.mark == "❯" || it.mark == "›" }.map { it.num.toString() }
    val completeOrderedOptions = nonMetaShown.size == q.labels.size && nonMetaShown.indices.all { i ->
        val opt = nonMetaShown[i]
        opt.num == i + 1 && logLabelMatchesLive(q.labels[i], opt.label, opt.truncatedByEllipsis, opt.rowLength, wrapWidth)
    }
    val allSequentialFromOne = !q.multi && qTail.length >= 12 && squash(q.question).endsWith(qTail) &&
        completeOrderedOptions &&
        nums.firstOrNull() == 1 && nums == (1..nums.last()).toList() && focusList.size == 1 &&
        nums.count { it <= q.labels.size } == q.labels.size
    if (allSequentialFromOne) {
        val liveChoices = q.labels.mapIndexed { i, label ->
            Choice(label, "${i + 1}", false, description = q.descriptions.getOrNull(i)?.takeIf(String::isNotBlank))
        } + buildList {
            if ((q.labels.size + 1) in nums) add(Choice("Type something.", "${q.labels.size + 1}", false))
            if ((q.labels.size + 2) in nums) add(Choice("Chat about this", "${q.labels.size + 2}", false))
        }
        return Prompt(
            q.question,
            liveChoices,
            selected = focusList.single(),
            region = rows,
            terminalReview = false,
            claudeAsk = true,
            parts = QuestionParts(tabs, heading + listOf(QBlock(QKind.TEXT, q.question))),
        )
    }
    val blocks = listOf(QBlock(QKind.TEXT, q.question)) + q.labels.mapIndexed { i, label ->
        QBlock(QKind.TEXT, "${i + 1}. $label" + (q.descriptions.getOrNull(i)?.takeIf(String::isNotBlank)?.let { " - $it" } ?: ""))
    }
    return Prompt(
        q.question,
        emptyList(),
        region = rows,
        terminalReview = true,
        claudeAsk = true,
        parts = QuestionParts(tabs, heading + blocks),
    )
}

private fun loggedQuestionMatchesLiveTail(tail: Prompt, q: LoggedQuestion): Boolean {
    if (q.multi != tail.multi) return false
    val tailText = squash(tail.shownParts().blocks.filter { it.text != QUESTION_CONTINUES_ABOVE_NOTE }.joinToString(" ") { it.text })
    if (tailText.length < 12 || !squash(q.question).endsWith(tailText)) return false
    val checkboxPrefix = Regex("""^\[[ xX✓✔]]\s+""")
    val liveLabels = tail.choices
        .filterNot { isTypedAnswerChoice(it.label) || it.label.equals("Chat about this", ignoreCase = true) }
        .map { parseLiveTruncatedLabel(it.label.replace(checkboxPrefix, "")) }
    return liveLabels.size == q.labels.size && liveLabels.indices.all { i ->
        val (live, truncated) = liveLabels[i]
        logLabelMatchesLive(q.labels[i], live, truncated)
    }
}

/** Enriches a live or recovered single-select Claude Ask prompt with full logged option descriptions when uniquely matched. */
internal fun enrichAskWithLog(card: Prompt, ask: LoggedAsk?): Prompt {
    if (ask == null || !card.claudeAsk || card.multi || card.terminalReview || card.choices.isEmpty() ||
        card.preview != null || (!card.recoveredClaudeAsk && !card.topOffScreen && !card.rebuiltTallDialog)) return card
    val cardQ = squash(card.question)
    val cardHasVisibleQ = cardQ.isNotEmpty() && cardQ != squash(QUESTION_CONTINUES_ABOVE_NOTE)
    val q = ask.questions.singleOrNull { q ->
        if (cardHasVisibleQ && !squash(q.question).endsWith(cardQ)) return@singleOrNull false
        squash(q.question) == cardQ ||
            (q.labels.size <= card.choices.size && q.labels.indices.all { i -> squash(card.choices[i].label) == squash(q.labels[i]) })
    } ?: return card
    val updated = card.choices.mapIndexed { i, c ->
        if (i < q.labels.size) c.copy(description = q.descriptions.getOrNull(i)?.takeIf(String::isNotBlank) ?: c.description)
        else c
    }
    return card.copy(choices = updated)
}

/**
 * 2.2.33: [card] with the whole text of its question when the screen has only the end of it and the log has one question
 * with that end and those options (on a slow link the log may still have the question before, with the same last words). Its options, its keys and the question it is compared by stay those of the screen.
 */
private fun withWholeText(card: Prompt, screen: String, ask: LoggedAsk?): Prompt {
    val end = squash(card.question)
    if (ask == null || !card.claudeAsk || card.preview != null || card.choices.isEmpty() || end.length < 12 || !claudeAskMissingHeader(screen)) return card
    val q = ask.questions.singleOrNull { squash(it.question).let { all -> all != end && all.endsWith(end) } && optionsOf(it, card) } ?: return card
    return card.copy(parts = card.shownParts().copy(blocks = listOf(QBlock(QKind.TEXT, q.question)))).withSpanOf(card)
}

/** Whether every option [card] shows is one of [q]'s, but for the row of a typed answer, Chat and the buttons. */
private fun optionsOf(q: LoggedQuestion, card: Prompt): Boolean {
    // The button has no number; a numbered "Submit" is an option.
    val live = card.choices.filterNot { it.keys == CLAUDE_CHECKBOX_ACTION || it.label in setOf("Submit", "Next") && it.keys.none(Char::isDigit) }
        .map { it.label.replace(CHECKBOX_LABEL, "") }
        .filterNot { isClaudeTypeSomethingLabel(it) || it == "Chat about this" }
        .map(::parseLiveTruncatedLabel)
    val found = live.count { (label, cut) -> q.labels.any { squash(it) == squash(label) || cut && squash(it).startsWith(squash(label)) } }
    // One row may hold what was typed instead of "Type something".
    val typed = if (card.choices.any { isClaudeTypeSomethingLabel(it.label.replace(CHECKBOX_LABEL, "")) }) 0 else 1
    return found > 0 && found >= live.size - typed
}

/** 2.2.15: [card] for a Claude pane, or the log's read-only card when [card] is missing or only the top-off review. */
internal fun withLoggedAskReview(card: Prompt?, screen: String, ask: LoggedAsk?, clipped: Boolean = false): Prompt? {
    // 2.2.19: options hidden by a short pane: the whole question, answered by [ClaudeCompactAsk.answer].
    ClaudeCompactAsk.card(screen, ask)?.let { return it }
    if (ClaudeCompactAsk.needsLog(screen)) {
        // Keep the visible choices readable while the log is in flight. Never guess a hidden row.
        val rows = stripAnsi(stripUntrustedAnsi(screen)).lines().map { it.trim() }
        val visible = when (claudeAskRevealKey(screen)) {
            "esc" -> listOf("A request is waiting for your answer.")
            "ctrl+end" -> rows.dropWhile { !CLAUDE_ASK_SINGLE_HEADER.matches(it) }.drop(1)
                .takeWhile { "Waiting for your answer (ctrl+end)" !in it }
            else -> rows.takeWhile { !CLAUDE_SINGLE_CLIP_COUNT.matches(it) }
        }
        val body = visible.joinToString("\n") { it.removePrefix("│").trim() }.trim()
        val note = if (clipped) "The start is not shown. Use the terminal keys to answer." else "Reading the whole question…"
        val blocks = listOf(QBlock(QKind.TEXT, note), QBlock(QKind.TEXT, body))
        return Prompt(body, emptyList(), region = rows, claudeAsk = true, terminalReview = true,
            topOffScreen = true, parts = QuestionParts(emptyList(), blocks))
    }
    val logReview = if (ask != null && (card == null || card.topOffScreen)) {
        claudeAskLogReview(screen, ask)
    } else {
        null
    }
    val reviewed = logReview ?: card?.let { enrichAskWithLog(it, ask) }?.let { withWholeText(it, screen, ask) }
    if (reviewed != null && (!reviewed.terminalReview || reviewed.choices.isNotEmpty())) {
        if (reviewed.claudeAsk && !reviewed.recoveredClaudeAsk && !reviewed.rebuiltTallDialog &&
            claudeAskMissingHeader(screen) &&
            // 2.2.33: not when the log shows that the whole question is on the card.
            ask?.questions.orEmpty().none { q -> squash(q.question).let { it == squash(reviewed.question) || reviewed.shownParts().blocks.any { b -> squash(b.text) == it } } } &&
            reviewed.shownParts().blocks.none { it.text == QUESTION_CONTINUES_ABOVE_NOTE }
        ) {
            val parts = reviewed.shownParts()
            return reviewed.copy(
                parts = parts.copy(blocks = listOf(QBlock(QKind.TEXT, QUESTION_CONTINUES_ABOVE_NOTE)) + parts.blocks),
            ).withSpanOf(reviewed)
        }
        return reviewed
    }
    if (reviewed == null || reviewed.topOffScreen || (reviewed.claudeAsk && reviewed.terminalReview && reviewed.choices.isEmpty())) {
        claudeTailAskWithVisibleOptions(screen, screen)?.let { tail ->
            if (logReview != null && reviewed === logReview) {
                val q = ask?.questions?.singleOrNull { loggedQuestionMatchesLiveTail(tail, it) }
                    ?.takeIf { squash(it.question) == squash(logReview.question) }
                if (q != null) {
                    val checkboxPrefix = Regex("""^\[[ xX✓✔]]\s+""")
                    val updatedChoices = tail.choices.map { c ->
                        val (stripped, truncated) = parseLiveTruncatedLabel(c.label.replace(checkboxPrefix, ""))
                        val matchIdx = q.labels.indices.firstOrNull { logLabelMatchesLive(q.labels[it], stripped, truncated) }
                        val desc = matchIdx?.let { q.descriptions.getOrNull(it)?.takeIf(String::isNotBlank) }
                        if (desc != null && c.description.isNullOrBlank()) c.copy(description = desc) else c
                    }
                    val logParts = logReview.shownParts()
                    val tailParts = tail.shownParts()
                    val headings = logParts.blocks.filter { it.kind == QKind.HEADING }
                    return tail.copy(
                        question = logReview.question,
                        choices = updatedChoices,
                        terminalReview = false,
                        claudeAsk = true,
                        parts = QuestionParts(
                            tabs = logParts.tabs.ifEmpty { tailParts.tabs },
                            blocks = headings + listOf(QBlock(QKind.TEXT, logReview.question)),
                        ),
                    ).withSpanOf(tail)
                }
            }
            return enrichAskWithLog(tail, ask)
        }
    }
    return reviewed
}

/**
 * 2.2.15: [p] as a read-only card that still lists every option it had ("1. Cat - Quiet and independent."),
 * so a question answered in Terminal can be read whole in the chat.
 */
internal fun Prompt.reviewKeepingOptions(rows: List<String> = emptyList()): Prompt {
    val base = shownParts()
    if (choices.isEmpty()) {
        // No parsed options (a typed answer row open, say): the dialog's numbered rows as they are drawn.
        val listed = mutableListOf<String>()
        for (r in rows) {
            val m = LOG_OPTION_ROW.matchEntire(r.trimEnd())
            if (m != null) listed += "${m.groupValues[2]}. ${m.groupValues[3].trim()}"
            else if (listed.isNotEmpty() && r.startsWith("     ") && r.isNotBlank()) listed[listed.lastIndex] += " " + r.trim()
        }
        // Options the card already lists (a preview's labels, say) are not listed twice; nor are rows of a drawn box.
        val stems = listed.map { it.substringAfter(". ").split(Regex("""\s{2,}|[│┌└]""")).first().trim() }
        if (listed.size < 2 || listed.any { '│' in it || '┌' in it } ||
            base.blocks.any { b -> listed.any { it in b.text } || stems.any { st -> b.text.trim() == st } })
            return copy(terminalReview = true)
        return copy(terminalReview = true, parts = base.copy(blocks = base.blocks + listed.map { QBlock(QKind.TEXT, it) }))
    }
    val listed = choices.map { c ->
        QBlock(QKind.TEXT, "${c.keys}. ${c.label}" + (c.description?.takeIf(String::isNotBlank)?.let { " - $it" } ?: ""))
    }
    return copy(choices = emptyList(), claudeCheckboxAction = null, terminalReview = true, parts = base.copy(blocks = base.blocks + listed))
}
