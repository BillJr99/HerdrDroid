package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.lookBackoff

/**
 * 2.2.19: the logged question a card with hidden options was made from: its place in the call and the question itself.
 * Two cards with the same value ask the same thing, wherever the highlight or the ticks are.
 */
data class CompactAsk(val index: Int, val question: LoggedQuestion) {
    /** The rows as the arrows reach them: the options from 1, the typed row, then Next or Submit on a multi-select. */
    internal val typedRow: Int get() = question.labels.size + 1
    internal val actionRow: Int get() = question.labels.size + 2
    internal fun rowOf(c: Choice): Int? = if (c.keys == CLAUDE_CHECKBOX_ACTION) actionRow.takeIf { question.multi }
        else c.keys.toIntOrNull()?.takeIf { it in 1..typedRow }
}

/**
 * 2.2.19 (the user, 2026-12-17: "no refusals no failed renders"): a Claude question too tall for its pane, answered from
 * Chat. Claude Code 2.1.352 then hides options in one of two ways, both captured in captures/hd2219/compact-answer:
 *  - "↑ 3 more lines · +3 more options" over the footer, with the highlighted option and perhaps a neighbour drawn;
 *  - "↑ 1 more" and "↓ 3 more" rows inside the options list.
 * In both, an arrow moves the highlight one row, never past the ends, and the view follows it. So the whole question
 * comes from Claude's session log, and the screen proves which option is highlighted before anything is picked.
 */
internal object ClaudeCompactAsk {
    private val FOOTER = Regex("""^(?:↑/↓ to navigate · )?(?:←/→ to switch · )?(?:enter to (?:select|submit|confirm)|space to toggle)""" +
        """(?: · .+)? · esc to cancel$""", RegexOption.IGNORE_CASE)
    private val MORE = Regex("""^[↑↓] [1-9]\d* more$""")
    private val OPTION = Regex("""^(?: {2})?(?:([❯›↑↓]) | {2})(\d{1,2})\. (?:\[([ xX✓✔])] ?)?(.*)$""")
    private val ACTION = Regex("""^\s*([❯›])?\s*(Next|Submit)$""")
    private const val FOOTER_ROWS = 4

    /** The dialog's rows in a screen: [top] is its first row, [end] the row after its options, [footer]..[last] its key hints. */
    private class Frame(val top: Int, val end: Int, val footer: Int, val last: Int, val ruled: Boolean)

    /** One read of the dialog. [focus] is a row of [ask]; [ticks] only the boxes on screen; [typed] the text in the typed row. */
    class View(val ask: CompactAsk, val focus: Int, val ticks: Map<Int, Boolean>, val typed: String?,
        val action: String?, val region: CardRegion)

    /** A dialog that hides options, or with [any] every dialog: its key hints are the screen's last rows, and it says that there is more. */
    private fun frame(rows: List<String>, any: Boolean = false): Frame? {
        val last = rows.indexOfLast { it.isNotBlank() }
        if (last < 1) return null
        val footer = (last downTo maxOf(1, last - FOOTER_ROWS + 1)).firstOrNull { s ->
            FOOTER.matches(rows.subList(s, last + 1).joinToString(" ") { it.trim() })
        } ?: return null
        val rule = (footer - 1 downTo 0).firstOrNull { CLAUDE_DIALOG_TOP_RULE.matches(rows[it]) }
        val top = rule?.plus(1) ?: 0
        val under = (footer - 1 downTo top).firstOrNull { rows[it].isNotBlank() } ?: return null
        val compact = longAskRows(rows, under) || CLAUDE_COMPACT_ASK_INDICATOR.matches(rows[under].trim()) || any && CLAUDE_SCROLL_INDICATOR.matches(rows[under].trim())
        if (!compact && (rule == null || !any && (top..under).none { MORE.matches(rows[it].trim()) })) return null
        return Frame(top, if (compact) under else footer, footer, last, rule != null)
    }

    // In 2.1.358 the clipped single-choice dialog can start at the empty gutter between paragraphs.
    private fun longAskRows(rows: List<String>, under: Int): Boolean =
        under > 0 && rows.first().trim() == "│" && CLAUDE_SINGLE_CLIP_COUNT.matches(rows[under].trim()) &&
            rows.take(under).any { it.trimStart().startsWith("│ ") } &&
            rows.take(under).none { OPTION.matchEntire(it)?.groups?.get(3) != null }

