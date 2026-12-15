package com.billmongan.herdrdroid.herdr

/**
 * S5 preparatory slice (pane-features-PLAN 3.4, s5-wiring-preflight-grok): the pure delivery
 * eligibility check for a new-pane send. The caller owns the pinned fetch and the actual guarded
 * delivery; this helper only decides, from one already-read snapshot, whether the exact
 * [TmpOpenState.Ready] pane may receive that send.
 *
 * Eligible only when ALL hold:
 *  - the state is exactly [TmpOpenState.Ready] with non-blank pane and tab IDs (Found carries
 *    no pane ID, and every other state is pending, failed, refused, or unverified: never eligible);
 *  - the snapshot is complete;
 *  - the caller bound this exact read: [fresh] is true (the snapshot was read for this send, not
 *    cached from before the open), [expectedConnection] is non-null, and [pinnedConnection] is
 *    that very object (`===`, never equality), so a read on a replaced connection for the same
 *    server refuses;
 *  - [expectedServerId] and [pinnedServerId] are the same non-blank server: the caller's pinned
 *    server, already used for the fetch;
 *  - exactly one pane in the snapshot has the exact Ready pane ID, that pane's tab ID is
 *    exactly the Ready tab ID, and that pane carries a non-blank agent (a plain shell or a
 *    pane whose agent exited is never a send target: the existing send permits would otherwise
 *    allow a terminal fallback into it).
 *
 * This check makes no authorization assumption from display labels (`tabLabel` is never
 * consulted). A wrong server, a replaced connection, an unpinned or stale snapshot, an
 * incomplete snapshot, a wrong tab, a missing pane, duplicate pane IDs, and a null or blank
 * agent all refuse. Occupant-level validation stays with the caller's guarded send path.
 * The function is pure: no I/O, no sends, no side effects.
 *
 * Caller contract: read the snapshot over the pinned connection immediately before calling,
 * pass `fresh = true` only for that read, and pass the identical connection object the read
 * was pinned to as both [expectedConnection] and [pinnedConnection].
 */
internal fun tmpReadyTarget(
    state: TmpOpenState?,
    snapshot: PaneSnapshot?,
    expectedServerId: String,
    pinnedServerId: String,
    fresh: Boolean,
    expectedConnection: Any?,
    pinnedConnection: Any?,
): Pane? {
    val ready = state as? TmpOpenState.Ready ?: return null
    if (ready.pane.isBlank() || ready.tab.isBlank()) return null
    val snap = snapshot ?: return null
    if (!snap.complete) return null
    if (!fresh) return null
    if (expectedConnection == null || pinnedConnection !== expectedConnection) return null
    if (expectedServerId.isBlank() || pinnedServerId != expectedServerId) return null
    val matches = snap.panes.filter { it.id == ready.pane }
    val pane = matches.singleOrNull() ?: return null
    if (pane.tabId != ready.tab) return null
    if (pane.agent.isNullOrBlank()) return null
    return pane
}
