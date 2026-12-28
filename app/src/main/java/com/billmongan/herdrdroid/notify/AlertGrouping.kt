package com.billmongan.herdrdroid.notify

/**
 * 2.2.17: notification grouping and rate limit per pane (the user: many alerts from one pane collapse
 * into one grouped notification, and at most one new alert per pane per [RATE_LIMIT_MS]).
 *
 * The watcher re-announces a question it has already alerted, so a repeat of the prompt already
 * showing is a no-op for the caller ([AlertDecision.duplicate]) and never inflates the group: the
 * waiting set holds each prompt identity once. An alert whose prompt identity ([alertIdentity]) is
 * new breaks through once per window, so a genuinely different question is not hidden behind the
 * older one. A prompt that is answered or cleared leaves the group through [answered] and [clear].
 * [quietUpdate] retargets the shown identity when a neutral alert is replaced by the confirmed
 * prompt (2.2.2), without consuming the rate-limit window.
 *
 * All entry points are synchronized: the watcher coroutines, the Android main thread (the action
 * receiver) and the UI all call in.
 */
internal data class AlertDecision(
    val show: Boolean,
    val pending: Int,
    /** True when [offer] saw the identity already showing: the caller must leave its actionable
     *  notification alone rather than replace it with the grouped card. */
    val duplicate: Boolean = false,
)

internal object AlertGrouping {
    /** At most one new alert per pane per this many milliseconds, except one new-identity break-through. */
    const val RATE_LIMIT_MS = 30_000L

    private class Pane {
        var shownAt: Long? = null
        var shownIdentity: String? = null
        var brokeThrough = false
        val waiting = LinkedHashSet<String>()

        /** Identities answered or dismissed here, so a quiet repeat cannot resurrect them. */
        val answered = LinkedHashSet<String>()
    }

    private val panes = HashMap<String, Pane>()

    /** Offers one alert for [key] ("server|pane") at [now], and says whether to show it fully. */
    @Synchronized
    fun offer(key: String, identity: String, now: Long, actionablePresent: Boolean = true): AlertDecision {
        val p = panes.getOrPut(key) { Pane() }
        p.answered.remove(identity)
        p.waiting.add(identity)
        if (!actionablePresent && p.shownIdentity != null) {
            p.shownIdentity = null
            p.shownAt = null
            p.brokeThrough = false
        }
        // A repeat of the card still showing leaves everything alone, including the rate-limit
        // clock: an answered card that comes back must be able to break through later.
        if (actionablePresent && identity == p.shownIdentity) {
            return AlertDecision(false, p.waiting.size, duplicate = true)
        }
        val within = p.shownAt?.let { now - it < RATE_LIMIT_MS } == true
        if (!within) p.brokeThrough = false
        val newIdentity = identity != p.shownIdentity
        val show = !within || (newIdentity && !p.brokeThrough)
        if (show) {
            if (within && newIdentity) p.brokeThrough = true
            p.shownAt = now
            p.shownIdentity = identity
        }
        return AlertDecision(show, p.waiting.size, duplicate = false)
    }

    /** Records a prompt arrived while the vault was locked: keeps group count without marking it shown. */
    @Synchronized
    fun recordLocked(key: String, identity: String) {
        val p = panes.getOrPut(key) { Pane() }
        p.answered.remove(identity)
        p.waiting.add(identity)
        p.shownIdentity = null
        p.shownAt = null
        p.brokeThrough = false
    }

    /**
     * Retargets [key]'s shown identity to [identity] (a quiet update replaces the alert already
     * showing), swapping the prior shown identity out of the waiting set. The rate-limit window is
     * left untouched, so the replacement does not spend or extend it. Returns false when [identity]
     * was already answered or dismissed so the caller skips reposting it.
     */
    @Synchronized
    fun quietUpdate(key: String, identity: String): Boolean {
        val p = panes.getOrPut(key) { Pane() }
        // Answered or dismissed prompts stay gone: a quiet repeat must not spend the burst's one
        // break-through or re-add a card that is no longer actionable.
        if (identity in p.answered) return false
        val old = p.shownIdentity
        if (old != null && old != identity) {
            p.waiting.remove(old)
            p.waiting.add(identity)
        } else {
            p.waiting.add(identity)
        }
        p.shownIdentity = identity
        return true
    }

    /** How many distinct alerts are in [key]'s current group. */
    @Synchronized
    fun pending(key: String): Int = panes[key]?.waiting?.size ?: 0

    /** One prompt was answered or dismissed, so it leaves the group. */
    @Synchronized
    fun answered(key: String, identity: String) {
        val p = panes[key] ?: return
        p.answered.add(identity)
        p.waiting.remove(identity)
        // The card is gone, so a prompt with this identity (or a still-waiting earlier prompt)
        // returning is a new decision, not a repeat of what is still showing.
        if (p.waiting.isEmpty() || p.shownIdentity == identity) {
            p.shownIdentity = null
            p.shownAt = null
            p.brokeThrough = false
        }
    }

    /** The pane has nothing showing any more (status changed, probe, disconnect). */
    @Synchronized
    fun clear(key: String) {
        panes.remove(key)
    }
}
