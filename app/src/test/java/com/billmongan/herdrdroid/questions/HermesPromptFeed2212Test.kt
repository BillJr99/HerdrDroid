package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.hermes.HermesGatewayPort
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun telegramTextComesFromTheCurrentSnapshotAndNeverEntersAlerts() = runBlocking {
        val gateway = Gateway()
        val feed = listGatewayQuestions(gateway)
        val card = mergeHermesPromptCards("one", feed, null, emptyList(), emptyList(), 42).single()
        assertEquals("printf sample", card.preview?.text)
        assertTrue(card.native == null)
        assertFalse(card.summary.contains("printf"))
        assertFalse(card.toString().contains("printf"))
        assertFalse(feed.toString().contains("printf"))
        assertTrue(mergeHermesPromptCards("one", emptyList(), null, emptyList(), listOf(card), 43).isEmpty())
        gateway.kind = "clarify"
        val next = listGatewayQuestions(gateway).single()
        assertEquals("Which garden?\n• North\n• South", next.preview?.text)
        gateway.clipped = true
        gateway.kind = "approval"
        assertTrue(listGatewayQuestions(gateway).single().preview == null)
    }

    @Test fun skipsLocalAndWebhookSessionsBeforeReadingAnyPrompt() = runBlocking {
        val gateway = Gateway()
        val sessions = JSONArray()
        for (source in listOf("cron", " Voice ", "webapp", "webhook", "msgraph_webhook")) {
            sessions.put(JSONObject().put("id", source).put("source", source).put("status", "waiting"))
        }
        assertTrue(listGatewayQuestions(gateway, active = JSONObject().put("sessions", sessions)).isEmpty())
        assertTrue(gateway.calls.isEmpty())
    }

    @Test fun discordQuestionsKeepTheirSourceWithoutATelegramPreview() = runBlocking {
        val row = JSONObject().put("id", "gateway-session").put("source", "discord").put("status", "waiting")
        val active = JSONObject().put("sessions", JSONArray().put(row))
        val question = listGatewayQuestions(Gateway(), active = active).single()
        assertEquals("Discord", question.sourceLabel)
        assertTrue(question.preview == null)
    }

    private class Gateway : HermesGatewayPort {
        override var open = true
        override val frames = MutableSharedFlow<JSONObject>()
        var kind = "approval"
        var clipped = false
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
                        .put(prompt(kind, 8).put("command", "printf sample").put("truncated", clipped)
                            .put("question", "Which garden?").put("choices", JSONArray(listOf("North", "South"))))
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
