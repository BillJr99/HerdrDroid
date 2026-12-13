package com.billmongan.herdrdroid.board

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// 2.2.12 saved the status "waiting-on-bill". The plugin keeps its head on upgrade and answers "unchanged",
// so the app itself must show and filter a decoded legacy card as "waiting-on-user".
@RunWith(RobolectricTestRunner::class)
class BoardLegacyStatus2213Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    @Test fun aDecodedLegacyCardHasTheCurrentStatus() {
        val card = BoardCard(card("old", "waiting-on-bill"))

        assertEquals("waiting-on-user", card.status)
        assertEquals("waiting-on-user", card.data.getString("status"))
        assertEquals("doing", BoardCard(card("other", "doing")).status)
    }

    @Test fun aNetworkSnapshotWithTheLegacyStatusIsNormalized() = runBlocking {
        val endpoint = BoardEndpoint(BoardTransport { _, _ ->
            JSONObject().put("ok", true).put("rev", REV).put("next_cursor", JSONObject.NULL)
                .put("cards", JSONArray(listOf(card("old", "waiting-on-bill"))))
        })

        assertEquals(listOf("waiting-on-user"), endpoint.snapshot().cards.map { it.status })
    }

    @Test fun aRestoredCacheAtTheSameRevisionShowsTheCardAsWaitingOnUser() {
        var disk: String? = null
        val original = BoardStore(save = { disk = it })
        original.connected("one", "store-one")
        original.snapshot("one", BoardSnapshot(REV, listOf(BoardCard(card("old", "doing")))))
        // The cache a 2.2.12 app wrote: the legacy status in the saved JSON.
        val legacy = JSONObject(disk!!)
        legacy.getJSONObject("one").getJSONArray("cards").getJSONObject(0).put("status", "waiting-on-bill")

        val restored = BoardStore(load = { legacy.toString() }, save = { disk = it })
        // The plugin keeps the head, so it answers unchanged and the app only updates its sync time.
        restored.markSynced("one", 5L)

        val shown = restored.state.value.getValue("one").cards.values
            .filter { it.status == "waiting-on-user" }
        assertEquals(listOf("old"), shown.map { it.id })
        assertTrue(restored.state.value.getValue("one").cards.values.none { it.status == "waiting-on-bill" })
        assertFalse(disk!!.contains("waiting-on-bill"))
    }

    @Test fun aQueuedEditFromThe2212AppUsesTheCurrentStatus() {
        val raw = JSONObject().put("token", "t").put("kind", "Update").put("id", "old")
            .put("fields", JSONObject().put("status", "waiting-on-bill")).put("attempted", false)

        assertEquals("waiting-on-user", BoardEdit.parse(raw).fields.getString("status"))
    }

    private fun card(id: String, status: String) = JSONObject()
        .put("id", id).put("rev", REV).put("title", id).put("status", status).put("owner", "")
        .put("depends_on", JSONArray()).put("waiting_on", JSONArray()).put("links", JSONArray()).put("notes", JSONArray())

    private companion object { val REV = "a".repeat(40) }
}
