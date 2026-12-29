package com.billmongan.herdrdroid

/** 2.3.10: how far one queued message really got, shown in the queue's delivery history. */
enum class DeliveryState { QUEUED, SENDING, DELIVERED, ACKNOWLEDGED, FAILED, RETRIED }

/**
 * One queued message's receipt. It is keyed by the queue row id, so it outlives the row and keeps its
 * state after the message left the queue. [serverId] and [paneId] scope it: pane ids repeat across servers.
 */
data class DeliveryReceipt(
    val id: Long,
    val serverId: String,
    val paneId: String,
    val text: String,
    val state: DeliveryState = DeliveryState.QUEUED,
    /** How many attempts were made; a second one is a retry, never a duplicate send of the first. */
    val attempts: Int = 0,
    val at: Long = System.currentTimeMillis(),
    val updatedAt: Long = at,
    val note: String? = null,
) {
    /** What the history row calls this state. */
    val label: String
        get() = when (state) {
            DeliveryState.QUEUED -> "Queued"
            DeliveryState.SENDING -> "Sending"
            DeliveryState.DELIVERED -> "Delivered"
            DeliveryState.ACKNOWLEDGED -> "Acknowledged"
            DeliveryState.FAILED -> "Failed"
            DeliveryState.RETRIED -> "Retry $attempts"
        }
}

/** This pane's receipts, newest change first. [serverId] scopes them, so another server's same pane id stays out. */
fun AppViewModel.deliveryHistory(serverId: String?, paneId: String): List<DeliveryReceipt> =
    deliveryReceipts.values.filter { it.serverId == serverId && it.paneId == paneId }
        .sortedWith(compareByDescending<DeliveryReceipt> { it.updatedAt }.thenByDescending { it.id })
        .take(HISTORY_KEPT)

/**
 * Receipts whose row has left the queue, for the history list. A row still queued or sending is
 * already drawn above, so it is not repeated here.
 */
fun AppViewModel.deliveryHistoryShown(serverId: String?, paneId: String): List<DeliveryReceipt> {
    val active = queued.map { it.id }.toHashSet()
    return deliveryHistory(serverId, paneId).filterNot { it.id in active }
        .filter {
            it.state == DeliveryState.DELIVERED || it.state == DeliveryState.ACKNOWLEDGED ||
                it.state == DeliveryState.FAILED || it.state == DeliveryState.RETRIED
        }
}

private const val HISTORY_KEPT = 20

internal fun AppViewModel.markQueued(q: AppViewModel.QueuedPrompt) {
    if (deliveryReceipts.containsKey(q.id)) return
    val now = System.currentTimeMillis()
    deliveryReceipts[q.id] = DeliveryReceipt(q.id, q.serverId, q.paneId, q.text, DeliveryState.QUEUED, 0, now, now)
    pruneDeliveryReceipts()
}

/**
 * An attempt began. A second attempt while one is already going, or after the message was delivered
 * or acknowledged, records nothing, so the history cannot show a duplicate send.
 */
internal fun AppViewModel.markSending(id: Long) {
    val r = deliveryReceipts[id] ?: return
    if (r.state == DeliveryState.SENDING || r.state == DeliveryState.DELIVERED || r.state == DeliveryState.ACKNOWLEDGED) return
    val attempts = r.attempts + 1
    val retry = r.state == DeliveryState.FAILED || attempts > 1
    deliveryReceipts[id] = r.copy(
        state = if (retry) DeliveryState.RETRIED else DeliveryState.SENDING,
        attempts = attempts, updatedAt = System.currentTimeMillis(),
        // A retry keeps the reason an earlier attempt failed, so the history still explains it.
        note = if (r.state == DeliveryState.FAILED || r.state == DeliveryState.RETRIED) r.note else null,
    )
}

internal fun AppViewModel.markDelivered(id: Long) {
    val r = deliveryReceipts[id] ?: return
    deliveryReceipts[id] = r.copy(state = DeliveryState.DELIVERED, updatedAt = System.currentTimeMillis(), note = null)
}

internal fun AppViewModel.markFailed(id: Long, why: String?) {
    val r = deliveryReceipts[id] ?: return
    deliveryReceipts[id] = r.copy(state = DeliveryState.FAILED, updatedAt = System.currentTimeMillis(), note = why)
}

/**
 * The agent's log is the only evidence that counts: a delivered receipt becomes acknowledged only
 * for the same server, pane and text. The newest matching one moves, so an older copy of the same
 * words is not acknowledged by a newer copy's evidence.
 */
/** The agent's log named this queue row's own message: acknowledge that receipt and no other. */
internal fun AppViewModel.markAcknowledged(id: Long) {
    val r = deliveryReceipts[id] ?: return
    if (r.state == DeliveryState.DELIVERED)
        deliveryReceipts[id] = r.copy(state = DeliveryState.ACKNOWLEDGED, updatedAt = System.currentTimeMillis())
}

/** Fallback for a sent row with no queue binding: match the same server, pane and text. */
internal fun AppViewModel.markAcknowledged(serverId: String?, paneId: String, text: String) {
    if (serverId == null) return
    deliveryReceipts.values
        .filter { it.serverId == serverId && it.paneId == paneId && it.text == text && it.state == DeliveryState.DELIVERED }
        .maxByOrNull { it.updatedAt }
        ?.let { r -> deliveryReceipts[r.id] = r.copy(state = DeliveryState.ACKNOWLEDGED, updatedAt = System.currentTimeMillis()) }
}

/** Keeps the in-memory history bounded, never dropping a row that is still queued. */
private fun AppViewModel.pruneDeliveryReceipts() {
    if (deliveryReceipts.size <= 200) return
    val live = queued.map { it.id }.toHashSet()
    val dead = deliveryReceipts.values.filterNot { it.id in live }.sortedBy { it.updatedAt }
    var drop = deliveryReceipts.size - 200
    for (r in dead) {
        if (drop-- <= 0) break
        deliveryReceipts.remove(r.id)
    }
}
