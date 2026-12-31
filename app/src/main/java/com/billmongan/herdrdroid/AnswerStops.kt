package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
import com.billmongan.herdrdroid.herdr.claudeChatAnswerFits
import com.billmongan.herdrdroid.herdr.typedAsk
import kotlinx.coroutines.CancellationException

/*
 * 2.2.32 (the user: "It just told me the answer to the question wasn't sent and the question was still there and to answer
 * in terminal"): what a held answer ([HeldAnswer]) does about a reason that stopped it. Until a key that answers has
 * gone, a passing reason only means: read the question again and go on. After that key, nothing is sent again, and the app
 * reads until the screen tells whether the answer went in.
 */

internal enum class AnswerStop {
    /** No link, the lock, another write to the pane: tried again until the answer is too old. */
    WAIT,
    /** The screen moved or could not be checked: tried again for [LOOK_MS]. */
    LOOK,
    /** The question was gone or another one: believed once [SETTLE_TRIES] tries in a row over [SETTLE_MS] say it. */
    SETTLE,
    /** The text is in the field, and Enter was not pressed. */
    TYPED,
    /** A real stop. */
    KEEP,
}

private const val LOOK_MS = 60_000L
private const val SETTLE_TRIES = 2
private const val SETTLE_MS = 2_000L

private val WAITS = setOf(ANSWER_NO_PLACE, ANSWER_NO_LINK, ANSWER_LANE_BUSY, ANSWER_LINK_CHANGED, LOCKED_ANSWER_NOTE)
private val LOOKS = setOf(QUESTION_UNVERIFIED_NOTE, ANSWER_PANE_UNCHECKED, ANSWER_UNCONFIRMED, FIELD_UNVERIFIED_NOTE,
    ROW_UNSEEN_NOTE)
private val SETTLES = setOf(CURRENT_CARD_NOTE, QUESTION_GONE_NOTE, OMP_ANSWERED_NOTE, ROW_NOT_FOCUSED_NOTE,
    FIELD_NOTHING_CHANGED, FIELD_UNCHANGED, FIELD_PUT_BACK)
private val RESTORED = setOf(FIELD_UNCHANGED, FIELD_PUT_BACK)
/** Notes of a typed answer that stops before its Enter, and of a highlight that did not come. */
private val UNREAD_TEXT = setOf(FREE_TEXT_NOT_READ_BACK, com.billmongan.herdrdroid.herdr.ClaudeCompactAsk.TEXT_UNSEEN)

/** What [why], said by the try [t] of [a], means for the next one. Nothing that answers has gone. */
internal fun stopOf(why: String, t: AnswerAttempt, a: HeldAnswer, live: Boolean): AnswerStop = when {
    why in RESTORED -> AnswerStop.SETTLE
    // Nothing went, whatever this try did before.
    why == ANSWER_NO_PLACE && (!t.wrote || resumes(a)) -> AnswerStop.WAIT
    // The text may be in the field: only a path that knows its own text there goes on from it.
    t.wrote -> if (!resumes(a)) AnswerStop.TYPED else if (t.moved || why in UNREAD_TEXT) AnswerStop.SETTLE
        else if (why in WAITS || why in LOOKS) AnswerStop.LOOK else AnswerStop.KEEP
    t.moved -> AnswerStop.LOOK
    why == ANSWER_UNCONFIRMED && !live || why in WAITS -> AnswerStop.WAIT
    why in LOOKS -> AnswerStop.LOOK
    why in SETTLES || why.endsWith(com.billmongan.herdrdroid.herdr.ClaudeCompactAsk.ROW_UNSEEN) -> AnswerStop.SETTLE
    else -> AnswerStop.KEEP
}

/** Notes after which the same answer can go to the same question by one more tap ([AppViewModel.answerAgain]). */
internal fun reoffers(note: String?): Boolean = note != null && (note in WAITS || note in LOOKS || note in SETTLES ||
    note.endsWith(com.billmongan.herdrdroid.herdr.ClaudeCompactAsk.ROW_UNSEEN) || note == com.billmongan.herdrdroid.herdr.CodexQueuedQuestion.STALE ||
    note == ANSWER_MARKED || note == ANSWER_NEEDS_LINK || note == ANSWER_WAITED_TOO_LONG)

/** Whether another try finds the text of this one in the field and goes on to its Enter. */
private fun resumes(a: HeldAnswer): Boolean = (a.act as? AnswerAct.Typed)?.let { act ->
    a.prompt.copilotAsk || a.prompt.grokAsk || a.prompt.compactAsk != null || a.prompt.typedAsk(act.choice, act.text) != null
} == true

/** What an answer that ends with its text in the field says: the path's own words, unless they only ask for another look. */
internal fun typedNote(why: String, t: AnswerAttempt): String =
    if (t.text && (t.moved || why in LOOKS || why in SETTLES)) CARD_TYPED_NO_ENTER else why

/** Counts an answer's stops. */
internal class AnswerStops {
    private var lookedFrom: Long? = null
    private var settling = 0
    private var settledFrom = 0L

    /** Whether [stop] ends the answer now. */
    fun spent(stop: AnswerStop): Boolean {
        if (stop != AnswerStop.SETTLE) settling = 0
        if (stop != AnswerStop.LOOK) lookedFrom = null
        val now = android.os.SystemClock.elapsedRealtime()
        return when (stop) {
            AnswerStop.WAIT -> false
            AnswerStop.LOOK -> now - (lookedFrom ?: now.also { lookedFrom = it }) >= LOOK_MS
            AnswerStop.SETTLE -> {
                if (settling++ == 0) settledFrom = now
                settling >= SETTLE_TRIES && now - settledFrom >= SETTLE_MS
            }
            AnswerStop.TYPED, AnswerStop.KEEP -> true
        }
    }
}

