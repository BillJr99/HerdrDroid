package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
import com.billmongan.herdrdroid.herdr.isClaudeWriteInChoice
import com.billmongan.herdrdroid.herdr.rowsAboveAsk
import com.billmongan.herdrdroid.herdr.sameAskInstance
import com.billmongan.herdrdroid.ui.armRawAnswerIfRefusal
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/*
 * 2.2.20 (asked for: "cache my response in case you can't send right away and then seamlessly send asynchronously"): a tap
 * on a card is taken at once and belongs to its question (server, pane, occupant, the whole question), not to the
 * screen it was tapped on. It goes through the same checked answer path as always ([AppViewModel.answerChoice] and the
 * others): the live screen is read and must show that very question right before the keys. Memory only.
 *
 * One that has waited (no link, a lock, the app away, or more than [BRIEF_MS]), or was tapped on a card last read longer
 * ago than that, also needs proof that the question is the
 * one it was given to and not a later one with the same words ([proveAsk]); without it nothing is sent and the
 * card asks for a new tap. A question with steps is never held: one answer is kept per pane, so a later step would go
 * without the earlier ones.
 */

internal sealed interface AnswerAct {
    data class Pick(val choice: Choice) : AnswerAct
    data class Key(val key: String) : AnswerAct
    data class Typed(val choice: Choice?, val text: String) : AnswerAct
}

internal enum class AnswerPhase { SENDING, HELD, DROPPED }

internal class HeldAnswer(
    val server: String, val pane: Pane, val prompt: Prompt, val act: AnswerAct, val label: String,
    /** Tapped in the Questions view, which shows a refusal on its own entry. */
    val fromQuestions: Boolean = false,
    val feedback: (String) -> Unit = {},
    val delivered: () -> Unit = {},
) {
    var phase by mutableStateOf(AnswerPhase.SENDING)
    /** Why it was dropped. */
    var note by mutableStateOf<String?>(null)
    /** It has waited, so the box it was typed in is gone. */
    var waited = false
    /** The screen rows above the question when it was tapped, and the agent's open tool call then, if known. */
    var above: List<String>? = null
    var call: String? = null
    /** The app saw this question close, so a prompt with the same words is a later one. */
    var closed = false
    /** The keys went out, or may have, though nothing confirmed it: "not sent" would be wrong. */
    var mayHaveGone = false
    /** When it was dropped. */
    var endedAt = 0L
    /** It waited long enough for another question to have come up, so [above] must still be there. */
    var strict = false
    var job: Job? = null
    val choice: Choice? get() = when (act) { is AnswerAct.Pick -> act.choice; is AnswerAct.Typed -> act.choice; is AnswerAct.Key -> null }
}

/**
 * One try of a held answer, carried by the coroutine that makes it ([answerAttempt]). What the answer path would say
 * in a notice comes here instead, so a normal wait shows on the card only.
 */
internal class AnswerAttempt {
    var job: Job? = null
    /** Keys or text may have reached the pane: from here on nothing is ever sent again. */
    var wrote = false
    var said: String? = null
    var delivered = false
    /** The answer this is a try of. */
    var of: HeldAnswer? = null
    /** Set when the answer needs proof of its question; cleared by the read that gives it. */
    var toProve: HeldAnswer? = null

    /** Right before anything is typed. */
    fun writing() {
        if (toProve != null) throw AskIsNew()
        wrote = true
    }
}

/** The question on the screen is not proven to be the one this answer was given to. Nothing was typed. */
internal class AskIsNew : Exception()

internal val answerAttempt = ThreadLocal<AnswerAttempt?>()

internal const val ANSWER_NO_LINK = "Not sent. Reconnect and check the question before trying again."
internal const val ANSWER_LANE_BUSY = "Another input is already being sent to this pane."
internal const val ANSWER_LINK_CHANGED = "Not sent. Refresh the question before trying again."
internal const val ANSWER_PANE_UNCHECKED = "The pane could not be checked. Refreshing the question in Chat."
internal const val ANSWER_UNCONFIRMED = "Could not confirm delivery. Refresh the question before trying again."
internal const val ANSWER_WAITED_TOO_LONG = "Not sent. This answer waited 10 minutes and could not go. Answer again if the question is still open."

