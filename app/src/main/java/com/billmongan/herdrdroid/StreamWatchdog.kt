package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.QuestionsAggregator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock

/**
 * dispatch-recovery-1229: a quiet active turn reconciled with authoritative state.
 *
 * A pane that reads WORKING but prints nothing is either long live work (leave
 * it alone) or a dead stream (reconnect) or a turn that already ended elsewhere
 * (reconcile). The only fresh truth is a pane read on the pinned connection;
 * the local belief never triggers a reconnect by itself.
 *
 * Guarantees:
 * - nothing is ever typed, answered or re-sent from here; pending sends keep
 *   their held state and `recoverSend` still owns redelivery;
 * - drafts are preserved: composer text, kept input, held answers and
 *   structured step drafts are never written here;
 * - every authoritative re-read waits [RECHECK_MS], including failed ones;
 * - a failed occupant listing ([Fresh.Absent] with `listed == null`) keeps the
 *   watch and its failure streak instead of pretending the pane is present or
 *   closed;
 * - a reconnect decision is applied only while the same [Herdr] instance is
 *   still the open link on the same connection for the same server.
 */
internal object StreamWatchdog {
    /** A WORKING pane this quiet gets one authoritative re-read before any decision. */
    const val QUIET_MS = 90_000L
    /** Minimum spacing between authoritative re-reads for one pane, pass or fail. */
    const val RECHECK_MS = QUIET_MS
    /** Consecutive failed re-reads that confirm a stale turn. */
    const val STALE_READS = 3

    /** What the app believed when the turn went quiet. */
    data class Belief(val pane: Pane, val lastOutputAt: Long)

    /** The authoritative answer: a fresh pane record, or why there is none. */
    sealed interface Fresh {
        data class Seen(val pane: Pane) : Fresh
        /** The read worked but the pane is not on it (closed, or scrolled back). */
        data object Absent : Fresh
        /** The read itself failed (link down, timeout, refused). */
        data object Failed : Fresh
    }

    /** Only [StaleReconnect] touches the link; only [TurnDone] refreshes panes. */
    sealed interface Verdict {
        data object KeepWatching : Verdict
        /** Same occupant, still working: long live work, do nothing. */
        data object LongLiveWork : Verdict
        /** The turn ended or moved elsewhere: reconcile, no reconnect. */
        data object TurnDone : Verdict
        /** Confirmed stale: reconnect through the existing lost-link path. */
        data object StaleReconnect : Verdict
    }

    fun due(belief: Belief, now: Long): Boolean = now - belief.lastOutputAt >= QUIET_MS

    /** No track yet, or the last check (failed or not) is at least [RECHECK_MS] old. */
    fun shouldRecheck(track: QuietTurn?, now: Long): Boolean =
        track == null || now - track.lastCheckedAt >= RECHECK_MS

    /**
     * [failures] counts consecutive [Fresh.Failed] reads so far. [listed] is the
     * fresh-listing result for an [Fresh.Absent] read: true (same occupant still
     * listed, so this is a scrolled-back pane), false (gone, turn done), or null
     * (the listing itself failed, so nothing is proven).
     */
    fun decide(belief: Belief, fresh: Fresh, listed: Boolean?, failures: Int): Verdict = when (fresh) {
        is Fresh.Seen ->
            if (QuestionsAggregator.sameOccupant(belief.pane, fresh.pane) && fresh.pane.status == Status.WORKING) Verdict.LongLiveWork
            else Verdict.TurnDone
        Fresh.Absent -> when (listed) {
            true -> Verdict.KeepWatching
            false -> Verdict.TurnDone
            null -> Verdict.KeepWatching
        }
        Fresh.Failed -> if (failures + 1 >= STALE_READS) Verdict.StaleReconnect else Verdict.KeepWatching
    }

    /**
     * The state transition, kept pure for tests: terminal verdicts drop the
     * track, a failed read increments the streak, and a failed listing keeps the
     * streak so a closed pane cannot be inferred from an unreadable list.
     */
    fun nextTrack(track: QuietTurn, fresh: Fresh, verdict: Verdict, now: Long, listedFailure: Boolean = false): QuietTurn? = when (verdict) {
        is Verdict.TurnDone, is Verdict.StaleReconnect -> null
        else -> track.copy(
            failures = when {
                fresh is Fresh.Failed -> track.failures + 1
                fresh is Fresh.Absent && listedFailure -> track.failures
                else -> 0
            },
            lastCheckedAt = now,
        )
    }
}

