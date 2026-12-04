package com.billmongan.herdrdroid.herdr

import org.json.JSONObject

/*
 * 2.2.15 (Bill: "It still says the beginning of the question is too tall to render in 2.2.14 please fix and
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
internal data class LoggedQuestion(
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

private val LOG_OPTION_ROW = Regex("""^([❯›]|\s)\s*(\d{1,2})\.\s+(?:\[[ xX✓✔]]\s+)?(\S.*)$""")
private val WS = Regex("""\s+""")

private fun squash(s: String) = s.replace(WS, " ").trim()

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
    if (footer <= 0 || !CLAUDE_SINGLE_CLIP_COUNT.matches(rows[footer - 1].trim())) return null
    // The dialog's top is off: no tab row, no question start, no rule row in the shown part.
    if ((0 until footer).any { claudeAskTab(rows[it]) || CLAUDE_DIALOG_TOP_RULE.matches(rows[it]) && it < firstOptionRow(rows, footer) }) return null
    val firstOption = firstOptionRow(rows, footer)
    if (firstOption >= footer) return null
    // What is shown above the first numbered option: the question's last rows (in Claude's "│" gutter or
    // plain), or the wrapped label and description rows of an option whose numbered row is off screen.
    val lead = rows.take(firstOption).dropLastWhile(String::isBlank)
    val guttered = lead.isNotEmpty() && lead.all { it.startsWith("│") }
    val continuation = lead.isNotEmpty() && !guttered && lead.all { it.isBlank() || it.startsWith("   ") }
    val shownTail = if (continuation) "" else squash(lead.joinToString(" ") { it.removePrefix("│").trim() })
    val leadText = if (continuation) squash(lead.joinToString(" ")) else ""
    // Numbered option rows (with their wrapped label rows and descriptions under them) up to "Type something".
    val shown = mutableListOf<Pair<Int, String>>()
    for (i in firstOption until footer) {
        val m = LOG_OPTION_ROW.matchEntire(rows[i]) ?: continue
        shown += m.groupValues[2].toInt() to squash(m.groupValues[3])
    }
    val numbers = shown.map { it.first }
    if (numbers != (numbers.first()..numbers.last()).toList()) return null
    val firstShown = numbers.first()
    // The question's tail sits right above option 1; an option's continuation right above a later one.
    if (continuation != (firstShown > 1)) return null
    val checkbox = (firstOption until footer).any { CLAUDE_TABBED_CHECKBOX_ROW.containsMatchIn(rows[it]) }
    val candidates = ask.questions.withIndex().filter { (_, q) ->
        val n = q.labels.size
        // Every logged option shown with its number, then "Type something" right after the last one.
        val last = shown.firstOrNull { it.first == n + 1 } ?: return@filter false
        if (!last.second.startsWith("Type something")) return@filter false
        // Past "Type something" only Claude's own "Chat about this" row (numbered n + 2 below the rule).
        if (shown.any { it.first > n + 2 || it.first == n + 2 && it.second != "Chat about this" }) return@filter false
        if (q.multi != checkbox) return@filter false
        shown.filter { it.first <= n }.all { (k, text) ->
            val label = squash(q.labels[k - 1])
            label == text || text.isNotEmpty() && label.startsWith(text) && label.length > text.length
        } && (shownTail.isEmpty() || squash(q.question).endsWith(shownTail)) &&
            (!continuation || squash(optionText(q, firstShown - 2)).let { it.endsWith(leadText) && it.length > leadText.length })
    }
    val (index, q) = candidates.singleOrNull() ?: return null
    // An off-screen checkbox's state is not in the log: such a dialog is never drawn from it.
    if (continuation && q.multi) return null
    val whole = squash(q.question)
    val hidden = whole.substring(0, whole.length - shownTail.length).trim()
    if (lead.isNotEmpty() && !continuation && hidden.isEmpty()) return null
    val width = (rows.maxOf { it.length }).coerceAtLeast(20)
    val above = mutableListOf<String>()
    above += "\u001B[2m" + "─".repeat(width) + "\u001B[0m"
    above += if (ask.questions.size == 1) {
        val header = q.header ?: return null
        if (header.length > 25) return null
        " ☐ $header"
    } else {
        val tabs = ask.questions.mapIndexed { i, it ->
            val title = it.header ?: return null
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

private fun firstOptionRow(rows: List<String>, footer: Int): Int =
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
internal fun claudeAskLogReview(screen: String, ask: LoggedAsk?): Prompt? {
    ask ?: return null
    val rows = withoutClaudeChromeUnderDialog(stripUntrustedAnsi(sanitizeLivePaneText(screen))).lines()
        .map { it.trimEnd() }.dropLastWhile(String::isBlank)
    val footer = claudeAskFooterStart(rows)
    if (footer <= 0 || (0 until footer).any { claudeAskFooterAt(rows, it) }) return null
    val gutterTail = squash(rows.take(footer).takeWhile { it.startsWith("│") || it.isBlank() }
        .joinToString(" ") { it.removePrefix("│").trim() })
    val labelsShown = (0 until footer).mapNotNull { LOG_OPTION_ROW.matchEntire(rows[it])?.groupValues?.get(3)?.let(::squash) }
    val matches = ask.questions.filter { q ->
        gutterTail.length >= 12 && squash(q.question).endsWith(gutterTail) ||
            labelsShown.size >= 2 && labelsShown.filterNot { it.startsWith("Type something") || it == "Chat about this" }
                .let { shown -> shown.isNotEmpty() && shown.all { s -> q.labels.any { squash(it).startsWith(s) } } }
    }
    val q = matches.singleOrNull() ?: return null
    val blocks = listOf(QBlock(QKind.TEXT, q.question)) + q.labels.mapIndexed { i, label ->
        QBlock(QKind.TEXT, "${i + 1}. $label" + (q.descriptions.getOrNull(i)?.takeIf(String::isNotBlank)?.let { " - $it" } ?: ""))
    }
    val heading = listOfNotNull(q.header).map { QBlock(QKind.HEADING, it) }
    return Prompt(q.question, emptyList(), region = rows, terminalReview = true, claudeAsk = true,
        parts = QuestionParts(emptyList(), heading + blocks))
}

/** 2.2.15: [card] for a Claude pane, or the log's read-only card when [card] is missing or only the top-off review. */
internal fun withLoggedAskReview(card: Prompt?, screen: String, ask: LoggedAsk?): Prompt? =
    if (ask != null && (card == null || card.topOffScreen && card.choices.isEmpty())) claudeAskLogReview(screen, ask) ?: card else card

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
