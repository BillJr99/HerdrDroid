package com.billmongan.herdrdroid.questions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.AnswerAct
import com.billmongan.herdrdroid.AnswerPhase
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.HeldAnswer
import com.billmongan.herdrdroid.ProseWait
import com.billmongan.herdrdroid.addsUp
import com.billmongan.herdrdroid.asksPermission
import com.billmongan.herdrdroid.giveAnswer
import com.billmongan.herdrdroid.heldAnswer
import com.billmongan.herdrdroid.herdr.ApprovalScope
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.approvalScope
import com.billmongan.herdrdroid.herdr.approveAllAsk
import com.billmongan.herdrdroid.herdr.cardChoiceBlockedReason
import com.billmongan.herdrdroid.herdr.isTypedAnswerChoice
import com.billmongan.herdrdroid.isMenu
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * 2.3.0 (the user: "have a answer all as recommended button on the waiting for you screen"): one tap answers every
 * waiting question that has a recommendation. A recommendation is the agent's own "(Recommended)" choice
 * ([recommendedChoice]), coordinator advice for that question, or a suggestion for that queue request ([AskHint]). What
 * goes is fixed at the tap: an answer whose request or recommendation is no longer what was drawn is not sent, and each
 * one goes through the checks of a single tap, on its own.
 */

/** One answer the button would send: an open question's choice ([entry]) or a queue request's yes or no ([row]). */
internal class Recommended(
    val key: String, val serverId: String, val server: String, val agent: String,
    val about: String, val answer: String, val by: String,
    /** Everything that was drawn: a tap sends only what still has the same. */
    val stamp: List<Any?>,
    val entry: QuestionEntry? = null, val choice: Choice? = null, val row: AskRow? = null,
    /** What the choice says it does, when it says so. */
    val effect: String? = null,
    val hint: AskHint? = null,
    /** 2.3.5: a question in the agent's own words, and its recommended button. */
    val words: ProseWait? = null, val pick: com.billmongan.herdrdroid.ui.TextQuestion.Choice? = null,
    /** 2.3.2: the coordinator recommends it, not the agent that asks or another one. */
    val coordinator: Boolean = false,
)

/** Why a waiting one needs its own answer, in the words shown under the button. */
internal enum class OwnWhy(val said: String) {
    NONE("no recommendation"), VIEW("not all in view"), TICKS("boxes or words to fill in"),
    PERMISSION("permission"), LASTING("lasting or unnamed permission"), RISKY("can't be undone, or could do harm"), BLOCKED("choice not available"),
    HIDDEN("hidden or look-alike text"), PRIVATE("private pane"), BUSY("already chosen or on its way"),
}

/** A waiting one that needs its own answer: which it is, in the words of its card, and why. */
internal class LeftOut(val name: String, val why: OwnWhy, val advice: QuestionAdvice? = null)

/** [left]: those that need their own answer. [note]: why the coordinator gives no advice (yet). [total]: all that wait where recommendations are on. */
internal class Recommendations(val picks: List<Recommended>, val left: List<LeftOut>, val note: String? = null, val total: Int = 0) {
    val why get() = left.map { it.why }
    val others get() = left.size
    val coordinator get() = picks.filter { it.coordinator }
    /** The agents' own get a button from two, or from one beside the coordinator's. */
    val agents get() = picks.filterNot { it.coordinator }.let { own -> if (own.size >= 2 || picks.any { it.coordinator }) own else emptyList() }
    /** 2.3.4: whenever something waits on a server with recommendations on, so the button is known before there is advice. */
    val shows get() = total > 0 || agents.isNotEmpty()
}

/** [leftOut]: by server, pane and approval note key (null for a pane's question), what the screen shows elsewhere. */
internal fun AppViewModel.recommendations(leftOut: ((String, String, String?) -> Boolean)? = null): Recommendations {
    if (locked) return Recommendations(emptyList(), emptyList())
    val questions = visibleInboxQuestions().filter { it.state == EntryState.READY && it.prompt != null && leftOut?.invoke(it.source.serverId, it.source.pane.id, null) != true }
    val asks = waiting.open().filter { leftOut?.invoke(it.serverId, "", it.noteKey) != true }
    val left = mutableListOf<LeftOut>()
    val picks = questions.mapNotNull { e -> recommendedQuestion(e) { why, advice ->
        left += LeftOut(brief(e.source.pane.tabName, e.source.serverLabel, checkNotNull(e.prompt).question), why, advice)
    } } +
        asks.mapNotNull { r -> recommendedRequest(r) { left += LeftOut(brief(waiting.chat.nameOf(r), r.serverLabel, r.item.summary), it) } }
    val prose = prose.open().filter { !it.moved && leftOut?.invoke(it.serverId, it.pane.id, null) != true }
    val worded = prose.mapNotNull { w -> recommendedWords(w) { left += LeftOut(brief(w.pane.tabName, w.serverLabel, w.question.words), it) } }
    val notes = questions.mapNotNull { questionNote(it.source.serverId, it.source.pane.id, checkNotNull(it.prompt)) } +
        asks.mapNotNull { waiting.batch.advice.note(it) } + prose.mapNotNull { questionNote(it.serverId, it.pane.id, it.question) }
    val (on, off) = (questions.map { it.source.serverId } + asks.map { it.serverId } + prose.map { it.serverId }).partition(::coordinatorAdviceEnabled)
    val note = (if (on.isEmpty() || off.isEmpty()) notes else notes + ADVICE_OFF).minByOrNull(adviceNotes::indexOf)
    return Recommendations(picks + worded, left, note, on.size)
}

