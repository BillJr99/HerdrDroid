package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.transcript.thisSession
import org.json.JSONObject

/** One option of a structured question read from an agent's session log. */
data class StructuredOption(
    val label: String,
    val note: String? = null,
)

/** One question step in a structured question call (single-question calls have one step). */
data class StructuredStep(
    val header: String? = null,
    val question: String,
    val options: List<StructuredOption>,
    val multi: Boolean = false,
)

/** Display-only label and note from the session log for one screen row key (never in Prompt equality). */
data class LogDisplayChoice(
    val label: String,
    val note: String? = null,
)

/**
 * 2.3.7: display-only question and option wording read from the session log. Kept on a non-constructor
 * var on [Prompt] ([Prompt.logDisplay], carried by [Prompt.withSpanOf]) so all comparisons, caches,
 * and key-sending guards continue using the live screen's [Prompt] verbatim.
 */
data class LogDisplayWords(
    val question: String,
    val choices: Map<String, LogDisplayChoice> = emptyMap(),
    val claude: Boolean = false,
)

/**
 * 2.3.7 slice 1: one small type for an open or answered question read from an agent's own record
 * (Claude AskUserQuestion, Oh My Pi ask). Screen reading stays for the live highlight, key sending,
 * and fallback when the log is absent or unreadable.
 */
data class StructuredQuestion(
    val callId: String,
    val question: String,
    val options: List<StructuredOption>,
    val multi: Boolean,
    val open: Boolean,
    val steps: List<StructuredStep> = listOf(StructuredStep(null, question, options, multi)),
    val lead: List<String> = emptyList(),
    val notes: List<String> = emptyList(),
    /** False when [callId] came from a fallback key instead of the log's real tool call id. */
    val realCallId: Boolean = false,
)

/**
 * 2.3.10: one staged step of one structured call, scoped by server, pane and the pane's verified
 * session. A fallback call id or a blank session cannot hold a draft.
 */
data class StructuredStepIdentity(
    val server: String,
    val pane: String,
    val session: String,
    val call: String,
    val step: Int,
)

internal fun StructuredQuestion.stepIdentity(server: String, pane: Pane, step: Int): StructuredStepIdentity? {
    val session = pane.namedSession?.takeIf { it.isNotBlank() } ?: return null
    if (!realCallId || callId.isBlank() || step !in steps.indices) return null
    return StructuredStepIdentity(server, pane.id, session, callId, step)
}

/** Every stagable step of this call on this pane, oldest first. */
internal fun StructuredQuestion.stepIdentities(server: String, pane: Pane): List<StructuredStepIdentity> =
    steps.indices.mapNotNull { stepIdentity(server, pane, it) }

internal fun StructuredQuestion.stepMatchesLive(step: Int, live: Prompt): Boolean {
    val expected = steps.getOrNull(step) ?: return false
    return StructuredQuestions.matchesQuestion(
        live,
        StructuredQuestion(callId, expected.question, expected.options, expected.multi, open = true,
            steps = listOf(expected), realCallId = realCallId),
    )
}

/**
 * Which step the live [prompt] shows. The styled tab bar decides between two steps with identical
 * wording; without a marked current tab, only one content match is accepted. Null when ambiguous.
 */
internal fun StructuredQuestion.liveStep(prompt: Prompt): Int? {
    val matches = steps.indices.filter { stepMatchesLive(it, prompt) }.toSet()
    val tabs = prompt.shownParts().tabs
    val marked = tabs.withIndex().filter { it.value.current }
    return when {
        marked.size == 1 && marked.single().index in steps.indices && marked.single().index in matches -> marked.single().index
        marked.isEmpty() && matches.size == 1 -> matches.single()
        else -> null
    }
}

/** What the session log says about a structured question call on a pane. */
sealed class LogQuestionState {
    /** The log has not been read, is missing, or is unreadable: keep screen-only fallback. */
    data object Unavailable : LogQuestionState()

    /** The log is readable and has no open question call (optionally noting the last answered one). */
    data class Clear(val lastAnswered: StructuredQuestion? = null) : LogQuestionState()

    /** The log is readable and has an open question call ([atSessionEnd] when it is the last session item). */
    data class Open(val question: StructuredQuestion, val atSessionEnd: Boolean = false, val queued: Boolean = false) : LogQuestionState()
}

