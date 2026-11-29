package com.billmongan.herdrdroid.hermes

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HermesExternalSession2212Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    @Test fun sourceLabelDoesNotExposeGatewayMetadata() {
        val row = JSONObject().put("id", "fixture-id").put("source", "telegram")
            .put("title", "Private fixture contact").put("last_reply", "Private fixture note")
            .put("model", "Private fixture detail")
        val session = checkNotNull(hermesSessionFromRow(row))
        assertTrue(session.title.startsWith("Telegram conversation"))
        assertEquals("", session.preview)
        assertNull(session.model)
        assertTrue(session.readOnly())
        assertEquals("Other source", hermesSessionSourceLabel("private source label"))
        assertFalse(checkNotNull(hermesSessionFromRow(row.put("source", "tui"))).readOnly())
    }

    @Test fun blankSourceSessionResumesAsCliWhileUnknownStaysReadOnly() = runBlocking {
        val blank = checkNotNull(
            hermesSessionFromRow(
                JSONObject().put("id", "fixture-blank").put("source", "").put("title", "Local prompt"),
            ),
        )
        assertFalse(blank.readOnly())
        assertEquals("Local prompt", blank.title)
        assertEquals("Hermes CLI", hermesSessionSourceLabel(""))

        val unknown = checkNotNull(
            hermesSessionFromRow(
                JSONObject().put("id", "fixture-other").put("source", "bridge-x").put("title", "Private text"),
            ),
        )
        assertTrue(unknown.readOnly())
        assertFalse(unknown.title.contains("Private"))

        val gw = FakeGateway { method, params ->
            when (method) {
                "commands.catalog" -> JSONObject().put("pairs", JSONArray())
                "session.list" -> JSONObject().put("sessions", JSONArray())
                "session.resume" -> {
                    assertEquals("fixture-blank", params.getString("session_id"))
                    JSONObject().put("session_id", "gw-1").put("stored_session_id", "fixture-blank")
                        .put("messages", JSONArray()).put("running", false)
                }
                else -> JSONObject()
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000L)
            chat.start()
            delay(50)
            chat.open(blank)
            delay(50)
            assertTrue("session.resume" in gw.requests.map { it.first })
            assertNull(chat.readOnlyReason)
            assertEquals("fixture-blank", chat.openId)
            chat.close()
        } finally {
            scope.cancel()
        }
    }

    @Test fun sameSourceReadOnlySessionsHaveDistinctNonIdentifyingTitles() {
        val first = checkNotNull(
            hermesSessionFromRow(
                JSONObject().put("id", "t1").put("source", "telegram")
                    .put("title", "Private one").put("last_active_at", 1_750_000_000.0),
            ),
        )
        val second = checkNotNull(
            hermesSessionFromRow(
                JSONObject().put("id", "t2").put("source", "telegram")
                    .put("title", "Private two").put("last_active_at", 1_750_003_600.0),
            ),
        )
        assertNotEquals(first.title, second.title)
        assertFalse(first.title.contains("Private"))
        assertFalse(second.title.contains("Private"))
    }

    @Test fun readsReversedExternalRowsInChronologicalOrderAndKeepsStableKeys() = runBlocking {
        val byRowId = hermesReadExternalSession("fixture-id") { _, _ ->
            JSONObject().put("session_id", "fixture-id").put(
                "rows",
                JSONArray()
                    .put(JSONObject().put("role", "assistant").put("text", "Second reply").put("row_id", 20))
                    .put(JSONObject().put("role", "user").put("text", "First prompt").put("row_id", 10)),
            )
        }
        assertEquals(listOf("First prompt", "Second reply"), listOf(
            byRowId.getJSONObject(0).getString("text"),
            byRowId.getJSONObject(1).getString("text"),
        ))

        val byTime = hermesReadExternalSession("fixture-id") { _, _ ->
            JSONObject().put("session_id", "fixture-id").put(
                "rows",
                JSONArray()
                    .put(JSONObject().put("role", "assistant").put("text", "Later").put("timestamp", 200.0))
                    .put(JSONObject().put("role", "user").put("text", "Earlier").put("timestamp", 100.0)),
            )
        }
        assertEquals(listOf("Earlier", "Later"), listOf(
            byTime.getJSONObject(0).getString("text"),
            byTime.getJSONObject(1).getString("text"),
        ))

        var slide = false
        val gw = FakeGateway { method, _ ->
            when (method) {
                "commands.catalog" -> JSONObject().put("pairs", JSONArray())
                "session.list" -> JSONObject().put("sessions", JSONArray())
                "session.transcript" -> {
                    val arr = JSONArray()
                    if (!slide) arr.put(JSONObject().put("role", "user").put("text", "Older").put("timestamp", 100.0))
                    arr.put(JSONObject().put("role", "assistant").put("text", "Kept").put("timestamp", 200.0))
                    JSONObject().put("session_id", "ext-1").put("rows", arr)
                }
                else -> JSONObject()
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 20L)
            chat.start()
            val ext = HermesSession("ext-1", "Telegram conversation", "", 200.0, "telegram", false, null)
            chat.open(ext)
            delay(15)
            val keyBefore = chat.items.last().key
            slide = true
            delay(40)
            val keyAfter = chat.items.single().key
            assertEquals(keyBefore, keyAfter)
            chat.close()
        } finally {
            scope.cancel()
        }
    }

    @Test fun readsTheSameConversationWithoutAttachingOrSending() = runBlocking {
        val calls = mutableListOf<String>()
        val id = "fixture-id"
        val rows = JSONArray()
            .put(JSONObject().put("role", "assistant").put("text", "A fixture answer.").put("row_id", 14))
            .put(JSONObject().put("role", "tool").put("content", "Unrendered fixture tool payload"))
            .put(JSONObject().put("role", "user").put("display_kind", "hidden").put("text", "Hidden fixture row"))
        suspend fun read() = hermesReadExternalSession(id) { method, params ->
            calls += method
            assertEquals(id, params.getString("session_id"))
            assertEquals("latest", params.getString("order"))
            JSONObject().put("session_id", id).put("rows", rows)
        }

        assertEquals("A fixture answer.", read().getJSONObject(0).getString("text"))
        rows.put(JSONObject().put("role", "user").put("content", "A new fixture turn."))
        val updated = read()
        assertEquals(2, updated.length())
        assertEquals("A new fixture turn.", updated.getJSONObject(1).getString("text"))
        assertEquals(listOf("session.transcript", "session.transcript"), calls)
    }

    @Test fun refusesRowsFromAReplacementSession() = runBlocking {
        val result = runCatching {
            hermesReadExternalSession("fixture-id") { _, _ ->
                JSONObject().put("session_id", "different").put("rows", JSONArray())
            }
        }
        assertTrue(result.isFailure)
    }

    @Test fun externalSelectionClosesInteractiveSocketAndIgnoresViewerRequests() = runBlocking {
        val request: suspend (String, JSONObject) -> JSONObject = { method, _ ->
            when (method) {
                "commands.catalog" -> JSONObject().put("pairs", JSONArray())
                "session.list" -> JSONObject().put("sessions", JSONArray())
                "session.transcript" -> JSONObject().put("session_id", "ext-1").put("rows", JSONArray())
                else -> JSONObject()
            }
        }
        val gw = FakeGateway(request)
        val viewer = FakeGateway(request)
        val replacement = FakeGateway(request)
        val modes = mutableListOf<Boolean>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000L, gatewayFactory = { passive ->
                modes += passive
                if (passive) viewer else replacement
            })
            chat.start()
            delay(20)
            gw.frames.emit(JSONObject().put("id", "pre-1").put("method", "approval")
                .put("params", JSONObject().put("command", "printf hi").put("description", "test")))
            delay(20)
            assertEquals(1, chat.asks.size)

            val ext = HermesSession("ext-1", "Telegram conversation", "", 100.0, "telegram", false, null)
            chat.open(ext)
            delay(20)
            assertTrue(chat.asks.isEmpty())
            assertFalse(gw.open)
            assertTrue(viewer.open)
            assertEquals(listOf(true), modes)
            assertTrue(gw.declines.isEmpty())
            assertTrue(gw.responds.isEmpty())

            val fakeApproval = Ask.Approval("fake-a", "cmd", "desc", listOf("once", "deny"))
            val fakeClarify = Ask.Clarify("fake-c", listOf(Ask.Question("q1", "Q?", emptyList())))
            chat.approve(fakeApproval, "once")
            chat.answer(fakeClarify, mapOf("q1" to "yes"))
            chat.cancelAsk(fakeApproval)
            assertTrue(gw.responds.isEmpty())

            viewer.frames.emit(JSONObject().put("id", "live-1").put("method", "approval")
                .put("params", JSONObject().put("command", "printf cli")))
            viewer.frames.emit(JSONObject().put("id", "live-2").put("method", "clarify")
                .put("params", JSONObject().put("questions", JSONArray())))
            viewer.frames.emit(JSONObject().put("id", "viewer-secret").put("method", "secret"))
            gw.frames.emit(JSONObject().put("id", "rpc-1").put("method", "secret"))
            delay(20)
            assertTrue(chat.asks.isEmpty())
            assertTrue(gw.responds.isEmpty())
            assertTrue(gw.declines.isEmpty())
            assertTrue(viewer.declines.isEmpty())
            assertTrue(viewer.responds.isEmpty())
            chat.showPicker()
            assertEquals(listOf(true), modes)
            chat.open(HermesSession("local", "Local conversation", "", 1.0, "cli", false, null))
            assertEquals(listOf(true, false), modes)
            assertFalse(viewer.open)
            assertTrue(replacement.requests.any { it.first == "session.resume" })
            chat.close()
        } finally {
            scope.cancel()
        }
    }

    @Test fun notFoundMarksLastSeenDropsSessionAndStopsWhileDisconnectKeepsClosedText() = runBlocking {
        var missing = false
        var transcriptReads = 0
        val ext = HermesSession("ext-dead", "Telegram conversation", "", 100.0, "telegram", false, null)
        val gw = FakeGateway { method, _ ->
            when (method) {
                "commands.catalog" -> JSONObject().put("pairs", JSONArray())
                "session.list" -> JSONObject().put(
                    "sessions",
                    JSONArray().put(JSONObject().put("id", "ext-dead").put("source", "telegram").put("last_active_at", 100.0)),
                )
                "session.transcript" -> {
                    transcriptReads++
                    if (missing) throw HermesError("Session not found")
                    JSONObject().put("session_id", "ext-dead").put(
                        "rows",
                        JSONArray().put(JSONObject().put("role", "assistant").put("text", "Kept message").put("row_id", 1)),
                    )
                }
                else -> JSONObject()
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 25L)
            chat.start()
            delay(20)
            chat.open(ext)
            delay(15)
            assertFalse(chat.externalStale)
            assertEquals("Kept message", (chat.items.single() as TextItem).text)

            missing = true
            delay(120)
            val readsAfterStop = transcriptReads
            delay(80)
            assertEquals(readsAfterStop, transcriptReads)
            assertTrue(chat.externalStale)
            assertTrue(chat.sessions.isEmpty())
            assertEquals("Kept message", (chat.items.single() as TextItem).text)
            assertTrue(chat.problem.orEmpty().contains("no longer available"))

            missing = false
            chat.reconnect()
            delay(20)
            assertFalse(chat.externalStale)
            gw.open = false
            gw.frames.emit(JSONObject().put("method", "_closed").put("reason", "eof"))
            delay(20)
            assertEquals(HermesPhase.OFFLINE, chat.phase)
            assertEquals("The connection to Hermes closed.", chat.problem)
            assertTrue(chat.externalStale)
            assertTrue(chat.sessions.isEmpty())
            chat.close()
        } finally {
            scope.cancel()
        }
    }

    @Test fun showPickerWhileOfflineOpensPickerAfterReconnectAndClearsOldProblem() = runBlocking {
        var failList = true
        val gw = FakeGateway { method, _ ->
            when (method) {
                "commands.catalog" -> JSONObject().put("pairs", JSONArray())
                "session.list" -> {
                    if (failList) throw HermesError("temporary failure")
                    JSONObject().put(
                        "sessions",
                        JSONArray().put(JSONObject().put("id", "s-1").put("source", "cli").put("title", "Fresh")),
                    )
                }
                "session.resume" -> error("showPicker must not resume storedId")
                else -> JSONObject()
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000L)
            val storedField = HermesChat::class.java.getDeclaredField("storedId").apply { isAccessible = true }
            storedField.set(chat, "old-cli")
            chat.showPicker()
            chat.reconnect()
            delay(30)
            assertEquals(HermesPhase.PICKER, chat.phase)
            assertEquals("Couldn't read the Hermes session list.", chat.problem)
            assertFalse("session.resume" in gw.requests.map { it.first })

            failList = false
            chat.refreshSessions()
            delay(30)
            assertNull(chat.problem)
            assertEquals(listOf("s-1"), chat.sessions.map { it.id })
            chat.close()
        } finally {
            scope.cancel()
        }
    }

    @Test fun newChatHidesRawGatewayExceptionText() = runBlocking {
        val gw = FakeGateway { method, _ ->
            when (method) {
                "commands.catalog" -> JSONObject().put("pairs", JSONArray())
                "session.list" -> JSONObject().put("sessions", JSONArray())
                "session.create" -> throw IllegalStateException("Secret internal socket trace xyz")
                else -> JSONObject()
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000L)
            chat.start()
            delay(20)
            chat.newChat()
            delay(20)
            assertEquals("Couldn't start a new chat.", chat.problem)
            assertFalse(chat.problem.orEmpty().contains("Secret internal socket trace"))
            chat.close()
        } finally {
            scope.cancel()
        }
    }

    @Test fun returnToPaneClearsPendingPickerSoReconnectResumesPreviousSession() = runBlocking {
        val gw = FakeGateway { method, params ->
            when (method) {
                "commands.catalog" -> JSONObject().put("pairs", JSONArray())
                "session.resume" -> {
                    assertEquals("stored-cli", params.getString("session_id"))
                    JSONObject().put("session_id", "gw-resumed").put("stored_session_id", "stored-cli")
                        .put("messages", JSONArray()).put("running", false)
                }
                else -> JSONObject()
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000L)
            val storedField = HermesChat::class.java.getDeclaredField("storedId").apply { isAccessible = true }
            storedField.set(chat, "stored-cli")
            chat.showPicker()
            chat.returnToPane()
            chat.reconnect()
            delay(30)
            assertEquals(HermesPhase.CHAT, chat.phase)
            assertEquals("stored-cli", chat.openId)
            assertTrue("session.resume" in gw.requests.map { it.first })
            chat.close()
        } finally {
            scope.cancel()
        }
    }

    @Test fun notFoundDetectionUsesStructuredGatewayCodesAndExactSessionWording() = runBlocking {
        val structured = hermesErrorFromJson(
            JSONObject().put("code", -32000).put("message", "Opaque gateway failure")
                .put("data", JSONObject().put("code", "session_not_found")),
            "session.transcript",
        )
        assertTrue(isHermesNotFoundError(structured))
        assertTrue(isHermesNotFoundError(hermesErrorFromJson(JSONObject().put("code", 404).put("message", "Gone"), "session.transcript")))
        assertFalse(isHermesNotFoundError(hermesErrorFromJson(JSONObject().put("code", -32601).put("message", "Method not found"), "session.transcript")))
        assertFalse(isHermesNotFoundError(hermesErrorFromJson(JSONObject().put("code", -32000).put("message", "Session not found").put("data", JSONObject().put("code", "rate_limited")), "session.transcript")))
        assertTrue(isHermesNotFoundError(HermesError("No such conversation")))
        assertFalse(isHermesNotFoundError(HermesError("File not found")))
        assertFalse(isHermesNotFoundError(HermesError("Missing parameter")))
        assertFalse(isHermesNotFoundError(HermesError("The connection to Hermes closed.")))

        var reads = 0
        val ext = HermesSession("ext-code", "Telegram conversation", "", 100.0, "telegram", false, null)
        val gw = FakeGateway { method, _ ->
            when (method) {
                "commands.catalog" -> JSONObject().put("pairs", JSONArray())
                "session.list" -> JSONObject().put("sessions", JSONArray())
                "session.transcript" -> {
                    reads++
                    throw structured
                }
                else -> JSONObject()
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 20L)
            chat.start()
            delay(20)
            chat.open(ext)
            delay(100)
            val stoppedAt = reads
            assertEquals(2, stoppedAt)
            delay(60)
            assertEquals(stoppedAt, reads)
            assertTrue(chat.problem.orEmpty().contains("no longer available"))
            chat.close()
        } finally {
            scope.cancel()
        }
    }

    private class FakeGateway(
        private val onRequest: suspend (String, JSONObject) -> JSONObject,
    ) : HermesGatewayPort {
        override var open = false
        override val frames = MutableSharedFlow<JSONObject>(extraBufferCapacity = 32)
        val requests = mutableListOf<Pair<String, JSONObject>>()
        val responds = mutableListOf<Pair<Any, JSONObject>>()
        val declines = mutableListOf<Pair<Any, String>>()

        override suspend fun connect() {
            open = true
        }

        override suspend fun request(method: String, params: JSONObject, timeoutMs: Long): JSONObject {
            requests += method to params
            return onRequest(method, params)
        }

        override fun respond(id: Any, result: JSONObject) {
            responds += id to result
        }

        override fun decline(id: Any, method: String) {
            declines += id to method
        }

        override fun close() {
            open = false
        }
    }
}
