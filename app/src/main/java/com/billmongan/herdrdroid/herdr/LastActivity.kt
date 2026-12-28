package com.billmongan.herdrdroid.herdr

/**
 * 2.2.17 drawer last activity (the user, 2026-12-10): each session drawer row says when its pane
 * last changed, "active 4m ago" while working and "idle 2h ago" otherwise. Tracking is
 * client-side and per server session, with the clock injected: the first poll of a pane only
 * takes the baseline fingerprint (status, plus the screen hash where the app has read the
 * screen), so its last change is unknown and the drawer shows nothing for it; a later poll
 * whose fingerprint differs stamps the time. Panes that leave a server's list are forgotten,
 * so a pane that comes back starts unknown again.
 */
class LastActivityTracker(private val now: () -> Long) {
    private data class Seen(val status: String, val screenHash: String?, val atMs: Long?)

    private val seen = mutableMapOf<String, Seen>()

    private fun key(serverId: String, paneId: String) = "$serverId|$paneId"

    /**
     * Records [pane] as now shown on [serverId] and returns its last-change time, or null
     * while it is still only known from the baseline poll. [screenHash] is null where the
     * app has not read the pane's screen this poll (watched servers): that keeps the hash
     * from an earlier poll, so a poll without a screen read never stamps by itself, while a
     * status change still does.
     */
    fun lastActivity(serverId: String, pane: Pane, screenHash: String?): Long? {
        val before = seen[key(serverId, pane.id)]
        val hash = screenHash ?: before?.screenHash
        val at = when {
            before == null -> null
            before.status == pane.status.name && (before.screenHash == null || before.screenHash == hash) -> before.atMs
            else -> now()
        }
        seen[key(serverId, pane.id)] = Seen(pane.status.name, hash, at)
        return at
    }

    /**
     * Records every pane of one poll and forgets panes no longer listed there. Returns true
     * when any stamp moved, so the caller can refresh what the drawer shows.
     */
    fun observeAll(serverId: String, panes: List<Pane>, screenHashes: Map<String, String>, complete: Boolean = true): Boolean {
        val listed = HashSet<String>(panes.size)
        var changed = false
        for (pane in panes) {
            listed += pane.id
            val before = seen[key(serverId, pane.id)]?.atMs
            if (lastActivity(serverId, pane, screenHashes[pane.id]) != before) changed = true
        }
        // Only this server's unlisted panes are forgotten; other servers keep theirs. A
        // partial poll (complete = false) forgets nothing, since unlisted may just be unread.
        if (complete) {
            val prefix = "$serverId|"
            seen.keys.retainAll { !it.startsWith(prefix) || it.substringAfter('|') in listed }
        }
        return changed
    }

    /** The tracked last-change time for a pane, without recording a new poll. */
    fun at(serverId: String, paneId: String): Long? = seen[key(serverId, paneId)]?.atMs
}

/**
 * "active 4m ago" for a working pane, "idle 2h ago" otherwise; null while the last change is
 * unknown. Spans: seconds under a minute, then whole minutes, hours and days.
 */
fun lastActivityText(status: Status, atMs: Long?, nowMs: Long): String? {
    if (atMs == null) return null
    val s = ((nowMs - atMs) / 1_000).coerceAtLeast(0)
    val shown = when {
        s < 60 -> "${s}s ago"
        s < 3_600 -> "${s / 60}m ago"
        s < 86_400 -> "${s / 3_600}h ago"
        else -> "${s / 86_400}d ago"
    }
    return (if (status == Status.WORKING) "active " else "idle ") + shown
}
