package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.LiveSession

/**
 * 2.2.12 (the user: "I'm seeing a warning: herdr out of date, the chat follows the terminal session. Make sure
 * it refreshes when this happens automatically"). After a fresh restart the agent's own record names the
 * new session while herdr still holds the old one (its integration reports only when the agent's session
 * start hook runs). The app never reports a session to herdr; it re-reads the pane list on a short backoff
 * until herdr catches up, and shows the terminal's session in the chat meanwhile.
 */
object SessionRefresh {
    /** Waits between re-reads while a pane is herdr-stale: 10, 20, 40, 80, 160 s, then every [MAX_MS]. */
    val BACKOFF_MS = listOf(10_000L, 20_000L, 40_000L, 80_000L, 160_000L)
    const val MAX_MS = 180_000L

    fun delayMs(attempt: Int): Long = BACKOFF_MS.getOrNull(attempt.coerceAtLeast(0)) ?: MAX_MS

    /** The terminal moved to another session between two reads (a fresh restart, /clear, a resume). */
    fun sessionChanged(prev: LiveSession?, next: LiveSession?): Boolean {
        val a = prev?.sid
        val b = next?.sid
        return !a.isNullOrBlank() && !b.isNullOrBlank() && a != b
    }

    data class Plan(
        /** Forget the chat kept for the old session (memory and phone storage) and read the new one from its start. */
        val dropOldChat: Boolean,
        /** Start (or keep) the backoff re-read loop. */
        val pollHerdr: Boolean,
        /** The warning is gone: stop any loop and start the schedule over next time. */
        val resetBackoff: Boolean,
    )

    fun plan(prev: LiveSession?, next: LiveSession?): Plan {
        val stale = next?.herdrStale == true
        return Plan(
            dropOldChat = sessionChanged(prev, next),
            pollHerdr = stale,
            resetBackoff = !stale,
        )
    }

    /** One poll belongs to one server, one pane and one visit of it: a reused pane id never continues an old loop. */
    fun token(server: String?, pane: String, visit: Long): String = "$server|$pane|$visit"

    /** An open pane whose reading is stale needs exactly one poll: start one unless that same visit already has it. */
    fun needsStart(live: LiveSession?, activeToken: String?, wanted: String): Boolean =
        live?.herdrStale == true && activeToken != wanted

    /** A running poll goes on only while its pane is still open on the same server and visit and herdr is still behind. */
    fun keepPolling(live: LiveSession?, token: String, currentToken: String?): Boolean =
        live?.herdrStale == true && currentToken == token
}