private val LOG_CHECKBOX_PREFIX = Regex("""^(\[[ xX✓✔]\]\s+)""")

/** Question text to display, read aloud by TalkBack, or copy: log words when present, else screen. */
internal fun Prompt.displayQuestion(): String = logDisplay?.question ?: question

/** Structured question parts to draw or copy: log question wording when present, else [shownParts]. */
internal fun Prompt.displayParts(): QuestionParts {
    val display = logDisplay ?: return shownParts()
    val base = shownParts()
    // A queued picker's first heading is its position. Replace the whole question, not that heading.
    val updatedBlocks = if (codexQueued) {
        listOfNotNull(codexQueuePosition?.let { QBlock(QKind.HEADING, "Question $it") },
            QBlock(QKind.HEADING, display.question))
    } else if (display.claude) {
        val headings = base.blocks.filter { it.kind == QKind.HEADING }
        headings + listOf(QBlock(QKind.TEXT, display.question))
    } else {
        var replaced = false
        val mapped = base.blocks.map { b ->
            if (!replaced && b.kind == QKind.HEADING) {
                replaced = true
                b.copy(text = display.question)
            } else {
                b
            }
        }
        if (replaced) mapped else listOf(QBlock(QKind.TEXT, display.question)) + mapped.drop(1)
    }
    return base.copy(blocks = updatedBlocks)
}

/** Choice label to draw, read aloud by TalkBack, or copy: log label when matched, else screen label. */
internal fun Prompt.displayChoiceLabel(choice: Choice): String {
    val logged = logDisplay?.choices?.get(choice.keys)?.label ?: return choice.label
    val prefix = LOG_CHECKBOX_PREFIX.find(choice.label)?.value.orEmpty()
    return if (prefix.isNotEmpty() && !LOG_CHECKBOX_PREFIX.containsMatchIn(logged)) prefix + logged else logged
}

/** Choice note to draw under the option label: log note when present, else screen description. */
internal fun Prompt.displayChoiceNote(choice: Choice): String? =
    logDisplay?.choices?.get(choice.keys)?.note ?: choice.description

/** Matches session questions to live dialogs for display. */
internal object StructuredQuestions {
    private val WS = Regex("""\s+""")
    private val NUMBER_PREFIX = Regex("""^(\d{1,2}\.\s+)""")

    private fun norm(s: String): String = s.replace(WS, " ").trim()
    private fun alnum(s: String): String = buildString {
        s.forEach { if (it.isLetterOrDigit()) append(it.lowercaseChar()) }
    }

    fun isStructuredAgent(agent: String?): Boolean {
        val a = agent?.lowercase() ?: return false
        return a == "claude" || a == "omp" || a == "pi" || a == "codex" || isOpenCode(a)
    }

    /** Parses a Claude AskUserQuestion tool call input using [LoggedAsk.parse]. */
    fun fromClaudeAsk(callId: String, ask: LoggedAsk, open: Boolean): StructuredQuestion {
        val steps = ask.questions.map { q ->
            val opts = q.labels.mapIndexed { i, label ->
                StructuredOption(label, q.descriptions.getOrNull(i)?.takeIf(String::isNotBlank))
            }
            StructuredStep(q.header, q.question, opts, q.multi)
        }
        val first = steps.first()
        return StructuredQuestion(callId, first.question, first.options, first.multi, open, steps)
    }

    fun parseClaude(callId: String, input: String?, open: Boolean): StructuredQuestion? =
        LoggedAsk.parse(input)?.let { fromClaudeAsk(callId, it, open) }

    /**
     * Parses an Oh My Pi `ask` tool call input, reusing [OmpAskWhole.ofLog] for HTML forms and
     * also accepting structured JSON `questions` / `options` inputs.
     */
    fun parseOmp(callId: String, input: String?, open: Boolean): StructuredQuestion? {
        OmpAskWhole.ofLog(input)?.let { d ->
            val steps = d.questions.map { q ->
                val opts = q.options.filterNot(::isTypedAnswerChoice).map { StructuredOption(it, null) }
                StructuredStep(null, q.text, opts, q.boxes)
            }.filter { it.options.isNotEmpty() }
            if (steps.isNotEmpty()) {
                val first = steps.first()
                return StructuredQuestion(callId, first.question, first.options, first.multi, open, steps, d.lead, d.notes)
            }
        }
        return parseJson(callId, input, open, openCode = false)
    }

