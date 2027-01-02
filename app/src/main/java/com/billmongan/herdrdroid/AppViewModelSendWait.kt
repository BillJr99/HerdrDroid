package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.diag.LinkDiag
import com.billmongan.herdrdroid.diag.NetworkWatch
import com.billmongan.herdrdroid.herdr.BUSY_HOLD
import com.billmongan.herdrdroid.herdr.CardChanged
import com.billmongan.herdrdroid.herdr.CardCheckFailed
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.HerdrError
import com.billmongan.herdrdroid.herdr.NO_CHANNEL
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.RelayRefusal
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.promptTargetNotFound
import com.billmongan.herdrdroid.herdr.refusedBeforeInput
import com.billmongan.herdrdroid.herdr.sameHarness
import com.billmongan.herdrdroid.ssh.ConnectionChanged
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// 2.2.32: a tap on Send is consent for that text to that agent session until you cancel it. When a send cannot go for a
// reason that passes by itself, and nothing was typed, it waits and is tried again. It says so quietly, and gives the
// reason after about two minutes ([typingWaitMs]).

internal const val LOCK_HOLD = "HerdrDroid is locked"
/** Only the kept link is open: nothing is read or sent until you are back. */
internal const val AWAY_HOLD = "you are not in the app"
internal const val LINK_HOLD = "the computer isn't connected"
internal const val UNLISTED_HOLD = "the pane isn't listed just now"
internal const val CHECKPOINT_HOLD = "a checkpoint of its folder was being made"
internal const val EARLIER_HOLD = "an earlier message to it is still waiting"

/** Reasons that pass without you. Any other one (a question, a draft, an open panel) is shown at once. */
private val PASSING_HOLDS = setOf(
    TYPING_HOLD, BUSY_HOLD, LOCK_HOLD, AWAY_HOLD, LINK_HOLD, UNLISTED_HOLD, EARLIER_HOLD, CHECKPOINT_HOLD,
    "its screen couldn't be read", "its screen couldn't be read first", "Hermes's composer isn't visible yet",
    "its screen changed just then", "the agent isn't ready in its pane yet",
)

internal fun passingHold(why: String): Boolean = why in PASSING_HOLDS

internal fun waitingToSend(why: String): String = "Waiting to send: ${why.trimEnd('.')}."

/** Why a write that proves nothing was typed waits, or null when the text may be in the pane or the failure needs you. */
internal fun notTypedHold(e: Throwable): String? = when {
    e is SendsWait -> e.why
    e is HerdrError && e.exit == NO_CHANNEL -> BUSY_HOLD
    e is CardChanged || e is CardCheckFailed -> "its screen changed just then"
    e is ConnectionChanged -> LINK_HOLD
    e is Exception && refusedBeforeInput(e) -> "a question is open in it; answer it first"
    e is Exception && promptTargetNotFound(e) -> "the agent isn't ready in its pane yet"
    else -> null
}

/** A held message met the app lock right before its write. Nothing was typed. */
internal class SendsWait(val why: String) : Exception(why)

/** Why held message [p] may not be read for or typed now, or null. An approved one ([AppViewModel.BoundSend.keepRow]) asks its own check about the lock. */
internal fun AppViewModel.sendsWait(p: AppViewModel.PendingSend): String? {
    // Away from the app, the lock's time can run out with nothing else noticing.
    // While that is being looked up the message waits, as behind the lock.
    val known = foreground || refreshAppLock()
    return if ((locked || !known) && p.bound?.keepRow != true) LOCK_HOLD else if (keptQuiet) AWAY_HOLD else null
}

/** 2.3.5: held [p] as it goes over [screen], which was just read ([AppViewModel.BoundSend.atScreen]), or null when nothing may go. */
internal suspend fun AppViewModel.overScreen(p: AppViewModel.PendingSend, screen: String, pane: Pane): AppViewModel.PendingSend? {
    val text = if (p.bound == null) p.text else p.bound.over(p.text, screen, pane) ?: return null
    return if (text == p.text) p else goesAs(p, text)
}

internal fun AppViewModel.stashAllowed(p: AppViewModel.PendingSend, server: String, screen: String): Boolean {
    if (current?.id != server || boundMoved(p.bound, p.paneId)) return false
    val agent = pane(p.paneId)?.agent ?: return false
    // 2.2.20: a "!" command put aside leaves the box in "!" mode, where the message would run as a command.
    return detectPrompt(screen, false, agent) == null && !usageDialogShown(agent, screen) &&
        !(agent.equals("claude", true) && com.billmongan.herdrdroid.herdr.claudeBashModeComposer(screen)) &&
        com.billmongan.herdrdroid.herdr.shellModeDraft(screen, agent) == null
}