internal const val ANSWER_ASK_IS_NEW = "Not sent. The question may be new since you answered. Tap again to answer this one."
internal const val ANSWER_NEEDS_LINK = "Not sent. This question needs the connection. Answer again once it is back."

/** Reasons that can pass by themselves. Any other reason, known or not, ends the answer. */
private val PASSING = setOf(ANSWER_NO_LINK, ANSWER_LANE_BUSY, ANSWER_LINK_CHANGED, ANSWER_UNCONFIRMED, LOCKED_ANSWER_NOTE)
/** Reasons that can pass, but not for ever: the screen could not be read in full. */
private val UNREADABLE = setOf(QUESTION_UNVERIFIED_NOTE, ANSWER_PANE_UNCHECKED)
/** Reasons that mean the question is over for this answer. */
private val OVER = setOf(CURRENT_CARD_NOTE, QUESTION_GONE_NOTE, OCCUPANT_REFUSAL, OMP_ANSWERED_NOTE, ANSWER_ASK_IS_NEW, ANSWER_NEEDS_LINK)
private const val UNREADABLE_TRIES = 3
private const val HOLD_MS = 10 * 60_000L
/** The same question is still up after so short a wait. */
private const val BRIEF_MS = 10_000L
/** After "the question may be new", a tap within this time is for the one on the screen. */
private const val RETAP_MS = 60_000L
/** How long a pane may be missing from a connected server's list (it is filled again after a reconnect). */
private const val MISSING_MS = 10_000L

internal const val WILL_SEND_WHEN_CONNECTED = "Will send when connected"
internal const val QUEUED_SENDS_WHEN_READY = "Queued: sends when ready"

internal fun AppViewModel.heldAnswer(server: String?, paneId: String): HeldAnswer? = server?.let { heldAnswers[it to paneId] }

/** What the card's title says while [a] is on its way or after it was dropped; null with no answer. */
internal fun AppViewModel.heldTitle(a: HeldAnswer?): String? = when (a?.phase) {
    AnswerPhase.SENDING -> "Sending"
    AnswerPhase.HELD -> if (serverLive(a.server)) QUEUED_SENDS_WHEN_READY else WILL_SEND_WHEN_CONNECTED
    // In the title, which is in view: the whole reason is under the options, and may be below the end of the chat.
    AnswerPhase.DROPPED -> when {
        a.mayHaveGone -> "May have been sent"
        a.note == ANSWER_ASK_IS_NEW -> "Not sent: the question may be new"
        a.note == ANSWER_NEEDS_LINK -> "Not sent: needs the connection"
        else -> "Not sent"
    }
    else -> null
}

/** What a card needs to show an answer of its pane: the answer, its state in words, and Cancel. */
internal class HeldCard(val answer: HeldAnswer, val title: String?, val cancel: (HeldAnswer) -> Unit)

internal fun AppViewModel.heldCard(server: String?, paneId: String): HeldCard? =
    heldAnswer(server, paneId)?.let { HeldCard(it, heldTitle(it), ::cancelAnswer) }

/** A tap on the open pane's card, which was drawn from a read of [drawn]. */
internal fun AppViewModel.giveCardAnswer(paneId: String, drawn: Pane?, prompt: Prompt, act: AnswerAct, label: String) {
    val server = current?.id ?: return
    giveAnswer(HeldAnswer(server, drawn ?: paneOn(server, paneId) ?: return flash(ANSWER_NO_LINK), prompt, act, label))
}

private val STEP = Regex("""^Question \d+/\d+""")

/** A question with steps, ticks or a form behind it: an answer to it makes sense only after the ones before. */
internal fun isForm(p: Prompt): Boolean = p.multi || p.ompAsk != null || p.ompForm != null || p.compactAsk != null || p.openCodeForm ||
    p.claudeCheckboxAction != null || p.codexQueued || p.shownParts().tabs.size >= 2 || STEP.containsMatchIn(p.question)

/** Whether an answer to [p] given while [server] is away can wait for it: not steps, nor a question nothing could prove later. */
internal fun AppViewModel.canWaitForLink(server: String, paneId: String, p: Prompt): Boolean =
    !isForm(p) && (isMenu(p) || com.billmongan.herdrdroid.herdr.tellsApart(cardCache.get(server, paneId, null)?.let { rowsAboveAsk(it.screen, p) }))

