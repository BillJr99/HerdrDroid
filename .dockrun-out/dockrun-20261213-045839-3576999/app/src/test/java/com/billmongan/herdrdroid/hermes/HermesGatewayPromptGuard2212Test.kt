package com.billmongan.herdrdroid.hermes

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * 2.2.12 guard tests: no lifecycle, poll, streaming, or state-transition path on [HermesChat] may
 * answer, decline, mark, or settle a Hermes gateway prompt (`approval` or `clarify`) without an
 * explicit user action. Uses a fake [HermesGatewayPort] that records every outgoing call/frame.
 */
class HermesGatewayPromptGuard2212Test {

    private sealed interface OutgoingFrame {
        data class Request(val method: String, val params: JSONObject) : OutgoingFrame
        data class Respond(val id: Any, val result: JSONObject) : OutgoingFrame
        data class Decline(val id: Any, val method: String) : OutgoingFrame
    }

    private class RecordingGateway(
        private val onRequest: suspend (String, JSONObject) -> JSONObject = { method, _ ->
            when (method) {
                "commands.catalog" -> JSONObject().put("pairs", JSONArray())
                "session.list" -> JSONObject().put("sessions", JSONArray())
                "session.active_list" -> JSONObject().put(
                    "sessions",
                    JSONArray().put(
                        JSONObject()
                            .put("id", "gw-ext-1")
                            .put("session_key", "telegram:1")
                            .put("source", "telegram")
                            .put("status", "waiting"),
                    ),
                )
                "session.resume" -> JSONObject()
                    .put("session_id", "gw-local-1")
                    .put("stored_session_id", "stored-local-1")
                    .put("messages", JSONArray())
                    .put("running", false)
                "session.create" -> JSONObject()
                    .put("session_id", "gw-new-1")
                    .put("stored_session_id", "stored-new-1")
                "session.transcript" -> JSONObject()
                    .put("session_id", "ext-1")
                    .put("rows", JSONArray())
                else -> JSONObject()
            }
        },
    ) : HermesGatewayPort {
        override var open: Boolean = false
        override val frames = MutableSharedFlow<JSONObject>(extraBufferCapacity = 32)
        val outgoing: MutableList<OutgoingFrame> = Collections.synchronizedList(mutableListOf())

        override suspend fun connect() {
            open = true
        }

        override suspend fun request(method: String, params: JSONObject, timeoutMs: Long): JSONObject {
            outgoing += OutgoingFrame.Request(method, JSONObject(params.toString()))
            return onRequest(method, params)
        }

        override fun respond(id: Any, result: JSONObject) {
            outgoing += OutgoingFrame.Respond(id, JSONObject(result.toString()))
        }

        override fun decline(id: Any, method: String) {
            outgoing += OutgoingFrame.Decline(id, method)
        }

        override fun close() {
            open = false
        }

        fun settlementFrames(): List<OutgoingFrame> = synchronized(outgoing) {
            outgoing.filter { frame ->
                when (frame) {
                    is OutgoingFrame.Respond,
                    is OutgoingFrame.Decline -> true
                    is OutgoingFrame.Request ->
                        frame.method.startsWith("approval.") ||
                            frame.method.startsWith("clarify.") ||
                            (frame.method.startsWith("plugin.herdr-bridge.") &&
                                frame.method != "plugin.herdr-bridge.status")
                }
            }
        }
    }

    private fun localSession() = HermesSession(
        id = "stored-local-1",
        title = "Local session",
        preview = "",
        lastActive = 100.0,
        source = "cli",
        running = false,
        model = null,
    )

    private fun approvalFrame(id: Any = "apr-1") = JSONObject()
        .put("id", id)
        .put("method", "approval")
        .put("params", JSONObject().put("command", "printf hi").put("description", "Demo check"))

    private fun clarifyFrame(id: Any = "clr-1") = JSONObject()
        .put("id", id)
        .put(
            "method",
            "clarify",
        )
        .put(
            "params",
            JSONObject().put(
                "questions",
                JSONArray().put(
                    JSONObject()
                        .put("qid", "q1")
                        .put("question", "Pick one")
                        .put("choices", JSONArray().put("A").put("B")),
                ),
            ),
        )

