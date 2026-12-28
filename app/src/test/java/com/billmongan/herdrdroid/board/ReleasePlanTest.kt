package com.billmongan.herdrdroid.board

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** hd237-release-page: the release page reads only the board; these tests hold the model to that. */
class ReleasePlanTest {

    private fun card(id: String, title: String, status: String = "doing", owner: String = "",
                     waitingOn: List<String> = emptyList(), build: String? = null, notes: List<JSONObject> = emptyList()) =
        BoardCard(JSONObject().put("id", id).put("title", title).put("status", status).put("owner", owner)
            .put("waiting_on", JSONArray(waitingOn)).apply {
                build?.let { put("build", it) }
                if (notes.isNotEmpty()) put("notes", JSONArray(notes))
            })

    private fun boards(vararg cards: BoardCard) =
        mapOf("s1" to BoardServer("store", cards = cards.associateBy { it.id }))

    @Test fun aReleaseIsTheTagAtTheStartOfTheTitle() {
        assertEquals("2.3.7", releaseTag("[2.3.7] Needs you list"))
        assertEquals("2.3.7", releaseTag("  [2.3.7] Spaces before the tag"))
        assertNull(releaseTag("2.3.7 without brackets"))
        // Only the tag at the start counts; a second bracket later in the title is plain text.
        assertEquals("unused", releaseTag("[unused] other [2.3.7]"))
    }

    @Test fun releasesComeFromTheTitlesOnceEach() {
        val plan = boards(card("a", "[2.3.7] one"), card("b", "[2.3.7] two"), card("c", "[2.3.6] old"),
            card("d", "[2.3.10] next"))
        assertEquals("newest first, by number", listOf("2.3.10", "2.3.7", "2.3.6"), releaseNames(plan))
    }

    @Test fun countsBlockedAndNeedYou() {
        val plan = buildReleasePlan("2.3.7", boards(
            card("a", "[2.3.7] done", status = "done"),
            card("b", "[2.3.7] blocked", status = "blocked"),
            card("c", "[2.3.7] working", status = "doing", owner = "w1:p1"),
            card("d", "[2.3.7] user", status = "waiting-on-user"),
            card("e", "[2.3.6] other", status = "done"),
        )) { _, _ -> false }
        assertEquals(4, plan.total)
        assertEquals(1, plan.done)
        assertEquals(1, plan.blocked)
        // The waiting-on-user card needs you from its own status; the others do not.
        assertEquals(1, plan.needsYouCount)
        assertEquals(listOf("d", "b", "c", "a"), plan.rows.map { it.cardId })
    }

    @Test fun aNeedsYouPredicateIsReadPerCard() {
        val plan = buildReleasePlan("2.3.7", boards(
            card("a", "[2.3.7] owner busy", owner = "w1:p1"),
            card("b", "[2.3.7] nobody", owner = "w1:p9"),
        )) { _, card -> card.id == "a" }
        assertEquals(1, plan.needsYouCount)
        assertEquals(true, plan.rows.first { it.cardId == "a" }.needsYou)
    }

    @Test fun theBlockerIsTheTitleOfTheCardItWaitsOn() {
        val plan = buildReleasePlan("2.3.7", boards(
            card("a", "[2.3.7] waits", waitingOn = listOf("b", "gone")),
            card("b", "[2.3.7] earlier"),
        )) { _, _ -> false }
        val row = plan.rows.first { it.cardId == "a" }
        assertEquals("earlier, gone", row.blocker)
        assertEquals("waits", row.title)
        assertNull(plan.rows.first { it.cardId == "b" }.blocker)
    }

    @Test fun aFinishedCardBlocksNothingAndServersKeepTheirOwnIds() {
        val one = boards(card("a", "[2.3.7] a", waitingOn = listOf("x", "y")), card("x", "Here"), card("y", "Ready", status = "done"))
        val two = mapOf("s2" to BoardServer("other", cards = mapOf("x" to card("x", "Elsewhere", status = "done"))))
        assertEquals("Here", buildReleasePlan("2.3.7", one + two) { _, _ -> false }.rows.single().blocker)
    }

    @Test fun stateIsTheWordNotTheKey() {
        val plan = buildReleasePlan("2.3.7", boards(card("a", "[2.3.7] x", status = "waiting-on-user"))) { _, _ -> false }
        assertEquals("Needs User", plan.rows.single().state)
    }

    @Test fun aBuildComesFromAFieldOrNoteAndOtherwiseThereIsNone() {
        val field = buildReleasePlan("2.3.7", boards(card("a", "[2.3.7] a", build = "green on 12f3"))) { _, _ -> false }
        assertEquals("green on 12f3", field.rows.single().build)
        val note = buildReleasePlan("2.3.7",
            boards(card("b", "[2.3.7] b", notes = listOf(JSONObject().put("build", "red: no tests"))))) { _, _ -> false }
        assertEquals("red: no tests", note.rows.single().build)
        val none = buildReleasePlan("2.3.7", boards(card("c", "[2.3.7] c"))) { _, _ -> false }
        assertNull(none.rows.single().build)
    }

    @Test fun rowsAreOrderedNeedsYouBlockedWorkWaitingDone() {
        val plan = buildReleasePlan("2.3.7", boards(
            card("done", "[2.3.7] d", status = "done"),
            card("wait", "[2.3.7] w", status = "waiting"),
            card("work", "[2.3.7] k", status = "review"),
            card("block", "[2.3.7] b", status = "blocked"),
            card("back", "[2.3.7] l", status = "backlog"),
        )) { server, card -> card.id == "work" }
        assertEquals(listOf("work", "block", "wait", "back", "done"), plan.rows.map { it.cardId })
    }
}
