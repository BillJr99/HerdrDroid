package com.billmongan.herdrdroid.board

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BoardEndpoint2212Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    @Test fun discoveryRequiresTheEnabledBoardPlugin() {
        fun inventory(id: String, enabled: Boolean) = JSONObject().put(
            "result",
            JSONObject().put("plugins", JSONArray(listOf(JSONObject()
                .put("plugin_id", id)
                .put("enabled", enabled)
                .put("plugin_root", "/work/plugins/board")))),
        )

        assertNull(boardPluginRoot(inventory("sample.other", true)))
        assertNull(boardPluginRoot(inventory("herdrdroid.board", false)))
        assertEquals("/work/plugins/board", boardPluginRoot(inventory("herdrdroid.board", true)))
    }

    @Test fun pagedListIncludesDoneAndKeepsRevision() = runBlocking {
        val requests = mutableListOf<Pair<BoardCommand, JSONObject>>()
        val endpoint = BoardEndpoint(BoardTransport { command, body ->
            requests += command to body
            when (requests.size) {
                1 -> response(revision)
                    .put("cards", JSONArray(listOf(card("first", "Open card", "doing"))))
                    .put("next_cursor", "next-page")
                2 -> response(revision)
                    .put("cards", JSONArray(listOf(card("second", "Closed card", "done"))))
                    .put("next_cursor", JSONObject.NULL)
                else -> error("Unexpected extra page")
            }
        })

        val snapshot = endpoint.snapshot()

        assertEquals(revision, snapshot.rev)
        assertEquals(listOf("first", "second"), snapshot.cards.map { it.id })
        assertEquals(listOf(BoardCommand.List, BoardCommand.List), requests.map { it.first })
        assertEquals("next-page", requests.last().second.getString("cursor"))
        assertTrue(requests.all { !it.second.has("status") })
    }

    @Test fun waitAndPullUseTheSameRevisionButDistinctCommands() = runBlocking {
        val requests = mutableListOf<Pair<BoardCommand, JSONObject>>()
        val endpoint = BoardEndpoint(BoardTransport { command, body ->
            requests += command to body
            response(nextRevision).put("cards", JSONArray())
                .put("removed", JSONArray(listOf("removed-card")))
                .put("resync", false).put("unchanged", false)
        })

        val waited = endpoint.changes(revision, wait = true)
        val pulled = endpoint.changes(nextRevision)

        assertEquals(listOf(BoardCommand.Wait, BoardCommand.Changes), requests.map { it.first })
        assertEquals(revision, requests.first().second.getString("since_rev"))
        assertEquals(nextRevision, requests.last().second.getString("since_rev"))
        assertTrue(requests.first().second.getInt("timeout_s") in 1..25)
        assertEquals(nextRevision, waited.rev)
        assertEquals(listOf("removed-card"), waited.removed.toList())
        assertEquals(nextRevision, pulled.rev)
    }

    @Test fun resyncIsNotMistakenForAnEmptyChangesResult() = runBlocking {
        val endpoint = BoardEndpoint(BoardTransport { _, _ ->
            response(nextRevision).put("resync", true)
                .put("cards", JSONArray()).put("removed", JSONArray())
        })

        assertTrue(endpoint.changes(revision).resync)
    }

    @Test fun getReturnsNotesHistoryAndBothDependencyDirections() = runBlocking {
        val endpoint = BoardEndpoint(BoardTransport { command, body ->
            assertEquals(BoardCommand.Get, command)
            assertEquals("first", body.getString("id"))
            response(revision).put("card", card("first", "Primary card", "waiting")
                .put("depends_on", JSONArray(listOf("prior")))
                .put("waiting_on", JSONArray(listOf("prior")))
                .put("notes", JSONArray(listOf(JSONObject().put("text", "Useful detail")))))
                .put("dependents", JSONArray(listOf(card("later", "Later card", "backlog"))))
                .put("history", JSONArray(listOf(JSONObject().put("subject", "editor: update first"))))
        })

        val result = endpoint.get("first")
        assertEquals(listOf("prior"), result.card.dependsOn)
        assertEquals(listOf("prior"), result.card.waitingOn)
        assertEquals("Useful detail", result.card.notes.single().getString("text"))
        assertEquals("later", result.dependents.single().id)
        assertEquals("editor: update first", result.history.single().getString("subject"))
    }

    @Test fun writesKeepTextAndConcurrencyTokensInJson() = runBlocking {
        val requests = mutableListOf<Pair<BoardCommand, JSONObject>>()
        val endpoint = BoardEndpoint(BoardTransport { command, body ->
            requests += command to body
            response(nextRevision).put("card", card("first", "Server card", "doing").put("rev", nextRevision))
        })
        val text = "Plain text with 'quotes', && and a newline\nSecond line"
        val fields = JSONObject().put("title", text)

        val created = endpoint.create(fields, "offline-identity")
        endpoint.update(created.id, created.rev!!, fields, "update-identity", "sample-card")
        endpoint.note(created.id, text, "note-identity", "sample-card")

        assertEquals(listOf(BoardCommand.Create, BoardCommand.Update, BoardCommand.Note), requests.map { it.first })
        assertEquals(text, requests[0].second.getString("title"))
        assertEquals("offline-identity", requests[0].second.getString("client_id"))
        assertFalse(requests[0].second.has("incarnation"))
        assertEquals("sample-card", requests[1].second.getString("incarnation"))
        assertEquals("sample-card", requests[2].second.getString("incarnation"))
        assertEquals(nextRevision, requests[1].second.getString("base_rev"))
        assertEquals(text, requests[1].second.getJSONObject("set").getString("title"))
        assertEquals("update-identity", requests[1].second.getString("mutation_id"))
        assertEquals(text, requests[2].second.getString("text"))
        assertEquals("note-identity", requests[2].second.getString("mutation_id"))
    }

    @Test fun updateConflictCarriesBothServerVersions() = runBlocking {
        val endpoint = BoardEndpoint(BoardTransport { command, body ->
            assertEquals(BoardCommand.Update, command)
            assertEquals(revision, body.getString("base_rev"))
            JSONObject().put("ok", false).put("rev", nextRevision)
                .put("error", JSONObject().put("code", "conflict").put("message", "The card changed."))
                .put("current", card("first", "Server title", "doing").put("rev", nextRevision))
                .put("base", card("first", "Old title", "backlog"))
        })

        val result = runCatching {
            endpoint.update("first", revision, JSONObject().put("title", "Phone title"), "update-identity")
        }.exceptionOrNull() as BoardFailure
        assertEquals("conflict", result.code)
        assertEquals("Server title", result.current?.title)
        assertEquals("Old title", result.base?.title)
    }

    @Test fun emptyStoreUsesNullRevisionForItsFirstWait() = runBlocking {
        val endpoint = BoardEndpoint { command, body ->
            when (command) {
                BoardCommand.List -> JSONObject().put("ok", true).put("rev", JSONObject.NULL)
                    .put("cards", JSONArray()).put("next_cursor", JSONObject.NULL)
                BoardCommand.Wait -> {
                    assertTrue(body.isNull("since_rev"))
                    assertTrue(body.has("since_rev"))
                    response(nextRevision).put("cards", JSONArray(listOf(card("first", "New card", "backlog"))))
                        .put("removed", JSONArray()).put("resync", true)
                }
                else -> error("Unexpected command: $command")
            }
        }
        val snapshot = endpoint.snapshot()
        assertNull(snapshot.rev)
        assertTrue(snapshot.cards.isEmpty())
        assertEquals(nextRevision, endpoint.changes(snapshot.rev, wait = true).rev)
    }

    @Test fun staleCursorRestartsFromTheFirstPage() = runBlocking {
        var reads = 0
        val endpoint = BoardEndpoint { command, body ->
            assertEquals(BoardCommand.List, command)
            when (reads++) {
                0 -> {
                    assertFalse(body.has("cursor"))
                    response(revision).put("cards", JSONArray(listOf(card("old", "Old", "doing"))))
                        .put("next_cursor", "obsolete")
                }
                1 -> {
                    assertEquals("obsolete", body.getString("cursor"))
                    JSONObject().put("ok", false).put("rev", nextRevision)
                        .put("error", JSONObject().put("code", "stale_cursor").put("message", "Try again"))
                }
                2 -> {
                    assertFalse(body.has("cursor"))
                    response(nextRevision).put("cards", JSONArray(listOf(card("new", "New", "doing"))))
                }
                else -> error("Unexpected extra page")
            }
        }
        val snapshot = endpoint.snapshot()
        assertEquals(nextRevision, snapshot.rev)
        assertEquals(listOf("new"), snapshot.cards.map { it.id })
    }

    @Test fun replacementOnTheSameConnectionCannotPopulateTheCachedBoard() = runBlocking {
        val expected = "original-store"
        val endpoint = BoardEndpoint { command, body ->
            if (command == BoardCommand.Info) {
                assertFalse(body.has("expected_store_id"))
                response(revision).put("store_id", expected).put("interface_version", 1)
            } else {
                assertEquals(expected, body.getString("expected_store_id"))
                JSONObject().put("ok", false).put("rev", nextRevision).put("error",
                    JSONObject().put("code", "store_changed").put("message", "The Board store changed."))
            }
        }

        val store = BoardStore()
        store.connected("one", endpoint.info())
        val cached = BoardCard(card("original", "Saved board", "doing"))
        store.snapshot("one", BoardSnapshot(revision, listOf(cached)))
        val edit = store.queueNote("one", cached, "Offline note")
        val operations = listOf<suspend () -> Unit>(
            { store.snapshot("one", endpoint.snapshot()) },
            { store.changes("one", endpoint.changes(revision)) },
            { store.changes("one", endpoint.changes(revision, wait = true)) },
            { endpoint.get(cached.id) },
            { store.flush("one", endpoint) },
        )
        operations.forEach { operation ->
            val failure = runCatching { operation() }.exceptionOrNull() as BoardFailure
            assertEquals("store_changed", failure.code)
        }
        val saved = store.state.value.getValue("one")
        assertEquals(expected, saved.storeId)
        assertEquals(revision, saved.rev)
        assertEquals(listOf(cached.id), saved.cards.keys.toList())
        assertEquals(edit, saved.edits.single().token)
        assertNull(saved.edits.single().issue)
    }

    private fun response(rev: String) = JSONObject().put("ok", true).put("rev", rev)

    private fun card(id: String, title: String, status: String) = JSONObject()
        .put("id", id)
        .put("rev", revision)
        .put("title", title)
        .put("status", status)
        .put("owner", "editor")
        .put("requested", "")
        .put("created", "2026-01-02T12:00:00+00:00")
        .put("updated", "2026-01-02T12:00:00+00:00")
        .put("depends_on", JSONArray())
        .put("waiting_on", JSONArray())
        .put("links", JSONArray())
        .put("next", "")
        .put("goal", "")
        .put("state", "")
        .put("resume_notes", "")
        .put("notes", JSONArray())
        .put("extra", JSONObject())

    private companion object {
        val revision = "a".repeat(40)
        val nextRevision = "b".repeat(40)
    }
}
