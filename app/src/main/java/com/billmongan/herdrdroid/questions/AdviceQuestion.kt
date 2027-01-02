package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.askRows
import com.billmongan.herdrdroid.asksPermission
import com.billmongan.herdrdroid.cogload.coordinatorLabel
import com.billmongan.herdrdroid.cogload.coordinatorTab
import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.herdr.LoggedQuestion
import com.billmongan.herdrdroid.herdr.OmpAsk
import com.billmongan.herdrdroid.herdr.OmpAskWhole
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.isOmpCut
import com.billmongan.herdrdroid.herdr.isTypedAnswerChoice
import com.billmongan.herdrdroid.herdr.loggedAskOf
import com.billmongan.herdrdroid.herdr.ompFromLog
import com.billmongan.herdrdroid.herdr.openCodeAdviceBlocks
import com.billmongan.herdrdroid.herdr.redactCommandText
import com.billmongan.herdrdroid.herdr.sameOccupant
import com.billmongan.herdrdroid.herdr.sha256Hex
import com.billmongan.herdrdroid.herdr.shownChoices
import com.billmongan.herdrdroid.paneIsPrivate
import com.billmongan.herdrdroid.partlyRead
import com.billmongan.herdrdroid.sameWhole
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.QState
import com.billmongan.herdrdroid.transcript.QuestionLog
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.ui.TextQuestion

/** Only the question and its choices and context go to the coordinator. The card stays on the phone. */
internal data class AdviceQuestion(
    val id: String, val digest: String, val pane: Pane, val question: String,
    val options: List<String>, val context: String, val serverId: String = "",
    private val card: Prompt? = null, private val prose: TextQuestion? = null, val alreadyMarked: Boolean = false, val boundPermission: Boolean = false,
    val openedMs: Long = 0L,
    val plannedStep: Pair<String, Int>? = null,
) {
    val heading get() = card?.question ?: question
    val permission get() = card?.let(::asksPermission) == true
    val shortened get() = isOmpCut(card) && card?.ompFromLog != true
    val isProse get() = prose != null

    fun matches(serverId: String, paneId: String, prompt: Prompt) =
        this.serverId == serverId && pane.id == paneId && card != null &&
            (if (permission) samePermission(card, prompt) else card == prompt.copy(selected = null) || sameCard(card, prompt))

    /** The same card as [other], for an answer asked on one reading and a later one of the same open prompt. */
    internal fun fits(other: AdviceQuestion): Boolean {
        if (permission || other.permission) return id == other.id && digest == other.digest
        val a = card ?: return false
        val b = other.card ?: return false
        return serverId == other.serverId && pane.id == other.pane.id && sameFit(a, b)
    }

    /** For tests: whether this question's card fits [prompt] under the same rule. */
    internal fun fitsPromptCard(prompt: Prompt): Boolean = card?.let { sameFit(it, prompt) } ?: false

    private fun sameFit(a: Prompt, b: Prompt): Boolean {
        if (a.ompFromLog && b.ompFromLog) {
            return a.ompCallId == b.ompCallId && a.choices.map { it.label } == b.choices.map { it.label }
        }
        if (a.choices.map { it.label } != b.choices.map { it.label } || a.currentStep() != b.currentStep()) return false
        if (a.ompFromLog || b.ompFromLog) {
            val whole = if (a.ompFromLog) a else b
            val cut = if (a.ompFromLog) b else a
            if (partlyRead(cut) && visibleCommand(cut).isBlank()) return false
            val cutText = cardNorm(visibleCommand(cut)).trimEnd('…')
            return cutText.isNotBlank() && cardNorm(visibleCommand(whole)).startsWith(cutText)
        }
        return a == b.copy(selected = null) || sameCard(a, b)
    }

    /** 2.3.4: the chat and the list read the pane on their own, so the same question can differ in what stands around it. */
    private fun sameCard(a: Prompt, b: Prompt) = !partlyRead(a) && !partlyRead(b) &&
        a.choices.map { it.label } == b.choices.map { it.label } && a.currentStep() == b.currentStep() && sameWhole(a, b)

    fun matches(serverId: String, paneId: String, question: TextQuestion) =
        this.serverId == serverId && pane.id == paneId && prose == question
}

