package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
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
)

/** What the session log says about a structured question call on a pane. */
sealed class LogQuestionState {
    /** The log has not been read, is missing, or is unreadable: keep screen-only fallback. */
    data object Unavailable : LogQuestionState()

    /** The log is readable and has no open question call (optionally noting the last answered one). */
    data class Clear(val lastAnswered: StructuredQuestion? = null) : LogQuestionState()

    /** The log is readable and has an open question call. */
    data class Open(val question: StructuredQuestion) : LogQuestionState()
}

/** Extracts, matches, and applies [StructuredQuestion] records for Claude and Oh My Pi. */
internal object StructuredQuestions {
    private val WS = Regex("""\s+""")
    private val CHECKBOX_PREFIX = Regex("""^(\[[ xX✓✔]\]\s+)""")
    private val NUMBER_PREFIX = Regex("""^(\d{1,2}\.\s+)""")

    private fun norm(s: String): String = s.replace(WS, " ").trim()
    private fun alnum(s: String): String = buildString {
        s.forEach { if (it.isLetterOrDigit()) append(it.lowercaseChar()) }
    }

    fun isStructuredAgent(agent: String?): Boolean {
        val a = agent?.lowercase() ?: return false
        return a == "claude" || a == "omp" || a == "pi"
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
        val obj = runCatching { JSONObject(input ?: return null) }.getOrNull() ?: return null
        val qs = obj.optJSONArray("questions")
        val steps = if (qs != null) {
            (0 until qs.length()).mapNotNull { i -> parseOmpJsonStep(qs.optJSONObject(i)) }
        } else {
            listOfNotNull(parseOmpJsonStep(obj))
        }
        if (steps.isEmpty()) return null
        val first = steps.first()
        return StructuredQuestion(callId, first.question, first.options, first.multi, open, steps)
    }

    private fun parseOmpJsonStep(q: JSONObject?): StructuredStep? {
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
        if (opts.size < 2) return null
        val multi = q.optBoolean("multi", q.optBoolean("multiSelect", false))
        val header = q.optString("header").ifBlank { q.optString("id") }.takeIf(String::isNotBlank)
        return StructuredStep(header, text, opts, multi)
    }

    /** Reads the current session's structured question state from live transcript items. */
    fun fromItems(agent: String?, items: List<Item>): LogQuestionState {
        val a = agent?.lowercase() ?: return LogQuestionState.Unavailable
        val session = items.thisSession()
        val callName = when (a) {
            "claude" -> "AskUserQuestion"
            "omp", "pi" -> "ask"
            else -> return LogQuestionState.Unavailable
        }
        val call = session.lastOrNull { it is ToolItem && it.name == callName } as? ToolItem
            ?: return LogQuestionState.Clear(null)
        val open = call.state == ToolState.RUNNING
        val callId = call.id?.takeIf(String::isNotBlank) ?: call.key
        val parsed = if (a == "claude") parseClaude(callId, call.input, open) else parseOmp(callId, call.input, open)
        return when {
            open && parsed != null -> LogQuestionState.Open(parsed)
            open -> LogQuestionState.Unavailable
            else -> LogQuestionState.Clear(parsed)
        }
    }

    /** True when [card] is an approval or agent control dialog that Point 5 must leave untouched. */
    fun isApprovalOrControl(card: Prompt, agent: String?): Boolean {
        if (card.ompApproval || card.piCall != null) return true
        if (card.updateAvailable || card.claudeModelControl || card.claudeExitControl ||
            card.claudeBackground || card.recoveredClippedApproval) return true
        if (card.claudeAsk || card.ompAsk != null || card.ompForm != null) return false
        return card.approvalIdentity != null ||
            card.choices.any { isRefusalLabel(it.label) || grantsStandingPermission(it.label) }
    }

    private fun bareChoiceLabel(label: String): String =
        norm(label.replace(CHECKBOX_PREFIX, ""))

