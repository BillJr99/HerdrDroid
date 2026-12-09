package com.billmongan.herdrdroid.herdr

/**
 * S5 preparatory slice (pane-features-PLAN 3.4, decision 5): the pure eligibility model for the
 * "finished, close it?" offer on an app-opened temporary pane. It is a state value with one
 * transition, fed by status samples and a clock; it wires nothing (no watcher, notification, send
 * or UI in this slice).
 *
 * Eligibility, exactly as planned: the pane has been seen WORKING at least once, or 20 s have
 * passed since watching started (so a pane that never reports working still qualifies), and it
 * has then sat DONE or IDLE continuously for 10 s. Anything else is ineligible: unverified
 * samples (NEEDS_YOU, UNKNOWN, a null status, or a vanished pane), a sample older than the
 * previous sighting (a stale or out-of-order read), and a working sample after eligibility was
 * reached (busy again, so the dwell restarts). Once eligible the verdict sticks until [dismiss]
 * or a fresh [start]; a duplicate sample never re-emits.
 */
internal class TmpOfferWatcher internal constructor(
    internal val startedAtMs: Long,
) {
    /** How long a pane may be watched without ever showing WORKING before age alone qualifies it. */
    internal companion object {
        const val NEVER_WORKING_MS: Long = 20_000
        const val DONE_DWELL_MS: Long = 10_000
    }

    private var seenWorking = false
    private var doneSinceMs: Long? = null
    private var lastSeenMs: Long? = null
    private var offered = false
    private var dismissed = false

    /**
     * One status sample at [nowMs] (monotonic). [status] is the shown status of the watched pane,
     * or null when it is unverified or vanished; null never qualifies and never resets the dwell
     * clock backwards. Returns true exactly once, on the sample that first makes the pane eligible.
     */
    fun observe(status: Status?, nowMs: Long): Boolean {
        if (dismissed || offered) return false
        val last = lastSeenMs
        if (last != null && nowMs < last) return false // stale or out-of-order: never act on it
        lastSeenMs = nowMs
        if (status == Status.WORKING) {
            seenWorking = true
            doneSinceMs = null
            return false
        }
        if (status != Status.DONE && status != Status.IDLE) return false
        val since = doneSinceMs ?: nowMs.also { doneSinceMs = it }
        val aged = nowMs - startedAtMs >= NEVER_WORKING_MS
        if ((seenWorking || aged) && nowMs - since >= DONE_DWELL_MS) {
            offered = true
            return true
        }
        return false
    }

    /** Keep never offers again for this pane, permanently, however it finishes later. */
    fun dismiss() {
        dismissed = true
    }

    /** Whether the offer has already fired (or was dismissed): a duplicate sample re-emits nothing. */
    fun get(): Boolean = offered
}
