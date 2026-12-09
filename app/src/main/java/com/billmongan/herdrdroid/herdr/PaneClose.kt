package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.ConnectionChanged
import kotlinx.coroutines.CancellationException

/**
 * Closing a tab, ordered against prompt sends to its panes (2.0.1 finding 2).
 *
 * The order chosen: confirming the close at once refuses every new send to the tab's panes and
 * revokes any send that has not reached the computer yet. A send already submitted finishes
 * first, because the close waits for each pane's dispatch lane; then the tab is closed. No write
 * starts after the close is confirmed. The close runs only over the connection it was confirmed
 * on, and only if the pane still holds the same occupant.
 */
internal class PaneClose(private val dispatch: PaneDispatch, private val gate: WriteGate) {
    interface Port {
        /** The live panes over [connection], or an exception. */
        suspend fun panes(connection: Any): List<Pane>
        suspend fun closeTab(tabId: String, connection: Any)

        /**
         * The registry snapshot the guarded route checks against; the exactness stays with
         * [TmpPane.canCloseTmpPane]. Only a guarded ([Intent.Guarded]) close reads it, and a
         * null snapshot (unknown registry) refuses before anything is sent.
         */
        suspend fun tmpEntries(connection: Any): List<TmpPaneEntry>?

        /** The guarded script close; only called with a proven registered (label, tab). */
        suspend fun closeTmp(tabId: String, label: String, connection: Any)

        /**
         * The one pinned status read used to reconcile an ambiguous guarded close: reports
         * closed only when the live panes prove the exact tab id is gone. Losing the registry
         * row alone proves nothing, so this re-reads the live panes itself.
         */
        suspend fun tmpStatusGone(label: String, tabId: String, connection: Any): Boolean
    }

    /**
     * What the confirm tap asked for. [Generic] is the existing close on every tab, temporary-
     * looking labels included. [Guarded] is the temporary-pane close: it alone checks the
     * registry, it alone runs the script close, and it never falls back to the generic route.
     */
    enum class Intent { Generic, Guarded }

    enum class Outcome { CLOSED, CHANGED, FAILED }

    class Result(val outcome: Outcome, val failure: Exception? = null)

    /** The confirmed close: marks [known] (the tab's panes as shown) closing, synchronously. */
    inner class Pending internal constructor(
        val server: String, val selected: Pane, val connection: Any, known: Collection<Pane>,
        val intent: Intent = Intent.Generic,
    ) {
        internal val marked = (known.filter { it.tabId == selected.tabId }.map { server to it.id } + (server to selected.id))
            .toSortedSet(compareBy({ it.first }, { it.second }))
        init { gate.beginClose(marked) }
    }

    /** Call on the confirm tap, before any suspension. The generic close, unchanged on every tab. */
    fun confirm(server: String, selected: Pane, connection: Any, known: Collection<Pane>) =
        Pending(server, selected, connection, known, Intent.Generic)

    /** Call on the temporary-pane confirm tap: the guarded close, and only the guarded close. */
    fun confirmTmp(server: String, selected: Pane, connection: Any, known: Collection<Pane>) =
        Pending(server, selected, connection, known, Intent.Guarded)

    /**
     * The guarded close, end to end, for the [Intent.Guarded] path only. This is the one entry
     * the view model calls for a temporary-pane close; [run] stays the shared ordering path.
     * A post-write transport exception (never [CancellationException] or [ConnectionChanged])
     * is ambiguous and is reconciled by one pinned status read inside [run].
     */
    suspend fun runGuarded(pending: Pending, port: Port): Result {
        require(pending.intent == Intent.Guarded) { "runGuarded is for a guarded close only" }
        return run(pending, port)
    }

    suspend fun run(pending: Pending, port: Port): Result {
        val held = mutableListOf<() -> Unit>()
        val marked = pending.marked.toMutableSet()
        try {
            for (key in pending.marked) held += dispatch.acquire(key)
            val live = port.panes(pending.connection)
            val now = live.singleOrNull { it.id == pending.selected.id }
            if (now == null || !sameOccupant(pending.selected, now)) return Result(Outcome.CHANGED)
            // A pane that joined the tab since the drawer was drawn is closed with it, so it too
            // must refuse sends first.
            val extra = live.filter { it.tabId == now.tabId }.map { pending.server to it.id }.filter { it !in marked }
                .sortedWith(compareBy({ it.first }, { it.second }))
            if (extra.isNotEmpty()) {
                gate.beginClose(extra)
                marked += extra
                // Not waited for: these sort outside the order already held, so waiting could
                // deadlock against another close of the same tab. A busy one means try again.
                for (key in extra) held += dispatch.tryAcquire(key) ?: return Result(Outcome.CHANGED)
            }
            if (pending.intent == Intent.Guarded) {
                // S2 guarded route (PLAN 3.2): only a proven registered entry may close, checked
                // with the occupant and connection revalidated immediately above. There is no
                // generic fallback for a guarded close, whatever its outcome.
                val label = now.tabLabel
                val entries = port.tmpEntries(pending.connection) ?: return Result(Outcome.CHANGED)
                if (!TmpPane.canCloseTmpPane(entries, label, now.tabId)) return Result(Outcome.CHANGED)
                // Everything but the transport's own typed failures marks the write as sent:
                // a thrown exception from here on is an ambiguous post-write loss.
                try {
                    port.closeTmp(now.tabId, label, pending.connection)
                } catch (c: CancellationException) {
                    throw c
                } catch (e: ConnectionChanged) {
                    throw e
                } catch (e: TmpCloseAmbiguous) {
                    throw e
                } catch (e: Exception) {
                    throw TmpCloseAmbiguous(e)
                }
                return Result(Outcome.CLOSED)
            }
            port.closeTab(now.tabId, pending.connection)
            return Result(Outcome.CLOSED)
        } catch (c: CancellationException) {
            throw c
        } catch (e: TmpCloseAmbiguous) {
            // The guarded write went out but its outcome is unknown: query the pinned status
            // exactly once. Report closed only if that confirms the exact tab is gone;
            // otherwise unknown (FAILED) — never fall back to the generic close, never retry.
            val gone = try {
                port.tmpStatusGone(pending.selected.tabLabel, pending.selected.tabId, pending.connection)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                false
            }
            return if (gone) Result(Outcome.CLOSED) else Result(Outcome.FAILED, e)
        } catch (e: ConnectionChanged) {
            return Result(Outcome.CHANGED, e)
        } catch (e: Exception) {
            return Result(Outcome.FAILED, e)
        } finally {
            held.asReversed().forEach { it() }
            gate.endClose(marked)
        }
    }
}

/** The guarded close was sent but its outcome is unknown; reconcile by status, never retry. */
internal class TmpCloseAmbiguous(cause: Throwable) : Exception(cause.message, cause)
