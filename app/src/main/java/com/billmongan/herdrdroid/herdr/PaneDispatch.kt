package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.sync.Mutex

/** Serializes one pane's app-initiated input, including its preflight reads. */
internal class PaneDispatch {
    private class Lane(val mutex: Mutex = Mutex(), var users: Int = 0, @Volatile var wanted: Boolean = false)
    private val lanes = mutableMapOf<Pair<String, String>, Lane>()

    private fun retain(key: Pair<String, String>) = synchronized(lanes) {
        lanes.getOrPut(key) { Lane() }.also { it.users++ }
    }

    private fun release(key: Pair<String, String>, lane: Lane) = synchronized(lanes) {
        if (--lane.users == 0) lanes.remove(key)
    }

    private fun unlock(key: Pair<String, String>, lane: Lane) {
        lane.wanted = false
        lane.mutex.unlock()
        release(key, lane)
    }

    /** Someone asked for this pane while it was held: a holder that is only waiting should let go. */
    fun wanted(key: Pair<String, String>): Boolean = synchronized(lanes) { lanes[key]?.wanted == true }

    fun tryAcquire(key: Pair<String, String>): (() -> Unit)? {
        val lane = retain(key)
        if (!lane.mutex.tryLock()) {
            lane.wanted = true
            release(key, lane)
            return null
        }
        return { unlock(key, lane) }
    }

    suspend fun acquire(key: Pair<String, String>): () -> Unit {
        val lane = retain(key)
        try {
            if (!lane.mutex.tryLock()) {
                lane.wanted = true
                lane.mutex.lock()
            }
        } catch (failure: Throwable) {
            release(key, lane)
            throw failure
        }
        return { unlock(key, lane) }
    }

    /** A timeout can discard the result after the mutex has already been granted. */
    suspend fun acquireWithin(key: Pair<String, String>, ms: Long): (() -> Unit)? {
        var pending: (() -> Unit)? = null
        try {
            kotlinx.coroutines.withTimeoutOrNull(ms) {
                pending = acquire(key)
                true
            } ?: return null
            return pending.also { pending = null }
        } finally {
            pending?.invoke()
        }
    }

    suspend fun <T> run(key: Pair<String, String>, block: suspend () -> T): T {
        val unlock = acquire(key)
        try {
            return block()
        } finally {
            unlock()
        }
    }
}