/** Telegram panes stay out even when hermes CLI panes share: direct messages are never coordinator input. */
private val telegramName = Regex("^hermes[-_ ]telegram(?:[-_ ]|$)", RegexOption.IGNORE_CASE)
internal fun isHermesTelegramName(name: String): Boolean = telegramName.containsMatchIn(name)

internal fun Pane.canShareAdvice(target: Pane, privatePane: Boolean?, includeOwn: Boolean = false): Boolean =
    privatePane == false && coordinatorLabel.matches(agent.orEmpty()) && coordinatorLabel.matches(coordinatorTab) &&
        !unsafe(agent.orEmpty()) && !unsafe(coordinatorTab) && !isProbe &&
        (includeOwn && sameOccupant(this, target) || id != target.id && (tabId.isBlank() || tabId != target.tabId) &&
            !coordinatorTab.equals(target.coordinatorTab, true)) &&
        listOfNotNull(agent, tabLabel, serverTabLabel, title).none(::isHermesTelegramName)

/** The command text a card shows, whole or cut: its command block, or the question when the box only shows rows. */
internal fun visibleCommand(p: Prompt): String {
    val shown = p.shownParts().blocks.filter { it.kind == QKind.COMMAND }.joinToString("\n") { it.text }
    return shown.ifBlank { p.question.removePrefix("Command:").trim() }
}

/** The box's decoration only: whitespace, horizontal rules and scroll marks. Signs and letters stay. */
internal fun cardNorm(s: String) = s.filterNot { it.isWhitespace() || it in '\u2500'..'\u257F' || it in "█│" }.trim()

// A message can join a prompt directly to the next sentence or to the digits it requests.
private const val promptEnd = """(?:\b|(?=(?-i:[A-Z0-9])))"""
private val sensitive = Regex(
    """(?i)\b(?:password|passwd|passphrase|passcode|pin|totp|otp|2fa|mfa|authenticator|credentials?|api[_ -]?key|private[_ -]?key|redacted)$promptEnd""" +
        """|\b(?:enter|type|send|provide|paste|give|need|your|the|digit|verification|login|security|approval|access|one[- ]time)\b[^.?\n]{0,32}\bcode$promptEnd""" +
        """|\bcode\s*[:?]|\b\d{3}[- ]?\d{3}\b|•••|\*{3}|\[masked]|\[hidden]|\.herdrdroid/secrets/"""
)

private val secretFlag = Regex("""(?i)--(?:token|secret|authorization)(?:\s|=)""")
internal fun unsafe(text: String): Boolean = secretFlag.containsMatchIn(text) || sensitive.containsMatchIn(text) || Redact.holdsSecret(text) ||
    redactCommandText(text) != text

/** Command text: plain words never hide it, only a real secret value does. */
internal fun commandHoldsSecret(text: String): Boolean =
    secretFlag.containsMatchIn(text) || Redact.holdsSecret(text) || redactCommandText(text) != text

private val quotedPiece = Regex("\"((?:[^\"\\\\\\r\\n]|\\\\.)*)\"|'([^'\\r\\n]*)'")

/** A command with only its secret values masked; the rest stays as written. A secret in a quoted nested command is masked too. */
internal fun maskedCommandText(text: String): String {
    if (text.isEmpty()) return text
    val inner = quotedPiece.replace(text) { m ->
        val body = m.groups[1]?.value ?: m.groups[2]?.value ?: return@replace m.value
        val masked = maskedCommandText(body)
        if (masked == body) m.value else {
            val q = if (m.groups[1] != null) "\"" else "'"
            q + masked + q
        }
    }
    return Redact.secrets(redactCommandText(inner))
}

/** 2.3.4: what an agent wrote before its question is only left out when it may hold a secret. Its question can still be advised on. */
private fun shareable(context: String): String = if (unsafe(context)) "" else context

private fun hashFields(fields: List<String>) =
    sha256Hex(fields.joinToString("") { "${it.length}:$it" }.toByteArray())

private fun candidate(
    server: String, pane: Pane, instance: String, step: Int, question: String, options: List<String>,
    context: String, card: Prompt? = null, prose: TextQuestion? = null, boundPermission: Boolean = false,
): AdviceQuestion {
    val digest = hashFields(listOf(question) + options)
    val id = hashFields(listOf(server, pane.id, pane.tabId, pane.namedSession.orEmpty(), pane.terminalId.orEmpty(),
        instance, step.toString(), digest)).take(32)
    return AdviceQuestion(id, digest, pane, question, options, context.takeLast(640).trim(), server,
        // A copy has no rows of its own, and they tell whether the command was shortened.
        card?.let { it.copy(selected = null).withSpanOf(it) }, prose,
        boundPermission = boundPermission, alreadyMarked = card?.let { ownRecommendation(it) != null } == true)
}

