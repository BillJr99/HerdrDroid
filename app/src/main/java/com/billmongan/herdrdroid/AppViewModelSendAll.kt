package com.billmongan.herdrdroid

import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.Backgrounder
import com.billmongan.herdrdroid.herdr.ClaudeOffer
import com.billmongan.herdrdroid.herdr.Pane
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A send-all run (2.3.5): this chat's greyed messages oldest-first through the single
 * send-immediately path, the ⋯ menu tap as the confirmation. [doneIds] are delivered
 * in order; anything still queued and not done is (re)tried until the queue is empty.
 */
data class SendAllProgress(val paneId: String, val doneIds: List<Long> = emptyList(), val stopped: Boolean = false)

/** Send-all runs by pane. Compose reads it through [AppViewModel.sendingAll]. */
private val sendAllRuns = mutableStateMapOf<String, SendAllProgress>()

/** Send-all runs by pane. */
val AppViewModel.sendingAll: Map<String, SendAllProgress> get() = sendAllRuns

/** A push that never reports back is unknown (past the Backgrounder's own bounds). */
private const val SEND_ALL_PUSH_TIMEOUT_MS = 150_000L
/** A Claude send-all message unconfirmed past the press retries is unknown, never repeated. */
private const val SEND_ALL_CLAUDE_WAIT_MS = 150_000L

/** Delivered ids of this pane's send-all run, oldest first. */
fun AppViewModel.sendAllDone(paneId: String): List<Long> = sendingAll[paneId]?.doneIds.orEmpty()

/** "Sending all, 2 of 5" for this pane's queue, or null when no run is going. */
fun AppViewModel.sendAllProgressText(paneId: String): String? {
    val st = sendingAll[paneId] ?: return null
    val remaining = pendingSendsShown(paneId).count { it.id !in st.doneIds }
    return "Sending all, ${st.doneIds.size} of ${st.doneIds.size + remaining}"
}

/**
 * "Send all immediately (N)" for the message box's ⋯ menu, or null when it must not show:
 * only while this chat has greyed messages AND send immediately can run for its agent now.
 */
fun AppViewModel.sendAllMenuEntry(paneId: String): String? {
    val p = pane(paneId) ?: return null
    if (!com.billmongan.herdrdroid.herdr.sendImmediatelyOffered(p.agent)) return null
    val shown = pendingSendsShown(paneId)
    if (shown.isEmpty() || sendImmediatelyBlock(paneId) != null) return null
    return "Send all immediately (${shown.size})"
}

/** A quota hold stops a send-all run: the agent is out of quota, so waiting cannot help. */
private fun AppViewModel.sendAllQuotaHold(pane: Pane): Boolean =
    (quotaFor(pane)?.tightest?.usedPercent ?: 0.0) >= 100.0

/**
 * The dialog fork for one Claude send: normally the offer raises the confirm dialog, but with the
 * send-all tap as the confirmation a queued offer presses at once, with every check the dialog
 * path runs (fresh read, queue identity, occupant, connection).
 */
internal fun AppViewModel.raiseOrPress(
    paneId: String,
    p: Pane,
    s: String,
    server: String?,
    connection: Any?,
    offer: ClaudeOffer,
    say: (String) -> Unit,
    authorizedSendAll: Boolean,
) {
    if (authorizedSendAll && offer is ClaudeOffer.QueuedOnly) {
        val queue = com.billmongan.herdrdroid.herdr.claudeQueuedIdentity(s)
        if (queue == null) return say("Not sent: Claude's queued messages couldn't be read whole.")
        pressClaudeSendNow(AppViewModel.ClaudeSendNowAsk(paneId, server, connection, p, queue, offer.sendKey, offer.queued.size))
    } else raiseClaudeSendNow(paneId, s, offer, say)
}

/** Start sending this chat's greyed messages oldest-first. The tap is the confirmation. */
fun AppViewModel.sendAllImmediately(paneId: String) {
    if (sendAllRuns.containsKey(paneId) || sendAllMenuEntry(paneId) == null) return
    sendAllRuns[paneId] = SendAllProgress(paneId)
    viewModelScope.launch { runSendAll(paneId) }
}

/** Stop this chat's send-all run after the message in flight. The rest stays queued. */
fun AppViewModel.stopSendAll(paneId: String) {
    val st = sendAllRuns[paneId] ?: return
    sendAllRuns[paneId] = st.copy(stopped = true)
}

