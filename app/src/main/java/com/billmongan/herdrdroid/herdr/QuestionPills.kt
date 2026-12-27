package com.billmongan.herdrdroid.herdr

/**
 * 2.2.0 (the user: "let me click on the pill buttons for multi question menus to go back to prior
 * questions or forth to other questions to revise before submitting"): a tap on a question pill
 * moves the agent's own multi-question dialog to that question, with the dialog's own navigation
 * keys, and nothing else.
 *
 * Claude Code's AskUserQuestion and OpenCode's native form show pills in the app.
 * Its footer says "Tab/Arrow keys to navigate", and the styled captures in
 * screens/claude/captured-2.1.329/styled (Right once and twice without answering, Left back, Left
 * back to an answered question with its answer still ticked) show Left and Right move one tab at a
 * time without answering. Codex's question overlay names only the question it shows ("Question
 * 1/2"), and Hermes's clarify batch has no tab bar to address from these controls.
 *
 * Navigation never sends Enter, Esc, Space or a digit. It uses Left or Right for Claude and Tab
 * for OpenCode, from the tab the live screen marks as current. The Submit pill only moves to the
 * review step; its Submit answers button still needs its own tap.
 */
internal object QuestionPills {
    /** Whether [agent]'s pills can be tapped at all: Claude multi-question dialogs or Codex request_user_input cards. */
    fun tappable(agent: String?, p: Prompt): Boolean =
        (agent.equals("claude", true) || (agent.equals("codex", true) && p.codexQuestion) || (isOpenCode(agent) && p.openCodeForm)) &&
            !p.terminalReview && p.shownParts().tabs.size >= 2

    /** Claude's keys from tab [from] to tab [to]: Right to go forward, Left to go back, one per tab. */
    fun claudeKeys(from: Int, to: Int): List<String> =
        if (to >= from) List(to - from) { "right" } else List(from - to) { "left" }

    /** The tab bar of a live read: the tabs, and whether a styled read marked the current one. */
    data class Bar(val tabs: List<QTab>, val marked: Boolean) {
        val current: Int get() = tabs.indexOfFirst { it.current }
        val titles: List<String> get() = tabs.map { it.title }
    }

    private val CODEX_PILL_PROGRESS = Regex("""^Question ([1-9]\d*)/([1-9]\d*)\b""")

    private fun codexBar(rows: List<String>): Bar? {
        val line = rows.lastOrNull { CODEX_PILL_PROGRESS.containsMatchIn(it.trim()) }?.trim() ?: return null
        val m = CODEX_PILL_PROGRESS.find(line) ?: return null
        val cur = m.groupValues[1].toIntOrNull() ?: return null
        val total = m.groupValues[2].toIntOrNull() ?: return null
        if (total < 2 || cur !in 1..total || rows.none { it.contains("←/→ to navigate questions") }) return null
        return Bar((1..total).map { idx -> QTab("Q$idx", done = false, current = idx == cur) }, marked = true)
    }

    /** The last tab bar on [text] (as [stripAnsi] gives it, with [TAB_CURRENT_MARK] kept), or null. */
    fun bar(text: String): Bar? {
        val rows = stripAnsi(unwrapClaudeAskBar(text)).lines().takeLast(if (isVerifiedTallAsk(text)) TALL_DIALOG_MAX_LINES else 80)
        // A plain bar needs its dialog's top rule above it; a prose look-alike must not displace the real bar.
        val line = rows.withIndex().lastOrNull { (i, r) -> liveTabBarAt(rows, i) { it.trim() } }?.value
        if (line != null) {
            val tabs = parseTabBar(line.trim())?.first ?: return null
            return Bar(tabs, line.indexOf(TAB_CURRENT_MARK) >= 0 && tabs.count { it.current } == 1)
        }
        return codexBar(rows)
    }

    private const val GONE = "the question is no longer on screen"
    private const val NO_BAR = "the question steps are no longer on screen"
    private const val NO_MARK = "the app couldn't see which question is shown"
    private const val TYPED_ROW = "the highlight is on the typed-answer row"
    private val PASSING = setOf(GONE, NO_BAR, NO_MARK)

