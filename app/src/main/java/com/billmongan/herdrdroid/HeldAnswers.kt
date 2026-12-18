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
import com.billmongan.herdrdroid.ui.armRawAnswerIfRefusal
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/*
 * 2.2.20 (Bill: "cache my response in case you can't send right away and then seamlessly send asynchronously"): a tap
 * on a card is taken at once and belongs to its question (server, pane, occupant, the whole question), not to the
 * screen it was tapped on. It goes through the same checked answer path as always ([AppViewModel.answerChoice] and the
 * others): the live screen is read and must show that very question right before the keys. Memory only.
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
}

internal val answerAttempt = ThreadLocal<AnswerAttempt?>()

internal const val ANSWER_NO_LINK = "Not sent. Reconnect and check the question before trying again."
internal const val ANSWER_LANE_BUSY = "Another input is already being sent to this pane."
internal const val ANSWER_LINK_CHANGED = "Not sent. Refresh the question before trying again."
internal const val ANSWER_PANE_UNCHECKED = "The pane could not be checked. Refreshing the question in Chat."
internal const val ANSWER_UNCONFIRMED = "Could not confirm delivery. Refresh the question before trying again."
internal const val ANSWER_WAITED_TOO_LONG = "Not sent. This answer waited 10 minutes and could not go. Answer again if the question is still open."

/** Reasons that can pass by themselves. Any other reason, known or not, ends the answer. */
private val PASSING = setOf(ANSWER_NO_LINK, ANSWER_LANE_BUSY, ANSWER_LINK_CHANGED, ANSWER_UNCONFIRMED, LOCKED_ANSWER_NOTE)
/** Reasons that can pass, but not for ever: the screen could not be read in full. */
private val UNREADABLE = setOf(QUESTION_UNVERIFIED_NOTE, ANSWER_PANE_UNCHECKED)
/** Reasons that mean the question is over for this answer. */
private val OVER = setOf(CURRENT_CARD_NOTE, QUESTION_GONE_NOTE, OCCUPANT_REFUSAL, OMP_ANSWERED_NOTE)
private const val UNREADABLE_TRIES = 3
private const val HOLD_MS = 10 * 60_000L
/** How long a pane may be missing from a connected server's list (it is filled again after a reconnect). */
private const val MISSING_MS = 10_000L

internal const val WILL_SEND_WHEN_CONNECTED = "Will send when connected"
internal const val QUEUED_SENDS_WHEN_READY = "Queued: sends when ready"

internal fun AppViewModel.heldAnswer(server: String?, paneId: String): HeldAnswer? = server?.let { heldAnswers[it to paneId] }

/** What the card's title says while [a] is on its way; null once it is not. */
internal fun AppViewModel.heldTitle(a: HeldAnswer?): String? = when (a?.phase) {
    AnswerPhase.SENDING -> "Sending"
    AnswerPhase.HELD -> if (serverLive(a.server)) QUEUED_SENDS_WHEN_READY else WILL_SEND_WHEN_CONNECTED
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

/** Takes a tapped answer. A new one replaces one that still waits; one being sent can't be changed. */
internal fun AppViewModel.giveAnswer(a: HeldAnswer, confirmed: Boolean = false) {
    val key = a.server to a.pane.id
    val old = heldAnswers[key]
    if (old?.phase == AnswerPhase.SENDING) return
    (a.act as? AnswerAct.Pick)?.choice?.let { c ->
        // A choice the app never sends says why at once, connected or not.
        val never = com.billmongan.herdrdroid.herdr.cardChoiceBlockedReason(a.prompt, c) ?: CLIPPED_NOTE.takeIf { a.prompt.clipped }
        if (never != null && com.billmongan.herdrdroid.herdr.approveAllAsk(a.prompt, c) == null) {
            flash(never); a.feedback(never); return
        }
        if (!confirmed && askApproveAll(a, c)) return
    }
    old?.job?.cancel()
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
    a.phase = AnswerPhase.DROPPED
    // Words typed in the Questions view are never lost: they go to the pane's answer box.
    (a.act as? AnswerAct.Typed)?.takeIf { a.fromQuestions && a.waited && chatAnswerDraft(a.server, a.pane.id) == null }?.let {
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
    while (true) {
        // The tap itself goes at once; later tries only with the app in front, where its checks can run.
        val target = if (first || foreground) heldTarget(a) else null
        first = false
        var pause = HELD_LOOK_MS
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
            }
        } else if (!serverLive(a.server) || locked || !foreground) seen = waited()
        else if (waited() - seen > MISSING_MS) return drop(a, QUESTION_GONE_NOTE)
        if (waited() > HOLD_MS) return drop(a, ANSWER_WAITED_TOO_LONG)
        a.waited = true
        a.phase = AnswerPhase.HELD
        heldAnswerPause(pause)
    }
}

private const val HELD_LOOK_MS = 500L
private const val HELD_RETRY_MS = 2_000L

private suspend fun AppViewModel.attempt(a: HeldAnswer, target: AppViewModel.CardTarget): AnswerAttempt {
    val t = AnswerAttempt()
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
private fun AppViewModel.sent(a: HeldAnswer, t: AnswerAttempt) {
    cardCache.drop(a.server, a.pane.id)
    val said = t.said
    if (said == null || said.startsWith("Sent ") || t.delivered) {
        forget(a)
        said?.let(::flash)
    } else drop(a, if (said == ANSWER_UNCONFIRMED) CARD_MAY_HAVE_SENT else said)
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
