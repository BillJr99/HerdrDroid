package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.hermes.HermesGatewayPort
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HermesPromptFeed2212Test {
    @Test fun listsOnlyCurrentExternalPromptsAndDetachesWithoutEndingSession() = runBlocking {
        val gateway = Gateway()
        val rows = listGatewayQuestions(gateway)
        val question = rows.single()
        assertEquals("Telegram", question.sourceLabel)
        assertEquals("Telegram conversation", question.session.title)
        assertEquals("", question.session.preview)
        assertTrue(question.approval)
        assertEquals(GatewayPromptKey("gateway-session", "prompt", 8L), question.key)
        assertEquals(listOf("session.active_list", "session.resume", "session.detach"), gateway.calls.map { it.first })
        val resume = gateway.calls[1].second
        assertTrue(resume.getBoolean("omit_messages"))
        val detach = gateway.calls[2].second
        assertEquals("subscription", detach.getString("subscription_id"))
        assertFalse(detach.has("end_reason"))
    }

    @Test fun refusesAResumeThatReturnsAnotherSession() = runBlocking {
        val gateway = Gateway().apply { returned = "other-session" }
        assertTrue(listGatewayQuestions(gateway).isEmpty())
        assertEquals("other-session", gateway.calls.last().second.getString("session_id"))
    }

    @Test fun missingSubscriptionClosesTheReadOnlyViewer() = runBlocking {
        val gateway = Gateway().apply { subscription = "" }
        assertTrue(listGatewayQuestions(gateway).isEmpty())
        assertFalse(gateway.open)
        assertEquals(listOf("session.active_list", "session.resume"), gateway.calls.map { it.first })
    }

    @Test fun rotatingPromptRetiresOldDeepLinkAndServersStaySeparate() = runBlocking {
        val question = listGatewayQuestions(Gateway()).single()
        var serial = 1
        val feed = HermesPromptFeed { "view-${serial++}" }
        val first = feed.replace("a", "First", listOf(question)).single()
        assertEquals(first.token, feed.replace("a", "First", listOf(question)).single().token)
        val nextServer = feed.replace("b", "Second", listOf(question)).single { it.serverId == "b" }
        assertNotEquals(first.token, nextServer.token)
        val nextGeneration = question.copy(key = question.key.copy(generation = 9))
        val next = feed.replace("a", "First", listOf(nextGeneration)).single { it.serverId == "a" }
        assertNotEquals(first.token, next.token)
        assertNull(feed.find(first.token))
        assertEquals(nextServer, feed.remove("a").single())
    }

    private class Gateway : HermesGatewayPort {
        override var open = true
        override val frames = MutableSharedFlow<JSONObject>()
        var returned = "gateway-session"
        var subscription = "subscription"
        val calls = mutableListOf<Pair<String, JSONObject>>()
        override suspend fun connect() { open = true }
        override fun close() { open = false }
        override fun respond(id: Any, result: JSONObject) = error("Read-only observer wrote to the gateway")
        override fun decline(id: Any, method: String) = error("Read-only observer wrote to the gateway")

        override suspend fun request(method: String, params: JSONObject, timeoutMs: Long): JSONObject {
            calls += method to params
            return when (method) {
                "session.active_list" -> JSONObject().put("sessions", JSONArray()
                    .put(row("gateway-session", "telegram", "waiting"))
                    .put(row("terminal-session", "tui", "waiting"))
                    .put(row("idle-session", "telegram", "idle"))
                    .put(row("api-session", "api_server", "waiting")))
                "session.resume" -> JSONObject().put("session_id", returned)
                    .put("subscription_id", subscription).put("execution_generation", 8)
                    .put("prompts", JSONArray()
                        .put(prompt("approval", 8))
                        .put(prompt("clarify", 7))
                        .put(prompt("sudo", 8)))
                "session.detach" -> JSONObject()
                else -> error("Unexpected request: $method")
            }
        }

        private fun row(id: String, source: String, status: String): JSONObject =
            JSONObject().put("id", id).put("source", source).put("status", status).put("title", "Private native title")

        private fun prompt(kind: String, generation: Int): JSONObject =
            JSONObject().put("kind", kind).put("prompt_id", "prompt").put("execution_generation", generation)
    }
}