    sealed interface Plan {
        data class Send(val keys: List<String>, val from: Int, val to: Int) : Plan
        /** The dialog already shows that question: nothing to send. */
        object Already : Plan
        data class Refuse(val why: String) : Plan
        /** 2.2.13 (the user: "it shouldn't be rejecting my commands"): the screen shows another question now; nothing is sent and the card shows it. */
        object Changed : Plan
    }

    /**
     * What a tap on pill [to] (titled [title]) of the card [shown] sends, from a live read: [text]
     * (stripped of styles, mark kept) and [fresh] (the card read from it). Refuses unless the live
     * dialog is the one the card was shown for, its current tab is marked, and the focused row is
     * not the free-text row (where Left and Right would move the text cursor instead).
     */
    fun plan(agent: String?, shown: Prompt, to: Int, title: String, text: String?, fresh: Prompt?): Plan {
        if (!tappable(agent, shown)) return Plan.Refuse("this agent's question steps are for display only")
        val shownTabs = shown.shownParts().tabs
        if (to !in shownTabs.indices || shownTabs[to].title != title) return Plan.Refuse("that step is not on this card")
        if (text == null || fresh == null) return Plan.Refuse(GONE)
        if (isOpenCode(agent)) {
            if (!cardAnswerStillFits(shown, fresh) || !fresh.openCodeForm) return Plan.Changed
            val tabs = fresh.shownParts().tabs
            val from = tabs.withIndex().singleOrNull { it.value.current }?.index
                ?: return Plan.Refuse(NO_MARK)
            if (from == to) return Plan.Already
            return Plan.Send(List((to - from + tabs.size) % tabs.size) { "tab" }, from, to)
        }
        if (claudeUsageOpen(text)) return Plan.Refuse("a usage screen is open")
        if (claudeQuestionBehindDraft(text)) return Plan.Refuse("text is typed in the input box")
        if (!cardAnswerStillFits(shown, fresh)) return Plan.Changed
        val bar = bar(text) ?: return Plan.Refuse(NO_BAR)
        if (bar.titles != shownTabs.map { it.title }) return Plan.Changed
        if (!bar.marked) return Plan.Refuse(NO_MARK)
        val from = bar.current
        if (from == to) return Plan.Already
        if (focusOnTypedRow(fresh)) return Plan.Refuse(TYPED_ROW)
        return Plan.Send(claudeKeys(from, to), from, to)
    }

    /**
     * Whether the dialog's highlight is unknown or on its free-text row ("Type something.", or the
     * row just above "Chat about this", where typed text replaces the label).
     */
    internal fun focusOnTypedRow(p: Prompt): Boolean {
        if (p.claudeCheckboxAction?.keys == p.selected && p.selected != null) return false
        val focus = p.choices.indexOfFirst { it.keys == p.selected }
        if (focus < 0) return true
        val label = p.choices[focus].label
        if (isTypedAnswerChoice(label) && !CHAT_ROW.matches(label.trim())) return true
        if (p.claudeCheckboxAction != null && isCheckbox(label)) return false
        return p.preview == null && p.choices.getOrNull(focus + 1)?.label?.trim()?.let(CHAT_ROW::matches) == true
    }

    private val CHAT_ROW = Regex("""^chat about this\.?$""", RegexOption.IGNORE_CASE)

    private fun stepPromptText(p: Prompt): String =
        p.shownParts().heading?.trim().orEmpty().ifEmpty { p.question.trim() }

    /**
     * Whether the read after the keys shows tab [to] of the same dialog: the same tab titles, the
     * styled mark on [to], and its question. A question's text is [known] when the app saw that
     * tab before, and must match; otherwise it must differ from [origin], the question the keys
     * left. The review step must offer its Submit answers button.
     */
    fun landed(titles: List<String>, to: Int, text: String?, after: Prompt?, origin: String?, known: String?): Boolean {
        if (text == null || after == null || after.terminalReview) return false
        if (after.openCodeForm) {
            val tabs = after.shownParts().tabs
            return tabs.map { it.title } == titles && tabs.withIndex().singleOrNull { it.value.current }?.index == to &&
                (known == null || tabs[to].submit || stepPromptText(after) == known)
        }
        val bar = bar(text) ?: return false
        if (bar.titles != titles || !bar.marked || bar.current != to) return false
        val heading = stepPromptText(after)
        if (bar.tabs[to].submit) return after.choices.any { it.label.trim().equals("Submit answers", true) }
        if (heading.isEmpty()) return false
        return if (known != null) heading == known else heading != origin?.trim()
    }