internal fun adviceForProse(server: String, pane: Pane, q: TextQuestion, mark: String = q.message): List<AdviceQuestion> {
    if (!q.waits || q.questions.any(::unsafe) || q.choices.any { unsafe(it.label) || unsafe(it.send) }) return emptyList()
    return listOf(candidate(server, pane, "prose:$mark", 0, q.questions.joinToString("\n"), q.choices.map { it.label }, shareable(q.message), prose = q))
}

private val askTools = setOf("AskUserQuestion", "ask", "question", "ask_user", "request_user_input", "request_user_input_async")
private val number = Regex("""^\d+\.\s+""")
private fun String.words() = removePrefix("[ ] ").removePrefix("[x] ").replaceFirst(number, "").filterNot(Char::isWhitespace)

/** Match the open card before using the other steps of a call from the same session. */
private fun ToolItem.steps(prompt: Prompt, shown: LoggedQuestion): List<LoggedQuestion>? {
    val steps = loggedAskOf(input)?.questions ?: OmpAskWhole.ofLog(input)?.questions?.map {
        LoggedQuestion(null, it.text, it.boxes, it.options.filterNot(::isTypedAnswerChoice))
    } ?: return null
    val heading = prompt.parts?.heading ?: prompt.question
    val matching = steps.indices.filter { i ->
        val q = steps[i]
        (q.question.words() == heading.words() || q.question.words() == shown.question.words()) &&
            q.labels.map { it.words() } == shown.labels.map { it.words() }
    }
    val active = prompt.currentStep() ?: matching.singleOrNull()
    return steps.takeIf { active != null && active in matching }
}

private fun Prompt.currentStep(): Int? = ompAsk?.openAt ?: compactAsk?.index ?: grokStep?.first?.minus(1)
    ?: parts?.tabs?.indexOfFirst { it.current && !it.submit }?.takeIf { it >= 0 }

private val hash = Regex("[0-9a-f]{64}")

/** All that a permission asks to allow, or null when its card does not say it. */
private fun permissionText(p: Prompt): String? {
    val parts = p.parts
    if (parts?.command != null) {
        // The parser already removed borders and the sidebar. Keep every command block and its context.
        val blocks = if (p.openCodePermission) parts.openCodeAdviceBlocks() else parts.blocks
        return blocks.filterNot { it.kind == QKind.HEADING && it.text == p.question }
            .joinToString("\n") { it.text.trim() }.ifBlank { null }
    }
    return (askRows(p) + listOfNotNull(p.approvalIdentity?.takeUnless(hash::matches))).map { it.trim() }
        .filter { it.isNotEmpty() && it.words() != p.question.words() }.distinct().joinToString("\n").ifBlank { null }
}

/** Only for displaying advice. A redraw still invalidates the old answer target. */
internal fun samePermission(a: Prompt, b: Prompt): Boolean =
    asksPermission(a) && asksPermission(b) && !partlyRead(a) && !partlyRead(b) &&
        !commandHoldsSecret(a.approvalIdentity.orEmpty()) && !commandHoldsSecret(b.approvalIdentity.orEmpty()) &&
        a.question == b.question && a.ompCallId == b.ompCallId &&
        a.choices.map { it.label to it.keys } == b.choices.map { it.label to it.keys } &&
        permissionText(a)?.let { it == permissionText(b) } == true

/** The command text the coordinator may see: only a secret value is masked; a row the server already masked stays as it came. */
internal fun shareableCommand(item: AskItem): AskItem {
    val secret = commandHoldsSecret(item.command)
    val already = item.masked || item.command.contains("[masked]")
    if (secret || already) {
        val shown = if (secret) maskedCommandText(item.command) else item.command
        return item.copy(command = shown, masked = true, summary = "", reason = "", cwd = "")
    }
    return item.copy(summary = shareable(item.summary), reason = shareable(item.reason), cwd = shareable(item.cwd))
}

