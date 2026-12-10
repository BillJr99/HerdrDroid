package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.LongText
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.TmpOpener
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.TmpProbeStore
import com.billmongan.herdrdroid.herdr.approvedAgents
import com.billmongan.herdrdroid.herdr.tmpOpen
import com.billmongan.herdrdroid.herdr.tmpProbe
import com.billmongan.herdrdroid.herdr.tmpStatus
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Pinned transport port for [TmpOpener] over a single [Herdr] client (S3). */
internal fun tmpOpenerPort(h: Herdr): TmpOpener.Port = object : TmpOpener.Port {
    override suspend fun probe(connection: Any, script: ByteArray) = h.tmpProbe(connection, script)
    override suspend fun open(
        connection: Any, script: ByteArray, agent: String, model: String?, owner: String, card: String, workspace: String?,
    ) = h.tmpOpen(connection, script, agent, model, owner, card, workspace)
    override suspend fun status(connection: Any, script: ByteArray) = h.tmpStatus(connection, script)
}

/**
 * Generation- and connection-pinned read-only probe refresh for [serverId] (S3).
 * Clears the offered result first, filters approved agents on Supported, and discards stale completions.
 */
internal fun launchTmpProbeRefresh(
    scope: CoroutineScope,
    serverId: String,
    store: TmpProbeStore,
    clientFor: (String) -> Herdr?,
    scriptBytes: suspend () -> ByteArray,
    setOffered: (String, TmpProbeResult?) -> Unit,
) {
    val generation = store.nextGeneration(serverId)
    setOffered(serverId, null)
    val h = clientFor(serverId) ?: run {
        if (store.store(serverId, generation, TmpProbeResult.Unknown)) setOffered(serverId, TmpProbeResult.Unknown)
        return
    }
    val connection = h.connectionIdentity ?: run {
        if (store.store(serverId, generation, TmpProbeResult.Unknown)) setOffered(serverId, TmpProbeResult.Unknown)
        return
    }
    scope.launch {
        val result = try {
            h.tmpProbe(connection, scriptBytes())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            TmpProbeResult.Unknown
        }
        if (clientFor(serverId) !== h || h.connectionIdentity !== connection) return@launch
        val filtered = when (result) {
            is TmpProbeResult.Supported -> TmpProbeResult.Supported(result.probe.copy(agents = result.probe.approvedAgents()))
            else -> result
        }
        if (store.store(serverId, generation, filtered)) {
            setOffered(serverId, filtered)
        }
    }
}

/**
 * S5 single-attempt guarded send adapter: joins actual write/upload completion, propagates caller
 * cancellation (cancelling child work and clearing any S5 pending row), never queues or replays,
 * and emits at most one authoritative callback outcome (delivered, onDropped, or onUncertain).
 */
internal suspend fun runTmpSendBoundOnce(
    pane: Pane,
    text: String,
    bound: AppViewModel.BoundSend,
    delivered: () -> Unit,
    currentConnection: () -> Any?,
    unconfirmedRefusal: () -> String?,
    dropPending: (Long) -> Unit,
    launchSingle: (
        failed: (String, Boolean) -> Unit,
        bound: AppViewModel.BoundSend,
        delivered: () -> Unit,
        onPendingId: (Long) -> Unit,
        dropped: () -> Unit,
    ) -> Job?,
    launchAttachment: (
        failed: (String, Boolean) -> Unit,
        bound: AppViewModel.BoundSend,
        delivered: () -> Unit,
        onPendingId: (Long) -> Unit,
        dropped: () -> Unit,
        onChild: (Job?) -> Unit,
    ) -> Job?,
) {
    val settled = AtomicBoolean(false)
    val pendingId = AtomicReference<Long?>(null)
    fun clearPending() { pendingId.getAndSet(null)?.let(dropPending) }
    fun emitDelivered() { if (settled.compareAndSet(false, true)) delivered() }
    fun emitDropped(why: String?) {
        if (settled.compareAndSet(false, true)) {
            clearPending()
            bound.onDropped?.invoke(why)
        }
    }
    fun emitUncertain() {
        if (settled.compareAndSet(false, true)) {
            clearPending()
            bound.onUncertain?.invoke()
        }
    }

    if (!bound.occupant.sameCardOccupant(pane)) { emitDropped(null); return }
    if (bound.connection != null && currentConnection() !== bound.connection) {
        emitDropped("the connection changed before sending")
        return
    }
    unconfirmedRefusal()?.let { emitDropped(it); return }

    val singleBound = bound.copy(restoreDraft = false, onDropped = ::emitDropped, onUncertain = ::emitUncertain)
    val onDrop: () -> Unit = { emitDropped("the connection or pane changed before sending") }
    val onFail: (String, Boolean) -> Unit = { why, uncertain -> if (uncertain) emitUncertain() else emitDropped(why) }
    var childJob: Job? = null
    val job = when (LongText.plan(text)) {
        is LongText.Plan.Single ->
            launchSingle(onFail, singleBound, ::emitDelivered, { pendingId.set(it) }, onDrop)
        is LongText.Plan.Attachment ->
            launchAttachment(onFail, singleBound, ::emitDelivered, { pendingId.set(it) }, onDrop) { childJob = it }
    } ?: run {
        if (!settled.get()) clearPending()
        return
    }
    try {
        job.join()
        childJob?.join()
    } catch (c: CancellationException) {
        job.cancel()
        childJob?.cancel()
        if (!settled.get()) clearPending()
        throw c
    } finally {
        if (!settled.get()) clearPending()
    }
}
