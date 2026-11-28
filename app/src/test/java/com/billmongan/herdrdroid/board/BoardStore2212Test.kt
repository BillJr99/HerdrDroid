package com.billmongan.herdrdroid.board

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BoardStore2212Test {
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
        val note = store.queueNote("one", "item", "Offline note")

        assertFalse(store.connected("one", "replacement"))
        assertTrue(store.connected("two", "replacement-two"))
        assertEquals("store-one", store.state.value.getValue("one").storeId)
        assertEquals(note, store.state.value.getValue("one").edits.single().token)
        assertTrue(store.state.value.getValue("two").edits.isEmpty())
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

    private fun accepted(card: JSONObject) = JSONObject().put("ok", true).put("rev", liveRev).put("card", card)

    private fun card(title: String, rev: String = liveRev) = JSONObject()
        .put("id", "item").put("title", title).put("status", "doing").put("rev", rev)

    private companion object {
        val oldRev = "a".repeat(40)
        val liveRev = "b".repeat(40)
    }
}