    fun needsLog(screen: String): Boolean {
        if (claudeAskRevealKey(screen) != null) return true
        val rows = plainRows(screen)
        val f = frame(rows) ?: return false
        return longAskRows(rows, f.end)
    }

    private fun plainRows(screen: String): List<String> {
        val rows = cardRows(screen).map { stripAnsi(stripUntrustedAnsi(it)).trimEnd() }
        return rows.take(withoutClaudeChromeUnderDialog(rows.joinToString("\n")).lines().size)
    }

    /** A dialog that hides options, without the log: its [rows], the question text on screen, and whether that is all of it. */
    class Hidden(val rows: List<String>, val text: String, val whole: Boolean)

    fun hidden(screen: String): Hidden? {
        val rows = plainRows(screen)
        val f = frame(rows) ?: return null
        val body = rows.subList(f.top, f.end).dropWhile { it.isBlank() || claudeAskTab(it) }
        val text = body.takeWhile { !MORE.matches(it.trim()) && !OPTION.matches(it) && !ACTION.matches(it) }
            .filter { f.ruled || it.trimStart().startsWith("│") }
            .joinToString(" ") { it.trim().removePrefix("│").trim() }.trim()
        // Three rows off screen are the rule, the tab bar and a blank row: the question itself is whole.
        val off = CLAUDE_COMPACT_ASK_INDICATOR.matchEntire(rows[f.end].trim())?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return Hidden(rows.subList(f.top, f.last + 1).dropWhile(String::isBlank), text, text.isNotEmpty() && (f.ruled || off <= 3))
    }

    /** Letters and digits only: wraps, gutters and Claude's own markup never count. */
    private fun folded(s: String) = s.filter(Char::isLetterOrDigit)
    /** Typed text without its wraps, and without the tick Claude draws after its first row once it is answered. */
    private fun unspaced(s: String) = s.filterNot { it.isWhitespace() || it == '\u00a0' || it == '✔' }

    /**
     * The dialog in [screen] as exactly one question of [ask], with one highlighted row that the screen shows whole
     * enough to name; null otherwise. A highlighted option counts only by its number and the start of its own label.
     * With [any] the dialog need not hide anything ([typedAsk]).
     */
    fun view(screen: String, ask: LoggedAsk?, any: Boolean = false): View? {
        ask ?: return null
        val rows = plainRows(screen)
        val f = frame(rows, any) ?: return null
        var at = f.top
        var topShown = f.ruled
        while (at < f.end && (rows[at].isBlank() || claudeAskTab(rows[at]))) { if (rows[at].isNotBlank()) topShown = true; at++ }
        val first = (at until f.end).firstOrNull { MORE.matches(rows[it].trim()) || OPTION.matches(rows[it]) || ACTION.matches(rows[it]) } ?: return null
        val lead = folded(rows.subList(at, first).joinToString(""))
        val actionAt = (f.end - 1 downTo first).firstOrNull { rows[it].isNotBlank() }?.takeIf { ACTION.matches(rows[it]) }
        val options = (first until (actionAt ?: f.end)).mapNotNull { i -> OPTION.matchEntire(rows[i])?.let { i to it } }
        val numbers = options.map { it.second.groupValues[2].toInt() }
        if (numbers != numbers.distinct().sorted()) return null
        val long = longAskRows(rows, f.end)
        val found = ask.questions.withIndex().filter { (_, q) ->
            if (long && (q.multi || lead.length < 12 || numbers != (1..q.labels.size + 1).toList() ||
                    options.take(q.labels.size).any { (_, m) ->
                        m.groupValues[4].trim() != q.labels[m.groupValues[2].toInt() - 1].trim()
                    })) return@filter false
            val text = folded(q.question)
            val typedRow = q.labels.size + 1
            val named = options.count { it.second.groupValues[2].toInt() <= q.labels.size }
            (if (topShown) text == lead else text.endsWith(lead)) && (lead.isNotEmpty() || named > 0) &&
                q.multi == (actionAt != null) && numbers.all { it in 1..typedRow } && options.all { (_, m) ->
                    val n = m.groupValues[2].toInt()
                    // An empty typed row of a multi-select may have no box yet.
                    (m.groupValues[3].isNotEmpty() == q.multi || any && n == typedRow) &&
                        (n == typedRow || folded(m.groupValues[4]).let { it.isNotEmpty() && folded(q.labels[n - 1]).startsWith(it) })
                }
        }.singleOrNull() ?: return null
        val q = CompactAsk(found.index, found.value)
        val focused = options.filter { it.second.groupValues[1] in FOCUS }.map { it.second.groupValues[2].toInt() } +
            listOfNotNull(q.actionRow.takeIf { actionAt != null && ACTION.matchEntire(rows[actionAt])!!.groupValues[1].isNotEmpty() })
        val typed = options.lastOrNull()?.takeIf { it.second.groupValues[2].toInt() == q.typedRow }?.let { (i, m) ->
            (listOf(m.groupValues[4]) + rows.subList(i + 1, actionAt ?: f.end).takeWhile { it.isNotBlank() && !MORE.matches(it.trim()) })
                .joinToString(" ") { it.trim() }.trim().takeUnless { it.isEmpty() || isClaudeTypeSomethingLabel(it) }
        }
        return View(q, focused.singleOrNull() ?: return null,
            options.filter { it.second.groupValues[3].isNotEmpty() }.associate { it.second.groupValues[2].toInt() to it.second.groupValues[3].isNotBlank() },
            typed, actionAt?.let { ACTION.matchEntire(rows[it])!!.groupValues[2] },
            CardRegion(cardRows(screen).lastIndex - f.last, f.last - f.top + 1))
    }