/** A form whose rows are ticked or set one by one before it is submitted. */
internal fun addsUp(p: Prompt): Boolean = p.multi || p.claudeCheckboxAction != null || p.ompAsk != null ||
    p.compactAsk?.question?.multi == true

/** Notes of an answer whose Enter went, though nothing on the screen confirmed it. */
internal fun unsure(said: String): Boolean = said == CARD_MAY_HAVE_SENT || said == ANSWER_UNCONFIRMED ||
    said == ANSWER_PANE_UNCHECKED || said == FREE_TEXT_NO_RECEIPT || said == FREE_TEXT_STILL_SHOWN ||
    said == CLAUDE_ANSWER_UNCONFIRMED || said == CODEX_ANSWER_UNCONFIRMED || said == com.billmongan.herdrdroid.herdr.ClaudeCompactAsk.UNCONFIRMED

/** From here on a tap on the same card is taken again ([AppViewModel.recentAnswerAge]). */
private const val TAP_TAKEN_MS = 8_000L
/**
 * 2.3.6 (the user: "Omp says the app can't tell if the answer went through"): Oh My Pi can draw an answered box for many
 * seconds more on a busy computer, so its card goes on waiting quietly for this long.
 */
private const val OMP_REDRAW_MS = 30_000L
/** The time between two reads once [TAP_TAKEN_MS] has passed. */
private const val SLOW_LOOK_MS = 2_000L
/** So long without one readable screen, on a live link, and the app says that it can't tell. */
private const val UNREAD_MS = 30_000L
private const val CONFIRM_MS = 10 * 60_000L

internal fun HeldAnswer.canRecheck() = !receiptChanged && arrived && act is AnswerAct.Pick &&
    !batch && pane.agent != "omp" && !crossedLock && !closed

/**
 * Reads the pane until it shows whether [a], whose keys went, was taken: false when its question is closed or another one
 * is up, true when it is still asked once a new tap is possible, null when no read could tell. Two reads in a row must
 * agree that it closed, since a redraw can hide a question. No key is ever sent from here.
 */
internal suspend fun AppViewModel.whetherStillAsked(a: HeldAnswer, said: String): Boolean? {
    val began = a.writtenAt.takeIf { it >= 0 } ?: android.os.SystemClock.elapsedRealtime()
    var unchanged = a.canRecheck()
    if (unchanged && a.retryGuard != null && a.retryConnection === heldTarget(a)?.connection) return true
    var read = began
    var closed = 0
    val held = said.startsWith(com.billmongan.herdrdroid.herdr.SUBMIT_UNSURE)
    while (true) {
        // The chat already shows another question.
        if (held && recentAnswerAge(a.server, a.pane.id) { true } != null && cardCache.get(a.server, a.pane.id, null) != null) return false
        val elapsed = android.os.SystemClock.elapsedRealtime() - began
        // Poll a still-open dialog more often during the short retry window.
        if (unchanged && elapsed < ANSWER_RECHECK_MS) heldAnswerPause(minOf(200L, ANSWER_RECHECK_MS - elapsed))
        else if (!unchanged) heldAnswerPause(if (elapsed < TAP_TAKEN_MS) HELD_LOOK_MS else SLOW_LOOK_MS)
        if (heldAnswer(a.server, a.pane.id) !== a) return false
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - began > CONFIRM_MS) return null
        val target = if (foreground) heldTarget(a) else null
        if (target == null) { unchanged = false; if (!serverLive(a.server) || locked || !foreground) read = now else if (now - read > UNREAD_MS) return null; continue }
        if (!target.pane.sameCardOccupant(a.pane)) return false
        var asked: Boolean? = null
        val checked = readOrNull {
            with(target) {
                freshAnswerGuarded(client, a.prompt, onGone = { asked = false }, onReplaced = { asked = false },
                    fits = { was, live -> sameStep(a, was, live).also { asked = it } })
            }
        }
        val guard = checked?.second
        if (asked != true || guard == null || guard.screen == "-" || a.crossedLock || a.closed) unchanged = false
        if (unchanged && android.os.SystemClock.elapsedRealtime() - began >= ANSWER_RECHECK_MS) {
            a.retryGuard = guard
            a.retryConnection = target.connection
            return true
        }
        if (asked != null) read = now else if (now - read > UNREAD_MS) return null
        closed = if (asked == false) closed + 1 else 0
        if (closed == 2) return false
        if (asked == true && now - began >= (if (a.pane.agent == "omp") OMP_REDRAW_MS else TAP_TAKEN_MS)) return true
    }
}

/**
 * Whether [live] still asks what [a] answered. A tapped choice changes its card (a tick, the next step), so the whole card
 * counts. A typed answer changes the field's row first, so there only the question and its step count.
 */
private fun sameStep(a: HeldAnswer, was: Prompt, live: Prompt): Boolean {
    if (cardAnswerStillFits(was, live) || claudeChatAnswerFits(was, live)) return true
    if (a.act !is AnswerAct.Typed) return false
    fun step(p: Prompt) = Triple(p.question.filter(Char::isLetterOrDigit), p.shownParts().tabs.indexOfFirst { it.current }, p.grokStep)
    return step(was) == step(live)
}

/** [read], where a failed read (not a cancelled one) tells nothing. */
internal suspend fun <T> readOrNull(read: suspend () -> T?): T? = try { read() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