internal fun adviceForPrompt(
    server: String, pane: Pane, p: Prompt, items: List<Item> = emptyList(), instance: String = "",
): List<AdviceQuestion> {
    if (p.hermesTelegram || p.hermesExpandCommand ||
        p.readingQuestion || p.unreadQuestion || p.terminalReview || p.clipped || p.ompPart || p.ompAsk?.onSubmit == true ||
        p.question.isBlank() || p.choices.isEmpty()) return emptyList()
    val turn = items.asReversed().asSequence().takeWhile { it !is UserItem }
    val context = shareable(turn.filterIsInstance<TextItem>().firstOrNull()?.text.orEmpty())
    if (asksPermission(p)) {
        // Some agents word every permission alike, so the whole request is part of the question, and of its digest: advice on
        // one command never fits the next.
        // A secret question or choice cannot be shown at all; a secret command still asks, masked.
        if (unsafe(p.question) || p.choices.any { unsafe(it.label) || unsafe(it.description.orEmpty()) }) return emptyList()
        val raw = permissionText(p) ?: return emptyList()
        // A command keeps its words; only a real secret value is masked, and the rest of the command still travels.
        val maskedRaw = maskedCommandText(raw)
        val commandSecret = maskedRaw != raw || raw.contains("[masked]") || p.approvalIdentity.orEmpty().contains("[masked]") ||
            commandHoldsSecret(p.approvalIdentity.orEmpty()) ||
            p.parts?.blocks?.any { commandHoldsSecret(it.text) } == true
        val asked = if (maskedRaw != raw) maskedRaw else raw
        // A redraw can change both the pane sequence and the list generation.
        val opened = instance.removePrefix("feed:").substringBefore(':').toLongOrNull() ?: 0L
        val occurrence = p.ompCallId?.takeIf { it.isNotBlank() } ?: if (opened > 0) "feed:$opened" else instance
        val bound = occurrence.isNotBlank() && !pane.agent.isNullOrBlank() &&
            (!pane.terminalId.isNullOrBlank() || !pane.namedSession.isNullOrBlank()) &&
            !commandSecret && !partlyRead(p) && (!isOmpCut(p) || p.ompFromLog) && !asked.contains('…') && !asked.contains("...")
        // Keep a diagnostic description for cards that cannot receive advice.
        val incomplete = if (partlyRead(p)) " (the command is not complete on screen)" else ""
        val identity = hashFields(listOf(pane.agent.orEmpty(), occurrence))
        return listOf(candidate(server, pane, "permission:$identity", 0, "${p.question}\n$asked$incomplete",
            shownChoices(p.choices, p.copilotAsk).map { it.label }.filterNot(::isTypedAnswerChoice), "", card = p, boundPermission = bound)
            .copy(openedMs = opened))
    }
    if (unsafe(p.question) || unsafe(p.approvalIdentity.orEmpty()) ||
        p.parts?.blocks?.any { unsafe(it.text) } == true || p.choices.any { unsafe(it.label) || unsafe(it.description.orEmpty()) }) return emptyList()
    val tabs = p.parts?.tabs.orEmpty()
    if (tabs.any { it.submit && it.current }) {
        if (!p.claudeAsk || com.billmongan.herdrdroid.herdr.hasUnansweredSubmitQuestions(p)) return emptyList()
        val answers = com.billmongan.herdrdroid.herdr.claudeReviewAnswers(p) ?: return emptyList()
        val questions = tabs.filterNot { it.submit }
        if (answers.isEmpty() || answers.size != questions.size) return emptyList()
        val rows = questions.zip(answers) { tab, answer ->
            if (answer.startsWith('\u0000')) "${tab.title}: ${answer.drop(1)}" else answer
        }
        val review = "Review your answers\n" + rows.joinToString("\n")
        if (unsafe(review) || review.length > 2000) return emptyList()
        return listOf(candidate(server, pane, instance, questions.size, review,
            p.choices.map { it.label }, "", card = p))
    }
    val tool = turn.filterIsInstance<ToolItem>()
        .firstOrNull { it.name in askTools }?.takeIf { it.state == ToolState.RUNNING || it.name.endsWith("_async") }
    val options = shownChoices(p.choices, p.copilotAsk).filterNot { isTypedAnswerChoice(it.label) || it.keys == OmpAsk.SUBMIT || it.label == OmpAsk.CANCEL_LABEL }
    val shown = p.compactAsk?.question ?: LoggedQuestion(null, p.question, p.multi, options.map { it.label }, options.map { it.description.orEmpty() })
    val logged = tool?.steps(p, shown)
    val ask = p.ompAsk
    val steps = logged ?: ask?.questions?.mapIndexed { i, text ->
        if (i == ask?.openAt) shown else LoggedQuestion(null, text, false, emptyList())
    } ?: listOf(shown)
    val at = if (steps.size == 1) 0 else p.currentStep() ?: steps.indices.singleOrNull {
        steps[it].question.words() == (p.parts?.heading ?: p.question).words()
    }
    if (steps.any { unsafe(it.header.orEmpty()) || unsafe(it.question) || it.labels.any(::unsafe) || it.descriptions.any(::unsafe) }) return emptyList()
    val key = if (logged != null) tool?.key.orEmpty() else instance
    return steps.mapIndexed { i, step ->
        val details = step.labels.mapIndexedNotNull { j, label ->
            step.descriptions.getOrNull(j)?.takeIf { it.isNotBlank() }?.let { "$label: $it" }
        }
        val note = (listOf(context) + details).joinToString("\n")
        candidate(server, pane, "card:$key", if (steps.size == 1) p.currentStep() ?: 0 else i,
            step.question, step.labels, note, card = p.takeIf { i == at }).copy(
                plannedStep = if (logged != null && p.claudeAsk) (tool?.id ?: key) to i else null)
    }
}

