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
        assertTrue(session.title.startsWith("Telegram conversation"))
        assertEquals("", session.preview)
        assertNull(session.model)
        assertTrue(session.readOnly())
        assertEquals("Other source", hermesSessionSourceLabel("private source label"))
        assertFalse(checkNotNull(hermesSessionFromRow(row.put("source", "tui"))).readOnly())
    }

    @Test fun blankSourceSessionResumesAsCliWhileUnknownStaysReadOnly() {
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

    @Test fun readsReversedExternalRowsInChronologicalOrder() = runBlocking {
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