    private fun isSpecialChoice(c: Choice): Boolean {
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

    /** True when [card] matches any step of [q]. */
    fun matchesQuestion(card: Prompt, q: StructuredQuestion): Boolean =
        q.steps.any { stepMatchesCard(it, card) }

    /**
     * Point 2: merges an open log [q] into a live screen-parsed [card], supplying the log's full
     * question wording and option labels/notes while preserving live screen highlight, keys,
     * checkboxes, extra UI rows, and span/dialogRows.
     */
    fun applyOpen(card: Prompt, q: StructuredQuestion, agent: String?): Prompt {
        val a = agent?.lowercase() ?: return card
        if (card.terminalReview || card.claudeBackground || card.preview != null) return card
        val isTargetDialog = (a == "claude" && card.claudeAsk) ||
            ((a == "omp" || a == "pi") && card.ompAsk != null)
        if (!isTargetDialog) return card
        val step = q.steps.singleOrNull { stepMatchesCard(it, card) }
            ?: q.steps.singleOrNull()?.takeIf { stepMatchesCard(it, card) }
            ?: return card

        val updatedChoices = card.choices.map { c ->
            if (isSpecialChoice(c)) return@map c
            val prefix = CHECKBOX_PREFIX.find(c.label)?.value.orEmpty()
            val bare = bareChoiceLabel(c.label)
            val opt = step.options.firstOrNull { labelMatches(it.label, bare) } ?: return@map c
            c.copy(
                label = prefix + opt.label,
                description = opt.note ?: c.description,
            )
        }
        val baseParts = card.shownParts()
        val updatedBlocks = if (a == "claude") {
            val headings = baseParts.blocks.filter { it.kind == QKind.HEADING }
            headings + listOf(QBlock(QKind.TEXT, step.question))
        } else {
            val replacedHeading = baseParts.blocks.mapIndexed { idx, b ->
                if (idx == 0 && b.kind == QKind.HEADING) b.copy(text = step.question) else b
            }
            replacedHeading
        }
        return card.copy(
            question = step.question,
            choices = updatedChoices,
            parts = baseParts.copy(blocks = updatedBlocks),
        ).withSpanOf(card).also { it.dialogRows = card.dialogRows }
    }

    /**
     * Point 3: builds a log-backed card shown with "Checking" when an open question call exists in
     * the log while the terminal screen is unreadable for a moment. Carries no screen highlight
     * (`selected = null`) and marks `logChecking = true` so no key can be sent without a fresh live
     * screen read.
     */
    fun toCheckingCard(q: StructuredQuestion, agent: String?): Prompt {
        val step = q.steps.first()
        val tabs = if (q.steps.size > 1) {
            q.steps.mapIndexed { i, s -> QTab(s.header ?: "Q${i + 1}", done = false, current = i == 0) }
        } else {
            emptyList()
        }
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
            parts = QuestionParts(tabs, blocks),
            claudeAsk = agent.equals("claude", true),
            logChecking = true,
        )
    }

    /**
     * Resolves [card] against [state]:
     * - Unavailable (Point 6): returns [card] unchanged.
     * - Open (Point 2): applies log wording and option notes onto matching live dialog.
     * - Clear (Points 4 & 5): drops stale answered dialog or unblocked false question, while
     *   leaving approvals and controls unchanged.
     */
    fun resolve(card: Prompt?, state: LogQuestionState, agent: String?, blocked: Boolean): Prompt? = when (state) {
        LogQuestionState.Unavailable -> card
        is LogQuestionState.Open -> when {
            card == null -> null
            isApprovalOrControl(card, agent) -> card
            else -> applyOpen(card, state.question, agent)
        }
        is LogQuestionState.Clear -> when {
            card == null -> null
            isApprovalOrControl(card, agent) -> card
            state.lastAnswered != null && matchesQuestion(card, state.lastAnswered) -> null
            !blocked -> null
            else -> card
        }
    }
}