    private fun parseJson(callId: String, input: String?, open: Boolean, openCode: Boolean): StructuredQuestion? {
        val obj = runCatching { JSONObject(input ?: return null) }.getOrNull() ?: return null
        val qs = obj.optJSONArray("questions")
        val steps = if (qs != null) {
            (0 until qs.length()).mapNotNull { i -> parseJsonStep(qs.optJSONObject(i)) }
        } else {
            listOfNotNull(parseJsonStep(obj))
        }
        if (steps.isEmpty() || openCode && steps.size != qs?.length()) return null
        val first = steps.first()
        return StructuredQuestion(callId, first.question, first.options, first.multi, open, steps)
    }

    private fun parseJsonStep(q: JSONObject?): StructuredStep? {
        if (q == null) return null
        val text = q.optString("question").ifBlank { q.optString("prompt") }.takeIf(String::isNotBlank) ?: return null
        val optsArr = q.optJSONArray("options") ?: return null
        val opts = (0 until optsArr.length()).mapNotNull { j ->
            val raw = optsArr.opt(j)
            when (raw) {
                is JSONObject -> {
                    val label = raw.optString("label").ifBlank { raw.optString("text") }.takeIf(String::isNotBlank) ?: return@mapNotNull null
                    val note = raw.optString("description").ifBlank { raw.optString("note") }.takeIf(String::isNotBlank)
                    StructuredOption(label, note)
                }
                is String -> raw.takeIf(String::isNotBlank)?.let { StructuredOption(it, null) }
                else -> null
            }
        }
        if (opts.size < 2 || opts.size != optsArr.length()) return null
        val multi = q.optBoolean("multi", q.optBoolean("multiSelect", q.optBoolean("multiple")))
        val header = q.optString("header").ifBlank { q.optString("id") }.takeIf(String::isNotBlank)
        return StructuredStep(header, text, opts, multi)
    }

    /** Reads the current session's structured question state from live transcript items. */
    fun fromItems(agent: String?, items: List<Item>): LogQuestionState {
        val a = agent?.lowercase() ?: return LogQuestionState.Unavailable
        val session = items.thisSession()
        if (!isStructuredAgent(a)) return LogQuestionState.Unavailable
        val at = session.indexOfLast { item ->
            item is ToolItem && when {
                a == "claude" -> item.name == "AskUserQuestion"
                a == "omp" || a == "pi" -> item.name == "ask"
                isOpenCode(a) -> item.name == "question"
                a == "codex" -> item.name == "request_user_input" || item.name == "request_user_input_async"
                else -> false
            }
        }
        val call = session.getOrNull(at) as? ToolItem ?: return LogQuestionState.Clear(null)
        // Codex acknowledges a queued call immediately. The following user message closes it.
        val open = if (call.name == "request_user_input_async")
            call.state != ToolState.ERROR && session.drop(at + 1).none { it is UserItem }
        else call.state == ToolState.RUNNING
        val realCallId = !call.id.isNullOrBlank()
        val callId = call.id?.takeIf(String::isNotBlank) ?: call.key
        val parsed = when (a) {
            "claude" -> parseClaude(callId, call.input, open)
            "omp", "pi" -> parseOmp(callId, call.input, open)
            "codex" -> loggedAskOf(call.input)?.let { fromClaudeAsk(callId, it, open) }
            else -> parseJson(callId, call.input, open, openCode = true)
        }
        return when {
            open && parsed != null -> LogQuestionState.Open(parsed.copy(realCallId = realCallId),
                atSessionEnd = session.lastOrNull() === call,
                queued = a == "codex" && call.name == "request_user_input_async" && call.state == ToolState.OK)
            open -> LogQuestionState.Unavailable
            else -> LogQuestionState.Clear(parsed?.copy(realCallId = realCallId))
        }
    }

