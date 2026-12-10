package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneSnapshot
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TmpOfferCard
import com.billmongan.herdrdroid.herdr.TmpOfferPhase
import com.billmongan.herdrdroid.herdr.TmpOfferRegistry
import com.billmongan.herdrdroid.herdr.TmpOpenState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Focused typed-fake tests for [TmpSendFlow] using the real [com.billmongan.herdrdroid.herdr.tmpReadyTarget],
 * [AppViewModel.BoundSend], and [TmpOfferRegistry]. No Android/ViewModel/SSH I/O.
 */
class TmpSendFlowTest {
    private data class RecordedSend(
        val target: Pane,
        val text: String,
        val bound: AppViewModel.BoundSend,
    )

    private class FakeDeps(
        var activeServerId: String? = "srv-1",
        var conn: Any? = Any(),
        var draftText: String = "please run the audit",
        val registry: TmpOfferRegistry = TmpOfferRegistry(store = null),
    ) : TmpSendFlow.Deps {
        var wallMs: Long = 1_700_000_000_000L
        var monoMs: Long = 10_000L
        val openCalls = mutableListOf<Pair<TmpSendRequest, Any>>()
        val readCalls = mutableListOf<Pair<String, Any>>()
        val sendCalls = mutableListOf<RecordedSend>()
        val clearCalls = mutableListOf<String>()
        var registerCalls = 0

        var onOpen: suspend (TmpSendRequest, Any) -> TmpOpenState = { _, _ ->
            TmpOpenState.Ready(label = "pi-tmp2", tab = "w2:t102", pane = "w2:p102")
        }
        var onRead: suspend (String, Any) -> TmpPinnedSnapshot? = { sid, c ->
            TmpPinnedSnapshot(
                serverId = sid,
                connection = c,
                snapshot = PaneSnapshot(listOf(originPane(), targetPane()), complete = true),
                fresh = true,
            )
        }
        var onSend: suspend (Pane, String, AppViewModel.BoundSend, () -> Unit) -> Unit = { _, _, _, delivered ->
            delivered()
        }

        override fun currentServerId(): String? = activeServerId
        override fun currentConnection(serverId: String): Any? = if (serverId == "srv-1") conn else null
        override suspend fun openOnce(req: TmpSendRequest, connection: Any): TmpOpenState {
            openCalls += req to connection
            return onOpen(req, connection)
        }
        override suspend fun readFreshPanes(serverId: String, connection: Any): TmpPinnedSnapshot? {
            readCalls += serverId to connection
            return onRead(serverId, connection)
        }
        override suspend fun sendGuarded(
            target: Pane,
            text: String,
            bound: AppViewModel.BoundSend,
            delivered: () -> Unit,
        ) {
            sendCalls += RecordedSend(target, text, bound)
            onSend(target, text, bound, delivered)
        }
        override fun readOriginDraft(originPaneId: String): String = draftText
        override fun clearOriginDraft(originPaneId: String) {
            clearCalls += originPaneId
            draftText = ""
        }
        override fun registerOffer(
            serverId: String,
            tabId: String,
            label: String,
            paneId: String,
            originPaneId: String,
            sentAtWallMs: Long,
            nowMonoMs: Long,
        ): TmpOfferCard? {
            registerCalls += 1
            return registry.register(serverId, tabId, label, paneId, originPaneId, sentAtWallMs, nowMonoMs)
        }
        override fun nowWallMs(): Long = wallMs
        override fun nowMonoMs(): Long = monoMs
    }

    private companion object {
        fun originPane() = Pane("p1", "w2:t2", "w2", "claude", Status.IDLE, "", "/fixture", tabLabel = "claude", terminalId = "t-origin")
        fun targetPane(
            id: String = "w2:p102",
            tabId: String = "w2:t102",
            agent: String? = "pi",
            terminalId: String = "t-new",
        ) = Pane(id, tabId, "w2", agent, Status.IDLE, "", "/fixture", tabLabel = "pi-tmp2", terminalId = terminalId)

        fun req(text: String = "please run the audit") = TmpSendRequest(
            serverId = "srv-1",
            originPaneId = "p1",
            text = text,
            agent = "pi",
            model = "llmproxy/flagship__free",
            owner = "bill",
            card = "hd2217-new-pane",
        )
    }

