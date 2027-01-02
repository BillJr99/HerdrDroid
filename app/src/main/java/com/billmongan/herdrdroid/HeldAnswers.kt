package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.CardInput
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.ApprovalScope
import com.billmongan.herdrdroid.herdr.Arrival
import com.billmongan.herdrdroid.herdr.approvalScope
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
import com.billmongan.herdrdroid.herdr.isClaudeWriteInChoice
import com.billmongan.herdrdroid.herdr.rowsAboveAsk
import com.billmongan.herdrdroid.herdr.sameAskInstance
import com.billmongan.herdrdroid.ui.armRawAnswerIfRefusal
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * 2.2.20 (asked for: "cache my response in case you can't send right away and then seamlessly send asynchronously"): a tap
 * on a card is taken at once and belongs to its question (server, pane, occupant, the whole question), not to the
 * screen it was tapped on. It goes through the same checked answer path as always ([AppViewModel.answerChoice] and the
 * others): the live screen is read and must show that very question right before the keys. Memory only.
 *
 * One that has waited (no link, a lock, the app away, or more than [BRIEF_MS]), or was tapped on a card last read longer
 * ago than that, also needs proof that the question is the
 * one it was given to or that the tap applies to the complete live request ([proveAsk]). Otherwise the card marks
 * the choice for review.
 *
 * 2.2.32 ("Really cut down on question render failures, answer failures and refusals"): what stops an answer before
 * anything was entered is judged by [stopOf]. A reason that passes by itself is waited out here, for questions with steps
 * too, and the question is read again before every try. One answer is kept per pane, so while one waits on a form whose
 * answers add up, a tap on another row is not taken: Submit would go without it.
 */

internal sealed interface AnswerAct {
    data class Pick(val choice: Choice) : AnswerAct
    data class Key(val key: String) : AnswerAct
    data class Typed(val choice: Choice?, val text: String) : AnswerAct
}

internal enum class AnswerPhase { SENDING, HELD, DROPPED }

internal class HeldAnswer(
    val server: String, val pane: Pane, prompt: Prompt, act: AnswerAct, val label: String,
    /** Tapped in the Questions view, which shows a refusal on its own entry. */
    val fromQuestions: Boolean = false,
    val feedback: (String) -> Unit = {},
    val delivered: () -> Unit = {},
) {
    /** The question it was given to and the answer: 2.3.4, as they are drawn now, once the same question is drawn anew ([follow]). */
    var prompt = prompt
        private set
    var act = act
        private set
    var questionGeneration: Long? = null
    private var follows = 0
    /** Goes on with [live] when that is the same question in another layout, at most [MAX_FOLLOWS] times. */
    fun follow(live: Prompt, queued: Boolean = false): Boolean {
        if (follows >= MAX_FOLLOWS) return false
        act = (if (queued) followTick(prompt, live, act) else followAnswer(prompt, live, act)) ?: return false
        prompt = live
        follows++
        return true
    }
    /** What is different in the question that is on the screen instead. */
    var changed: String? = null
    /** The same for the log: the kind of difference and which copy was partly read, never the question's words. */
    var stopped: String? = null
    val tappedAt = android.os.SystemClock.elapsedRealtime()
    var crossedLock = false
    var phase by mutableStateOf(AnswerPhase.SENDING)
    /** 2.3.6: the computer made its check and took the answer's own keys or text, so the card may say that it was sent. */
    var writtenAt = -1L
    var streamedStep: Prompt? = null
    var streamConfirmed = false
    var receiptChanged = false
    var retryGuard: com.billmongan.herdrdroid.herdr.CardGuard? = null
    var retryConnection: Any? = null
    var arrived by mutableStateOf(false)
    /** Why it was dropped. */
    var note by mutableStateOf<String?>(null)
    private var deliveredNotified = false

    /** Tells the one [delivered] callback once, however many completion paths reach it. */
    fun notifyDelivered() {
        if (deliveredNotified) return
        deliveredNotified = true
        delivered()
    }
    /** It has waited, so the box it was typed in is gone. */
    var waited = false
    /** It waited for the connection, or for the app to be back in front, and its card said that it would go. You may have looked away since. */
    var promised = false
    /** What it waits for is a free channel on the computer. */
    var noPlace by mutableStateOf(false)
    /** The screen rows above the question when it was tapped, and the agent's open tool call then, if known. */
    var above: List<String>? = null
    var provisional = false
    var call: String? = null
    /** The app saw this question close, so a prompt with the same words is a later one. */
    var closed = false
    /** The keys went out, or may have, though nothing confirmed it: "not sent" would be wrong. */
    var mayHaveGone by mutableStateOf(false)
    /** When it was dropped. */
    var endedAt = 0L
    /** It waited long enough for another question to have come up, so [above] must still be there. */
    var strict = false
    /** 2.3.0: one of the answers of one tap on "Answer as recommended". It never follows a changed request. */
    var batch = false
    /** Told once whether it went ([RecommendedRun]). */
    var ended: ((Boolean) -> Unit)? = null
    fun end(went: Boolean) { ended.also { ended = null }?.invoke(went) }
    var job: Job? = null
    /** 2.3.2: the timer that dismisses a dropped tap with no words of his own. */
    var autoDismiss: Job? = null
    val choice: Choice? get() = when (val act = act) { is AnswerAct.Pick -> act.choice; is AnswerAct.Typed -> act.choice; is AnswerAct.Key -> null }
}

/**
 * One try of a held answer, carried by the coroutine that makes it ([answerAttempt]). What the answer path would say
 * in a notice comes here instead, so a normal wait shows on the card only.
 */