    private val FOCUS = setOf("❯", "›")

    /** The whole question as a card to answer, when [screen] hides options of it and shows its highlight; else null. */
    fun card(screen: String, ask: LoggedAsk?): Prompt? {
        val reveal = claudeAskRevealKey(screen)
        val v = if (reveal == null) view(screen, ask) ?: return null else {
            val logged = ask?.questions?.singleOrNull()?.takeUnless { it.multi } ?: return null
            if (reveal == "ctrl+end") {
                val lead = plainRows(screen).dropLastWhile(String::isBlank).takeLastWhile { it.trimStart().startsWith("│") }
                    .dropLast(1).joinToString("") { folded(it) }
                if (lead.length < 12 || !folded(logged.question).startsWith(lead)) return null
            }
            View(CompactAsk(0, logged), 0, emptyMap(), null, null, CardRegion(0, cardRows(screen).size))
        }
        val q = v.ask.question
        fun tick(n: Int) = if (!q.multi) "" else when (v.ticks[n]) { true -> "[✔] "; false -> "[ ] "; null -> "" }
        val choices = q.labels.mapIndexed { i, label ->
            Choice(tick(i + 1) + label, "${i + 1}", false, description = q.descriptions.getOrNull(i)?.takeIf(String::isNotBlank))
        } + Choice("Type something else", "${v.ask.typedRow}", false)
        val several = checkNotNull(ask).questions.size > 1
        val tabs = if (several) ask.questions.mapIndexed { i, it ->
            QTab(it.header?.take(25)?.trim()?.takeIf(String::isNotEmpty) ?: "Q${i + 1}", done = false, current = i == v.ask.index)
        } + QTab("Submit", done = false, current = false, submit = true) else emptyList()
        return Prompt(q.question, choices,
            selected = if (v.focus == 0) null else if (v.focus == v.ask.actionRow) CLAUDE_CHECKBOX_ACTION else v.focus.toString(),
            multi = q.multi, claudeAsk = true, compactAsk = v.ask,
            claudeCheckboxAction = v.action?.let { Choice(it, CLAUDE_CHECKBOX_ACTION, false) },
            parts = QuestionParts(tabs, listOfNotNull(q.header).map { QBlock(QKind.HEADING, it) } + QBlock(QKind.TEXT, q.question)))
    }

    /** One fresh read: the dialog (null when it is not this view any more) and the check the next keys go under. */
    class Look(val view: View?, val guard: CardGuard, val revealKey: String?)

    /** What the answer needs: keys sent under a screen check, a fresh read (null when it failed or the pane changed), a wait. */
    class Io(val send: suspend (CardInput, CardGuard) -> Unit, val look: suspend () -> Look?, val pause: suspend (Long) -> Unit)

