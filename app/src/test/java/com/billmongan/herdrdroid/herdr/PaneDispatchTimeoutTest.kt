package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PaneDispatchTimeoutTest {
    @Test fun timeoutAfterGrantReturnsLane() = checkHandoff(cancel = false)
    @Test fun cancellationAfterGrantReturnsLane() = checkHandoff(cancel = true)

    private fun checkHandoff(cancel: Boolean) = runBlocking {
        val dispatch = PaneDispatch()
        val key = "server" to "pane"
        val release = dispatch.acquire(key)
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { dispatch.acquireWithin(key, if (cancel) 10_000L else 500L) }
        // Hold the timeout scope open after acquire returns, so the timeout wins the handoff.
        val child = Job(waiter.children.single())
        release()
        yield()
        assertFalse(waiter.isCompleted)
        assertNull(dispatch.tryAcquire(key))
        if (cancel) waiter.cancelAndJoin() else assertNull(waiter.await())
        assertTrue(child.isCancelled)
        checkNotNull(dispatch.tryAcquire(key)) { "timed out holder kept the lane" }.invoke()
    }
}