    /** True when [card] is an approval or agent control dialog that must remain untouched. */
    fun isApprovalOrControl(card: Prompt, agent: String?): Boolean {
        if (card.ompApproval || card.openCodePermission || card.piCall != null) return true
        if (card.updateAvailable || card.claudeModelControl || card.claudeExitControl ||
            card.claudeBackground || card.recoveredClippedApproval || card.limitNotice) return true
        if (card.claudeAsk || card.ompAsk != null || card.ompForm != null || card.codexQuestion || card.openCodeQuestionFrame != null) return false
        return card.approvalIdentity != null ||
            card.choices.any { isRefusalLabel(it.label) || grantsStandingPermission(it.label) }
    }

    /** True when [card] or [screen] shows a genuine agent dialog frame rather than plain chat text. */
    fun hasDialogFrame(card: Prompt, screen: String?, agent: String?): Boolean {
        if (card.openCodeForm || card.codexQuestion || selfFramed(card) || card.claudeAsk || card.dialogRows != null) return true
        if (isApprovalOrControl(card, agent)) return true
        if (screen != null && hasRealDialogSignal(screen, agent)) return true
        if (agent.equals("pi", true) && screen != null && activePiQuestion(screen, null) != null) return true
        return false
    }

    private fun bareChoiceLabel(label: String): String =
        norm(label.replace(LOG_CHECKBOX_PREFIX, ""))

    private fun isSpecialChoice(c: Choice): Boolean {
        if (c.keys == CodexQueuedQuestion.SKIP_KEYS || c.keys == CodexQueuedQuestion.OTHER_KEYS || c.keys == OPENCODE_FORM_CUSTOM) return true
        if (c.keys == CLAUDE_CHECKBOX_ACTION || c.keys == OmpAsk.SUBMIT || c.keys == "esc") return true
        val bare = bareChoiceLabel(c.label)
        if (isTypedAnswerChoice(bare)) return true
        if (c.keys.none(Char::isDigit) && bare in setOf("Submit", "Next", OmpAsk.SUBMIT_LABEL, OmpAsk.CANCEL_LABEL)) return true
        return false
    }

    private fun labelMatches(loggedLabel: String, liveLabel: String): Boolean {
        val log = norm(loggedLabel)
        val raw = norm(liveLabel)
        val cut = raw.endsWith("…") || raw.endsWith("...")
        val clean = raw.removeSuffix("…").removeSuffix("...").trimEnd()
        if (clean.isEmpty()) return false
        if (log == clean || alnum(log) == alnum(clean)) return true
        return cut && (log.startsWith(clean) || alnum(log).startsWith(alnum(clean)))
    }

    private fun stepMatchesCard(step: StructuredStep, card: Prompt): Boolean {
        val cardQ = alnum(card.question.replace(NUMBER_PREFIX, ""))
        val stepQ = alnum(step.question)
        val qMatches = cardQ.isNotEmpty() && (cardQ == stepQ || stepQ.endsWith(cardQ) || cardQ.endsWith(stepQ))
        val regular = card.choices.filterNot(::isSpecialChoice)
        val matchedOpts = regular.count { c ->
            val bare = bareChoiceLabel(c.label)
            step.options.any { o -> labelMatches(o.label, bare) }
        }
        val optsMatch = regular.isNotEmpty() && matchedOpts >= minOf(regular.size, step.options.size) && matchedOpts >= 2
        return qMatches || optsMatch
    }

    /** Exact normalized question wording check used when deciding if a stale card was already answered. */
    private fun questionWordsEqual(card: Prompt, q: StructuredQuestion): Boolean {
        val cardQ = alnum(card.question.replace(NUMBER_PREFIX, ""))
        return cardQ.isNotEmpty() && q.steps.any { alnum(it.question) == cardQ }
    }

    /** True when [card] matches any step of [q]. */
    fun matchesQuestion(card: Prompt, q: StructuredQuestion): Boolean =
        q.steps.any { stepMatchesCard(it, card) }