internal class AnswerAttempt {
    var beforeAnswer: (() -> Boolean)? = null
    var stillQueued: (() -> Boolean)? = null
    var job: Job? = null
    /** Text may be in the answer field. Arrows alone do not count: they answer nothing, and each try reads the highlight. */
    var wrote = false
    /** The answer's own text went into the field, and no Enter with it. */
    var text = false
    /** A key that answers may have reached the pane: from here on nothing is ever sent again. */
    var committed = false
    /** The computer refused or could not make its check before the keys: the screen moved, no more than that. */
    var moved = false
    var said: String? = null
    var delivered = false
    /** The answer this is a try of. */
    var of: HeldAnswer? = null
    /** Set when the answer needs proof of its question; cleared by the read that gives it. */
    var toProve: HeldAnswer? = null
    var changedRequest = false
    /** The question that its last read of the pane found, whether it fits or not. */
    var live: Prompt? = null

    /** Right before [input] is typed; null for input of another kind, which counts as an answer. */
    fun writing(input: CardInput? = null) {
        if (toProve != null || stillQueued?.invoke() == false) throw AskIsNew()
        if (changedRequest) {
            val a = of ?: throw AskIsNew()
            if (a.crossedLock || a.mayHaveGone || committed || !a.withinTapWindow()) throw AskIsNew()
        }
        val keys = (input as? CardInput.Keys)?.keys
        // A key tapped on the card is the answer itself.
        if (keys != null && of?.act !is AnswerAct.Key) {
            // Raise and Lower effort on Claude's model list are one arrow each: there it is the whole answer.
            if (keys.all { it in MOVES } && of?.prompt?.claudeModelControl != true) return
            if (keys.all { it in EDITS } || keys == listOf("z") && of?.prompt?.grokAsk == true && of?.act is AnswerAct.Typed) { wrote = true; return }
        }
        // The typed value and its verified Enter are one answer. Never spend another Enter.
        val finishingText = text && !committed && keys == listOf("enter")
        if (!finishingText && beforeAnswer?.invoke() == false) throw AskIsNew()
        wrote = true
        // Text for a tapped row, such as the number of a listed option, is the answer too.
        if (input is CardInput.Text && !input.enter && of?.act is AnswerAct.Typed) text = true else committed = true
    }

    /** The computer took the input. Arrows, and text with no Enter yet, are not the answer. */
    fun arrived() {
        if (committed) of?.let {
            it.writtenAt = android.os.SystemClock.elapsedRealtime()
            it.arrived = true
        }
    }

    /** The state to go [back] to when the computer refused the input before typing any of it. */
    fun mark() = Triple(wrote, text, committed)
    fun back(to: Triple<Boolean, Boolean, Boolean>) { wrote = to.first; text = to.second; committed = to.third }

    private companion object {
        val MOVES = setOf("up", "down", "left", "right")
        /** Ctrl+U empties the field, Tab opens Codex's notes, and Shift+Left its list of questions. Grok's z opens its field. */
        val EDITS = setOf("ctrl+u", "tab", "shift+left")
    }
}

/** The question on the screen is not proven to be the one this answer was given to. Nothing was typed. */
internal class AskIsNew : Exception()

internal val answerAttempt = ThreadLocal<AnswerAttempt?>()

internal const val ANSWER_NO_LINK = "Not sent. Reconnect and check the question before trying again."
/** 2.3.4: the computer had no free channel, so nothing was sent. The answer waits and goes by itself; this is the title of its card. */
internal const val ANSWER_NO_PLACE = "Waiting for the server"
internal const val ANSWER_LANE_BUSY = "Another input is already being sent to this pane."
internal const val ANSWER_LINK_CHANGED = "Not sent. Refresh the question before trying again."
internal const val ANSWER_PANE_UNCHECKED = "The pane could not be checked. Refreshing the question in Chat."
internal const val ANSWER_UNCONFIRMED = "Could not confirm delivery. Refresh the question before trying again."
internal const val ANSWER_WAITED_TOO_LONG = "Not sent. This answer waited 10 minutes and could not go. Answer again if the question is still open."

internal const val ANSWER_MARKED = "This is a new request. Your choice is marked: tap to send."
internal const val ANSWER_ONE_FIRST = "Your last answer to this question is still on its way. Tap again once it is in."
internal const val ANSWER_NEEDS_LINK = "Not sent. This question needs the connection. Answer again once it is back."

/** Reasons that mean the question is over for this answer. */
private val OVER = setOf(CURRENT_CARD_NOTE, QUESTION_GONE_NOTE, OCCUPANT_REFUSAL, OMP_ANSWERED_NOTE, ANSWER_MARKED, ANSWER_NEEDS_LINK)
private const val MAX_FOLLOWS = 2
/** The same question is still up after so short a wait. */
private const val BRIEF_MS = 10_000L
private const val FRESH_YES_MS = 60_000L
/** How long a pane may be missing from a connected server's list (it is filled again after a reconnect). */
private const val MISSING_MS = 10_000L

internal const val WILL_SEND_WHEN_CONNECTED = "Will send when connected"
internal const val QUEUED_SENDS_WHEN_READY = "Queued: sends when ready"

internal fun AppViewModel.heldAnswer(server: String?, paneId: String): HeldAnswer? = server?.let { heldAnswers[it to paneId] }

