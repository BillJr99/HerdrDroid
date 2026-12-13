package com.billmongan.herdrdroid.board

/** An inventory read can wake discovery, but a failed probe never creates its own polling loop. */
internal class BoardProbeRetry {
    private var connection: Any? = null
    private var failures = 0
    private var nextAt = 0L
    private var finished = false

    fun due(identity: Any, now: Long, manual: Boolean): Boolean {
        if (connection !== identity) {
            connection = identity
            failures = 0
            nextAt = 0L
            finished = false
        }
        return manual || !finished && now >= nextAt
    }

    fun record(identity: Any, now: Long, success: Boolean) {
        if (connection !== identity) return
        finished = success
        if (success) failures = 0
        else {
            nextAt = now + (2_000L shl failures)
            failures = (failures + 1).coerceAtMost(4)
        }
    }

    fun invalidate(identity: Any) {
        if (connection !== identity) return
        failures = 0
        nextAt = 0L
        finished = false
    }
}
