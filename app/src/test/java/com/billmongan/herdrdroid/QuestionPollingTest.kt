package com.billmongan.herdrdroid

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class QuestionPollingTest {
    @Test fun onlyTheForegroundSpeedsUp() {
        assertEquals(15_000L, questionInterval(false, true))
        assertEquals(5_000L, questionInterval(true, false))
        assertEquals(2_000L, questionInterval(true, true))
    }

    @Test fun reconnectWakesTheReaderEvenWhenTheIntervalDoesNotChange() = runTest {
        val wake = mutableStateOf(0L)
        val reads = mutableListOf<Long>()
        val poll = pollQuestions({ 15_000L }, { throw it }, { wake.value }) { reads += testScheduler.currentTime }
        try {
            runCurrent()
            wake.value++
            Snapshot.sendApplyNotifications()
            runCurrent()
            assertEquals(listOf(0L, 0L), reads)
        } finally {
            poll.cancelAndJoin()
        }
    }

    @Test fun aSlowReaderCannotBlockTheOtherAndOpeningWakesItBeforeTheNextTick() = runBlocking {
        val interval = mutableStateOf(60_000L)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val slow = pollQuestions({ interval.value }, { throw it }) {
            started.complete(Unit)
            release.await()
        }
        val fast = pollQuestions({ interval.value }, { throw it }) {
            if (!first.complete(Unit)) second.complete(Unit)
        }
        try {
            withTimeout(3_000) {
                started.await()
                first.await()
                interval.value = 30_000L
                Snapshot.sendApplyNotifications()
                second.await()
                assertFalse(release.isCompleted)
            }
        } finally {
            slow.cancelAndJoin()
            fast.cancelAndJoin()
        }
    }
}
