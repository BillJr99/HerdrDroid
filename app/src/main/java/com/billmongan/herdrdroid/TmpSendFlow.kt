package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneSnapshot
import com.billmongan.herdrdroid.herdr.TmpOfferCard
import com.billmongan.herdrdroid.herdr.TmpOpenState
import com.billmongan.herdrdroid.herdr.tmpReadyTarget
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException

/**
 * Typed input for one S5 send-to-new-pane attempt (PLAN 3.4).
 * [text] is the raw origin composer snapshot (never wrapped and never truncated here).
 */
internal data class TmpSendRequest(
    val serverId: String,
    val originPaneId: String,
    val text: String,
    val agent: String,
    val model: String? = null,
    val owner: String = "bill",
    val card: String = "-",
    val workspace: String? = null,
)

/** One fresh pinned pane snapshot returned by [TmpSendFlow.Deps.readFreshPanes]. */
internal data class TmpPinnedSnapshot(
    val serverId: String,
    val connection: Any?,
    val snapshot: PaneSnapshot?,
    val fresh: Boolean,
)

/** Outcome of one [TmpSendFlow.send] attempt. */
internal sealed interface TmpSendOutcome {
    /** Another send-to-new-pane attempt is already running in this flow. */
    data object Busy : TmpSendOutcome
    /** Pre-flight refusal before any open was started. */
    data class Refused(val why: String) : TmpSendOutcome
    /** Open finished in any non-Ready state (including Found, Unknown, Starting, AgentFailed, Refused). */
    data class NotReady(val state: TmpOpenState) : TmpSendOutcome
    /** The origin server or pinned connection became stale before the send was dispatched. */
    data class StaleOrigin(val state: TmpOpenState) : TmpSendOutcome
    /** Fresh pinned target verification or occupant guard refused before delivery. */
    data class StaleTarget(val state: TmpOpenState.Ready, val why: String? = null) : TmpSendOutcome
    /** Delivery was not confirmed (transport throw, DeliveryUncertain, or unacknowledged return). */
    data class Uncertain(val state: TmpOpenState.Ready, val target: Pane) : TmpSendOutcome
    /** Guarded send was acknowledged; origin draft was cleared only if unchanged, and offer was registered. */
    data class Sent(
        val state: TmpOpenState.Ready,
        val target: Pane,
        val card: TmpOfferCard?,
        val originDraftCleared: Boolean,
    ) : TmpSendOutcome
}

/**
 * Isolated S5 core send-to-new-pane coordinator (PLAN 3.4, decision 5).
 *
 * Guarantees:
 * - At most one in-flight attempt at a time (concurrent callers get [TmpSendOutcome.Busy] with no open).
 * - Opens once on a pinned connection; only [TmpOpenState.Ready] proceeds ([TmpOpenState.Found] and
 *   all other states return [TmpSendOutcome.NotReady] with zero reads, zero writes, preserved draft,
 *   and zero offer registration).
 * - Reads one fresh pinned pane snapshot and validates the exact target through [tmpReadyTarget]
 *   (same server, identical `===` connection, complete fresh snapshot, exact pane and tab IDs,
 *   non-blank agent).
 * - Dispatches at most one guarded send with [AppViewModel.BoundSend] (`restoreDraft = false`,
 *   pinned `connection`).
 * - Only inside the idempotent `delivered` acknowledgement callback does it compare-clear the origin
 *   composer draft (only when the current server and live origin draft still match the snapshot) and
 *   register the temporary pane offer once.
 * - Any stale origin, stale target, occupant refusal, or uncertain delivery preserves the origin
 *   draft and never registers an offer or replays the open/send.
 */