    /** [sent]: the answer went and Claude showed it. [note]: what to tell the user, a refusal when not [sent]. */
    class Outcome(val sent: Boolean, val note: String)

    /**
     * Answers row [goal] of [want], with [text] for the typed row. Each step goes under the check of the read before it:
     *  1. arrows to the row, then reads until the highlight is on it (a lost arrow is corrected, at most [ROUNDS] times);
     *  2. for the typed row, the text without Enter, then a read that shows exactly that text there;
     *  3. Space for a multi-select's option, else Enter, once and only on the confirmed row; then reads that show it took.
     * Whatever is not confirmed stops it with nothing more sent. [replace] is the earlier answer the typed row may hold,
     * which is emptied first; any other text there is left alone.
     */
    suspend fun answer(want: CompactAsk, goal: Int, text: String?, io: Io, replace: String? = null): Outcome {
        val name = when (goal) {
            want.actionRow -> "Next or Submit"
            want.typedRow -> "the typed answer row"
            else -> "\"${want.question.labels[goal - 1].take(40)}\""
        }
        fun ours(l: Look?): View? = l?.view?.takeIf { it.ask == want }
        suspend fun until(ok: (Look) -> Boolean): Pair<Look?, Boolean> {
            var l: Look? = null
            // 2.3.24: the first look is at once; a retry waits about 50, 100, 200, 300 ms.
            repeat(READS) { n ->
                io.pause(lookBackoff(n))
                l = io.look()
                if (l?.let(ok) == true) return l to true
            }
            return l to false
        }
        // A redraw between the read and the key is refused on the computer and nothing goes: read again, and send only
        // if the very same state shows.
        suspend fun press(input: CardInput, at: Look) {
            try { io.send(input, at.guard) } catch (e: CardChanged) {
                // 2.3.24: a card-change refusal waits the redraw gap and looks again, as before.
                io.pause(READ_GAP_MS)
                val again = io.look() ?: throw e
                val was = ours(at) ?: throw e
                val v = ours(again) ?: throw e
                if (v.focus != was.focus || v.typed != was.typed || v.ticks != was.ticks) throw e
                io.send(input, again.guard)
            }
        }
        val lost = Outcome(false, "Not sent. The screen did not show $name highlighted, so nothing was picked.")

        val first = io.look() ?: return lost
        var now: Look? = if (first.revealKey != null) {
            // Esc on the question cancels it. Check the entire overlay, send once, then prove the exposed row.
            io.send(CardInput.Keys(listOf(first.revealKey)), first.guard)
            until { it.view != null }.first
        } else first
        for (round in 1..ROUNDS) {
            val v = ours(now) ?: return lost
            val steps = goal - v.focus
            if (steps == 0) break
            press(CardInput.Keys(List(kotlin.math.abs(steps)) { if (steps > 0) "down" else "up" }), checkNotNull(now))
            val (read, there) = until { ours(it)?.focus == goal }
            if (!there && (ours(read) ?: return lost).focus == v.focus) return lost
            now = read
        }
        var v = ours(now)?.takeIf { it.focus == goal } ?: return lost

        if (text != null) {
            fun holds(l: Look?) = ours(l)?.let { it.focus == goal && it.typed != null && unspaced(it.typed) == unspaced(text) } == true
            if (v.typed != null && !holds(now)) {
                if (replace == null || unspaced(v.typed.orEmpty()) != unspaced(replace))
                    return Outcome(false, "Not sent. Claude's answer field already holds other text. Clear it first.")
                // Ctrl+U empties one drawn row of a wrapped answer (captured live), so it goes once for each.
                for (row in 1..CLEARS) {
                    val was = unspaced(v.typed ?: break)
                    press(CardInput.Keys(listOf("ctrl+u")), checkNotNull(now))
                    val (read, less) = until { l ->
                        ours(l)?.let { r -> r.focus == goal && unspaced(r.typed.orEmpty()).let { it.length < was.length && was.startsWith(it) } } == true
                    }
                    if (!less) return Outcome(false, "Not sent. The earlier answer in Claude's answer field could not be cleared. Clear it first.")
                    now = read
                    v = checkNotNull(ours(read))
                }
                if (v.typed != null) return Outcome(false, "Not sent. The earlier answer in Claude's answer field could not be cleared. Clear it first.")
            }
            if (v.typed == null) {
                press(CardInput.Text(text, enter = false), checkNotNull(now))
                val (read, shown) = until(::holds)
                if (!shown) return Outcome(false, TEXT_UNSEEN)
                now = read
                v = checkNotNull(ours(read))
            }
        }

        val toggle = want.question.multi && goal < want.typedRow
        press(CardInput.Keys(listOf(if (toggle) "space" else "enter")), checkNotNull(now))
        val ticked = v.ticks[goal] != true
        var gone = 0
        val (_, took) = until { l ->
            val after = ours(l)
            when {
                toggle -> after != null && after.focus == goal && after.ticks[goal] == ticked
                // Twice in a row: a half-drawn screen is not an answered question.
                after == null -> ++gone == 2
                else -> { gone = 0; want.question.multi && text != null && after.focus == want.actionRow && after.ticks[goal] != false }
            }
        }
        if (!took) return Outcome(false, UNCONFIRMED)
        return Outcome(true, when {
            toggle -> (if (ticked) "Ticked " else "Unticked ") + name
            want.question.multi && text != null -> "Added your answer"
            goal == want.actionRow -> "Moved on"
            text != null -> "Answered: ${text.take(40)}"
            else -> "Answered: ${want.question.labels[goal - 1].take(40)}"
        })
    }

