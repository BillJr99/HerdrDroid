package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.TmpOpener
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.TmpProbeStore
import com.billmongan.herdrdroid.herdr.approvedAgents
import com.billmongan.herdrdroid.herdr.tmpOpen
import com.billmongan.herdrdroid.herdr.tmpProbe
import com.billmongan.herdrdroid.herdr.tmpStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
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