internal class TmpSendFlow(private val deps: Deps) {
    interface Deps {
        /** Current active server ID in the UI/VM, used to detect origin server switches. */
        fun currentServerId(): String?
        /** Current pinned connection identity object for [serverId], or null if disconnected. */
        fun currentConnection(serverId: String): Any?
        /** One-shot open over [connection] (delegates to [com.billmongan.herdrdroid.herdr.TmpOpener.openOnce]). */
        suspend fun openOnce(req: TmpSendRequest, connection: Any): TmpOpenState
        /** Fresh pane snapshot fetched over [connection] immediately after [TmpOpenState.Ready]. */
        suspend fun readFreshPanes(serverId: String, connection: Any): TmpPinnedSnapshot?
        /**
         * Single guarded send bound to [bound] (`restoreDraft = false`, pinned `connection`).
         * Must invoke [delivered] only after the write is acknowledged by the remote host.
         */
        suspend fun sendGuarded(target: Pane, text: String, bound: AppViewModel.BoundSend, delivered: () -> Unit)
        /** Live composer draft text for [originPaneId] (used for compare-before-clear on acknowledgement). */
        fun readOriginDraft(originPaneId: String): String
        /** Clears the composer draft for [originPaneId] when the snapshot still matches. */
        fun clearOriginDraft(originPaneId: String)
        /** Registers the newly sent temporary pane in [com.billmongan.herdrdroid.herdr.TmpOfferRegistry]. */
        fun registerOffer(
            serverId: String,
            tabId: String,
            label: String,
            paneId: String,
            originPaneId: String,
            sentAtWallMs: Long,
            nowMonoMs: Long,
        ): TmpOfferCard?
        fun nowWallMs(): Long
        fun nowMonoMs(): Long
    }

    private val inFlight = AtomicBoolean(false)

    suspend fun send(req: TmpSendRequest): TmpSendOutcome {
        if (req.serverId.isBlank() || req.originPaneId.isBlank() || req.text.isBlank() || req.agent.isBlank()) {
            return TmpSendOutcome.Refused("invalid request")
        }
        if (!inFlight.compareAndSet(false, true)) return TmpSendOutcome.Busy
        try {
            if (deps.currentServerId() != req.serverId) return TmpSendOutcome.Refused("origin server not current")
            val conn = deps.currentConnection(req.serverId) ?: return TmpSendOutcome.Refused("not connected")
            val openState = deps.openOnce(req, conn)
            if (openState !is TmpOpenState.Ready) return TmpSendOutcome.NotReady(openState)

            if (deps.currentServerId() != req.serverId || deps.currentConnection(req.serverId) !== conn) {
                return TmpSendOutcome.StaleOrigin(openState)
            }
            val fetched = deps.readFreshPanes(req.serverId, conn)
                ?: return TmpSendOutcome.StaleTarget(openState, "could not read panes")
            if (deps.currentServerId() != req.serverId || deps.currentConnection(req.serverId) !== conn) {
                return TmpSendOutcome.StaleOrigin(openState)
            }
            val target = tmpReadyTarget(
                state = openState,
                snapshot = fetched.snapshot,
                expectedServerId = req.serverId,
                pinnedServerId = fetched.serverId,
                fresh = fetched.fresh,
                expectedConnection = conn,
                pinnedConnection = fetched.connection,
            ) ?: return TmpSendOutcome.StaleTarget(openState, "ready target not verified")

            var acknowledged = false
            var dropped = false
            var droppedWhy: String? = null
            var uncertain = false
            var originDraftCleared = false
            var registeredCard: TmpOfferCard? = null

            val bound = AppViewModel.BoundSend(
                occupant = target,
                text = req.text,
                restoreDraft = false,
                connection = conn,
                freshUnlistedTarget = true,
                onDropped = { why ->
                    dropped = true
                    droppedWhy = why
                },
                onUncertain = {
                    uncertain = true
                },
            )
            val delivered: () -> Unit = {
                if (!acknowledged) {
                    acknowledged = true
                    if (deps.currentServerId() == req.serverId &&
                        deps.readOriginDraft(req.originPaneId) == req.text
                    ) {
                        deps.clearOriginDraft(req.originPaneId)
                        originDraftCleared = true
                    }
                    registeredCard = deps.registerOffer(
                        req.serverId,
                        openState.tab,
                        openState.label,
                        openState.pane,
                        req.originPaneId,
                        deps.nowWallMs(),
                        deps.nowMonoMs(),
                    )
                }
            }

            try {
                deps.sendGuarded(target, req.text, bound, delivered)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!acknowledged && !dropped) uncertain = true
            }

            return when {
                acknowledged -> TmpSendOutcome.Sent(openState, target, registeredCard, originDraftCleared)
                dropped -> TmpSendOutcome.StaleTarget(openState, droppedWhy)
                uncertain -> TmpSendOutcome.Uncertain(openState, target)
                else -> TmpSendOutcome.Uncertain(openState, target)
            }
        } finally {
            inFlight.set(false)
        }
    }
}
