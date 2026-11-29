package com.billmongan.herdrdroid.board

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BoardStore2212Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    @Test fun lostCreateReceiptReplaysSameClientIdAfterRestart() = runBlocking {
        var disk: String? = null
        val original = BoardStore(save = { disk = it })
        original.connected("one", "store-one")
        val token = original.queueCreate("one", JSONObject().put("title", "Draft card"))
        var receipts = 0
        val endpoint = BoardEndpoint { command, body ->
            assertEquals(BoardCommand.Create, command)
            assertEquals(token, body.getString("client_id"))
            assertEquals("Draft card", body.getString("title"))
            if (receipts++ == 0) throw IllegalStateException("Connection lost after commit")
            accepted(card("committed"))
        }

        val interrupted = runCatching { original.flush("one", endpoint) }
        assertTrue(interrupted.isFailure)
        val restored = BoardStore(load = { disk }, save = { disk = it })
        assertEquals(token, restored.state.value.getValue("one").edits.single().token)
        restored.flush("one", endpoint)
        assertEquals(2, receipts)
        assertTrue(restored.state.value.getValue("one").edits.isEmpty())
    }

    @Test fun pendingEditsBindToTheirOriginalStore() {
        val store = BoardStore()
        assertTrue(store.connected("one", "store-one"))
        assertTrue(store.connected("two", "store-two"))
        val note = store.queueNote("one", BoardCard(card("Original", oldRev)), "Offline note")

        assertFalse(store.connected("one", "replacement"))
        assertTrue(store.connected("two", "replacement-two"))
        assertEquals("store-one", store.state.value.getValue("one").storeId)
        assertEquals(note, store.state.value.getValue("one").edits.single().token)
        assertTrue(store.state.value.getValue("two").edits.isEmpty())
    }

    @Test fun replacementKeepsQueuedEditsDiscardableButCannotReplayThem() = runBlocking {
        var disk: String? = null
        val store = BoardStore(save = { disk = it })
        store.connected("one", "original")
        val create = store.queueCreate("one", JSONObject().put("title", "Original draft"))
        val note = store.queueNote("one", BoardCard(card("Original", oldRev)), "Original note")
        store.markReplaced("one")

        val restored = BoardStore(load = { disk })
        assertTrue(restored.state.value.getValue("one").replaced)
        restored.flush("one", BoardEndpoint { _, _ -> error("Queued edit escaped its original store") })
        restored.resolve("one", create, keepPhone = true)
        assertEquals(listOf(create, note), restored.state.value.getValue("one").edits.map { it.token })
        restored.resolve("one", create, keepPhone = false)
        assertFalse(restored.connected("one", "replacement"))
        restored.resolve("one", note, keepPhone = false)
        assertTrue(restored.connected("one", "replacement"))
        assertEquals(BoardServer("replacement"), restored.state.value.getValue("one"))
    }

    @Test fun queuedEditsResumeWhenTheOriginalStoreReturns() = runBlocking {
        val store = BoardStore()
        store.connected("one", "original")
        val token = store.queueCreate("one", JSONObject().put("title", "Original draft"))
        assertFalse(store.connected("one", "replacement"))
        assertTrue(store.connected("one", "original"))
        assertFalse(store.state.value.getValue("one").replaced)
        var writes = 0
        store.flush("one", BoardEndpoint { command, body ->
            assertEquals(BoardCommand.Create, command)
            assertEquals(token, body.getString("client_id"))
            writes++
            accepted(card("Original draft"))
        })
        assertEquals(1, writes)
        assertTrue(store.state.value.getValue("one").edits.isEmpty())
    }

    @Test fun conflictPersistsAndOnlyUserResolutionCanResubmit() = runBlocking {
        var disk: String? = null
        val store = BoardStore(save = { disk = it })
        store.connected("one", "store-one")
        val oldCard = card("original", oldRev)
        val liveCard = card("server change", liveRev)
        val token = store.queueUpdate("one", BoardCard(oldCard), JSONObject().put("title", "phone change"))
        var sends = 0
        val endpoint = BoardEndpoint { command, body ->
            assertEquals(BoardCommand.Update, command)
            when (sends++) {
                0 -> {
                    assertEquals(oldRev, body.getString("base_rev"))
                    assertEquals(token, body.getString("mutation_id"))
                    JSONObject().put("ok", false)
                        .put("rev", liveRev)
                        .put("error", JSONObject().put("code", "conflict").put("message", "Card changed"))
                        .put("base", oldCard)
                        .put("current", liveCard)
                }
                else -> {
                    assertEquals(liveRev, body.getString("base_rev"))
                    assertNotEquals(token, body.getString("mutation_id"))
                    assertEquals("phone change", body.getJSONObject("set").getString("title"))
                    accepted(card("phone change"))
                }
            }
        }

        store.flush("one", endpoint)
        val restored = BoardStore(load = { disk }, save = { disk = it })
        val conflict = restored.state.value.getValue("one").edits.single()
        assertTrue(conflict.conflict)
        assertEquals("original", conflict.base?.title)
        assertEquals("server change", conflict.current?.title)
        restored.flush("one", endpoint)
        assertEquals(1, sends)

        restored.resolve("one", token, keepPhone = true)
        restored.flush("one", endpoint)
        assertEquals(2, sends)
        assertTrue(restored.state.value.getValue("one").edits.isEmpty())
    }

    @Test fun deletedCardConflictCanBeDiscardedWithoutAnyResend() = runBlocking {
        val store = BoardStore()
        store.connected("one", "store-one")
        val prior = card("original", oldRev)
        val token = store.queueUpdate("one", BoardCard(prior), JSONObject().put("title", "phone change"))
        var sends = 0
        val endpoint = BoardEndpoint { command, _ ->
            assertEquals(BoardCommand.Update, command)
            sends++
            JSONObject().put("ok", false).put("rev", liveRev)
                .put("error", JSONObject().put("code", "conflict").put("message", "Card was removed"))
                .put("base", prior).put("current", JSONObject.NULL)
        }

        store.flush("one", endpoint)
        val conflict = store.state.value.getValue("one").edits.single()
        assertTrue(conflict.conflict)
        assertEquals(null, conflict.current)
        store.resolve("one", token, keepPhone = true)
        store.flush("one", endpoint)
        assertEquals(1, sends)

        store.resolve("one", token, keepPhone = false)
        assertTrue(store.state.value.getValue("one").edits.isEmpty())
    }

    @Test fun offlineNoteThenUpdateValidatesOriginalRevisionBeforeAppendingNote() = runBlocking {
        val store = BoardStore()
        store.connected("one", "store-one")
        val note = store.queueNote("one", BoardCard(card("Original", oldRev)), "Offline note")
        val edit = store.queueUpdate("one", BoardCard(card("Original", oldRev)), JSONObject().put("title", "Changed"))
        val commands = mutableListOf<BoardCommand>()
        val endpoint = BoardEndpoint { command, body ->
            commands += command
            if (command == BoardCommand.Update) {
                assertEquals(oldRev, body.getString("base_rev"))
                assertEquals(edit, body.getString("mutation_id"))
            } else {
                assertEquals(note, body.getString("mutation_id"))
                assertEquals("Offline note", body.getString("text"))
            }
            accepted(card("Changed"))
        }

        store.flush("one", endpoint)
        assertEquals(listOf(BoardCommand.Update, BoardCommand.Note), commands)
        assertTrue(store.state.value.getValue("one").edits.isEmpty())
    }

    @Test fun offlineUpdatesAdvanceTheirBaseBeforeInterleavedNotesAndKeepNoteOrder() = runBlocking {
        val store = BoardStore()
        store.connected("one", "store-one")
        val prior = BoardCard(card("Original", oldRev))
        store.queueUpdate("one", prior, JSONObject().put("title", "Changed"))
        val firstNote = store.queueNote("one", BoardCard(card("Original", oldRev)), "First")
        store.queueUpdate("one", prior, JSONObject().put("owner", "Editor"))
        val secondNote = store.queueNote("one", BoardCard(card("Original", oldRev)), "Second")
        val revisions = mutableListOf<String>()
        val notes = mutableListOf<String>()
        val endpoint = BoardEndpoint { command, body ->
            when (command) {
                BoardCommand.Update -> revisions += body.getString("base_rev")
                BoardCommand.Note -> notes += body.getString("mutation_id")
                else -> error("Unexpected command")
            }
            accepted(card("Changed"))
        }

        store.flush("one", endpoint)
        assertEquals(listOf(oldRev, liveRev), revisions)
        assertEquals(listOf(firstNote, secondNote), notes)
        assertTrue(store.state.value.getValue("one").edits.isEmpty())
    }

    @Test fun attemptedNoteRetriesWithItsOriginalTokenAndDoesNotAdvanceSubsequentEdit() = runBlocking {
        var disk: String? = null
        val store = BoardStore(save = { disk = it })
        store.connected("one", "store-one")
        val note = store.queueNote("one", BoardCard(card("Original", oldRev)), "Offline note")
        assertTrue(runCatching {
            store.flush("one", BoardEndpoint { command, body ->
                assertEquals(BoardCommand.Note, command)
                assertEquals(note, body.getString("mutation_id"))
                error("Connection lost after commit")
            })
        }.isFailure)

        val restored = BoardStore(load = { disk }, save = { disk = it })
        assertTrue(restored.state.value.getValue("one").edits.single().attempted)
        restored.queueUpdate("one", BoardCard(card("Original", oldRev)), JSONObject().put("title", "Phone change"))
        val commands = mutableListOf<BoardCommand>()
        restored.flush("one", BoardEndpoint { command, body ->
            commands += command
            if (command == BoardCommand.Note) {
                assertEquals(note, body.getString("mutation_id"))
                accepted(card("Server change"))
            } else {
                assertEquals(oldRev, body.getString("base_rev"))
                JSONObject().put("ok", false).put("rev", liveRev)
                    .put("error", JSONObject().put("code", "conflict").put("message", "Card changed"))
                    .put("current", card("Server change")).put("base", card("Original", oldRev))
            }
        })
        assertEquals(listOf(BoardCommand.Note, BoardCommand.Update), commands)
        assertEquals("Server change", restored.state.value.getValue("one").edits.single().current?.title)
    }

    @Test fun syncTimeAndAvailabilityPersistIndependentlyOfQueuedEdits() {
        var disk: String? = null
        val store = BoardStore(save = { disk = it })
        store.connected("one", "store-one")
        store.snapshot("one", BoardSnapshot(oldRev, listOf(BoardCard(card("Original", oldRev)))), syncedAt = 100L)
        val note = store.queueNote("one", BoardCard(card("Original", oldRev)), "Offline note")
        store.changes("one", BoardChanges(liveRev, emptyList(), emptyList(), false, false), syncedAt = 200L)
        store.changes("one", BoardChanges(liveRev, emptyList(), emptyList(), false, true))
        assertEquals(200L, store.state.value.getValue("one").lastSync)
        store.markSynced("one", 300L)
        store.markUnavailable("one")

        val restored = BoardStore(load = { disk })
        val cached = restored.state.value.getValue("one")
        assertFalse(cached.available)
        assertEquals(300L, cached.lastSync)
        assertEquals("Original", cached.cards.getValue("item").title)
        assertEquals(note, cached.edits.single().token)
        assertFalse(restored.connected("one", "store-replacement"))
        assertTrue(restored.connected("one", "store-one"))
        assertTrue(restored.state.value.getValue("one").available)
    }

    @Test fun invalidatedEndpointAcknowledgesInFlightEditAndLeavesLaterEditsQueued() = runBlocking {
        val store = BoardStore()
        store.connected("one", "store-one")
        val first = store.queueCreate("one", JSONObject().put("title", "First"))
        val second = store.queueCreate("one", JSONObject().put("title", "Second"))
        var available = true
        val requests = mutableListOf<String>()
        val endpoint = BoardEndpoint { _, body ->
            requests += body.getString("client_id")
            available = false
            accepted(card("First"))
        }

        store.flush("one", endpoint) { available }
        store.flush("one", endpoint) { available }

        assertEquals(listOf(first), requests)
        assertEquals(second, store.state.value.getValue("one").edits.single().token)
    }

    @Test fun savedDraftsKeepTheCardSelectedBeforeASameIdRefresh() {
        val store = BoardStore()
        store.connected("one", "store-one")
        val first = BoardCard(card("Original", oldRev).put("incarnation", "original-card"))
        store.snapshot("one", BoardSnapshot(oldRev, listOf(first)))
        val draftCard = store.state.value.getValue("one").cards.getValue("item")
        val replacement = BoardCard(card("Replacement", liveRev).put("incarnation", "replacement-card"))
        store.changes("one", BoardChanges(liveRev, listOf(replacement), emptyList(), false, false))
        assertEquals("replacement-card", store.state.value.getValue("one").cards.getValue("item").incarnation)

        store.queueNote("one", draftCard, "Note started before refresh")
        store.queueUpdate("one", draftCard, JSONObject().put("title", "Edit started before refresh"))

        val edits = store.state.value.getValue("one").edits.associateBy(BoardEdit::kind)
        assertEquals("original-card", edits.getValue(BoardEditKind.Note).incarnation)
        assertEquals("original-card", edits.getValue(BoardEditKind.Update).incarnation)
        assertEquals(oldRev, edits.getValue(BoardEditKind.Update).rev)
    }

    @Test fun updateAndNoteRetainTheirCapturedIncarnationAcrossReplacementAndRestart() = runBlocking {
        for (kind in listOf(BoardEditKind.Update, BoardEditKind.Note)) {
            for (code in listOf("incarnation_required", "incarnation_mismatch")) {
                var disk: String? = null
                val store = BoardStore(save = { disk = it })
                store.connected("one", "store-one")
                val original = BoardCard(card("Original", oldRev).put("incarnation", "original-card"))
                val replacement = BoardCard(card("Replacement", liveRev).put("incarnation", "replacement-card"))
                store.snapshot("one", BoardSnapshot(oldRev, listOf(original)))
                store.snapshot("one", BoardSnapshot(liveRev, listOf(replacement)))
                val token = if (kind == BoardEditKind.Note) store.queueNote("one", original, "The old card")
                    else store.queueUpdate("one", original, JSONObject().put("title", "The old card"))
                val restored = BoardStore(load = { disk }, save = { disk = it })
                assertEquals("original-card", restored.state.value.getValue("one").edits.single().incarnation)
                var requests = 0
                val endpoint = BoardEndpoint { command, body ->
                    requests++
                    assertEquals(if (kind == BoardEditKind.Note) BoardCommand.Note else BoardCommand.Update, command)
                    assertEquals("original-card", body.getString("incarnation"))
                    assertEquals(token, body.getString("mutation_id"))
                    JSONObject().put("ok", false).put("current", replacement.data).put("error",
                        JSONObject().put("code", code).put("message", "The previous card is unavailable."))
                }
                restored.flush("one", endpoint)
                val again = BoardStore(load = { disk })
                val conflict = again.state.value.getValue("one").edits.single()
                assertTrue(code, conflict.conflict && conflict.hardConflict)
                assertEquals("replacement-card", conflict.current?.incarnation)
                again.resolve("one", token, keepPhone = true)
                again.flush("one", endpoint)
                assertEquals(1, requests)
                assertEquals(token, again.state.value.getValue("one").edits.single().token)
                again.resolve("one", token, keepPhone = false)
                assertTrue(again.state.value.getValue("one").edits.isEmpty())
            }
        }
    }

    @Test fun olderPersistedNoteNeverAcquiresTheCurrentCardsIncarnation() = runBlocking {
        var disk: String? = null
        val store = BoardStore(save = { disk = it })
        store.connected("one", "store-one")
        val original = BoardCard(card("Original", oldRev))
        assertEquals("legacy", original.incarnation)
        store.queueNote("one", original, "An old note")
        val persisted = JSONObject(checkNotNull(disk))
        persisted.getJSONObject("one").getJSONArray("edits").getJSONObject(0).remove("incarnation")
        val restored = BoardStore(load = { persisted.toString() })
        val replacement = BoardCard(card("Replacement", liveRev).put("incarnation", "replacement-card"))
        restored.snapshot("one", BoardSnapshot(liveRev, listOf(replacement)))
        restored.flush("one", BoardEndpoint { _, body ->
            assertFalse(body.has("incarnation"))
            JSONObject().put("ok", false).put("error", JSONObject().put("code", "incarnation_required")
                .put("message", "The card ID was reused."))
        })
        assertTrue(restored.state.value.getValue("one").edits.single().hardConflict)
    }

    @Test fun acknowledgingAnOldNoteDoesNotAdvanceAnUpdateForTheNewCard() = runBlocking {
        val store = BoardStore()
        store.connected("one", "store-one")
        val old = BoardCard(card("Old", oldRev).put("incarnation", "original-card"))
        val new = BoardCard(card("Replacement", oldRev).put("incarnation", "replacement-card"))
        store.queueNote("one", old, "Prior note")
        assertTrue(runCatching { store.flush("one", BoardEndpoint { _, _ -> error("Lost acknowledgement") }) }.isFailure)
        store.queueUpdate("one", new, JSONObject().put("title", "New card edited"))
        val requests = mutableListOf<BoardCommand>()
        store.flush("one", BoardEndpoint { command, body ->
            requests += command
            if (command == BoardCommand.Note) {
                assertEquals("original-card", body.getString("incarnation"))
                accepted(card("Old", liveRev).put("incarnation", "original-card"))
            } else {
                assertEquals(oldRev, body.getString("base_rev"))
                assertEquals("replacement-card", body.getString("incarnation"))
                accepted(card("New card edited", liveRev).put("incarnation", "replacement-card"))
            }
        })
        assertEquals(listOf(BoardCommand.Note, BoardCommand.Update), requests)
    }

    @Test fun frozenBoardPausesWritesButCanBeReadAndRetriesTheSameQueueAfterThaw() = runBlocking {
        var disk: String? = null
        val store = BoardStore(save = { disk = it })
        store.connected("one", "store-one")
        val note = store.queueNote("one", BoardCard(card("Original", oldRev)), "Phone note")
        val create = store.queueCreate("one", JSONObject().put("title", "Queued card"))
        val commands = mutableListOf<BoardCommand>()
        var frozen = true
        val endpoint = BoardEndpoint { command, request ->
            commands += command
            when (command) {
                BoardCommand.Changes -> JSONObject().put("ok", true).put("rev", liveRev).put("unchanged", true)
                BoardCommand.Note -> {
                    assertEquals(note, request.getString("mutation_id"))
                    if (frozen) frozenWriteReply()
                    else accepted(card("Original", liveRev))
                }
                BoardCommand.Create -> {
                    assertEquals(create, request.getString("client_id"))
                    accepted(card("Queued card", liveRev))
                }
                else -> error("Unexpected command")
            }
        }

        store.flush("one", endpoint)
        assertTrue(endpoint.changes(oldRev).unchanged)
        assertEquals(listOf(BoardCommand.Note, BoardCommand.Changes), commands)
        val restored = BoardStore(load = { disk })
        val queued = restored.state.value.getValue("one").edits
        assertEquals(listOf(note, create), queued.map(BoardEdit::token))
        assertTrue(queued.all { it.issue == null && !it.conflict && !it.attempted })

        assertFalse(restored.replayDueAfterWatch("one", now = 24_999, lastAttemptAt = 0))
        frozen = false
        assertTrue(restored.replayDueAfterWatch("one", now = 25_000, lastAttemptAt = 0))
        restored.flush("one", endpoint)
        assertEquals(listOf(BoardCommand.Note, BoardCommand.Changes, BoardCommand.Note, BoardCommand.Create), commands)
        assertTrue(restored.state.value.getValue("one").edits.isEmpty())
        assertFalse(restored.replayDueAfterWatch("one", now = 55_000, lastAttemptAt = 25_000))
    }

    @Test fun frozenReplayPreservesAnAttemptedNoteAndTheLaterUpdatesOriginalRevision() = runBlocking {
        var disk: String? = null
        val store = BoardStore(save = { disk = it })
        store.connected("one", "store-one")
        val original = BoardCard(card("Original", oldRev).put("incarnation", "original-card"))
        val note = store.queueNote("one", original, "Queued note")
        assertTrue(runCatching {
            store.flush("one", BoardEndpoint { command, request ->
                assertEquals(BoardCommand.Note, command)
                assertEquals(note, request.getString("mutation_id"))
                error("Connection lost before the note receipt")
            })
        }.isFailure)
        val update = store.queueUpdate("one", original, JSONObject().put("title", "Queued update"))
        val frozen = mutableListOf<BoardCommand>()
        store.flush("one", BoardEndpoint { command, request ->
            frozen += command
            assertEquals(note, request.getString("mutation_id"))
            frozenWriteReply()
        })
        assertEquals(listOf(BoardCommand.Note), frozen)

        val restored = BoardStore(load = { disk })
        val queued = restored.state.value.getValue("one").edits
        assertEquals(listOf(note, update), queued.map(BoardEdit::token))
        assertTrue(queued.first().attempted)
        assertTrue(queued.all { it.issue == null && !it.conflict })
        val replay = mutableListOf<BoardCommand>()
        restored.flush("one", BoardEndpoint { command, request ->
            replay += command
            assertEquals("original-card", request.getString("incarnation"))
            if (command == BoardCommand.Note) assertEquals(note, request.getString("mutation_id"))
            else {
                assertEquals(update, request.getString("mutation_id"))
                assertEquals(oldRev, request.getString("base_rev"))
            }
            accepted(card("Saved", liveRev).put("incarnation", "original-card"))
        })
        assertEquals(listOf(BoardCommand.Note, BoardCommand.Update), replay)
        assertTrue(restored.state.value.getValue("one").edits.isEmpty())
    }

    private fun frozenWriteReply() =
        JSONObject(checkNotNull(javaClass.getResource("/board/protocol/frozen-write.json")).readText())

    private fun accepted(card: JSONObject) = JSONObject().put("ok", true).put("rev", liveRev).put("card", card)

    private fun card(title: String, rev: String = liveRev) = JSONObject()
        .put("id", "item").put("title", title).put("status", "doing").put("rev", rev)

    private companion object {
        val oldRev = "a".repeat(40)
        val liveRev = "b".repeat(40)
    }
}