    internal const val UNCONFIRMED = "Couldn't confirm that Claude took the answer. Check the question before you answer again."
    /** The end of the note of a highlight that did not come. */
    internal const val ROW_UNSEEN = "highlighted, so nothing was picked."
    internal const val TEXT_UNSEEN = "Couldn't confirm the typed answer on screen, so Enter was not pressed. The text may be in Claude's answer field."
    private const val ROUNDS = 3
    private const val CLEARS = 24
    private const val READS = 12
    private const val READ_GAP_MS = 200L
}

/**
 * 2.2.32 (the user: "I tried to type that as an answer to the first question but it said that it couldn't verify the
 * pane"): this card's question for an answer typed into [choice], Claude's last row, so that [ClaudeCompactAsk.answer]
 * types it. That path reads text that wraps over several rows and a menu that the text pushes off the screen; the
 * one-row editor could do neither and refused. Null where that editor still applies: a short change of an earlier
 * answer, and the older menus with a Chat row under the typed one.
 */
internal fun Prompt.typedAsk(choice: Choice?, text: String): CompactAsk? {
    if (loneCheckbox || !claudeAsk || terminalReview || choice == null || choice != choices.lastOrNull() ||
        !isTypedAnswerChoice(choice.label) || choice.keys != "${choices.size}" || isClaudeTypeSomethingLabel(text)) return null
    val earlier = claudeWriteIn
    if (earlier != null && maxOf(claudeWriteInUnits(text), claudeWriteInUnits(earlier)) <= claudeWriteInMax) return null
    return CompactAsk(0, LoggedQuestion(null, question, claudeCheckboxAction != null,
        choices.dropLast(1).map { it.label.replace(TICK_BOX, "") }))
}

private val TICK_BOX = Regex("""^\[[ xX✓✔]] ?""")

/** An overlay must still cover the live screen when the guarded key is sent. */
internal fun claudeAskRevealKey(screen: String): String? {
    val rows = stripAnsi(stripUntrustedAnsi(screen)).lines().map { it.trim() }.dropLastWhile(String::isEmpty)
    val last = rows.lastOrNull() ?: return null
    if (last.startsWith("│") && "Waiting for your answer (ctrl+end) ↓" in last &&
        rows.any { CLAUDE_ASK_SINGLE_HEADER.matches(it) }) return "ctrl+end"
    if (last != "enter to open · esc to close") return null
    val title = rows.indexOfLast { it == "Notifications" }
    if (title < 1 || !rows[title - 1].matches(Regex("▔{8,}")) ||
        rows.getOrNull(title + 1) != "A request is waiting for your answer. It shows once this list closes.") return null
    val body = rows.subList(title + 2, rows.lastIndex)
    return "esc".takeIf { body.count { it.startsWith("❯ • ") } == 1 && body.none { claudeAskFooter(it) } }
}
