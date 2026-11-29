package com.billmongan.herdrdroid.hermes

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.Forward
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue

class HermesGatewayHandshake2212Test {
    @Test fun observerHelloOmitsCapabilityAndCannotSendAnswers() = runBlocking {
        val messages = wireMessages(HermesGateway.observer(unusedLink()), attemptAnswers = true)
        assertEquals(listOf("session.active_list"), messages.map { it.getString("method") })
    }

    @Test fun interactiveHelloStillAdvertisesViewerRequestsBeforeReading() = runBlocking {
        val messages = wireMessages(HermesGateway(unusedLink()))
        assertEquals(listOf("client.capabilities", "session.active_list"), messages.map { it.getString("method") })
        assertTrue(messages.first().getJSONObject("params").getBoolean("server_requests"))
    }

    private fun unusedLink(): HerdrSsh =
        HerdrSsh("127.0.0.1", 1, "fixture", Credentials(null, null), null, { null })

    private suspend fun wireMessages(gateway: HermesGateway, attemptAnswers: Boolean = false): List<JSONObject> = MockWebServer().use { server ->
        val received = ConcurrentLinkedQueue<JSONObject>()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(JSONObject().put("method", "event")
                    .put("params", JSONObject().put("type", "gateway.ready")).toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val request = JSONObject(text)
                received.add(request)
                if (!request.has("method")) return
                webSocket.send(JSONObject().put("jsonrpc", "2.0").put("id", request.get("id"))
                    .put("result", JSONObject()).toString())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }
        }))
        server.start()
        try {
            withTimeout(6_000L) {
                val request = Request.Builder().url(server.url("/").toString().replaceFirst("http", "ws")).build()
                gateway.connectSocket(request, Forward(server.port) {})
                if (attemptAnswers) {
                    gateway.respond("fixture-answer", JSONObject().put("decision", "once"))
                    gateway.decline("fixture-decline", "approval")
                }
                // Its response is a barrier after any earlier frame sent on this socket.
                gateway.request("session.active_list")
            }
            received.toList()
        } finally {
            gateway.close()
        }
    }
}