private fun AppViewModel.markSendAllDone(paneId: String, id: Long) {
    val st = sendAllRuns[paneId] ?: return
    if (id !in st.doneIds) sendAllRuns[paneId] = st.copy(doneIds = st.doneIds + id)
}

/** One send-all pass: each message through the single send path, next only once delivered. */
private suspend fun AppViewModel.runSendAll(paneId: String) {
    try {
        while (true) {
            val st = sendAllRuns[paneId] ?: return
            if (st.stopped) return
            val target = pane(paneId)
            if (target == null || link != Link.CONNECTED) { delay(1_000); continue }
            if (sendAllQuotaHold(target)) {
                flash("Send all stopped: ${target.agentName} is out of quota.")
                return
            }
            if (sendImmediatelyBlock(paneId) != null) { delay(1_000); continue }
            val remaining = pendingSendsShown(paneId).filter { it.id !in st.doneIds }.sortedBy { it.at }
            if (remaining.isEmpty()) return
            if (!deliverSendAllOnce(paneId, remaining.first())) return
        }
    } finally {
        sendAllRuns.remove(paneId)
    }
}

/**
 * One send-all message through the single send-immediately path, true to go on.
 * Only the message leaving the queue counts as delivered: a DONE whose message is still
 * queued (reconcile lag, or an idle agent with nothing to take) waits and re-pushes, never
 * marks. UNCERTAIN stops the run (never repeated by itself); anything else transient waits.
 */
private suspend fun AppViewModel.deliverSendAllOnce(paneId: String, ps: AppViewModel.PendingSend): Boolean {
    val target = pane(paneId) ?: return true
    if (target.agent.equals("claude", true)) return deliverClaudeSendAllOnce(paneId, ps)
    val deadline = System.currentTimeMillis() + SEND_ALL_PUSH_TIMEOUT_MS
    while (true) {
        if (sendAllRuns[paneId]?.stopped == true) return false
        if (pendingSendsShown(paneId).none { it.id == ps.id }) {
            markSendAllDone(paneId, ps.id)
            return true
        }
        if (System.currentTimeMillis() > deadline) {
            flash("Send all stopped: the result is unknown for \"${ps.text.take(60)}\". " +
                "Check the pane; it was not sent again.")
            return false
        }
        if (sendImmediatelyBlock(paneId) != null) { delay(1_000); continue }
        val done = CompletableDeferred<Backgrounder.Outcome?>()
        pushUntilTaken(paneId, ps.text, ps.id) { outcome ->
            if (!done.isCompleted) done.complete(outcome)
        }
        when (withTimeoutOrNull(60_000) { done.await() }) {
            Backgrounder.Outcome.DONE -> {
                // The key went; the queue shows it taken once reconcile catches up.
                // Still there below means re-push, never mark.
                var waited = 0
                while (pendingSendsShown(paneId).any { it.id == ps.id } &&
                    sendAllRuns[paneId]?.stopped != true && waited < 30) {
                    delay(1_000)
                    waited++
                }
            }
            Backgrounder.Outcome.UNCERTAIN -> {
                flash("Send all stopped: the result is unknown for \"${ps.text.take(60)}\". " +
                    "Check the pane; it was not sent again.")
                return false
            }
            else -> delay(1_000) // BLOCKED/STUCK/TIMED_OUT/a push that never launched: wait, re-check, re-push.
        }
    }
}

/**
 * One send-all message for Claude: the same fresh read and offer as the single tap, but the
 * send-all tap is the confirmation, so no per-message dialog. Delivery is the message leaving
 * Claude's queue; a bound overrun is unknown, never a repeat.
 */
private suspend fun AppViewModel.deliverClaudeSendAllOnce(paneId: String, ps: AppViewModel.PendingSend): Boolean {
    askClaudeSendNowFresh(paneId, ps, authorizedSendAll = true)
    val start = System.currentTimeMillis()
    while (System.currentTimeMillis() - start < SEND_ALL_CLAUDE_WAIT_MS) {
        val st = sendAllRuns[paneId] ?: return false
        if (st.stopped) return false
        if (pendingSendsShown(paneId).none { it.id == ps.id }) {
            markSendAllDone(paneId, ps.id)
            return true
        }
        delay(1_000)
    }
    flash("Send all stopped: the result is unknown for \"${ps.text.take(60)}\". " +
        "Check the pane; it was not sent again.")
    return false
}