internal fun AppViewModel.hasAdviceQuestions(server: String): Boolean = !locked && (
    visibleQuestions().any { it.source.serverId == server && it.state == EntryState.READY } ||
        prose.waitingOn(server) > 0 ||
        sessions().any { it.server.id == server && cardCache.get(server, it.pane.id, it.pane) != null }
    )

/** A confirmed card can stay open in chat while the list is hidden. Never take text from the raw terminal. */
/** Which open request [prompt] is, or blank when the app can't tell. */
internal fun AppViewModel.occurrenceOf(server: String, paneId: String, prompt: Prompt, entry: QuestionEntry?): String {
    // The feed preserves both values across redraws. Its counter alone restarts with the app.
    if (asksPermission(prompt) && entry != null && entry.generation > 0) return "feed:${entry.since}:${entry.generation}"
    if (server != current?.id) return ""
    return questionsFor(paneId).lastOrNull()?.takeIf {
        it.state == QState.OPEN && QuestionLog.sameCard(it.sig, QuestionLog.signature(prompt))
    }?.key.orEmpty()
}

internal fun AppViewModel.adviceQuestions(
    server: String, target: Pane, probe: TmpProbeResult? = tmpProbeFor(server),
): List<AdviceQuestion> {
    if (locked || !coordinatorAdviceEnabled(server)) return emptyList()
    fun allowed(pane: Pane): Boolean {
        val live = paneOn(server, pane.id) ?: return false
        fun shareable(p: Pane) = p.canShareAdvice(target, paneIsPrivate(server, p, probe), includeOwn = true) &&
            (p.serverTabLabel == null || paneIsPrivate(server, p.copy(tabLabel = p.coordinatorTab), probe) == false)
        return sameOccupant(live, pane) && shareable(pane) && shareable(live) && !answerInFlight(server, pane.id)
    }
    val entries = visibleQuestions().filter { it.source.serverId == server }.associateBy { it.source.pane.id }
    return buildList {
        for (s in sessions()) {
            if (s.server.id != server) continue
            val entry = entries[s.pane.id]
            if (entry != null && entry.state != EntryState.READY) continue
            val cached = cardCache.get(server, s.pane.id, s.pane)
            val prompt = entry?.prompt ?: cached?.prompt ?: continue
            val pane = entry?.source?.pane ?: cached?.pane ?: continue
            if (!allowed(pane) || recentAnswerAge(server, pane.id) { it == prompt || com.billmongan.herdrdroid.herdr.sameOmpBox(it, prompt) } != null) continue
            addAll(adviceForPrompt(server, pane, prompt, cardItems(server, pane.id).orEmpty(), occurrenceOf(server, pane.id, prompt, entry)))
        }
        for (wait in prose.open()) {
            if (wait.serverId == server && allowed(wait.pane)) addAll(adviceForProse(server, wait.pane, wait.question, wait.mark))
        }
    }
}