    /** The outcome of a tap, for the card's note and the log. */
    sealed interface Outcome {
        data class Moved(val to: Int, val keys: List<String>) : Outcome
        object Already : Outcome
        data class Refused(val why: String) : Outcome
        /** Nothing was sent: the screen shows another question; the card is brought up to it. */
        object Changed : Outcome
        /** Keys went, but the screen did not show the tapped question; no more keys were sent. */
        data class Missed(val to: Int, val keys: List<String>) : Outcome
    }

    /**
     * One tap, end to end: [read] the live screen (null when the card's pane, server or occupant
     * changed, or the read failed), [plan], [send] the keys once, then read again up to [tries]
     * times (with [pause] between) until the tapped question shows. [headings] remembers each
     * tab's question for this dialog, so returning to one is checked against what it showed.
     */
    suspend fun move(
        agent: String?, shown: Prompt, to: Int, title: String,
        headings: MutableMap<Int, String>,
        read: suspend () -> String?,
        detect: (String) -> Prompt?,
        stillCurrent: () -> Boolean,
        send: suspend (List<String>) -> Unit,
        pause: suspend () -> Unit = {},
        tries: Int = 4,
    ): Outcome {
        var fresh: Prompt? = null
        // 2.2.32: a screen that moved or was read half drawn is read again before the tap is refused.
        suspend fun look(): Plan {
            var p: Plan = Plan.Refuse(GONE)
            for (n in 0..tries) {
                if (n > 0) pause()
                val text = read()
                fresh = text?.let(detect)
                p = plan(agent, shown, to, title, text, fresh)
                if (p !is Plan.Refuse || p.why !in PASSING || !stillCurrent()) break
            }
            return p
        }
        /** Whether [keys] went: false when the computer's check found another screen than the last read. */
        suspend fun went(keys: List<String>): Boolean = try { send(keys); true } catch (e: CardChanged) { false }
        var next = look()
        // Left and Right move the text cursor in the typed-answer row, so the highlight goes one row up first.
        if (next is Plan.Refuse && next.why == TYPED_ROW && fresh?.let { p -> p.choices.indexOfFirst { it.keys == p.selected } > 0 } == true &&
            stillCurrent() && went(listOf("up"))) { pause(); next = look() }
        when (val p = next) {
            is Plan.Refuse -> return Outcome.Refused(p.why)
            Plan.Changed -> return Outcome.Changed
            Plan.Already -> return Outcome.Already
            is Plan.Send -> {
                val origin = stepPromptText(checkNotNull(fresh)).ifEmpty { null }
                if (origin != null && !shown.shownParts().tabs[p.from].submit) headings.putIfAbsent(p.from, origin)
                if (!stillCurrent()) return Outcome.Refused("the pane changed")
                if (!went(p.keys)) {
                    // Nothing went. The same step still on screen takes the same keys; anything else is left alone.
                    pause()
                    if (look() != p || !stillCurrent()) return Outcome.Changed
                    send(p.keys)
                }
                val titles = shown.shownParts().tabs.map { it.title }
                repeat(tries) {
                    pause()
                    if (!stillCurrent()) return Outcome.Missed(to, p.keys)
                    val after = read()
                    val card = after?.let(detect)
                    if (landed(titles, to, after, card, origin, headings[to])) {
                        card?.let(::stepPromptText)?.takeIf { it.isNotEmpty() && !shown.shownParts().tabs[to].submit }
                            ?.let { headings[to] = it }
                        return Outcome.Moved(to, p.keys)
                    }
                }
                return Outcome.Missed(to, p.keys)
            }
        }
    }
}
