package com.billmongan.herdrdroid

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class TickQueue237Test {
    private val empty = TickState((1..5).associate { "$it" to false })
    private fun tap(key: String) = TickEdit(key, key, toggle = true)
    private val submit = TickEdit("submit", "Submit", submit = true)

    @Test fun fiveTapsDuringHalfSecondReadsStayImmediateAndOrdered() = runBlocking {
        var now = 0L
        val gate = CompletableDeferred<Unit>()
        val writes = mutableListOf<String>()
        val queue = TickQueue<String>(empty, { now }) { edit, expected, write ->
            gate.await()
            now += 500
            if (write()) writes += edit.key
            expected
        }
        queue.add(tap("1"))
        val job = launch { queue.drain() }
        yield()
        for (n in 2..5) queue.add(tap("$n"))
        queue.drain()
        assertTrue(queue.wanted.ticks.values.all { it })
        assertEquals(0L, now)
        assertEquals(5, queue.pending.size)
        gate.complete(Unit)
        job.join()
        assertEquals(listOf("1", "2", "3", "4", "5"), writes)
        assertEquals(2500L, now)
        assertEquals(queue.wanted, queue.read)
    }

    @Test fun aTappedCheckboxTwiceBeforeSendingCancelsItsToggle() = runBlocking {
        val writes = mutableListOf<String>()
        val queue = TickQueue<String>(empty, { 0L }) { edit, expected, write ->
            if (write()) writes += edit.key
            expected
        }
        queue.add(tap("1")); queue.add(tap("1"))
        assertTrue(queue.pending.isEmpty())
        queue.add(tap("2")); queue.drain()
        assertEquals(listOf("2"), writes)
        assertNull(queue.failure)
    }

    /** 2.3.24: a second tap on the pending Next or Submit does nothing. It neither cancels nor queues twice. */
    @Test fun aSecondTapOnAQueuedSubmitDoesNothingAndSendsItOnce() = runBlocking {
        var now = 0L
        val gate = CompletableDeferred<Unit>()
        val writes = mutableListOf<String>()
        val queue = TickQueue<String>(empty, { now }) { edit, _, write ->
            gate.await()
            if (write()) writes += edit.key
            empty
        }
        queue.add(submit)
        val job = launch { queue.drain() }
        yield()
        assertTrue(queue.pending.any { it.submit })
        queue.add(submit) // the second tap while the first waits for its read
        assertEquals(1, queue.pending.count { it.submit })
        gate.complete(Unit)
        job.join()
        assertEquals(listOf("submit"), writes)
        assertNull(queue.failure)
    }

    /** 2.3.24: a checkbox tapped while Next waits still goes before it. */
    @Test fun aCheckboxAddedWhileTheSubmitWaitsGoesBeforeIt() {
        val queue = TickQueue<String>(empty, { 0L }) { _, expected, _ -> expected }
        queue.add(submit)
        queue.add(tap("2"))
        assertEquals(listOf("2", "submit"), queue.pending.map { it.key })
    }

    @Test fun lostKeyStopsBeforeSubmitAndRestoresReadState() = runBlocking {
        val writes = mutableListOf<String>()
        val queue = TickQueue<String>(empty, { 0L }) { edit, _, write ->
            if (write()) writes += edit.key
            empty
        }
        queue.add(tap("1")); queue.add(tap("2")); queue.add(submit)
        queue.drain(); queue.drain()
        assertEquals(listOf("1"), writes)
        assertEquals(empty, queue.wanted)
        assertEquals(listOf("1", "2", "submit"), queue.failure?.map { it.key })
    }

    @Test fun replacementAndRestartDiscardPendingKeys() = runBlocking {
        var writes = 0
        fun fresh() = TickQueue<String>(empty, { 0L }) { _, _, _ -> writes++; null }
        val queue = fresh()
        queue.add(tap("1")); queue.add(submit)
        queue.drain()
        assertEquals(1, writes)
        assertEquals(2, queue.failure?.size)
        val restart = fresh()
        restart.drain()
        assertEquals(1, writes)
        assertEquals(empty, restart.wanted)
    }

    @Test fun typedTextMustMatchBeforeSubmit() = runBlocking {
        val queue = TickQueue<String>(empty, { 0L }) { edit, expected, write ->
            assertFalse(edit.submit)
            assertTrue(write())
            expected.copy(text = "other")
        }
        queue.add(TickEdit("text", "type", text = "dill"))
        queue.add(submit)
        queue.drain()
        assertEquals("other", queue.read.text)
        assertEquals(2, queue.failure?.size)
    }

    @Test fun editWhileSubmitIsBeingCheckedGoesFirst() = runBlocking {
        val writes = mutableListOf<String>()
        lateinit var q: TickQueue<String>
        q = TickQueue(empty, { 0L }) { edit, expected, write ->
            if (edit.submit && writes.isEmpty()) q.add(tap("3"))
            if (write()) {
                writes += edit.key
                assertFalse(write())
                expected
            } else null
        }
        q.add(submit)
        q.drain()
        assertEquals(listOf("3", "submit"), writes)
        assertNull(q.failure)
    }

    @Test fun differentQuestionAfterFirstTickCannotReceiveTheSecondOrSubmit() = runBlocking {
        val writes = mutableListOf<String>()
        val q = TickQueue<String>(empty, { 0L }) { edit, expected, write ->
            if (writes.isNotEmpty()) null else {
                if (write()) writes += edit.key
                expected
            }
        }
        q.add(tap("1")); q.add(tap("2")); q.add(submit)
        q.drain()
        assertEquals(listOf("1"), writes)
        assertEquals(listOf("2", "submit"), q.failure?.map { it.key })
        assertEquals(true, q.wanted.ticks["1"])
    }

    @Test fun stoppingDuringReceiptDoesNotReportASentChoiceOrSubmit() = runBlocking {
        for (edit in listOf(submit, TickEdit("1", "One"))) {
            lateinit var q: TickQueue<String>
            q = TickQueue(empty, { 0L }) { _, expected, write ->
                assertTrue(write())
                q.stop()
                expected
            }
            q.add(edit)
            q.drain()
            assertNull(q.failure)
            assertTrue(q.pending.isEmpty())
        }
    }

    @Test fun serverBusyForMoreThanThirtySecondsDoesNotSpendTheTap() = runBlocking {
        var now = 0L
        val q = TickQueue<String>(empty, { now }) { _, expected, write ->
            now += 31_000L
            assertTrue(write())
            expected
        }
        q.add(tap("1"))
        q.drain()
        assertEquals(true, q.read.ticks["1"])
    }
}
