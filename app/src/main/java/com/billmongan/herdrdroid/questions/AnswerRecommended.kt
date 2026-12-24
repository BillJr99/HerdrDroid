package com.billmongan.herdrdroid.questions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.AnswerAct
import com.billmongan.herdrdroid.AnswerPhase
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.HeldAnswer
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
import com.billmongan.herdrdroid.ui.ownName
import com.billmongan.herdrdroid.ui.sessionName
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
    /** 2.3.2: the coordinator recommends it, not the agent that asks or another one. */
    val coordinator: Boolean = false,
)

/** Why a waiting one needs its own answer, in the words shown under the button. */
internal enum class OwnWhy(val said: String) {
    NONE("no recommendation"), VIEW("not all in view"), TICKS("boxes or words to fill in"), HIGHLIGHT("the highlight is elsewhere"),
    PERMISSION("permission"), LASTING("lasting or unnamed permission"), RISKY("risky yes"), BLOCKED("choice not available"),
    HIDDEN("hidden or look-alike text"), PRIVATE("private pane"), BUSY("already chosen or on its way"),
}

/** [why]: one for each waiting one that needs its own answer. [note]: the coordinator can't be reached, or hasn't answered. */
internal class Recommendations(val picks: List<Recommended>, val why: List<OwnWhy>, val note: String? = null) {
    val others get() = why.size
    val coordinator get() = picks.filter { it.coordinator }
    /** The agents' own get a button from two, or from one beside the coordinator's. */
    val agents get() = picks.filterNot { it.coordinator }.let { own -> if (own.size >= 2 || picks.any { it.coordinator }) own else emptyList() }
    val shows get() = coordinator.isNotEmpty() || agents.isNotEmpty() || note != null
}

/** [leftOut]: by server, pane and approval note key (null for a pane's question), what the screen shows elsewhere. */
internal fun AppViewModel.recommendations(leftOut: ((String, String, String?) -> Boolean)? = null): Recommendations {
    if (locked) return Recommendations(emptyList(), emptyList())
    val questions = visibleInboxQuestions().filter { it.state == EntryState.READY && it.prompt != null && leftOut?.invoke(it.source.serverId, it.source.pane.id, null) != true }
    val asks = waiting.open().filter { leftOut?.invoke(it.serverId, "", it.noteKey) != true }
    val why = mutableListOf<OwnWhy>()
    val picks = questions.mapNotNull { recommendedQuestion(it, why::add) } + asks.mapNotNull { recommendedRequest(it, why::add) }
    val notes = questions.mapNotNull { questionNote(it.source.serverId, it.source.pane.id, checkNotNull(it.prompt)) } +
        asks.mapNotNull { waiting.batch.advice.note(it) }
    return Recommendations(picks, why, notes.firstOrNull { it == NO_COORDINATOR } ?: notes.firstOrNull())
}

/**
 * Null where a second look is needed: a yes that looks risky, a permission that lasts or one the app can't name, a request not wholly in view,
 * a form with several ticks, or words to type.
 */
internal fun batchChoice(p: Prompt, advice: QuestionAdvice?, why: (OwnWhy) -> Unit = {}): Choice? {
    fun own(w: OwnWhy): Choice? { why(w); return null }
    if (p.terminalReview || p.clipped || p.topOffScreen || p.recoveredClippedApproval || p.unreadQuestion) return own(OwnWhy.VIEW)
    if (addsUp(p)) return own(OwnWhy.TICKS)
    val c = if (advice == null) recommendedChoice(p) ?: return own(OwnWhy.NONE) else {
        // Advice replaces only the label marker. Keep the same independent highlight check as recommendedChoice.
        val label = advice.answers.singleOrNull() ?: return own(OwnWhy.TICKS)
        val hit = p.choices.singleOrNull { it.label == label } ?: return own(OwnWhy.NONE)
        if (p.selected != null && !p.selectedAssumed) {
            if (p.selected != hit.keys) return own(OwnWhy.HIGHLIGHT)
        } else if (!p.appOwned) return own(OwnWhy.HIGHLIGHT)
        hit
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

private fun AppViewModel.recommendedQuestion(e: QuestionEntry, why: (OwnWhy) -> Unit): Recommended? {
    fun own(w: OwnWhy): Recommended? { why(w); return null }
    val p = e.prompt ?: return own(OwnWhy.VIEW)
    if (e.target == null) return own(OwnWhy.VIEW)
    val pane = e.source.pane
    val server = e.source.serverId
    val advice = questionAdvice(server, pane.id, p)
    val c = batchChoice(p, advice, why) ?: return null
    if (answerInFlight(server, pane.id) || heldAnswer(server, pane.id).let { it != null && it.phase != AnswerPhase.DROPPED }) return own(OwnWhy.BUSY)
    val about = listOfNotNull(p.question, p.parts?.command?.takeIf { it !in p.question }).filter { it.isNotBlank() }.joinToString("\n")
    val effect = listOfNotNull(c.description, advice?.reason).filter { it.isNotBlank() }.joinToString("\n").ifBlank { null }
    val by = if (advice == null) pane.agentName else "the coordinator"
    return Recommended(e.key, server, e.source.serverLabel, sessionName(pane), about,
        c.label, by, listOf(p, c, e.generation, pane.agent, pane.terminalId, pane.sessionId, advice), entry = e, choice = c, effect = effect,
        coordinator = advice != null)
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
        hint = hint, coordinator = hint.coordinator && !ownName(hint, item, name))
}

/** The one line that says what came of the tap; it goes by itself. */
internal class RecommendedRun(private val scope: CoroutineScope) {
    var line by mutableStateOf<String?>(null)
        private set
    /** For [of] answers: call the result once for each, with whether it went. */
    fun start(of: Int): (Boolean) -> Unit {
        line = null
        var went = 0
        var open = 0
        return { ok ->
            if (ok) went++ else open++
            if (went + open == of) {
                val said = if (open == 0) "$went answered" else "$went answered, $open changed: open"
                line = said
                scope.launch { delay(LINE_MS); if (line === said) line = null }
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
    for (d in drawn) {
        val live = now[d.key]?.takeIf { it.stamp == d.stamp }
        val e = live?.entry
        when {
            live == null -> came(false)
            live.row != null -> requests += AskAnswer(live.row, live.answer == "Approve", alone = true)
            e != null -> {
                val target = e.target as? AppViewModel.CardTarget
                val a = HeldAnswer(e.source.serverId, e.source.pane, checkNotNull(e.prompt), AnswerAct.Pick(checkNotNull(live.choice)),
                    live.answer, fromQuestions = true, feedback = { questionsFeed.note(e.key, questionsRefusal(target, it)) })
                a.batch = true
                a.ended = came
                giveAnswer(a)
                // Refused at once, as for one that is on its way.
                if (heldAnswer(a.server, a.pane.id) !== a) a.end(false)
            }
        }
    }
    if (requests.isNotEmpty()) waiting.batch.sendAlone(place, requests, came)
    questionsFeed.poke()
}
