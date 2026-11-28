package com.billmongan.herdrdroid.hermes

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HermesExternalSession2212Test {
    @Test fun sourceLabelDoesNotExposeGatewayMetadata() {
        val row = JSONObject().put("id", "fixture-id").put("source", "telegram")
            .put("title", "Private fixture contact").put("last_reply", "Private fixture note")
            .put("model", "Private fixture detail")
        val session = checkNotNull(hermesSessionFromRow(row))
        assertEquals("Telegram conversation", session.title)
        assertEquals("", session.preview)
        assertNull(session.model)
        assertTrue(session.readOnly())
        assertEquals("Other source", hermesSessionSourceLabel("private source label"))
        assertFalse(checkNotNull(hermesSessionFromRow(row.put("source", "tui"))).readOnly())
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
}