    @Test fun happyPathOpensOnceVerifiesReadySendsBoundClearsSameDraftAndRegistersOnce() = runBlocking {
        val deps = FakeDeps()
        val pinnedConn = checkNotNull(deps.conn)
        val flow = TmpSendFlow(deps)

        val outcome = flow.send(req())

        assertTrue("expected Sent, got $outcome", outcome is TmpSendOutcome.Sent)
        val sent = outcome as TmpSendOutcome.Sent
        assertEquals(1, deps.openCalls.size)
        assertSame(pinnedConn, deps.openCalls[0].second)
        assertEquals(1, deps.readCalls.size)
        assertSame(pinnedConn, deps.readCalls[0].second)
        assertEquals(1, deps.sendCalls.size)
        val call = deps.sendCalls[0]
        assertEquals("w2:p102", call.target.id)
        assertEquals("please run the audit", call.text)
        assertEquals("w2:p102", call.bound.occupant.id)
        assertFalse("restoreDraft must stay false", call.bound.restoreDraft)
        assertSame(pinnedConn, call.bound.connection)
        assertTrue(sent.originDraftCleared)
        assertEquals(listOf("p1"), deps.clearCalls)
        assertEquals("", deps.draftText)
        assertEquals(1, deps.registerCalls)
        val cards = deps.registry.cardsFor("srv-1", "p1")
        assertEquals(1, cards.size)
        assertEquals("w2:t102", cards[0].tabId)
        assertEquals("w2:p102", cards[0].paneId)
        assertEquals("pi-tmp2", cards[0].label)
        assertEquals("p1", cards[0].originPaneId)
        assertEquals(TmpOfferPhase.TRACKING, cards[0].phase)
        assertNotNull(sent.card)
    }

    @Test fun foundAndOtherNonReadyStatesRefuseWithoutReadSendClearOrRegistration() = runBlocking {
        val nonReady = listOf(
            TmpOpenState.Found(label = "pi-tmp2", tab = "w2:t102"),
            TmpOpenState.Unknown,
            TmpOpenState.Starting(label = "pi-tmp2", tab = "w2:t102", pane = "w2:p102"),
            TmpOpenState.AgentFailed(label = "pi-tmp2", tab = "w2:t102", pane = "w2:p102"),
            TmpOpenState.Refused(phase = "open", why = "busy"),
            TmpOpenState.Unsupported,
        )
        for (state in nonReady) {
            val deps = FakeDeps()
            deps.onOpen = { _, _ -> state }
            val outcome = TmpSendFlow(deps).send(req())
            assertEquals("state $state must return NotReady", TmpSendOutcome.NotReady(state), outcome)
            assertEquals(1, deps.openCalls.size)
            assertTrue("no pane read for $state", deps.readCalls.isEmpty())
            assertTrue("no send write for $state", deps.sendCalls.isEmpty())
            assertTrue("draft must stay untouched for $state", deps.clearCalls.isEmpty())
            assertEquals("please run the audit", deps.draftText)
            assertEquals(0, deps.registerCalls)
            assertTrue(deps.registry.cardsFor("srv-1", "p1").isEmpty())
        }
    }

    @Test fun staleOrInvalidReadyTargetRefusesWithoutSendClearOrRegistration() = runBlocking {
        val cases: List<Pair<String, (FakeDeps) -> Unit>> = listOf(
            "stale snapshot (fresh=false)" to { d ->
                d.onRead = { sid, c ->
                    TmpPinnedSnapshot(sid, c, PaneSnapshot(listOf(originPane(), targetPane()), true), fresh = false)
                }
            },
            "incomplete snapshot" to { d ->
                d.onRead = { sid, c ->
                    TmpPinnedSnapshot(sid, c, PaneSnapshot(listOf(originPane(), targetPane()), false), fresh = true)
                }
            },
            "wrong tab for pane id" to { d ->
                d.onRead = { sid, c ->
                    TmpPinnedSnapshot(sid, c, PaneSnapshot(listOf(originPane(), targetPane(tabId = "w2:t999")), true), fresh = true)
                }
            },
            "plain shell (null agent)" to { d ->
                d.onRead = { sid, c ->
                    TmpPinnedSnapshot(sid, c, PaneSnapshot(listOf(originPane(), targetPane(agent = null)), true), fresh = true)
                }
            },
            "mismatched snapshot connection" to { d ->
                d.onRead = { sid, _ ->
                    TmpPinnedSnapshot(sid, Any(), PaneSnapshot(listOf(originPane(), targetPane()), true), fresh = true)
                }
            },
            "missing pane in snapshot" to { d ->
                d.onRead = { sid, c ->
                    TmpPinnedSnapshot(sid, c, PaneSnapshot(listOf(originPane()), true), fresh = true)
                }
            },
        )
        for ((name, configure) in cases) {
            val deps = FakeDeps()
            configure(deps)
            val outcome = TmpSendFlow(deps).send(req())
            assertTrue("$name must refuse as StaleTarget, got $outcome", outcome is TmpSendOutcome.StaleTarget)
            assertEquals(1, deps.openCalls.size)
            assertTrue("$name must send nothing", deps.sendCalls.isEmpty())
            assertTrue("$name must preserve draft", deps.clearCalls.isEmpty())
            assertEquals("please run the audit", deps.draftText)
            assertEquals(0, deps.registerCalls)
            assertTrue(deps.registry.cardsFor("srv-1", "p1").isEmpty())
        }
    }