    /**
     * Point 2 + H1/H2: attaches display-only log words ([Prompt.logDisplay]) onto a copy of [card]
     * without changing any constructor field of [Prompt]. Regular rows match by position when row
     * counts are equal and every row fits; otherwise only a single unambiguous match is applied so
     * two cut rows with the same prefix never show the wrong label on a key.
     */
    fun applyOpen(card: Prompt, q: StructuredQuestion, agent: String?): Prompt {
        val a = agent?.lowercase() ?: return card
        if (card.terminalReview || card.claudeBackground || card.preview != null) return card
        val isTargetDialog = (a == "claude" && card.claudeAsk) ||
            ((a == "omp" || a == "pi") && card.ompAsk != null) ||
            (a == "codex" && card.codexQuestion) ||
            (isOpenCode(a) && card.openCodeQuestionFrame != null && card.shownParts().tabs.none { it.current && it.submit })
        if (!isTargetDialog) return card
        val regular = card.choices.filterNot(::isSpecialChoice)
        fun rowsMatch(step: StructuredStep) = regular.size == step.options.size &&
            regular.indices.all { i -> labelMatches(step.options[i].label, bareChoiceLabel(regular[i].label)) }
        val step = q.steps.singleOrNull { candidate ->
            if (a == "codex" || isOpenCode(a)) {
                candidate.multi == card.multi && labelMatches(candidate.question, card.question) &&
                    regular.isNotEmpty() && rowsMatch(candidate)
            } else stepMatchesCard(candidate, card)
        } ?: return card
        val choiceMap = mutableMapOf<String, LogDisplayChoice>()
        if (rowsMatch(step)) {
            regular.forEachIndexed { i, c ->
                val opt = step.options[i]
                choiceMap[c.keys] = LogDisplayChoice(opt.label, opt.note)
            }
        } else {
            regular.forEach { c ->
                val bare = bareChoiceLabel(c.label)
                val matches = step.options.filter { o -> labelMatches(o.label, bare) }
                if (matches.size == 1) {
                    val opt = matches[0]
                    choiceMap[c.keys] = LogDisplayChoice(opt.label, opt.note)
                }
            }
        }
        val display = LogDisplayWords(step.question, choiceMap, claude = a == "claude")
        return card.copy().withSpanOf(card).also { it.logDisplay = display }
    }

    /**
     * Point 3 + M2: builds a log-backed card shown with "Checking" when a single-step open question
     * call exists in the log while the terminal screen is unreadable for a moment. Returns null for
     * multi-step questions so the screen falls back to the unread card instead of guessing step 1.
     */
    fun toCheckingCard(q: StructuredQuestion, agent: String?): Prompt? {
        if (q.steps.size > 1) return null
        val step = q.steps.first()
        val blocks = buildList {
            step.header?.let { add(QBlock(QKind.HEADING, it)) }
            q.lead.forEach { add(QBlock(QKind.TEXT, it)) }
            add(QBlock(QKind.TEXT, step.question))
            q.notes.forEach { add(QBlock(QKind.TEXT, it)) }
        }
        val choices = step.options.mapIndexed { i, o ->
            val label = if (step.multi) "[ ] ${o.label}" else o.label
            Choice(label, (i + 1).toString(), pressEnter = false, description = o.note)
        }
        return Prompt(
            question = step.question,
            choices = choices,
            selected = null,
            multi = step.multi,
            parts = QuestionParts(emptyList(), blocks),
            claudeAsk = agent.equals("claude", true),
            logChecking = true,
        )
    }

    /**
     * Resolves [card] against [state]:
     * - Unavailable (Point 6): returns [card] unchanged.
     * - Open (Point 2 + H1/H2): attaches display-only log words onto matching live dialog.
     * - Clear (Points 4 & 5 + H3/H4): keeps any card while blocked; when unblocked drops stale
     *   answered cards only on equal question words, and drops only text without a real dialog frame.
     */
    fun resolve(
        card: Prompt?,
        state: LogQuestionState,
        agent: String?,
        blocked: Boolean,
        screen: String? = null,
    ): Prompt? = when (state) {
        LogQuestionState.Unavailable -> card
        is LogQuestionState.Open -> when {
            card == null -> null
            isApprovalOrControl(card, agent) -> card
            else -> applyOpen(card, state.question, agent)
        }
        is LogQuestionState.Clear -> when {
            card == null -> null
            // A queued Codex question stays open while the user writes about something else: its screen decides.
            blocked || card.codexQuestion || isApprovalOrControl(card, agent) -> card
            state.lastAnswered != null && questionWordsEqual(card, state.lastAnswered) -> null
            hasDialogFrame(card, screen, agent) -> card
            else -> null
        }
    }
}