/** A question that approves nothing: the same words and choices asked again take the same answer. */
internal fun isMenu(p: Prompt): Boolean = p.claudeAsk || p.compactAsk != null || p.codexQuestion || p.copilotAsk || p.grokAsk ||
    p.ompAsk != null || p.hermesClarify || p.openCodeQuestionFrame != null

/**
 * 2.2.32 (the user: "Not sent the question may be new please fix"): whether [live], read just now and already checked to
 * have the title, details and choices of the card, is the question [t]'s answer was given to. A slow tap or a new
 * connection is no sign of another question. Another tool call is one, and so is a permission prompt whose first the app
 * saw close. A menu then needs no more; a permission prompt also needs the same work above it ([sameAskInstance]), since
 * an old Yes must never approve a later request. The open tool call alone does not prove a permission prompt: the log can
 * lag behind the screen, and a subagent's prompts are not in it.
 */
internal suspend fun AppViewModel.proveAsk(t: AnswerAttempt, live: Prompt, history: suspend () -> String) {
    val a = t.of ?: return
    val call = runningCall(a.server, a.pane.id, menu = a.prompt.claudeAsk)
    if (a.call != null && call != null && a.call != call) throw AskIsNew()
    if (isMenu(a.prompt)) { t.toProve = null; return }
    if (a.closed) throw AskIsNew()
    if (t.toProve != null && !sameAskInstance(a.above, rowsAboveAsk(history(), live))) throw AskIsNew()
    t.toProve = null
}

/**
 * The card [a] was given on was last read so long ago that another question with its words can have come up since. After
 * a refusal that said so, the next tap is meant for the question that is there.
 */
private fun AppViewModel.givenOnAnOldRead(a: HeldAnswer, before: HeldAnswer?): Boolean {
    val now = android.os.SystemClock.elapsedRealtime()
    if (before?.note == ANSWER_ASK_IS_NEW && now - before.endedAt < RETAP_MS) return false
    return cardCache.seenAt(a.server, a.pane.id)?.let { now - it > BRIEF_MS } == true
}

/** What tells [a]'s question from a later one with the same words, as the app saw it at the tap. */
private fun AppViewModel.noteInstance(a: HeldAnswer) {
    if (a.above != null) return
    val open = paneText.takeIf { a.server == current?.id && paneTextPane == a.pane.id && it.isNotEmpty() }
    a.above = open?.let { rowsAboveAsk(it, a.prompt) } ?: cardCache.get(a.server, a.pane.id, null)?.let { rowsAboveAsk(it.screen, a.prompt) }
    a.call = runningCall(a.server, a.pane.id, menu = a.prompt.claudeAsk)
}

/**
 * Another way answered the pane's question (an alert, the terminal's keys): an answer that still waits is spent.
 * The [answerAttempt] guard below only works because the answer calls in [attempt] run synchronously on this thread
 * up to their launch: a suspension between [answerAttempt.set] and the launch would lose the thread-local and let this
 * cancel a try that is in flight. Keep those calls non-suspending; the try itself runs in the launched job.
 */
internal fun AppViewModel.answeredElsewhere(server: String, paneId: String) {
    if (answerAttempt.get() != null) return
    heldAnswer(server, paneId)?.takeIf { it.phase == AnswerPhase.HELD }?.let { it.job?.cancel(); forget(it) }
}

/**
 * 2.2.32: a live read of [pane] showed [screen], with no question. Herdr must also say that the agent no longer waits, since
 * a redraw can hide a question for a moment. An answer that may have been sent was, so its note goes. A new tap on the same
 * card is still refused for as long as before ([recentAnswerAge]).
 */
internal fun AppViewModel.questionClosed(server: String, pane: Pane, screen: String) {
    if (screen.isBlank() || pane.status == com.billmongan.herdrdroid.herdr.Status.NEEDS_YOU) return
    heldAnswer(server, pane.id)?.takeIf { it.phase == AnswerPhase.HELD }?.closed = true
    heldAnswer(server, pane.id)?.takeIf { it.mayHaveGone && it.pane.sameCardOccupant(pane) }?.let(::forget)
}

