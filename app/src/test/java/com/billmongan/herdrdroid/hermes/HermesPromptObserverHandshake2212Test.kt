package com.billmongan.herdrdroid.hermes

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.Forward
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue

class HermesPromptObserverHandshake2212Test {
    @Test fun observerDoesNotAdvertiseOrHandleViewerRequests() = runBlocking {
        val observer = HermesGateway.observer(unusedLink())
        val (methods, inbound) = runWire(observer, readPrompts = true)
        assertEquals(listOf("session.active_list", "session.resume", "session.detach"), methods)
        assertTrue(inbound.isEmpty())
    }

    @Test fun interactiveGatewayStillAdvertisesViewerRequests() = runBlocking {
        val (methods, inbound) = runWire(HermesGateway(unusedLink()), readPrompts = false)
        assertEquals(listOf("client.capabilities", "session.active_list"), methods)
        assertEquals(listOf("fixture.request"), inbound)
    }

    private fun unusedLink(): HerdrSsh =
        HerdrSsh("127.0.0.1", 1, "fixture", Credentials(null, null), null, { null })

    private suspend fun runWire(gateway: HermesGateway, readPrompts: Boolean): Pair<List<String>, List<String>> =
        coroutineScope {
            val methods = ConcurrentLinkedQueue<String>()
            val handled = ConcurrentLinkedQueue<String>()
            val listener = launch(start = CoroutineStart.UNDISPATCHED) {
                gateway.frames.collect { frame ->
                    if (frame.has("id")) handled.add(frame.getString("method"))
                }
            }
            try {
                MockWebServer().use { server ->
                    server.enqueue(MockResponse().withWebSocketUpgrade(gatewayFixture(methods)))
                    server.start()
                    try {
                        withTimeout(6_000L) {
                            val request = Request.Builder().url(server.url("/").toString().replaceFirst("http", "ws")).build()
                            gateway.connectSocket(request, Forward(server.port) {})
                            if (readPrompts) {
                                gateway.respond("fixture-answer", JSONObject().put("decision", "once"))
                                gateway.decline("fixture-decline", "approval")
                                val summary = checkNotNull(HermesGatewayPromptObserver(gateway).read())
                                assertEquals("fixture-prompt", summary.prompts.single().promptId)
                            } else gateway.request("session.active_list")
                            yield()
                        }
                    } finally {
                        gateway.close()
                    }
                }
            } finally {
                listener.cancel()
            }
            methods.toList() to handled.toList()
        }

    private fun gatewayFixture(methods: ConcurrentLinkedQueue<String>) = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send(JSONObject().put("method", "event")
                .put("params", JSONObject().put("type", "gateway.ready")).toString())
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val request = JSONObject(text)
            val method = request.optString("method")
            // A reply/error from the viewer has an ID but no method. Count it too.
            methods.add(method)
            if (method.isEmpty()) return
            val result = when (method) {
                "client.capabilities" -> {
                    assertTrue(request.getJSONObject("params").getBoolean("server_requests"))
                    JSONObject()
                }
                "session.active_list" -> {
                    webSocket.send(JSONObject().put("jsonrpc", "2.0").put("id", "fixture-request")
                        .put("method", "fixture.request").toString())
                    JSONObject().put("sessions", JSONArray().put(JSONObject()
                        .put("id", "fixture-session").put("session_key", "fixture-session")
                        .put("source", "telegram").put("status", "waiting")))
                }
                "session.resume" -> JSONObject().put("session_id", "fixture-session").put("subscription_id", "fixture-sub")
                    .put("prompts", JSONArray().put(JSONObject().put("kind", "approval")
                        .put("prompt_id", "fixture-prompt").put("execution_generation", 2)))
                else -> JSONObject()
            }
            if (request.has("id")) webSocket.send(JSONObject().put("jsonrpc", "2.0").put("id", request.get("id"))
                .put("result", result).toString())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }
    }
}
