package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * races-36d7d7ef38: a remote call wrapped in runCatching must not swallow a cancellation. The two
 * call sites that used getOrDefault (the pane previews read and agentVersions) now go through
 * cancelPropagating, so this pins the behavior they rely on.
 */
class HerdrCancelPropagating237Test {
    @Test fun cancellationIsNotTurnedIntoTheDefault() = runBlocking {
        val cancellation = CancellationException("stopped")
        val thrown = try {
            cancelPropagating<String>({ throw cancellation }, { "default" })
            null
        } catch (c: CancellationException) {
            c
        }
        assertSame(cancellation, thrown)
    }

    @Test fun anyOtherFailureStillTakesTheDefault() = runBlocking {
        assertEquals("default", cancelPropagating<String>({ throw IllegalStateException("read failed") }, { "default" }))
    }

    @Test fun anAssertionErrorStillTakesTheDefault() = runBlocking {
        assertEquals("default", cancelPropagating<String>({ throw AssertionError("fixture") }, { "default" }))
    }
}