/** Takes a tapped answer. A new one replaces one that still waits; one being sent can't be changed. */
internal fun AppViewModel.giveAnswer(a: HeldAnswer, confirmed: Boolean = false) {
    val key = a.server to a.pane.id
    val old = heldAnswers[key]
    if (old?.phase == AnswerPhase.SENDING) {
        flash(ANSWER_ALREADY_SENDING); a.feedback(ANSWER_ALREADY_SENDING); return
    }
    noteInstance(a)
    (a.act as? AnswerAct.Pick)?.choice?.let { c ->
        // A choice the app never sends says why at once, connected or not.
        val never = com.billmongan.herdrdroid.herdr.cardChoiceBlockedReason(a.prompt, c) ?: CLIPPED_NOTE.takeIf { a.prompt.clipped }
        if (never != null && com.billmongan.herdrdroid.herdr.approveAllAsk(a.prompt, c) == null) {
            flash(never); a.feedback(never); return
        }
        if (!confirmed && askApproveAll(a, c)) return
    }
    old?.job?.cancel()
    a.strict = givenOnAnOldRead(a, old)
    heldAnswers[key] = a
    a.job = viewModelScope.launch { carry(a) }
}

internal fun AppViewModel.cancelAnswer(a: HeldAnswer) {
    if (a.phase == AnswerPhase.SENDING) return
    a.job?.cancel()
    forget(a)
}

internal fun AppViewModel.dropAnswers(server: String) {
    heldAnswers.filterKeys { it.first == server }.values.toList().forEach { it.job?.cancel(); forget(it) }
}

private fun AppViewModel.forget(a: HeldAnswer) {
    val key = a.server to a.pane.id
    if (heldAnswers[key] === a) heldAnswers.remove(key)
}

private fun AppViewModel.drop(a: HeldAnswer, why: String) {
    a.note = why
    noteFailure(a.server, a.pane.id, why, known = true)
    a.endedAt = android.os.SystemClock.elapsedRealtime()
    a.phase = AnswerPhase.DROPPED
    // Typed words are never lost: they go to the pane's answer box when the box they were typed in may be gone.
    (a.act as? AnswerAct.Typed)?.takeIf { (a.fromQuestions && a.waited || why == ANSWER_ASK_IS_NEW) && chatAnswerDraft(a.server, a.pane.id) == null }?.let {
        setChatAnswerDraft(a.server, a.pane.id, AppViewModel.ChatAnswerDraft(null, a.prompt, it.choice, it.text))
    }
    a.feedback(why)
    // 2.2.19's way out of a refusal, on the pane it happened in; not where this question is no longer the one asked.
    if (a.server == current?.id && why !in OVER) armRawAnswerIfRefusal(why, a.pane.id)
}

/** A target bound to the answer's own server and pane, whatever screen is open; null while nothing can be sent there. */
private fun AppViewModel.heldTarget(a: HeldAnswer): AppViewModel.CardTarget? {
    if (locked || !serverLive(a.server)) return null
    val client = clientFor(a.server) ?: return null
    return AppViewModel.CardTarget(client, client.connectionIdentity ?: return null, a.server, paneVisit,
        paneOn(a.server, a.pane.id) ?: return null, if (a.fromQuestions) 0L else -1L, held = true)
}

