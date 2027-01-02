package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.claudeQueuedIdentity
import com.billmongan.herdrdroid.herdr.claudeQueuedIs
import com.billmongan.herdrdroid.herdr.claudeKeySentText
import com.billmongan.herdrdroid.herdr.claudeQueueHeld
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.Backgrounder
import com.billmongan.herdrdroid.herdr.ClaudeOffer
import com.billmongan.herdrdroid.herdr.Pane
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Progress belongs to one view model and one server, even when pane ids repeat. */
data class SendAllProgress(val paneId: String, val doneIds: List<Long> = emptyList(), val stopped: Boolean = false)

val AppViewModel.sendingAll: Map<String, SendAllProgress>
    get() = sendAllRuns.filterKeys { it.first == current?.id }.mapKeys { it.key.second }

/** Delivered ids of this pane's send-all run, oldest first. */
fun AppViewModel.sendAllDone(paneId: String): List<Long> = sendingAll[paneId]?.doneIds.orEmpty()

/** "Sending all, 2 of 5" for this pane's queue, or null when no run is going. */
fun AppViewModel.sendAllProgressText(paneId: String): String? {
    val st = sendingAll[paneId] ?: return null
    val remaining = pendingSendsShown(paneId).count { it.id !in st.doneIds }
    val progress = "Sending all, ${st.doneIds.size} of ${st.doneIds.size + remaining}"
    return sendImmediatelyBlock(paneId)?.let { "$progress · $it" } ?: progress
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

/** A refusal is final. Only a blocked read before the first key is safe to retry. */
internal class SendAllAttempt(val row: AppViewModel.PendingSend, val permitted: () -> Boolean) {
    val result = CompletableDeferred<Backgrounder.Outcome>()
    var reason: String? = null
    var queued = emptyList<String>()

    fun refuse(why: String) {
        if (result.isCompleted) return
        reason = why
        result.complete(Backgrounder.Outcome.CHANGED)
    }
}

internal fun AppViewModel.pressSendAllQueue(batch: SendAllAttempt, pane: Pane, screen: String, connection: Any) {
    val offer = claudeSendNowOfferOn(pane, screen, fresh = true)
    if (offer is ClaudeOffer.Refused) return batch.refuse("Not sent: ${offer.why}.")
    val queue = claudeQueuedIdentity(screen)
    if (offer !is ClaudeOffer.QueuedOnly || queue == null || offer.queued.none { claudeQueuedIs(it, batch.row.text) })
        return batch.refuse("Not sent: Claude no longer shows this message in its queue.")
    batch.queued = offer.queued
    val ask = AppViewModel.ClaudeSendNowAsk(pane.id, current?.id, connection, pane, queue, offer.sendKey, offer.queued.size)
    claudeTaskKey(pane.id, offer.sendKey, batch.permitted, queuedOnly = true, ask = ask, expect = pane) { why ->
        if (why == claudeKeySentText(offer.sendKey) || why.startsWith("Claude no longer")) batch.result.complete(Backgrounder.Outcome.DONE)
        else batch.refuse(why)
    }
}

fun AppViewModel.stopSendAll(paneId: String) {
    val key = (current?.id ?: return) to paneId
    sendAllRuns[key]?.let { sendAllRuns[key] = it.copy(stopped = true) }
}

fun AppViewModel.sendAllImmediately(paneId: String) {
    val key = (current?.id ?: return) to paneId
    if (key in sendAllRuns || sendAllMenuEntry(paneId) == null) return
    val target = pane(paneId) ?: return
    val client = herdr ?: return
    val connection = client.connectionIdentity ?: return
    fun currentTarget() = current?.id == key.first && herdr === client && client.connectionIdentity === connection &&
        pane(paneId)?.sameCardOccupant(target) == true && sendAllRuns[key]?.stopped == false
    fun ready() = currentTarget() && link == Link.CONNECTED
    sendAllRuns[key] = SendAllProgress(paneId)
    viewModelScope.launch {
        try {
            while (currentTarget()) {
                if (sendAllQuotaHold(target)) {
                    flash("Send all stopped: ${target.agentName} is out of quota.")
                    return@launch
                }
                if (sendImmediatelyBlock(paneId) != null) { delay(1_000); continue }
                val state = sendAllRuns.getValue(key)
                val rows = pendingSendsShown(paneId).filter { it.id !in state.doneIds }.sortedBy { it.at }
                val row = rows.firstOrNull() ?: return@launch
                val attempt = SendAllAttempt(row) { ready() && sendAllRuns[key] === state }
                val outcome = withTimeoutOrNull(60_000) {
                    if (target.agent.equals("claude", true)) askClaudeSendNowFresh(paneId, row, attempt)
                    else if (!pushUntilTaken(paneId, row.text, row.id, attempt.permitted) { result, pressed ->
                        attempt.result.complete(if (pressed && result == Backgrounder.Outcome.BLOCKED)
                            Backgrounder.Outcome.DONE else result)
                    }) return@withTimeoutOrNull Backgrounder.Outcome.BLOCKED
                    attempt.result.await()
                }
                if (!currentTarget()) return@launch
                attempt.reason?.let { flash(it); return@launch }
                if (outcome == Backgrounder.Outcome.BLOCKED) { delay(1_000); continue }
                // Claude's own Send now takes the displayed queue in one press.
                val sent = if (attempt.queued.isEmpty()) listOf(row) else rows.filter { r ->
                    attempt.queued.any { claudeQueuedIs(it, r.text) }
                }
                val confirmed = outcome == Backgrounder.Outcome.DONE && withTimeoutOrNull(30_000) {
                    while (ready()) {
                        if (transcriptPane == paneId && sent.all { logShows(it) }) return@withTimeoutOrNull true
                        if (attempt.queued.isNotEmpty()) {
                            val live = quietly { h -> if (h === client) h.readStyledViewport(paneId, connection) else null }
                            if (ready() && live != null && claudeQueueHeld(live) == 0) return@withTimeoutOrNull true
                        }
                        if (pendingSendsShown(paneId).none { it.id == row.id }) break
                        delay(500)
                    }
                    false
                } == true
                if (!currentTarget()) return@launch
                if (!confirmed) {
                    flash("Send all stopped: the result is unknown. Check the pane before sending again.")
                    return@launch
                }
                sendAllRuns[key] = state.copy(doneIds = state.doneIds + sent.map { it.id })
            }
        } finally {
            sendAllRuns.remove(key)
        }
    }
}