/** What the card's title says while [a] is on its way or after it was dropped; null with no answer. */
internal fun AppViewModel.heldTitle(a: HeldAnswer?): String? = when (a?.phase) {
    AnswerPhase.SENDING -> if (a.arrived) "Sent, waiting for ${a.pane.agentName.ifBlank { "the agent" }}" else
        // Nothing can tell yet: the card says only that the app checks.
        if (a.mayHaveGone) null else "Sending\u2026"
    AnswerPhase.HELD -> if (a.noPlace && serverLive(a.server)) ANSWER_NO_PLACE else if (serverLive(a.server)) QUEUED_SENDS_WHEN_READY else WILL_SEND_WHEN_CONNECTED
    // In the title, which is in view: the whole reason is under the options, and may be below the end of the chat.
    AnswerPhase.DROPPED -> when {
        a.mayHaveGone -> "May have been sent"
        a.note == ANSWER_MARKED -> null
        a.note == ANSWER_NEEDS_LINK -> "Not sent: needs the connection"
        else -> "Not sent"
    }
    else -> null
}

/** Hide only the question being submitted. Keep navigation, checkboxes and a failed answer available. */
internal fun AppViewModel.submittingCard(server: String?, pane: Pane?, prompt: Prompt?): Boolean {
    if (pane == null || prompt == null) return false
    if (server != null && answeredQueue(server, pane, prompt)) return true
    val a = heldAnswer(server, pane.id) ?: return false
    if (a.phase != AnswerPhase.SENDING || !a.pane.sameCardOccupant(pane) ||
        (a.prompt != prompt && !sameAsk(a.prompt, prompt))) return false
    return a.endsDialog()
}

/** A tick, navigation or an intermediate choice leaves the form on screen. */
internal fun HeldAnswer.endsDialog(): Boolean {
    val tabs = prompt.shownParts().tabs
    if (tabs.size > 1 && tabs.none { it.current && it.submit }) return false
    return when (val action = act) {
        is AnswerAct.Key -> false
        is AnswerAct.Typed -> !addsUp(prompt)
        is AnswerAct.Pick -> prompt.isTickSubmit(action.choice) ||
            !addsUp(prompt) && !com.billmongan.herdrdroid.herdr.isCheckbox(action.choice.label) &&
                action.choice.label != "Show full command"
    }
}

/** What a card needs to show an answer of its pane: the answer, its state in words, and Cancel. */
internal class HeldCard(val answer: HeldAnswer, val title: String?, val cancel: (HeldAnswer) -> Unit,
    /** 2.2.33: gives the same answer to the question on the screen now; null where that is not the same question. */
    val again: (() -> Unit)? = null)

internal fun AppViewModel.heldCard(server: String?, paneId: String): HeldCard? =
    heldAnswer(server, paneId)?.let { HeldCard(it, heldTitle(it), ::cancelAnswer, answerAgain(it)) }

/**
 * 2.2.33 ("seamless and non-refusing"): a dropped answer keeps the user's choice, one tap from going to the question that
 * is on the screen. It is a new answer, given to the card as it is drawn now, with every check and the approve-everything
 * dialog. Never for one that may have gone, nor for a card that asks or offers anything else.
 */
internal fun AppViewModel.answerAgain(a: HeldAnswer): (() -> Unit)? {
    if (a.phase != AnswerPhase.DROPPED || a.mayHaveGone || !reoffers(a.note) || locked || !serverLive(a.server)) return null
    val pane = paneOn(a.server, a.pane.id)?.takeIf { it.sameCardOccupant(a.pane) } ?: return null
    val card = cardCache.get(a.server, a.pane.id, pane)?.prompt?.takeIf { cardAnswerStillFits(a.prompt, it) } ?: return null
    fun now(c: Choice) = card.choices.singleOrNull { it.keys == c.keys && it.label == c.label }
    val act = when (val was = a.act) {
        is AnswerAct.Pick -> AnswerAct.Pick(now(was.choice) ?: return null)
        is AnswerAct.Typed -> AnswerAct.Typed(was.choice?.let { now(it) ?: return null }, was.text)
        is AnswerAct.Key -> was
    }
    return {
        giveAnswer(HeldAnswer(a.server, pane, card, act, a.label, a.fromQuestions, a.feedback, delivered = {
            a.notifyDelivered()
            // The words were kept in the answer box when the first try was dropped.
            if (act is AnswerAct.Typed && chatAnswerDraft(a.server, pane.id)?.text?.trim() == act.text.trim()) setChatAnswerDraft(a.server, pane.id, null)
        }))
    }
}

/** A tap on the open pane's card, which was drawn from a read of [drawn]. */
internal fun AppViewModel.giveCardAnswer(paneId: String, drawn: Pane?, prompt: Prompt, act: AnswerAct, label: String) {
    val server = current?.id ?: return
    giveAnswer(HeldAnswer(server, drawn ?: paneOn(server, paneId) ?: return flash(ANSWER_NO_LINK), prompt, act, label))
}

/** Whether the card has enough context to promise an offline answer without relying on a short-lived tap. */
internal fun AppViewModel.canWaitForLink(server: String, paneId: String, p: Prompt): Boolean =
    isMenu(p) || com.billmongan.herdrdroid.herdr.tellsApart(cardCache.get(server, paneId, null)?.let { rowsAboveAsk(it.screen, p) })

/** A question that approves nothing: the same words and choices asked again take the same answer. */
internal fun isMenu(p: Prompt): Boolean = p.claudeAsk || p.compactAsk != null || p.codexQuestion || p.copilotAsk || p.grokAsk || p.museAsk ||
    p.ompAsk != null || p.ompForm != null || p.hermesClarify || p.openCodeQuestionFrame != null || p.codexQueued