private suspend fun AppViewModel.carry(a: HeldAnswer) {
    val began = android.os.SystemClock.elapsedRealtime()
    fun waited() = android.os.SystemClock.elapsedRealtime() - began
    var unreadable = 0
    var seen = 0L
    var first = true
    var link: Any? = null
    while (true) {
        if (waited() > HOLD_MS) return drop(a, ANSWER_WAITED_TOO_LONG)
        // The tap itself goes at once; later tries only with the app in front, where its checks can run.
        val target = if (first || foreground) heldTarget(a) else null
        if (first) link = target?.connection
        first = false
        if (target == null || target.connection !== link || waited() > BRIEF_MS) a.strict = true
        var pause = HELD_LOOK_MS
        var refused: String? = null
        if (target != null) {
            seen = waited()
            if (!target.pane.sameCardOccupant(a.pane)) return drop(a, OCCUPANT_REFUSAL)
            if (!answerInFlight(a.server, a.pane.id)) {
                a.phase = AnswerPhase.SENDING
                val t = attempt(a, target)
                if (t.wrote || t.delivered) return sent(a, t)
                // With nothing said the question changed; a new card that already points to the same answer says so itself.
                val why = t.said ?: if (carriesAnswer(a.server, a.pane.id)) return forget(a) else CURRENT_CARD_NOTE
                if (why !in PASSING && why !in UNREADABLE) return drop(a, why)
                if ((why in UNREADABLE || why == ANSWER_UNCONFIRMED && serverLive(a.server)) && ++unreadable >= UNREADABLE_TRIES) return drop(a, why)
                pause = HELD_RETRY_MS
                refused = why
            }
        } else if (!serverLive(a.server) || locked || !foreground) seen = waited()
        else if (waited() - seen > MISSING_MS) return drop(a, QUESTION_GONE_NOTE)
        a.waited = true
        // Nothing to prove it by later, or steps before it: say so now instead of promising to send it.
        if (isForm(a.prompt) || a.strict && !isMenu(a.prompt) && !com.billmongan.herdrdroid.herdr.tellsApart(a.above)) return drop(a, refused?.takeIf { serverLive(a.server) } ?: ANSWER_NEEDS_LINK)
        a.phase = AnswerPhase.HELD
        heldAnswerPause(pause)
    }
}

private const val HELD_LOOK_MS = 500L
private const val HELD_RETRY_MS = 2_000L

private suspend fun AppViewModel.attempt(a: HeldAnswer, target: AppViewModel.CardTarget): AnswerAttempt {
    val t = AnswerAttempt()
    t.of = a
    if (a.strict) t.toProve = a
    answerAttempt.set(t)
    try {
        when (val act = a.act) {
            is AnswerAct.Pick -> answerChoice(a.pane.id, a.prompt, act.choice, target = target, confirmed = true)
            is AnswerAct.Key -> answerCardKey(target, a.prompt, act.key, a.label)
            is AnswerAct.Typed -> answerTyped(target, a.prompt, act.choice, act.text) { t.delivered = true; a.delivered() }
        }
    } finally {
        answerAttempt.remove()
    }
    t.job?.join()
    return t
}

/** Something was typed, or may have been: the answer is spent, whatever came after. */
private suspend fun AppViewModel.sent(a: HeldAnswer, t: AnswerAttempt) {
    cardCache.drop(a.server, a.pane.id)
    val said = t.said
    if (said == null || said.startsWith("Sent ") || t.delivered) {
        forget(a)
        said?.let(::flash)
    } else {
        a.mayHaveGone = true
        // 2.2.32: this note asks for another tap, so it and the buttons come once a tap is taken again. Another question ends the wait.
        if (said.startsWith(com.billmongan.herdrdroid.herdr.SUBMIT_UNSURE)) while (recentAnswerAge(a.server, a.pane.id) { true } != null) {
            if (cardCache.get(a.server, a.pane.id, null) != null) return forget(a)
            heldAnswerPause(HELD_LOOK_MS)
            // The question closed meanwhile ([questionClosed]).
            if (heldAnswer(a.server, a.pane.id) !== a) return
        }
        drop(a, if (said == ANSWER_UNCONFIRMED) CARD_MAY_HAVE_SENT else said)
    }
}

/**
 * The composer's typed answer to the question [card] shows, held like a tap. False when this is not an answer to it
 * (another question, or none): the composer's own route then decides ([AppViewModel.sendChatAnswerDraft]).
 */
internal fun AppViewModel.giveTypedAnswer(server: String?, pane: Pane?, card: Prompt?, draft: AppViewModel.ChatAnswerDraft): Boolean {
    val text = draft.text.trim()
    if (server == null || pane == null || card == null || text.isEmpty() || card.terminalReview || card.clipped) return false
    if (draft.target != null && (draft.target.server != server || !draft.target.pane.sameCardOccupant(pane))) return false
    val choice = if (cardAnswerStillFits(draft.prompt, card)) draft.choice
        else if (draft.prompt.isClaudeWriteInChoice(draft.choice)) card.choices.singleOrNull { card.isClaudeWriteInChoice(it) } ?: return false
        else return false
    giveAnswer(HeldAnswer(server, pane, card, AnswerAct.Typed(choice, text), text, delivered = {
        if (chatAnswerDraft(server, pane.id) == draft) setChatAnswerDraft(server, pane.id, null)
    }))
    return true
}