/** One waiting question or request in a few words. */
private fun brief(agent: String, server: String, about: String): String =
    "$agent on $server" + inertLine(about).let { if (it.isBlank()) "" else ": " + if (it.length > BRIEF_MOST) it.take(BRIEF_MOST).trimEnd() + "\u2026" else it }
private const val BRIEF_MOST = 60

/**
 * Null where a second look is needed: a yes that looks risky, a permission that lasts or one the app can't name, a request not wholly in view,
 * a form with several ticks, or words to type.
 */
internal fun batchChoice(p: Prompt, advice: QuestionAdvice?, why: (OwnWhy) -> Unit = {}): Choice? {
    fun own(w: OwnWhy): Choice? { why(w); return null }
    if (p.terminalReview || p.clipped || p.topOffScreen || p.recoveredClippedApproval || p.unreadQuestion) return own(OwnWhy.VIEW)
    if (addsUp(p)) return own(OwnWhy.TICKS)
    val c = if (advice == null) {
        // A queued preview has no cursor. Only a deliberate in-app tap can use its marker.
        // CodexQueuedQuestion checks the live question and options again before sending.
        recommendedChoice(p) ?: (if (p.codexQueued && p.codexQuestion && !p.codexPickerOpen && p.selectedAssumed &&
            p.approvalIdentity == null && !p.openCodePermission && !asksPermission(p)) {
            p.choices.singleOrNull { it.label.contains("(Recommended)", ignoreCase = true) }
                ?.takeIf { it.label.endsWith("(Recommended)", ignoreCase = true) && it.keys.toIntOrNull() != null }
        } else null) ?: return own(OwnWhy.NONE)
    } else {
        // 2.3.4: the coordinator names the option itself, so where the highlight is says nothing about it.
        val label = advice.answers.singleOrNull() ?: return own(OwnWhy.TICKS)
        p.choices.singleOrNull { it.label == label } ?: return own(OwnWhy.NONE)
    }
    val scope = c.approvalScope()
    if (scope == ApprovalScope.STANDING || !isMenu(p) && scope != ApprovalScope.ONCE && scope != ApprovalScope.REFUSAL) return own(OwnWhy.LASTING)
    if (scope != ApprovalScope.REFUSAL) {
        if (asksPermission(p) && advice != null) return own(OwnWhy.PERMISSION)
        if (riskOf(p) == Risk.HIGH) return own(OwnWhy.RISKY)
    }
    if (isTypedAnswerChoice(c.label)) return own(OwnWhy.TICKS)
    if (cardChoiceBlockedReason(p, c) != null) return own(OwnWhy.BLOCKED)
    if (approveAllAsk(p, c) != null) return own(OwnWhy.LASTING)
    return c
}

private fun AppViewModel.recommendedQuestion(e: QuestionEntry, why: (OwnWhy, QuestionAdvice?) -> Unit): Recommended? {
    fun own(w: OwnWhy, advice: QuestionAdvice? = null): Recommended? { why(w, advice); return null }
    val p = e.prompt ?: return own(OwnWhy.VIEW)
    if (e.target == null) return own(OwnWhy.VIEW)
    val pane = e.source.pane
    val server = e.source.serverId
    val advice = questionAdvice(server, pane.id, p)
    // A permission can have valid advice and still require an individual decision.
    val c = batchChoice(p, advice) { reason ->
        own(reason, advice?.takeIf { asksPermission(p) && reason in listOf(OwnWhy.PERMISSION, OwnWhy.LASTING) })
    } ?: return null
    if (answerInFlight(server, pane.id) || heldAnswer(server, pane.id).let { it != null && it.phase != AnswerPhase.DROPPED }) return own(OwnWhy.BUSY)
    val about = listOfNotNull(p.question, p.parts?.command?.takeIf { it !in p.question }).filter { it.isNotBlank() }.joinToString("\n")
    val effect = listOfNotNull(c.description, advice?.reason).filter { it.isNotBlank() }.joinToString("\n").ifBlank { null }
    val by = if (advice == null) pane.tabName else "the coordinator"
    return Recommended(e.key, server, e.source.serverLabel, pane.tabName, about,
        c.label, by, listOf(p, c, e.generation, pane.agent, pane.terminalId, pane.sessionId, advice), entry = e, choice = c, effect = effect,
        coordinator = advice != null)
}