/** Asked right before [p]'s write starts, on any thread. Once it has started, its later steps go too: half a message is worse. */
internal fun AppViewModel.heldAdmission(p: AppViewModel.PendingSend): () -> Boolean {
    var began = false
    return { began || (!locked && !keptQuiet).also { began = it } }
}

/** Your own command that starts or opens another session, once it went to the pane: from which session, and the first one seen after it. */
internal class OwnSessionCommand(val row: Long?, val at: Long, val from: String?) { @Volatile var to: String? = null }

private val SESSION_STARTERS = setOf("/clear", "/new", "/reset", "/resume", "/session", "/sessions", "/fork", "/branch", "/continue", "/switch", "/compress")
private val Pane.anySession: String? get() = namedSession ?: terminalId

/** [text] went to [pane], as the row [row] or from a menu. */
internal fun AppViewModel.noteOwnCommand(server: String?, pane: Pane, text: String, row: Long? = null) {
    if (text.trim().substringBefore(' ').lowercase() in SESSION_STARTERS)
        ownCommands[server to pane.id] = OwnSessionCommand(row, System.currentTimeMillis(), pane.anySession)
}

/**
 * Whether [now] runs another session than the one [p] was written for. The first session that your own command (/clear,
 * /resume) started is no such change, when the command went at most two minutes before [p], or since. The command's own
 * row gets no such pass, and neither does a session after that one.
 */
internal fun AppViewModel.sessionReplaced(p: AppViewModel.PendingSend, now: Pane): Boolean {
    val was = p.recipient ?: return false
    val changed = if (was.namedSession != null && now.namedSession != null) was.namedSession != now.namedSession
        else was.terminalId != null && now.terminalId != null && was.terminalId != now.terminalId
    if (!changed) return false
    val own = ownCommands[p.serverId to p.paneId]?.takeIf { it.row != p.id && it.at >= p.at - 120_000L && it.from == was.anySession } ?: return true
    if (own.to == null) own.to = now.anySession
    return own.to != now.anySession
}

/** How long a queued message that could not go waits before its next try: 15 seconds, then longer, at most two minutes. */
internal fun queueRetryMs(tries: Int): Long = (15_000L * tries).coerceAtMost(120_000L)

/** A queued message that did not go, with nothing typed: it stays queued, goes again by itself, and says why once it has waited. */
internal fun AppViewModel.QueuedPrompt.waitsAgain(why: String): AppViewModel.QueuedPrompt {
    val now = android.os.SystemClock.elapsedRealtime()
    val since = if (blockedAt == 0L) now else blockedAt
    return copy(sending = false, leaving = false, needsTap = false, triedAt = now, tries = tries + 1, blockedAt = since, recovering = why == LINK_HOLD,
        note = waitingToSend(why).takeIf { now - since >= typingWaitMs })
}

/** The same agent session in the same terminal. The folder may move while the agent works. */
internal fun sameSession(was: Pane, now: Pane): Boolean =
    sameHarness(was, now) && was.sessionId == now.sessionId && was.terminalId == now.terminalId

/** [read] until it answers, for up to two minutes. */
internal suspend fun <T : Any> untilRead(read: suspend () -> T?): T? {
    val until = android.os.SystemClock.elapsedRealtime() + typingWaitMs
    while (true) {
        read()?.let { return it }
        if (android.os.SystemClock.elapsedRealtime() >= until) return null
        delay(2_000)
    }
}

/** Results of Claude's send-now key that pass by themselves; none of them pressed the key. */
internal const val KEY_VIEW_CHANGED = "Not sent: the view changed. Try again."
internal const val KEY_NOT_CONNECTED = "Not sent: not connected."
internal const val KEY_RELINKED = "Not sent: the connection changed since you were asked. Nothing was sent."
internal const val KEY_LANE_BUSY = "Not sent: another action on this pane is still running. Check the pane."
internal const val KEY_CHECK_FAILED = "Not sent: the check on the computer failed."
internal const val KEY_STILL_CHECKING = "Not sent: an earlier key is still being checked."
internal const val KEY_QUEUE_MOVED = "Not sent: Claude's screen changed (its queued messages, a task, text in the input box, or a dialog)."

internal const val KEY_TASK_MOVED = "Not sent: Claude's screen changed (a different or second task, text in the input box, or a dialog)."

