package com.billmongan.herdrdroid.notify

/**
 * 2.2.17: notification grouping and rate limit per pane (Bill: many alerts from one pane collapse
 * into one grouped notification, and at most one new alert per pane per [RATE_LIMIT_MS]).
 *
 * The watcher re-announces a question it has already alerted, so the repeats join the group and only
 * raise its count. An alert whose prompt identity ([alertIdentity]) is new breaks through once per
 * window, so a genuinely different question is not hidden behind the older one. A prompt that is
 * answered or cleared leaves the group through [answered] and [clear].
 */
internal data class AlertDecision(val show: Boolean, val pending: Int)

internal object AlertGrouping {
    /** At most one new alert per pane per this many milliseconds, except one new-identity break-through. */
    const val RATE_LIMIT_MS = 30_000L

    private class Pane {
        var shownAt: Long? = null
        var shownIdentity: String? = null
        var brokeThrough = false
        val waiting = ArrayList<String>()
    }

    private val panes = HashMap<String, Pane>()

    /** Offers one alert for [key] ("server|pane") at [now], and says whether to show it fully. */
    fun offer(key: String, identity: String, now: Long): AlertDecision {
        val p = panes.getOrPut(key) { Pane() }
        p.waiting.add(identity)
        val within = p.shownAt?.let { now - it < RATE_LIMIT_MS } == true
        if (!within) p.brokeThrough = false
        val newIdentity = identity != p.shownIdentity
        val show = !within || (newIdentity && !p.brokeThrough)
        if (show) {
            if (within && newIdentity) p.brokeThrough = true
            p.shownAt = now
            p.shownIdentity = identity
        }
        return AlertDecision(show, p.waiting.size)
    }

    /** How many alerts are in [key]'s current group. */
    fun pending(key: String): Int = panes[key]?.waiting?.size ?: 0

    /** One prompt was answered or dismissed, so it leaves the group. */
    fun answered(key: String, identity: String) {
        panes[key]?.waiting?.remove(identity)
    }

    /** The pane has nothing showing any more (status changed, probe, disconnect). */
    fun clear(key: String) {
        panes.remove(key)
    }
}