    @Test fun unattendedLifecycleAndIncomingPromptsEmitZeroSettlementFrames() = runBlocking {
        val gw = RecordingGateway()
        val observer = RecordingGateway()
        val watch = com.billmongan.herdrdroid.questions.HermesQuestionWatch(observer)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000L)
            chat.start()
            delay(20)
            chat.refreshSessions()
            assertTrue(watch.readState(emptySet()) != null)
            chat.open(localSession())
            delay(20)

            gw.frames.emit(approvalFrame("apr-unattended"))
            gw.frames.emit(clarifyFrame("clr-unattended"))
            delay(20)

            assertEquals(2, chat.asks.size)
            assertTrue(watch.readState(emptySet()) != null)
            chat.refreshSessions()
            delay(20)
            chat.close()

            assertTrue(
                "unattended lifecycle must emit zero settlement frames, saw: ${gw.settlementFrames()}",
                gw.settlementFrames().isEmpty(),
            )
            assertEquals(2, observer.outgoing.filterIsInstance<OutgoingFrame.Request>().count {
                it.method == "session.active_list"
            })
            assertTrue(observer.settlementFrames().isEmpty())
        } finally {
            watch.close()
            scope.cancel()
        }
    }

    @Test fun passiveStreamingAndCancellationEventsEmitZeroSettlementFrames() = runBlocking {
        val gw = RecordingGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000L)
            chat.start()
            delay(20)
            chat.newChat()
            delay(20)

            gw.frames.emit(
                JSONObject().put("method", "event").put(
                    "params",
                    JSONObject()
                        .put("session_id", "gw-new-1")
                        .put("type", "message.delta")
                        .put("payload", JSONObject().put("text", "Working... ")),
                ),
            )
            gw.frames.emit(
                JSONObject().put("method", "event").put(
                    "params",
                    JSONObject()
                        .put("session_id", "gw-new-1")
                        .put("type", "tool.start")
                        .put("payload", JSONObject().put("tool_id", "t1").put("name", "read_file")),
                ),
            )
            gw.frames.emit(approvalFrame("apr-stream"))
            gw.frames.emit(clarifyFrame("clr-stream"))
            delay(20)
            assertEquals(2, chat.asks.size)

            gw.frames.emit(
                JSONObject().put("method", "event").put(
                    "params",
                    JSONObject()
                        .put("session_id", "gw-new-1")
                        .put("type", "request.cancel")
                        .put("payload", JSONObject().put("id", "apr-stream")),
                ),
            )
            gw.frames.emit(
                JSONObject().put("method", "event").put(
                    "params",
                    JSONObject()
                        .put("session_id", "gw-new-1")
                        .put("type", "message.complete")
                        .put("payload", JSONObject().put("text", "Done.")),
                ),
            )
            delay(20)

            assertEquals(1, chat.asks.size)
            assertTrue(
                "streaming/cancel events must emit zero settlement frames, saw: ${gw.settlementFrames()}",
                gw.settlementFrames().isEmpty(),
            )
            chat.close()
        } finally {
            scope.cancel()
        }
    }

    @Test fun explicitUserActionsSendExactlyOneResponseAndNeverTouchBridgeMarks() = runBlocking {
        val gw = RecordingGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000L)
            chat.start()
            delay(20)
            chat.open(localSession())
            delay(20)

            gw.frames.emit(approvalFrame("apr-tap"))
            gw.frames.emit(clarifyFrame("clr-tap"))
            gw.frames.emit(clarifyFrame("clr-cancel"))
            delay(20)
            assertTrue(gw.settlementFrames().isEmpty())

            val approval = chat.asks[0] as Ask.Approval
            val clarifySubmit = chat.asks[1] as Ask.Clarify
            val clarifyCancel = chat.asks[2] as Ask.Clarify

            chat.approve(approval, "once")
            chat.answer(clarifySubmit, mapOf("q1" to "A"))
            chat.cancelAsk(clarifyCancel)

            val settlements = gw.settlementFrames()
            assertEquals(3, settlements.size)
            assertTrue(settlements.all { it is OutgoingFrame.Respond })
            val responses = settlements.filterIsInstance<OutgoingFrame.Respond>()
            assertEquals(listOf("apr-tap", "clr-tap", "clr-cancel"), responses.map { it.id })
            assertEquals("once", responses[0].result.getString("choice"))
            assertEquals("submitted", responses[1].result.getString("outcome"))
            assertEquals("cancelled", responses[2].result.getString("outcome"))
            assertTrue(chat.asks.isEmpty())
            chat.close()
        } finally {
            scope.cancel()
        }
    }

    @Test fun readOnlyExternalSessionBlocksExplicitAnswerMethodsFromSendingAnyResponse() = runBlocking {
        val polls = AtomicInteger(0)
        val polledTwice = CompletableDeferred<Unit>()
        lateinit var gw: RecordingGateway
        gw = RecordingGateway(
            onRequest = { method, params ->
                when (method) {
                    "commands.catalog" -> JSONObject().put("pairs", JSONArray())
                    "session.list" -> JSONObject().put("sessions", JSONArray())
                    "session.resume" -> JSONObject()
                        .put("session_id", "gw-local-1")
                        .put("stored_session_id", params.optString("session_id", "stored-local-1"))
                        .put("messages", JSONArray())
                        .put("running", false)
                    "session.transcript" -> {
                        if (polls.incrementAndGet() >= 2) polledTwice.complete(Unit)
                        JSONObject().put("session_id", "ext-1").put("rows", JSONArray())
                    }
                    else -> JSONObject()
                }
            },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 15L)
            chat.start()
            delay(20)

            // Pending local prompts before opening an external read-only session must never be declined.
            chat.open(localSession())
            delay(20)
            gw.frames.emit(approvalFrame("pre-ext-apr"))
            gw.frames.emit(clarifyFrame("pre-ext-clr"))
            delay(20)
            assertEquals(2, chat.asks.size)

            val external = HermesSession("ext-1", "Telegram conversation", "", 100.0, "telegram", false, null)
            chat.open(external)
            delay(20)
            assertTrue(chat.asks.isEmpty())
            assertTrue(
                "opening external session with pending local asks must emit zero settlement frames, saw: ${gw.settlementFrames()}",
                gw.settlementFrames().isEmpty(),
            )

            // Fresh incoming approval/clarify frames while external is open must never be declined or settled.
            gw.frames.emit(approvalFrame("in-ext-apr"))
            gw.frames.emit(clarifyFrame("in-ext-clr"))
            withTimeout(3_000) { polledTwice.await() }
            assertTrue(chat.asks.isEmpty())

            val syntheticApproval = Ask.Approval("ext-a", "cmd", "desc", listOf("once", "deny"))
            val syntheticClarify = Ask.Clarify("ext-c", listOf(Ask.Question("q1", "Q?", listOf("Yes"))))
            chat.approve(syntheticApproval, "once")
            chat.answer(syntheticClarify, mapOf("q1" to "Yes"))
            chat.cancelAsk(syntheticApproval)
            chat.cancelAsk(syntheticClarify)

            assertTrue(
                "external read-only session must never send responses, declines, or bridge calls, saw: ${gw.settlementFrames()}",
                gw.settlementFrames().isEmpty(),
            )
            chat.close()
        } finally {
            scope.cancel()
        }
    }

    @Test fun switchingToPickerAndReconnectingNeverSettlesPendingAsks() = runBlocking {
        val gw = RecordingGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000L)
            chat.start()
            delay(20)
            chat.open(localSession())
            delay(20)

            gw.frames.emit(approvalFrame("apr-keep"))
            delay(20)
            assertEquals(1, chat.asks.size)

            chat.send("Check status")
            chat.steer("Keep waiting")
            chat.interrupt()
            chat.showPicker()
            chat.reconnect()
            delay(20)

            assertTrue(
                "chat controls, picker, and reconnect must emit zero settlement frames, saw: ${gw.settlementFrames()}",
                gw.settlementFrames().isEmpty(),
            )
            chat.close()
        } finally {
            scope.cancel()
        }
    }
}
