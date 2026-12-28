package com.billmongan.herdrdroid.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * races-ab5ce462f5 @153: one failed work refresh used to escape the poll loop before its delay,
 * so the task view stopped updating for good. The tick now swallows a failure and tries again.
 */
class GuardedPollTick237Test {
    @Test fun aFailedRefreshDoesNotStopTheNextTick() = runBlocking {
        var second = false
        guardedPollTick { throw IllegalStateException("refresh failed") }
        guardedPollTick { second = true }
        assertTrue("the poll died on the first failure", second)
    }

    @Test fun cancellationStillPropagates() = runBlocking {
        val thrown = try {
            guardedPollTick { throw CancellationException("stopped") }
            null
        } catch (c: CancellationException) {
            c
        }
        assertTrue("cancellation was swallowed", thrown != null)
    }
}
