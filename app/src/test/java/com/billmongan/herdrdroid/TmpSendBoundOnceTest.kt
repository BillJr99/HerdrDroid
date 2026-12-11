package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.LongText
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Focused seam tests for [runTmpSendBoundOnce]: single authoritative callback outcome,
 * real write/upload job join, caller cancellation propagation + child cancellation,
 * pending-row cleanup, and occupant/connection pre-flight refusal.
 */
class TmpSendBoundOnceTest {
    private fun pane(terminalId: String = "t1") =
        Pane("w2:p102", "w2:t102", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi-tmp2", terminalId = terminalId)

    @Test fun singleSuccessJoinsCompletionAndEmitsDeliveredOnce() = runBlocking {
        val conn = Any()
        val target = pane()
        val gate = CompletableDeferred<Unit>()
        var deliveredCount = 0
        val dropped = mutableListOf<String?>()
        var uncertainCount = 0
        val clearedPending = mutableListOf<Long>()
        var childFinished = false

        val bound = AppViewModel.BoundSend(
            occupant = target,
            text = "hello",
            restoreDraft = true, // adapter must force restoreDraft = false
            connection = conn,
            onDropped = { dropped += it },
            onUncertain = { uncertainCount += 1 },
        )

        val caller = launch {
            runTmpSendBoundOnce(
                pane = target,
                text = "hello",
                bound = bound,
                delivered = { deliveredCount += 1 },
                currentConnection = { conn },
                unconfirmedRefusal = { null },
                dropPending = { clearedPending += it },
                launchSingle = { _, b, del, onPid, _ ->
                    assertFalse("adapter must force restoreDraft = false", b.restoreDraft)
                    onPid(42L)
                    launch {
                        gate.await()
                        del()
                        del() // second call must be ignored
                        b.onDropped?.invoke("late drop ignored")
                        b.onUncertain?.invoke()
                        childFinished = true
                    }
                },
                launchAttachment = { _, _, _, _, _, _ -> error("unexpected attachment") },
            )
        }
        assertFalse(caller.isCompleted)
        gate.complete(Unit)
        caller.join()

        assertTrue(childFinished)
        assertEquals(1, deliveredCount)
        assertTrue(dropped.isEmpty())
        assertEquals(0, uncertainCount)
        assertTrue(clearedPending.isEmpty())
    }

    @Test fun occupantOrPinnedConnectionMismatchOrUnconfirmedRefusesWithoutLaunching() = runBlocking {
        val conn = Any()
        val target = pane("t1")
        val cases = listOf(
            Triple(pane("t2"), conn, null),
            Triple(target, Any(), null),
            Triple(target, conn, "Hermes unconfirmed"),
        )
        for ((livePane, liveConn, refusal) in cases) {
            var launched = 0
            val dropped = mutableListOf<String?>()
            var delivered = 0
            val bound = AppViewModel.BoundSend(
                occupant = target,
                text = "hello",
                restoreDraft = false,
                connection = conn,
                onDropped = { dropped += it },
            )
            runTmpSendBoundOnce(
                pane = livePane,
                text = "hello",
                bound = bound,
                delivered = { delivered += 1 },
                currentConnection = { liveConn },
                unconfirmedRefusal = { refusal },
                dropPending = {},
                launchSingle = { _, _, _, _, _ -> launched += 1; null },
                launchAttachment = { _, _, _, _, _, _ -> launched += 1; null },
            )
            assertEquals(0, launched)
            assertEquals(0, delivered)
            assertEquals(1, dropped.size)
        }
    }

    @Test fun refusalOrEphemeralDropClearsPendingRowAndEmitsSingleDrop() = runBlocking {
        val conn = Any()
        val target = pane()
        for (mode in listOf("fail", "drop")) {
            val dropped = mutableListOf<String?>()
            var uncertain = 0
            var delivered = 0
            val cleared = mutableListOf<Long>()
            val bound = AppViewModel.BoundSend(
                occupant = target,
                text = "hello",
                restoreDraft = false,
                connection = conn,
                onDropped = { dropped += it },
                onUncertain = { uncertain += 1 },
            )
            runTmpSendBoundOnce(
                pane = target,
                text = "hello",
                bound = bound,
                delivered = { delivered += 1 },
                currentConnection = { conn },
                unconfirmedRefusal = { null },
                dropPending = { cleared += it },
                launchSingle = { fail, _, _, onPid, onDrop ->
                    onPid(77L)
                    launch {
                        if (mode == "fail") fail("screen unreadable", false) else onDrop()
                        onDrop() // duplicate must not fire twice
                    }
                },
                launchAttachment = { _, _, _, _, _, _ -> error("unexpected attachment") },
            )
            assertEquals(1, dropped.size)
            assertEquals(0, uncertain)
            assertEquals(0, delivered)
            assertEquals(listOf(77L), cleared)
        }
    }

    @Test fun uncertainFailureClearsPendingRowAndEmitsSingleUncertain() = runBlocking {
        val conn = Any()
        val target = pane()
        var uncertain = 0
        val dropped = mutableListOf<String?>()
        var delivered = 0
        val cleared = mutableListOf<Long>()
        val bound = AppViewModel.BoundSend(
            occupant = target,
            text = "hello",
            restoreDraft = false,
            connection = conn,
            onDropped = { dropped += it },
            onUncertain = { uncertain += 1 },
        )
        runTmpSendBoundOnce(
            pane = target,
            text = "hello",
            bound = bound,
            delivered = { delivered += 1 },
            currentConnection = { conn },
            unconfirmedRefusal = { null },
            dropPending = { cleared += it },
            launchSingle = { fail, b, _, onPid, _ ->
                onPid(88L)
                launch {
                    b.onUncertain?.invoke()
                    fail("late fail ignored", true)
                }
            },
            launchAttachment = { _, _, _, _, _, _ -> error("unexpected attachment") },
        )
        assertEquals(1, uncertain)
        assertTrue(dropped.isEmpty())
        assertEquals(0, delivered)
        assertEquals(listOf(88L), cleared)
    }

    @Test fun callerCancellationCancelsChildClearsPendingAndPropagates() = runBlocking {
        val conn = Any()
        val target = pane()
        val started = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        val cleared = mutableListOf<Long>()
        var childJob: Job? = null
        var caughtCancel = false
        var callbacks = 0
        val bound = AppViewModel.BoundSend(
            occupant = target,
            text = "hello",
            restoreDraft = false,
            connection = conn,
            onDropped = { callbacks += 1 },
            onUncertain = { callbacks += 1 },
        )
        val caller = launch {
            try {
                runTmpSendBoundOnce(
                    pane = target,
                    text = "hello",
                    bound = bound,
                    delivered = { callbacks += 1 },
                    currentConnection = { conn },
                    unconfirmedRefusal = { null },
                    dropPending = { cleared += it },
                    launchSingle = { _, _, _, onPid, _ ->
                        onPid(99L)
                        launch {
                            started.complete(Unit)
                            never.await()
                        }.also { childJob = it }
                    },
                    launchAttachment = { _, _, _, _, _, _ -> error("unexpected attachment") },
                )
            } catch (_: CancellationException) {
                caughtCancel = true
            }
        }
        started.await()
        caller.cancel()
        caller.join()

        assertTrue("CancellationException must propagate", caughtCancel)
        assertTrue("child job must be cancelled on caller cancel", checkNotNull(childJob).isCancelled)
        assertEquals(listOf(99L), cleared)
        assertEquals(0, callbacks)
    }

    @Test fun callerCancellationAfterDeliveredPreservesAckAndDoesNotClearPending() = runBlocking {
        val conn = Any()
        val target = pane()
        val acked = CompletableDeferred<Unit>()
        val holdAfterAck = CompletableDeferred<Unit>()
        val cleared = mutableListOf<Long>()
        var childJob: Job? = null
        var caughtCancel = false
        var deliveredCount = 0
        val dropped = mutableListOf<String?>()
        var uncertainCount = 0
        val bound = AppViewModel.BoundSend(
            occupant = target,
            text = "hello",
            restoreDraft = false,
            connection = conn,
            onDropped = { dropped += it },
            onUncertain = { uncertainCount += 1 },
        )
        val caller = launch {
            try {
                runTmpSendBoundOnce(
                    pane = target,
                    text = "hello",
                    bound = bound,
                    delivered = { deliveredCount += 1 },
                    currentConnection = { conn },
                    unconfirmedRefusal = { null },
                    dropPending = { cleared += it },
                    launchSingle = { _, b, del, onPid, _ ->
                        onPid(100L)
                        launch {
                            del()
                            acked.complete(Unit)
                            try {
                                holdAfterAck.await()
                            } finally {
                                // Late callbacks after ack/cancel must neither clear pending nor emit.
                                b.onDropped?.invoke("late drop after ack")
                                b.onUncertain?.invoke()
                            }
                        }.also { childJob = it }
                    },
                    launchAttachment = { _, _, _, _, _, _ -> error("unexpected attachment") },
                )
            } catch (_: CancellationException) {
                caughtCancel = true
            }
        }
        acked.await()
        caller.cancel()
        caller.join()

        assertTrue("CancellationException must propagate", caughtCancel)
        assertTrue("child job must be cancelled on caller cancel", checkNotNull(childJob).isCancelled)
        assertEquals(1, deliveredCount)
        assertTrue("ack must preserve pending state on post-ack cancel", cleared.isEmpty())
        assertTrue(dropped.isEmpty())
        assertEquals(0, uncertainCount)
    }

    @Test fun attachmentPathJoinsOuterUploadAndInnerChildJob() = runBlocking {
        val longText = "a".repeat(LongText.SINGLE_MAX_BYTES + 1024)
        assertTrue(LongText.plan(longText) is LongText.Plan.Attachment)
        val conn = Any()
        val target = pane()
        val innerGate = CompletableDeferred<Unit>()
        var delivered = 0
        var innerCompleted = false
        val bound = AppViewModel.BoundSend(
            occupant = target,
            text = longText,
            restoreDraft = false,
            connection = conn,
        )
        val caller = launch {
            runTmpSendBoundOnce(
                pane = target,
                text = longText,
                bound = bound,
                delivered = { delivered += 1 },
                currentConnection = { conn },
                unconfirmedRefusal = { null },
                dropPending = {},
                launchSingle = { _, _, _, _, _ -> error("unexpected single") },
                launchAttachment = { _, _, del, onPid, _, onChild ->
                    launch {
                        onPid(101L)
                        val inner = launch {
                            innerGate.await()
                            del()
                            innerCompleted = true
                        }
                        onChild(inner)
                    }
                },
            )
        }
        innerGate.complete(Unit)
        caller.join()
        assertTrue(innerCompleted)
        assertEquals(1, delivered)
    }
}