/** A card that lets the agent do something: run a command, change a file, use a permission. Not a question of its own ([isMenu]). */
internal fun asksPermission(p: Prompt): Boolean = !isMenu(p) && (p.approvalIdentity != null || p.openCodePermission ||
    p.parts?.command != null || p.choices.any { it.approvalScope() != ApprovalScope.UNKNOWN })

private fun HeldAnswer.withinTapWindow(): Boolean =
    isMenu(prompt) || choice?.approvalScope() == ApprovalScope.REFUSAL ||
        android.os.SystemClock.elapsedRealtime() - tappedAt in 0L until FRESH_YES_MS

/** Only named, single-use choices can follow a changed request. A raw key could mean something else. */
private fun HeldAnswer.fitsReplacement(live: Prompt): Boolean {
    val c = (act as? AnswerAct.Pick)?.choice ?: return false
    val scope = c.approvalScope()
    if (scope == ApprovalScope.STANDING || c !in prompt.choices || c !in live.choices || !cardAnswerStillFits(prompt, live)) return false
    // The same options under the same text: nothing is approved here, so a part of the text is enough.
    if (scope == ApprovalScope.REFUSAL || isMenu(prompt)) return true
    if (prompt.clipped || live.clipped || prompt.topOffScreen || live.topOffScreen ||
        prompt.recoveredClippedApproval || live.recoveredClippedApproval || prompt.unreadQuestion || live.unreadQuestion) return false
    if (prompt.parts != live.parts || prompt.question != live.question) return false
    val parts = prompt.parts ?: return false
    return scope == ApprovalScope.ONCE && !changesFiles(prompt) && (!parts.command.isNullOrBlank() || parts.details.any { it.isNotBlank() })
}

/**
 * A prompt to edit or write a file names the file, while the change itself may stand above it (Codex shows only the path).
 * Two such prompts can read alike and mean different changes, so a Yes never follows from one to the other.
 */
internal fun changesFiles(p: Prompt): Boolean {
    val parts = p.parts
    val command = parts?.command?.trim().orEmpty()
    // What it asks and its title only: a command, a rule or a reason beside it may well hold such a word, and the
    // question can hold all of the prompt in one line.
    return "Accept this file edit?" in p.question || FILE_CHANGE_ASK.containsMatchIn(p.question) ||
        // "Create timestamp file" can be the title of a command, which the card shows whole.
        !RUNS_A_COMMAND.containsMatchIn(p.question) && parts?.blocks.orEmpty().any { it.kind != com.billmongan.herdrdroid.herdr.QKind.COMMAND && FILE_CHANGE_TITLE.containsMatchIn(it.text) } ||
        // Only a path: the change to it is not in the card.
        ONLY_A_PATH.matches(command)
}