private val PASSING_KEYS = setOf(KEY_VIEW_CHANGED, KEY_RELINKED, KEY_NOT_CONNECTED, KEY_LANE_BUSY, KEY_CHECK_FAILED, KEY_STILL_CHECKING, KEY_QUEUE_MOVED,
    com.billmongan.herdrdroid.herdr.KEY_UNREAD, com.billmongan.herdrdroid.herdr.KEY_SCROLLED, "Not sent: Claude's screen couldn't be read.")

/**
 * A confirmed Send now for the messages Claude holds in its own queue. Before any background key attempt a temporary refusal is retried for
 * up to two minutes. Each try reads the pane afresh and needs the same agent and the very queue you were asked about, so
 * a new connection is no reason to ask again. After that the messages still go: Claude reads its queue after its step.
 */
internal fun AppViewModel.pressClaudeSendNow(asked: AppViewModel.ClaudeSendNowAsk) {
    val until = android.os.SystemClock.elapsedRealtime() + typingWaitMs
    viewModelScope.launch {
        while (true) {
            var why = KEY_NOT_CONNECTED
            if (!linkDown && current?.id == asked.serverId) {
                var moveAttempted = false
                val first = CompletableDeferred<String>()
                claudeTaskKey(asked.paneId, com.billmongan.herdrdroid.herdr.ClaudeTaskKey.CTRL_ENTER, { true }, queuedOnly = true,
                    ask = asked.copy(connection = herdr?.connectionIdentity), expect = asked.occupant, onMoveAttempt = { moveAttempted = true }) { said ->
                    if (moveAttempted || said !in PASSING_KEYS) com.billmongan.herdrdroid.herdr.claudeKeyShown(said)?.let { paneFlash(asked.serverId, asked.paneId, it, null) }
                    first.complete(said)
                }
                why = first.await()
                if (moveAttempted || why !in PASSING_KEYS) return@launch
            }
            if (android.os.SystemClock.elapsedRealtime() >= until)
                return@launch paneFlash(asked.serverId, asked.paneId, "$why The messages stay in Claude's queue, and Claude reads them after its current step.", null)
            delay(2_000)
        }
    }
}

/**
 * 2.2.33: Background on one named command. What passes by itself (an open question, a moving screen, another action on the
 * pane, a lost link) is tried again for up to two minutes. Each try reads the pane afresh and needs the same agent and that
 * very command. Any other answer, or the last one, is said the usual way, with its dialog.
 */
internal fun AppViewModel.backgroundWhenAble(paneId: String, occupant: Pane, task: String) {
    val until = android.os.SystemClock.elapsedRealtime() + typingWaitMs
    val server = current?.id
    val key = com.billmongan.herdrdroid.herdr.ClaudeTaskKey.CTRL_B
    viewModelScope.launch {
        while (current?.id == server) {
            val asks = pane(paneId)?.let(::hasPendingQuestion) == true
            val last = android.os.SystemClock.elapsedRealtime() >= until
            if (linkDown && last) return@launch flash(KEY_NOT_CONNECTED)
            if (asks && last) return@launch flash("Not sent: ${occupant.agentName} has a question open. Answer it first.")
            if (!asks && !linkDown) {
                val first = CompletableDeferred<String>()
                claudeTaskKey(paneId, key, { true }, expectTask = task, expect = occupant) { said ->
                    if (!said.startsWith("Not sent")) flash(said)
                    first.complete(said)
                }
                val why = first.await()
                if (!why.startsWith("Not sent")) return@launch
                // This try still holds the pane for a moment; a call before it lets go would say nothing.
                while (paneId in backgroundingPanes) delay(50)
                if (last || why !in PASSING_KEYS && why != KEY_TASK_MOVED) return@launch claudeTaskKey(paneId, key, { true }, expectTask = task, expect = occupant)
            }
            delay(2_000)
        }
    }
}

/**
 * Send prompt to another agent. A refusal that passes by itself is tried again until you close the dialog, each time
 * through every check, and after a reconnect only when the same session is still in that pane. [waiting] gets what the
 * dialog says meanwhile: a draft or a question there at once, any other reason after a while.
 */
internal suspend fun AppViewModel.sendRemotePromptUntil(
    session: AppViewModel.Session, first: AppViewModel.RemotePromptTarget, text: String, waiting: (String) -> Unit, allowed: () -> Boolean,
): com.billmongan.herdrdroid.herdr.RelayResult {
    val began = android.os.SystemClock.elapsedRealtime()
    var target: AppViewModel.RemotePromptTarget? = first
    while (true) {
        var why: RelayRefusal? = RelayRefusal.LINK
        target = target?.takeIf(::remotePromptCurrent) ?: bindRemotePrompt(session)
        target?.let { to ->
            why = null
            val result = promptRelay.send(to.route, text, refused = { why = it }) { allowed() && remotePromptCurrent(to) }
            if (why?.transient != true) return result
        }
        val yours = why == RelayRefusal.DRAFT || why == RelayRefusal.QUESTION || why == RelayRefusal.USAGE
        waiting(if (yours || android.os.SystemClock.elapsedRealtime() - began >= typingWaitMs) waitingToSend(why?.why.orEmpty()) else WAITING_TO_SEND)
        delay(3_000)
    }
}