/** Consecutive failed re-reads and the last check, per open pane. */
internal data class QuietTurn(val failures: Int, val lastCheckedAt: Long)

/** The read, the listing and the side effects all belong to this link and server. */
private fun AppViewModel.stillPinned(h: Herdr?, connection: Any?, serverId: String): Boolean =
    herdr === h && h?.connectionIdentity === connection && current?.id == serverId

/**
 * Reconcile one quiet turn. Reads the pane once on the pinned connection, then
 * the fresh listing only when the pane is absent, and applies a verdict only if
 * that same link is still the open one. Never sends, never clears a draft; see
 * [StreamWatchdog].
 */
internal suspend fun AppViewModel.checkQuietTurn(
    serverId: String,
    paneId: String,
    lastOutputAt: Long,
    now: Long = System.currentTimeMillis(),
): StreamWatchdog.Verdict {
    val key = serverId to paneId
    val streamWatches = paneReader.streamWatches
    val lock = paneReader.streamLocks.getOrPut(key) { kotlinx.coroutines.sync.Mutex() }
    return lock.withLock {
        val beliefPane = paneOn(serverId, paneId)
        val belief = beliefPane?.let { StreamWatchdog.Belief(it, lastOutputAt) }
        if (belief == null || belief.pane.status != Status.WORKING || !StreamWatchdog.due(belief, now)) {
            if (belief == null || belief.pane.status != Status.WORKING) streamWatches.remove(key)
            return@withLock StreamWatchdog.Verdict.KeepWatching
        }
        // A first read has no previous timestamp, even when the elapsed clock is near zero.
        if (!StreamWatchdog.shouldRecheck(streamWatches[key], now)) return@withLock StreamWatchdog.Verdict.KeepWatching
        val track = streamWatches.getOrPut(key) { QuietTurn(0, now) }
        val h = herdr
        val connection = h?.connectionIdentity
        val fresh: StreamWatchdog.Fresh = if (h == null || connection == null) {
            StreamWatchdog.Fresh.Failed
        } else {
            try {
                val seen = h.cardPane(paneId, connection)
                if (seen == null) StreamWatchdog.Fresh.Absent else StreamWatchdog.Fresh.Seen(seen)
            } catch (e: CancellationException) {
                throw e
            } catch (_: com.billmongan.herdrdroid.ssh.LinkDown) {
                StreamWatchdog.Fresh.Failed
            } catch (_: Exception) {
                // A busy channel, missing pane or malformed reply does not prove the server went away.
                if (streamWatches[key] === track && stillPinned(h, connection, serverId)) {
                    streamWatches[key] = QuietTurn(0, now)
                }
                return@withLock StreamWatchdog.Verdict.KeepWatching
            }
        }
        if (streamWatches[key] !== track || !stillPinned(h, connection, serverId)) return@withLock StreamWatchdog.Verdict.KeepWatching
        // A fresh listing, never the cached inventory: a scrolled-back pane reads
        // as absent but is still the same occupant. A listing failure proves
        // nothing, so keep the watch and its streak rather than closing or
        // reconnecting the pane.
        var listingFailure = false
        val listed: Boolean? = if (fresh is StreamWatchdog.Fresh.Absent && h != null && connection != null) {
            try {
                h.panesOn(connection).any { QuestionsAggregator.sameOccupant(belief.pane, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                listingFailure = true
                null
            }
        } else {
            false
        }
        if (streamWatches[key] !== track || !stillPinned(h, connection, serverId)) return@withLock StreamWatchdog.Verdict.KeepWatching
        val verdict = StreamWatchdog.decide(belief, fresh, listed, track.failures)
        val next = StreamWatchdog.nextTrack(track, fresh, verdict, now, listingFailure)
        if (next == null) streamWatches.remove(key) else streamWatches[key] = next
        when (verdict) {
            is StreamWatchdog.Verdict.TurnDone -> refreshPanes()
            is StreamWatchdog.Verdict.StaleReconnect -> linkLostForPaneRead(null, "stream-watchdog-stale")
            else -> Unit
        }
        verdict
    }
}