/** "Do you want to make this edit to a.txt?", "Allow changes in this file?": the change is within a few words of the asking. */
private val FILE_CHANGE_ASK = Regex("""\b(do you want|would you like|allow|may i|can i|shall i|should i|is it ok|ok)(\s+[\w'"]+){0,4}?\s+(edits?|editing|writ(e|ing)|creat(e|ing|ion)|overwrit(e|ing)|patch(es)?|modify(ing)?|sav(e|ing)|replac(e|ing)|updat(e|es|ing)|apply(ing)?|changes?)\b[^?]*\?""", RegexOption.IGNORE_CASE)
private val RUNS_A_COMMAND = Regex("""^\s*bash command\b|\brun(ning)? (this|the following) command\?""", RegexOption.IGNORE_CASE)
/** "Edit file", "Create file src/a.py", "Description: Apply proposed file edits", or a question in the text that asks for a change. */
private val FILE_CHANGE_TITLE = Regex("""^\s*(description:\s*)?(edit|write|create|overwrite|update|modify|apply|patch)(\s+\w+)?\s+(file|edits?|patch|changes)\b|\b(make|apply) (this|these|the following) (edits?|changes?)\b""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
private val ONLY_A_PATH = Regex("""(~|\.{1,2})?/\S+|\S+\.[A-Za-z0-9]{1,8}""")

/** Distinguish a redraw from a later request. A new request never starts a second send. */
internal suspend fun AppViewModel.proveAsk(t: AnswerAttempt, live: Prompt, history: suspend () -> String) {
    val a = t.of ?: return
    val call = runningCall(a.server, a.pane.id, menu = a.prompt.claudeAsk)
    val changedCall = a.call != null && call != null && a.call != call
    val changedRows = !isMenu(a.prompt) && t.toProve != null && !changedCall && !a.closed &&
        !sameAskInstance(a.above, rowsAboveAsk(history(), live))
    if (locked || a.mayHaveGone || paneOn(a.server, a.pane.id)?.sameCardOccupant(a.pane) != true) throw AskIsNew()
    if (changedCall || a.closed || changedRows || t.changedRequest) {
        if (a.batch || a.crossedLock || t.wrote || t.committed || !a.withinTapWindow() || !a.fitsReplacement(live)) throw AskIsNew()
        t.changedRequest = true
    }
    t.toProve = null
}

private fun AppViewModel.givenOnAnOldRead(a: HeldAnswer): Boolean =
    cardCache.seenAt(a.server, a.pane.id)?.let { android.os.SystemClock.elapsedRealtime() - it > BRIEF_MS } == true

/** What tells [a]'s question from a later one with the same words, as the app saw it at the tap. */
internal fun AppViewModel.noteInstance(a: HeldAnswer) {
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
    tickCards[server to paneId]?.stop()
    heldAnswer(server, paneId)?.takeIf { it.phase == AnswerPhase.HELD }?.let { it.job?.cancel(); forget(it) }
}

/**
 * 2.2.32: a live read of [pane] showed [screen], with no question. Herdr must also say that the agent no longer waits, since
 * a redraw can hide a question for a moment. An answer that may have been sent was, so its note goes. 2.3.0: the note
 * of one that was not sent goes too, for nothing is left to answer; not one with words you typed. A new tap on the same
 * card is still refused for as long as before ([recentAnswerAge]).
 */
internal fun AppViewModel.questionClosed(server: String, pane: Pane, screen: String) {
    if (screen.isBlank() || pane.status == com.billmongan.herdrdroid.herdr.Status.NEEDS_YOU) return
    tickCards[server to pane.id]?.closed()
    heldAnswer(server, pane.id)?.takeIf { it.phase == AnswerPhase.HELD }?.closed = true
    heldAnswer(server, pane.id)?.takeIf { (it.mayHaveGone || it.phase == AnswerPhase.DROPPED && it.act !is AnswerAct.Typed) && it.pane.sameCardOccupant(pane) }?.let(::forget)
}

/** Takes a tapped answer. A new one replaces one that still waits; one being sent can't be changed. */
internal fun AppViewModel.giveAnswer(a: HeldAnswer, confirmed: Boolean = false) {
    val key = a.server to a.pane.id
    if (questionRuns[key]?.owns == true) {
        a.feedback(ANSWER_ALREADY_SENDING)
        a.end(false)
        return
    }
    val old = heldAnswers[key]
    if (old == null && !confirmed && !a.batch && queueTick(a)) return
    if (old?.phase == AnswerPhase.SENDING) {
        flash(ANSWER_ALREADY_SENDING); a.feedback(ANSWER_ALREADY_SENDING); return
    }
    // The answers of such a form go together, so the one that waits goes first ([addsUp]).
    if (old?.phase == AnswerPhase.HELD && old.act != a.act && addsUp(old.prompt)) {
        flash(ANSWER_ONE_FIRST); a.feedback(ANSWER_ONE_FIRST); return
    }
    if (locked) a.crossedLock = true
    noteInstance(a)
    (a.act as? AnswerAct.Pick)?.choice?.let { c ->
        // A choice the app never sends says why at once, connected or not.
        val never = com.billmongan.herdrdroid.herdr.cardChoiceBlockedReason(a.prompt, c) ?: CLIPPED_NOTE.takeIf { a.prompt.clipped }
        if (never != null && com.billmongan.herdrdroid.herdr.approveAllAsk(a.prompt, c) == null) {
            flash(never); a.feedback(never); return
        }
        if (!confirmed && askApproveAll(a, c)) return
    }
    if (old?.phase == AnswerPhase.DROPPED && old.mayHaveGone && old.act == a.act && !a.batch &&
        old.pane.sameCardOccupant(a.pane) && sameAsk(old.prompt, a.prompt)) {
        a.retryGuard = old.retryGuard
        a.retryConnection = old.retryConnection
    }
    old?.job?.cancel()
    old?.end(false)
    a.strict = givenOnAnOldRead(a) || a.batch && com.billmongan.herdrdroid.herdr.tellsApart(a.above)
    if (a.fromQuestions) a.questionGeneration = questionsFeed.aggregator.entry("${a.server}|${a.pane.id}")
        ?.takeIf { it.prompt == a.prompt }?.generation
    submittedQuestions.remove(key)
    heldAnswers[key] = a
    if (a.endsDialog() && serverLive(a.server)) answerStatusChanged(a.server, a.pane)
    a.job = viewModelScope.launch { carry(a) }
}

internal fun AppViewModel.cancelAnswer(a: HeldAnswer) {
    if (a.phase == AnswerPhase.SENDING) return
    a.job?.cancel()
    forget(a)
}

internal fun AppViewModel.dropAnswers(server: String) {
    tickCards.keys.filter { it.first == server }.forEach { tickCards.remove(it)?.stop() }
    heldAnswers.filterKeys { it.first == server }.values.toList().forEach { it.job?.cancel(); forget(it) }
}

/** Arrows and the like only move in a list; Esc is an answer. A tick in a box sends nothing by itself. */
internal fun AppViewModel.record(a: HeldAnswer, arrival: Arrival) {
    val answers = when (val act = a.act) {
        is AnswerAct.Key -> act.key == "esc"
        is AnswerAct.Pick -> !com.billmongan.herdrdroid.herdr.isCheckbox(act.choice.label)
        is AnswerAct.Typed -> true
    }
    if (answers) recordCardAnswer(a.server, a.pane.id, a.prompt, (a.act as? AnswerAct.Typed)?.text ?: a.label, arrival, a.pane.agentName)
}

private fun AppViewModel.forget(a: HeldAnswer, went: Boolean = false) {
    if (went) { record(a, Arrival.ARRIVED); a.notifyDelivered() }
    a.autoDismiss?.cancel()
    a.end(went)
    val key = a.server to a.pane.id
    if (heldAnswers[key] === a) {
        if (went && a.endsDialog()) submittedQuestions[key] = AppViewModel.SubmittedQuestion(a.pane, a.prompt)
        heldAnswers.remove(key)
        if (a.endsDialog()) answerStatusChanged(a.server, a.pane)
    }
    if (went) finishQuestion(a)
}

internal fun AppViewModel.finishQuestion(a: HeldAnswer) {
    val generation = a.questionGeneration ?: return
    val key = "${a.server}|${a.pane.id}"
    if (a.endsDialog()) questionsFeed.answered(key, generation)
    else questionsFeed.afterStep(key, generation)
}

/** Says in the log why [a] stopped, and has the list read its pane again at once, so the card shows the question as it is now. */
private fun AppViewModel.noteStop(a: HeldAnswer, what: String) {
    com.billmongan.herdrdroid.diag.DiagLog.log("answer",
        "${a.pane.id}: $what from ${if (a.fromQuestions) "Waiting on you" else "the chat"}; ${a.stopped ?: "the question was not compared"}", a.server)
    if (a.fromQuestions) questionsFeed.reread("${a.server}|${a.pane.id}")
}

private fun AppViewModel.drop(a: HeldAnswer, why: String, spent: Boolean = false) {
    record(a, if (a.mayHaveGone) Arrival.UNCONFIRMED else Arrival.NOT_SENT)
    a.note = why
    noteStop(a, if (a.mayHaveGone) "not confirmed" else "not sent")
    val typed = a.act as? AnswerAct.Typed
    val draft = typed?.let { chatAnswerDraft(a.server, a.pane.id) }
    // 2.3.0: nothing is left to do, and no words would be lost: the answer and its card go, and a toast says why.
    // 2.3.5: but not one that waited for the connection, when another agent has the pane: its line stays until you have seen it.
    // Nor when the pane itself is gone: no card or list has room for it any more, so the toast says it as well.
    val paneGone = a.promised && why == QUESTION_GONE_NOTE && paneOn(a.server, a.pane.id) == null
    val othersPane = a.promised && why == OCCUPANT_REFUSAL
    if (paneGone) warn(if (typed == null) why else "$why Your words are in the message box.", a.server, a.pane)
    if (othersPane || paneGone) cardCache.drop(a.server, a.pane.id)
    if (!othersPane && !paneGone && !a.mayHaveGone && (why in OVER_NOTES || a.closed && why == CURRENT_CARD_NOTE) && (draft == null || draft.text.trim() == typed?.text)) {
        noteFailure(a.server, a.pane.id, why, known = true)
        if (typed != null && draft == null) setChatAnswerDraft(a.server, a.pane.id, AppViewModel.ChatAnswerDraft(null, a.prompt, typed.choice, typed.text))
        cardCache.drop(a.server, a.pane.id)
        forget(a)
        if (why == QUESTION_GONE_NOTE || why == OMP_ANSWERED_NOTE) {
            a.questionGeneration?.let { questionsFeed.answered("${a.server}|${a.pane.id}", it) }
        }
        if (typed != null) a.feedback(why)
        warn(if (typed == null) why else "$why Your words are in the message box.", a.server, a.pane)
        questionsFeed.poke()
        return
    }
    if (why != ANSWER_MARKED) noteFailure(a.server, a.pane.id, why, known = true)
    a.endedAt = android.os.SystemClock.elapsedRealtime()
    a.phase = AnswerPhase.DROPPED
    if (a.endsDialog()) answerStatusChanged(a.server, a.pane)
    a.end(false)
    // Typed words are never lost: they go to the pane's answer box when the box they were typed in may be gone.
    // 2.3.1: not once their Enter went or may have gone, or the box would offer them for a second send.
    (a.act as? AnswerAct.Typed)?.takeIf { !spent && !othersPane && (a.fromQuestions && a.waited || why == CURRENT_CARD_NOTE || why == ANSWER_MARKED || paneGone) && chatAnswerDraft(a.server, a.pane.id) == null }?.let {
        setChatAnswerDraft(a.server, a.pane.id, AppViewModel.ChatAnswerDraft(null, a.prompt, it.choice, it.text))
    }
    a.feedback(withChange(why, a.changed))
    // 2.3.2: a dropped tap with no words of his own goes by itself after a few seconds on the open chat,
    // the way OK dismisses it. Typed words, and anything that may have gone, stay until he taps OK, and
    // so does a drop found on another pane, which is the case the line's own comment is about.
    // 2.3.5: so does one that waited for the connection: its line was gone before you looked again, and the card stood there as if never tapped.
    a.autoDismiss?.cancel()
    if (a.act !is AnswerAct.Typed && !a.mayHaveGone && !a.promised) {
        a.autoDismiss = viewModelScope.launch {
            delay(5_000)
            if (a.phase != AnswerPhase.DROPPED || a.act is AnswerAct.Typed || a.mayHaveGone ||
                heldAnswers[a.server to a.pane.id] !== a) return@launch
            if (a.fromQuestions && listOnScreen) questionsFeed.clearNote("${a.server}|${a.pane.id}")
            else if (a.server != current?.id || (screen as? Screen.Agent)?.paneId != a.pane.id) return@launch
            forget(a)
        }
    }
    // 2.2.19's way out of a refusal, on the pane it happened in; not where this question is no longer the one asked.
    if (a.server == current?.id && why !in OVER) armRawAnswerIfRefusal(why, a.pane.id)
}

/** A changed check before any text. The next attempt must prove the question again at the write. */
private fun HeldAnswer.untouchedMenu(t: AnswerAttempt): Boolean {
    val typed = act as? AnswerAct.Typed ?: return false
    return !t.wrote && !t.committed && !t.delivered && !t.changedRequest && !mayHaveGone && !closed && !crossedLock &&
        !pane.sessionId.isNullOrBlank() && !pane.agent.isNullOrBlank() && isMenu(prompt) && !partlyRead(prompt) &&
        com.billmongan.herdrdroid.herdr.AnswerLog.plainAnswer(prompt.question, typed.text)
}

/** A missed read has no replacement question. Keep the original response bound during the normal read retry window. */
internal fun HeldAnswer.waitForMenu(t: AnswerAttempt): Boolean =
    t.said == QUESTION_UNVERIFIED_NOTE && t.live == null && untouchedMenu(t)

internal fun HeldAnswer.retryTyped(t: AnswerAttempt): Boolean {
    if (!untouchedMenu(t)) return false
    val now = t.live ?: return false
    if (!isMenu(now) || partlyRead(prompt) || partlyRead(now) || prompt.question != now.question) return false
    return cardAnswerStillFits(prompt, now) || follow(now)
}

/** A target bound to the answer's own server and pane, whatever screen is open; null while nothing can be sent there. */
internal fun AppViewModel.heldTarget(a: HeldAnswer): AppViewModel.CardTarget? {
    if (locked || !serverLive(a.server)) return null
    val client = clientFor(a.server) ?: return null
    return AppViewModel.CardTarget(client, client.connectionIdentity ?: return null, a.server, paneVisit,
        paneOn(a.server, a.pane.id) ?: return null, if (a.fromQuestions) 0L else -1L, held = true)
}

private suspend fun AppViewModel.carry(a: HeldAnswer) {
    val result = carryToWrite(a) ?: return
    sent(a, result)
}

/** Both held and queued answers wait here until input goes out or a check rules it out. */
internal suspend fun AppViewModel.carryToWrite(
    a: HeldAnswer, stillQueued: (() -> Boolean)? = null, beforeAnswer: (() -> Boolean)? = null,
    onRefused: () -> Unit = {},
): AnswerAttempt? {
    fun stopWith(why: String): AnswerAttempt? {
        if (stillQueued == null) drop(a, why) else a.note = why
        return null
    }
    val began = android.os.SystemClock.elapsedRealtime()
    fun waited() = android.os.SystemClock.elapsedRealtime() - began
    val visit = answerVisit
    val origin = current?.id
    var awaitingMenu = false
    var rereading = false
    fun sameVisit() = visit == answerVisit && current?.id == origin && !locked && !a.crossedLock
    val stops = AnswerStops()
    var seen = 0L
    var first = true
    var link: Any? = null
    while (true) {
        if (questionRuns[a.server to a.pane.id]?.owns == true) return stopWith(ANSWER_ALREADY_SENDING)
        if ((rereading || awaitingMenu) && !sameVisit()) return stopWith(CURRENT_CARD_NOTE)
        if (stillQueued?.invoke() == false) return stopWith(CURRENT_CARD_NOTE)
        if (waited() > HOLD_MS) return stopWith(ANSWER_WAITED_TOO_LONG)
        // The tap itself goes at once; later tries only with the app in front, where its checks can run.
        val target = if (first || foreground) heldTarget(a) else null
        if ((rereading || awaitingMenu) && (target == null || target.connection !== link)) return stopWith(CURRENT_CARD_NOTE)
        if (first) link = target?.connection
        first = false
        if (target == null || target.connection !== link) a.promised = true
        if (a.promised || waited() > BRIEF_MS) a.strict = true
        var pause = HELD_LOOK_MS
        var refused: String? = null
        if (target != null) {
            seen = waited()
            if (!target.pane.sameCardOccupant(a.pane)) return stopWith(OCCUPANT_REFUSAL)
            if (!answerInFlight(a.server, a.pane.id)) {
                if (a.phase != AnswerPhase.SENDING) {
                    a.phase = AnswerPhase.SENDING
                    if (a.endsDialog()) answerStatusChanged(a.server, a.pane)
                }
                val t = attempt(a, target, stillQueued, if (!rereading && !awaitingMenu) beforeAnswer else {
                    { sameVisit() && beforeAnswer?.invoke() != false }
                })
                if (t.committed || t.delivered) return t
                if (!t.wrote) onRefused()
                // With nothing said the question changed; a new card that already points to the same answer says so itself.
                val why = t.said ?: CURRENT_CARD_NOTE
                if (sameVisit() && a.waitForMenu(t)) {
                    if (stops.spent(AnswerStop.LOOK)) return stopWith(why)
                    awaitingMenu = true
                    a.strict = true
                    a.waited = true
                    a.phase = AnswerPhase.HELD
                    if (a.endsDialog()) answerStatusChanged(a.server, a.pane)
                    heldAnswerPause(HELD_LOOK_MS)
                    continue
                }
                if (rereading) return stopWith(why)
                if (a.act is AnswerAct.Typed && (why == CURRENT_CARD_NOTE || why == QUESTION_UNVERIFIED_NOTE)) {
                    if (!sameVisit() || !a.retryTyped(t)) return stopWith(why)
                    rereading = true
                    a.strict = true
                    continue
                }
                if (why == CURRENT_CARD_NOTE || why == QUESTION_UNVERIFIED_NOTE && t.live?.let(::partlyRead) == true) {
                    // Only a part of it is on the screen: read it whole, as its card is read.
                    val live = t.live?.let { if (!t.wrote && partlyRead(it)) wholeCard(a.server, a.pane.id) ?: it else it }
                    if (live != null && !t.wrote && a.follow(live, stillQueued != null)) {
                        com.billmongan.herdrdroid.diag.DiagLog.log("answer", "${a.pane.id}: the same question is drawn anew; going on with it", a.server)
                        clearCarry(a.server, a.pane.id)
                        continue
                    }
                    if (stillQueued != null && live != null && !partlyRead(live) && live.question != a.prompt.question)
                        return stopWith(CURRENT_CARD_NOTE)
                    a.changed = live?.let { whatChanged(a.prompt, it) }
                    a.stopped = stopReason(a.prompt, live, a.act)
                }
                val stop = stopOf(why, t, a, serverLive(a.server))
                if (stops.spent(stop)) {
                    if (stillQueued == null && t.said == null && carriesAnswer(a.server, a.pane.id)) {
                        noteStop(a, "marked on the new card")
                        forget(a)
                        return null
                    }
                    return stopWith(if (stop == AnswerStop.TYPED) typedNote(why, t) else why)
                }
                // The question was not there, or not whole: a later one with its words needs proof.
                if (stop == AnswerStop.SETTLE) a.strict = true
                if (stop == AnswerStop.WAIT) pause = HELD_RETRY_MS
                a.noPlace = why == ANSWER_NO_PLACE
                refused = why
            }
        } else if (!serverLive(a.server) || locked || !foreground) seen = waited()
        else if (waited() - seen > MISSING_MS) return stopWith(QUESTION_GONE_NOTE)
        a.waited = true
        // Nothing to prove it by later: say so now instead of promising to send it.
        if (a.strict && !a.noPlace && !isMenu(a.prompt) && !a.fitsReplacement(a.prompt) && !com.billmongan.herdrdroid.herdr.tellsApart(a.above)) return stopWith(refused?.takeIf { serverLive(a.server) } ?: ANSWER_NEEDS_LINK)
        if (a.phase != AnswerPhase.HELD) {
            a.phase = AnswerPhase.HELD
            if (a.endsDialog()) answerStatusChanged(a.server, a.pane)
        }
        heldAnswerPause(pause)
    }
}

internal const val HELD_LOOK_MS = 500L
private const val HELD_RETRY_MS = 2_000L

internal suspend fun AppViewModel.attempt(a: HeldAnswer, target: AppViewModel.CardTarget,
    stillQueued: (() -> Boolean)? = null, beforeAnswer: (() -> Boolean)? = null): AnswerAttempt {
    val t = AnswerAttempt()
    t.of = a
    t.stillQueued = stillQueued
    t.beforeAnswer = beforeAnswer
    if (a.strict) t.toProve = a
    answerAttempt.set(t)
    try {
        when (val act = a.act) {
            is AnswerAct.Pick -> answerChoice(a.pane.id, a.prompt, act.choice, target = target, confirmed = true)
            is AnswerAct.Key -> answerCardKey(target, a.prompt, act.key, a.label)
            is AnswerAct.Typed -> answerTyped(target, a.prompt, act.choice, act.text) { t.delivered = true; a.notifyDelivered() }
        }
    } finally {
        answerAttempt.remove()
    }
    t.job?.join()
    return t
}

/** Something was typed, or may have been: the answer is spent, whatever came after. */
private suspend fun AppViewModel.sent(a: HeldAnswer, t: AnswerAttempt) {
    waiting.preview.checked("${a.server}|${a.pane.id}")
    if (!a.streamConfirmed) cardCache.drop(a.server, a.pane.id)
    val said = t.said
    if (said == null || said.startsWith("Sent ") || t.delivered && !unsure(said)) {
        forget(a, went = true)
        said?.let(::flash)
        return
    }
    a.mayHaveGone = true
    // 2.2.32: read on until the screen tells. Nothing more is pressed, and the card asks for a tap only when one is taken again.
    val still = whetherStillAsked(a, said)
    if (heldAnswer(a.server, a.pane.id) !== a) return
    if (still == false) {
        if (!t.delivered && a.act is AnswerAct.Typed) a.notifyDelivered()
        forget(a, went = true)
        return
    }
    drop(a, if (still == true) com.billmongan.herdrdroid.herdr.submitUnsureNote(a.pane.agentName.ifBlank { "the agent" })
        else if (said == ANSWER_UNCONFIRMED) CARD_MAY_HAVE_SENT else said, spent = t.delivered)
}

internal fun AppViewModel.ChatAnswerDraft.fitsCard(card: Prompt): Boolean =
    if (prompt.codexQueued) !card.clipped && com.billmongan.herdrdroid.herdr.CodexQueuedQuestion.answerFits(prompt, card)
    else cardAnswerStillFits(prompt, card)

/**
 * The composer's typed answer to the question [card] shows, held like a tap. False when this is not an answer to it
 * (another question, or none): the composer's own route then decides ([AppViewModel.sendChatAnswerDraft]).
 */
internal fun AppViewModel.giveTypedAnswer(server: String?, pane: Pane?, card: Prompt?, draft: AppViewModel.ChatAnswerDraft): Boolean {
    val text = draft.text.trim()
    if (server == null || pane == null || card == null || text.isEmpty() || card.terminalReview || card.clipped) return false
    if (draft.target != null && (draft.target.server != server || !draft.target.pane.sameCardOccupant(pane))) return false
    val choice = if (draft.fitsCard(card)) draft.choice
        else if (draft.prompt.isClaudeWriteInChoice(draft.choice)) {
            val other = card.choices.singleOrNull { card.isClaudeWriteInChoice(it) }
            if (other == null || !isMenu(card) || draft.prompt.question != card.question) {
                // A fresh tap after reading the changed card is a new answer.
                if (other != null && isMenu(card) && chatAnswerDraft(server, pane.id) == draft)
                    setChatAnswerDraft(server, pane.id, draft.copy(prompt = card, choice = other))
                flashNote("The question changed. Check your answer before sending.")
                return true
            }
            other
        } else return false
    giveAnswer(HeldAnswer(server, pane, card, AnswerAct.Typed(choice, text), text, delivered = {
        if (chatAnswerDraft(server, pane.id) == draft) setChatAnswerDraft(server, pane.id, null)
    }))
    return true
}
