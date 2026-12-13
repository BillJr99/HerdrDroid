package com.billmongan.herdrdroid.board

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// A card whose status the app does not list (a newer plugin's value) must still load, keep its
// status text unchanged, and sort into the list without an error.
@RunWith(RobolectricTestRunner::class)
class BoardUnknownStatus2213Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    @Test fun cardWithAnUnlistedStatusStaysVisible() = runBlocking {
        val endpoint = BoardEndpoint(BoardTransport { _, _ ->
            JSONObject().put("ok", true).put("rev", REV).put("next_cursor", JSONObject.NULL).put(
                "cards",
                JSONArray(listOf(card("known", "doing"), card("new", "status-from-the-future"), card("user", "waiting-on-user"))),
            )
        })

        val snapshot = endpoint.snapshot()

        assertEquals(listOf("known", "new", "user"), snapshot.cards.map { it.id })
        assertEquals("status-from-the-future", snapshot.cards[1].status)
        // The same ordering the Board screen applies to its list.
        val sorted = snapshot.cards.sortedWith(compareBy<BoardCard> { boardStatuses.indexOf(it.status) }.thenBy { it.title.lowercase() })
        assertEquals(3, sorted.size)
        assertEquals(snapshot.cards.map { it.id }.toSet(), sorted.map { it.id }.toSet())
    }

    private fun card(id: String, status: String) = JSONObject()
        .put("id", id).put("rev", REV).put("title", id).put("status", status).put("owner", "")
        .put("depends_on", JSONArray()).put("waiting_on", JSONArray()).put("links", JSONArray()).put("notes", JSONArray())

    private companion object { val REV = "a".repeat(40) }
}
