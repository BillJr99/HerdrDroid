package com.billmongan.herdrdroid

import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** How often the stream's heartbeat may start a quiet scan. */
internal const val QUIET_SCAN_MS = 5_000L

/** One pane a quiet scan should reconcile: its id and when the stream last saw it print. */
internal data class QuietTurnCandidate(val paneId: String, val lastOutputAt: Long)

/**
 * dispatch-recovery-1229: the panes a quiet scan should reconcile, in list order. A pane
 * qualifies only when the list reads [Status.WORKING] and the stream recorded output for it at
 * least [quietMs] ago. A pane with no recorded output has no time and is never a candidate: no
 * output memory means no stale verdict.
 */
internal fun quietTurnCandidates(
    panes: List<Pane>,
    lastOutputAt: (String) -> Long?,
    now: Long,
    quietMs: Long = StreamWatchdog.QUIET_MS,
): List<QuietTurnCandidate> = panes.mapNotNull { p ->
    if (p.status != Status.WORKING) return@mapNotNull null
    val at = lastOutputAt(p.id) ?: return@mapNotNull null
    if (now - at < quietMs) return@mapNotNull null
    QuietTurnCandidate(p.id, at)
}

/**
 * dispatch-recovery-1229: the quiet stream's own heartbeat starts a scan, so the app adds no
 * second poller. Throttled to [QUIET_SCAN_MS] and one scan at a time, and it never reads or
 * sends itself. [checkQuietTurn] does the authoritative read on the pinned connection, owns the
 * verdict and preserves the occupant and connection identity.
 */
internal fun AppViewModel.watchQuietTurns(serverId: String) {
    val r = paneReader
    if (locked || herdr == null || current?.id != serverId) return
    val now = SystemClock.elapsedRealtime()
    if (r.quietJob?.isActive == true) return
    if (now - r.quietScanAt < QUIET_SCAN_MS) return
    r.quietScanAt = now
    val h = herdr ?: return
    r.quietJob = viewModelScope.launch {
        val candidates = quietTurnCandidates(rawWorkPanes, { r.outputAt(serverId, it) }, SystemClock.elapsedRealtime())
        for (c in candidates) {
            if (!isActive || locked || herdr !== h || current?.id != serverId) return@launch
            try {
                checkQuietTurn(serverId, c.paneId, c.lastOutputAt, SystemClock.elapsedRealtime())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A scan that cannot read leaves the watch to the next one.
            }
        }
    }
}