internal const val WAITING_TO_SEND = "Waiting to send"

/** What [AppViewModel.paneDraftBusy] says while a Send draft or Clear draft waits for its next try. */
internal const val DRAFT_WAITS = "waiting"
private const val DRAFT_RETRY_MS = 3_000L

/** Cancel on the draft card: no further try. An Enter already on its way is still reported. */
internal fun AppViewModel.cancelPaneDraft(paneId: String) {
    val lane = (current?.id ?: return) to paneId
    paneDraftAction.waits.remove(lane)?.cancel()
}

/** The target to try again on: the same session on the same server, on today's connection; null while it can't be seen. */
internal fun AppViewModel.draftTargetNow(was: AppViewModel.CardTarget): AppViewModel.CardTarget? =
    if (current?.id != was.server) null else cardTarget(was.pane.id)?.takeIf { sameSession(was.pane, it.pane) }

/** Another session is in the pane, so the draft you saw is not the one there. */
internal fun AppViewModel.draftSessionGone(was: AppViewModel.CardTarget): Boolean =
    current?.id == was.server && !linkDown && pane(was.pane.id)?.let { !sameSession(was.pane, it) } == true

/** Between two tries: the card says it waits, and after about two minutes the pane's notice says why. */
internal suspend fun AppViewModel.waitWithDraft(lane: Pair<String, String>, clear: Boolean, why: String, since: Long) {
    draftActions = draftActions + (lane to DRAFT_WAITS)
    if (android.os.SystemClock.elapsedRealtime() - since >= typingWaitMs)
        noteSendProblem(lane.first, lane.second, "Waiting to ${if (clear) "clear" else "send"} the draft: ${why.trimEnd('.')}.")
    delay(DRAFT_RETRY_MS)
}

/** Whether the pane's notice is [waitWithDraft]'s own, which goes when the draft's send or clear ends. */
internal fun AppViewModel.lastWaitNote(lane: Pair<String, String>): Boolean = sendNotices.any {
    it.serverId == lane.first && it.paneId == lane.second && !it.passing && (it.text.startsWith("Waiting to send the draft") || it.text.startsWith("Waiting to clear the draft"))
}

/** The longest the fallback's reconnect waits for a send in flight (the send lane's own timeout is 30 s). */
private const val FALLBACK_SEND_WAIT_MS = 45_000L

/**
 * After a read timed out and the fallback fired: reconnect [h]'s connection with small packets,
 * but only once nothing is being sent on its send lane (pre-review M2), so a message or key
 * press in flight is never cut off. A send that outlives [FALLBACK_SEND_WAIT_MS] has passed its
 * own timeout and is treated as abandoned. Nothing happens if [h] is no longer the open server.
 * 2.2.7 (Codex's review): nor once the socket that stalled was replaced (a newer one in the same
 * client already uses small packets) or the phone's network changed while it waited (that
 * ends the session's small packets), so a newer connection is never cut for an older stall.
 */
internal fun AppViewModel.reconnectForFallback(h: Herdr) {
    val s = h.transport
    val stalled = s.socketIdentity
    val net = NetworkWatch.changes
    viewModelScope.launch {
        val start = System.currentTimeMillis()
        var waited = false
        while (s.sendsRunning > 0 && System.currentTimeMillis() - start < FALLBACK_SEND_WAIT_MS) {
            waited = true
            delay(100)
        }
        if (waited) DiagLog.log("link",
            "server=${LinkDiag.serverTag(current?.id)} fallback-reconnect waited_for_send=" +
                (if (s.sendsRunning > 0) "abandoned" else "done") + " ms=${System.currentTimeMillis() - start}")
        if (herdr !== h) return@launch
        val skip = when {
            s.socketIdentity !== stalled -> "connection-replaced"
            NetworkWatch.changes != net -> "network-change"
            else -> null
        }
        if (skip != null) {
            DiagLog.log("link",
                "server=${LinkDiag.serverTag(current?.id)} fallback-reconnect skipped reason=$skip")
            return@launch
        }
        linkLostForPaneRead(null, "small-packets-fallback")
    }
}