    @Test fun staleOriginOrReplacedConnectionBeforeSendPreservesDraftAndNeverSends() = runBlocking {
        val deps = FakeDeps()
        deps.onOpen = { _, _ ->
            deps.conn = Any() // SSH reconnected while open was in flight
            TmpOpenState.Ready(label = "pi-tmp2", tab = "w2:t102", pane = "w2:p102")
        }
        val outcome = TmpSendFlow(deps).send(req())
        assertTrue("expected StaleOrigin, got $outcome", outcome is TmpSendOutcome.StaleOrigin)
        assertEquals(1, deps.openCalls.size)
        assertTrue(deps.readCalls.isEmpty())
        assertTrue(deps.sendCalls.isEmpty())
        assertEquals("please run the audit", deps.draftText)
        assertEquals(0, deps.registerCalls)
        assertTrue(deps.registry.cardsFor("srv-1", "p1").isEmpty())
    }

    /**
     * Post-read pin regression: the connection swaps WHILE the fresh inventory read is in
     * flight, but the read itself returns a valid complete snapshot bound to the ORIGINAL
     * pinned connection. The post-read re-check must still refuse as StaleOrigin: one open,
     * one read on the original connection, no send, draft unchanged, no clear, no register.
     */
    @Test fun connectionSwappedDuringReadRefusesStaleOriginWithoutSend() = runBlocking {
        val deps = FakeDeps()
        val original = deps.conn
        deps.onRead = { sid, c ->
            deps.conn = Any() // reconnect lands while the pinned read is in flight
            TmpPinnedSnapshot(
                serverId = sid,
                connection = c,
                snapshot = PaneSnapshot(listOf(originPane(), targetPane()), complete = true),
                fresh = true,
            )
        }
        val outcome = TmpSendFlow(deps).send(req())
        assertTrue("expected StaleOrigin, got $outcome", outcome is TmpSendOutcome.StaleOrigin)
        assertEquals(1, deps.openCalls.size)
        assertSame(original, deps.openCalls.single().second)
        assertEquals(1, deps.readCalls.size)
        assertSame(original, deps.readCalls.single().second)
        assertTrue("no send may go out on a replaced connection", deps.sendCalls.isEmpty())
        assertEquals("please run the audit", deps.draftText)
        assertTrue(deps.clearCalls.isEmpty())
        assertEquals(0, deps.registerCalls)
        assertTrue(deps.registry.cardsFor("srv-1", "p1").isEmpty())
    }

    @Test fun replacedOriginDraftIsPreservedWhileAcknowledgedSendStillRegistersOffer() = runBlocking {
        val deps = FakeDeps()
        deps.onSend = { _, _, _, delivered ->
            deps.draftText = "user typed something newer"
            delivered()
        }
        val outcome = TmpSendFlow(deps).send(req())
        assertTrue(outcome is TmpSendOutcome.Sent)
        val sent = outcome as TmpSendOutcome.Sent
        assertFalse("replaced origin draft must not be cleared", sent.originDraftCleared)
        assertTrue(deps.clearCalls.isEmpty())
        assertEquals("user typed something newer", deps.draftText)
        assertEquals(1, deps.sendCalls.size)
        assertEquals(1, deps.registerCalls)
        assertEquals(1, deps.registry.cardsFor("srv-1", "p1").size)
    }

    @Test fun occupantDroppedDuringSendPreservesDraftAndNeverRegisters() = runBlocking {
        val deps = FakeDeps()
        deps.onSend = { _, _, bound, _ ->
            bound.onDropped?.invoke("occupant changed")
        }
        val outcome = TmpSendFlow(deps).send(req())
        assertTrue(outcome is TmpSendOutcome.StaleTarget)
        assertEquals("occupant changed", (outcome as TmpSendOutcome.StaleTarget).why)
        assertEquals(1, deps.openCalls.size)
        assertEquals(1, deps.sendCalls.size)
        assertTrue(deps.clearCalls.isEmpty())
        assertEquals("please run the audit", deps.draftText)
        assertEquals(0, deps.registerCalls)
        assertTrue(deps.registry.cardsFor("srv-1", "p1").isEmpty())
    }

    @Test fun uncertainDeliveryOrThrowPreservesDraftAndNeverRegistersOrReplays() = runBlocking {
        for (mode in listOf("onUncertain", "throw", "silent")) {
            val deps = FakeDeps()
            deps.onSend = { _, _, bound, _ ->
                when (mode) {
                    "onUncertain" -> bound.onUncertain?.invoke()
                    "throw" -> throw IllegalStateException("link dropped mid-write")
                    "silent" -> Unit
                }
            }
            val outcome = TmpSendFlow(deps).send(req())
            assertTrue("$mode must return Uncertain, got $outcome", outcome is TmpSendOutcome.Uncertain)
            assertEquals("no replay open for $mode", 1, deps.openCalls.size)
            assertEquals("no replay send for $mode", 1, deps.sendCalls.size)
            assertTrue("draft preserved for $mode", deps.clearCalls.isEmpty())
            assertEquals("please run the audit", deps.draftText)
            assertEquals(0, deps.registerCalls)
            assertTrue(deps.registry.cardsFor("srv-1", "p1").isEmpty())
        }
    }