/** 2.3.5: a question in words goes too when the coordinator recommends one of its own buttons. */
private fun AppViewModel.recommendedWords(w: ProseWait, why: (OwnWhy) -> Unit): Recommended? {
    fun own(o: OwnWhy): Recommended? { why(o); return null }
    val advice = questionAdvice(w.serverId, w.pane.id, w.question) ?: return own(OwnWhy.TICKS)
    val label = advice.answers.singleOrNull() ?: return own(OwnWhy.TICKS)
    val c = w.question.choices.singleOrNull { it.label == label }?.takeIf { w.question.questions.size == 1 } ?: return own(OwnWhy.TICKS)
    if (highRisk((listOf(w.question.question) + w.question.choices.map { it.label }).joinToString("\n"))) return own(OwnWhy.RISKY)
    return Recommended("words:" + w.key, w.serverId, w.serverLabel, w.pane.tabName, w.question.words, c.label, "the coordinator",
        listOf(w.mark, c, w.pane.terminalId, w.pane.sessionId, advice), effect = advice.reason.ifBlank { null }, coordinator = true, words = w, pick = c)
}

private fun AppViewModel.recommendedRequest(row: AskRow, why: (OwnWhy) -> Unit): Recommended? {
    fun own(w: OwnWhy): Recommended? { why(w); return null }
    val batch = waiting.batch
    val hint = waiting.hintOf(row) ?: return own(OwnWhy.NONE)
    val item = row.item
    if (hint.odd) return own(OwnWhy.HIDDEN)
    if (hint.approve) {
        if (waiting.hidden(row)) return own(OwnWhy.HIDDEN)
        if (item.command.isBlank()) return own(OwnWhy.PRIVATE)
        if (needsOwnAnswer(item) || !item.approveCanBeMarked()) return own(OwnWhy.RISKY)
    }
    // [ApprovalBatch.pickOf] has the user's own choice first, and a yes only where the form may mark one.
    val pick = if (hint.approve) AskPick.YES else AskPick.NO
    if (batch.busy || waiting.busy(row) || batch.pickOf(row) != pick || batch.putOff(row) || waiting.chat.heldFor(row) != null) return own(OwnWhy.BUSY)
    val name = waiting.chat.nameOf(row)
    return Recommended("ask:" + row.key, row.serverId, row.serverLabel, name,
        listOf(inertLine(item.summary), inert(item.command)).filter { it.isNotBlank() }.joinToString("\n"),
        if (hint.approve) "Approve" else "Deny", hint.by, listOf(row.key, hint), row = row,
        hint = hint, coordinator = hint.coordinator)
}

/** The one line that says what came of the tap; it goes by itself. */
internal class RecommendedRun(private val scope: CoroutineScope) {
    var line by mutableStateOf<String?>(null)
        private set
    /** For [of] answers: call the result once for each, with its name and whether it went. */
    fun start(of: Int): (String, Boolean) -> Unit {
        line = null
        var went = 0
        val open = mutableListOf<String>()
        return { name, ok ->
            if (ok) went++ else open += name
            if (went + open.size == of) {
                val said = if (open.isEmpty()) "$went answered" else "$went answered, ${open.size} still open: ${open.joinToString("; ")}"
                line = said
                scope.launch { delay(if (open.isEmpty()) LINE_MS else 3 * LINE_MS); if (line === said) line = null }
            }
        }
    }

    private companion object { const val LINE_MS = 5_000L }
}

/** The tap: [drawn] is what was on screen. */
internal fun AppViewModel.answerRecommended(drawn: List<Recommended>, place: String = "list") {
    if (locked || drawn.isEmpty()) return
    val now = recommendations().picks.associateBy { it.key }
    val came = recommendedRun.start(drawn.size)
    val requests = mutableListOf<AskAnswer>()
    val ends = HashMap<String, (Boolean) -> Unit>()
    for (d in drawn) {
        val live = now[d.key]?.takeIf { it.stamp == d.stamp }
        fun ended(ok: Boolean) = came(brief(d.agent, d.server, d.row?.item?.summary ?: d.about), ok)
        val e = live?.entry
        when {
            live == null -> ended(false)
            live.words != null -> checkNotNull(live.pick).let { prose.answer(live.words, it.send, it, mustShow = true, ::ended) }
            live.row != null -> { requests += AskAnswer(live.row, live.answer == "Approve"); ends[live.row.noteKey] = ::ended }
            e != null -> {
                val target = e.target as? AppViewModel.CardTarget
                val a = HeldAnswer(e.source.serverId, e.source.pane, checkNotNull(e.prompt), AnswerAct.Pick(checkNotNull(live.choice)),
                    live.answer, fromQuestions = true, feedback = { questionsFeed.note(e.key, questionsRefusal(target, it)) })
                a.batch = true
                a.ended = ::ended
                giveAnswer(a)
                // Refused at once, as for one that is on its way.
                if (heldAnswer(a.server, a.pane.id) !== a) a.end(false)
            }
        }
    }
    if (requests.isNotEmpty()) waiting.batch.sendAlone(place, requests) { row, ok -> ends.getValue(row.noteKey)(ok) }
    questionsFeed.poke()
}