    @Test fun doubleDeliveredCallbackIsIdempotent() = runBlocking {
        val deps = FakeDeps()
        deps.onSend = { _, _, _, delivered ->
            delivered()
            delivered()
        }
        val outcome = TmpSendFlow(deps).send(req())
        assertTrue(outcome is TmpSendOutcome.Sent)
        assertEquals(1, deps.clearCalls.size)
        assertEquals(1, deps.registerCalls)
        assertEquals(1, deps.registry.cardsFor("srv-1", "p1").size)
    }

    @Test fun concurrentAttemptWhileInFlightReturnsBusyWithoutSecondOpen() = runBlocking {
        val deps = FakeDeps()
        val openStarted = CompletableDeferred<Unit>()
        val releaseOpen = CompletableDeferred<Unit>()
        deps.onOpen = { _, _ ->
            openStarted.complete(Unit)
            releaseOpen.await()
            TmpOpenState.Ready(label = "pi-tmp2", tab = "w2:t102", pane = "w2:p102")
        }
        val flow = TmpSendFlow(deps)
        val first = async { flow.send(req()) }
        openStarted.await()

        val second = flow.send(req())
        assertEquals(TmpSendOutcome.Busy, second)
        assertEquals(1, deps.openCalls.size)

        releaseOpen.complete(Unit)
        assertTrue(first.await() is TmpSendOutcome.Sent)
        assertEquals(1, deps.openCalls.size)
        assertEquals(1, deps.sendCalls.size)
        assertEquals(1, deps.registerCalls)
    }

    @Test fun deliveredThenExceptionReturnsSentWithPreservedRegistrationAndClear() = runBlocking {
        val deps = FakeDeps()
        deps.onSend = { _, _, _, delivered ->
            delivered()
            throw IllegalStateException("post-ack follow-up failed")
        }
        val outcome = TmpSendFlow(deps).send(req())
        assertTrue("expected Sent, got $outcome", outcome is TmpSendOutcome.Sent)
        val sent = outcome as TmpSendOutcome.Sent
        assertTrue(sent.originDraftCleared)
        assertEquals(listOf("p1"), deps.clearCalls)
        assertEquals("", deps.draftText)
        assertEquals(1, deps.openCalls.size)
        assertEquals(1, deps.sendCalls.size)
        assertEquals(1, deps.registerCalls)
        assertEquals(1, deps.registry.cardsFor("srv-1", "p1").size)
    }

    @Test fun droppedThenExceptionReturnsStaleTargetPreservingDraftWithoutRegistration() = runBlocking {
        val deps = FakeDeps()
        deps.onSend = { _, _, bound, _ ->
            bound.onDropped?.invoke("occupant changed")
            throw IllegalStateException("joined write rethrown after drop")
        }
        val outcome = TmpSendFlow(deps).send(req())
        assertTrue("expected StaleTarget, got $outcome", outcome is TmpSendOutcome.StaleTarget)
        assertEquals("occupant changed", (outcome as TmpSendOutcome.StaleTarget).why)
        assertEquals(1, deps.openCalls.size)
        assertEquals(1, deps.sendCalls.size)
        assertTrue(deps.clearCalls.isEmpty())
        assertEquals("please run the audit", deps.draftText)
        assertEquals(0, deps.registerCalls)
        assertTrue(deps.registry.cardsFor("srv-1", "p1").isEmpty())
    }

    @Test fun cancellationPropagatesAndReleasesInFlightLock() = runBlocking {
        val deps = FakeDeps()
        var failWithCancel = true
        deps.onSend = { _, _, _, delivered ->
            if (failWithCancel) throw CancellationException("cancelled")
            delivered()
        }
        val flow = TmpSendFlow(deps)
        var caughtCancel = false
        try {
            flow.send(req())
        } catch (_: CancellationException) {
            caughtCancel = true
        }
        assertTrue("CancellationException must propagate", caughtCancel)
        assertEquals("please run the audit", deps.draftText)
        assertEquals(0, deps.registerCalls)

        failWithCancel = false
        val next = flow.send(req())
        assertTrue("inFlight must be released after cancellation, got $next", next is TmpSendOutcome.Sent)
        assertEquals(2, deps.openCalls.size)
        assertEquals(1, deps.registerCalls)
    }
}
