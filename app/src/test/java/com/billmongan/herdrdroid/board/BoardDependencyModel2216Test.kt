package com.billmongan.herdrdroid.board

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// 2.2.16: the dependency model behind the board's "Waiting on" / "Blocking" sections,
// the waiting chip and the dependency chart. Pure functions, no Android dependencies.
class BoardDependencyModel2216Test {

    private fun card(
        id: String,
        title: String = id,
        status: String = "doing",
        owner: String = "",
        dependsOn: List<String> = emptyList(),
        waitingOn: List<String> = emptyList(),
        created: String? = null,
        updated: String? = null,
    ) = BoardCard(
        JSONObject()
            .put("id", id)
            .put("title", title)
            .put("status", status)
            .put("owner", owner)
            .put("depends_on", JSONArray(dependsOn))
            .put("waiting_on", JSONArray(waitingOn))
            .apply {
                if (created != null) put("created", created)
                if (updated != null) put("updated", updated)
            }
    )

    @Test fun dependencyIdsMergeBothListsWithoutDuplicates() {
        val c = card("a", dependsOn = listOf("b", "c"), waitingOn = listOf("c", "d"))
        assertEquals(listOf("b", "c", "d"), dependencyIds(c))
    }

    @Test fun waitingChipTextCountsStatusesOfWhatTheCardWaitsOn() {
        val cards = listOf(
            card("a", status = "waiting", waitingOn = listOf("b", "c", "d")),
            card("b", status = "waiting"),
            card("c", status = "waiting"),
            card("d", status = "review"),
        )
        val byId = cards.associateBy { it.id }
        assertEquals("Waiting on 3 cards: 2 waiting, 1 review", waitingChipText(cards.first(), byId))
        assertNull(waitingChipText(card("plain"), byId))
    }

    @Test fun dependencyRowsShowJobDependenciesAsLabels() {
        val cards = listOf(
            card("a", waitingOn = listOf("b", "job-text")),
            card("b", title = "Second", status = "review", owner = "bill"),
        )
        val rows = dependencyRows(cards.first(), cards.associateBy { it.id })
        assertEquals(2, rows.size)
        assertEquals("Second", rows[0].title)
        assertEquals("review", rows[0].status)
        assertEquals("bill", rows[0].owner)
        // An entry that names no known card is a job dependency: the text is the label.
        assertEquals("job-text", rows[1].id)
        assertEquals("job-text", rows[1].title)
        assertEquals("", rows[1].status)
    }

    @Test fun ganttLanesGroupByOwnerAndBarsRunCreatedToDoneOrNow() {
        val now = parseBoardTime("2026-01-05T00:00:00Z") ?: 1_000_000L
        val cards = listOf(
            card("a", title = "Alpha", owner = "bill", created = "2026-01-01T00:00:00Z", updated = "2026-01-02T00:00:00Z"),
            card("b", title = "Beta", owner = "bill", status = "done", created = "2026-01-01T00:00:00Z", updated = "2026-01-03T00:00:00Z"),
            card("c", title = "Gamma", owner = "amy", created = "2026-01-02T00:00:00Z"),
        )
        val chart = boardGantt(cards, now, byOwner = true)
        assertEquals(listOf("amy", "bill"), chart.lanes.map { it.label })
        // Within a lane bars are ordered by start then title.
        assertEquals(listOf("Alpha", "Beta"), chart.lanes[1].bars.map { it.title })
        // A done bar ends at its updated time; an open bar ends at now.
        assertEquals(parseBoardTime("2026-01-03T00:00:00Z"), chart.lanes[1].bars[1].endMs)
        assertEquals(now, chart.lanes[0].bars[0].endMs)
        // Fractions stay in 0..1 and the earliest bar starts at 0.
        val first = chart.lanes[1].bars[0]
        assertEquals(0f, chart.startFraction(first), 0.0001f)
        assertTrue(chart.endFraction(first) <= 1f)
        assertTrue(chart.startFraction(chart.lanes[0].bars[0]) >= 0f)
    }

    @Test fun ganttEdgesLinkCardsAndKeepJobDependenciesAsLabels() {
        val now = parseBoardTime("2026-01-05T00:00:00Z") ?: 1_000_000L
        val cards = listOf(
            card("a", waitingOn = listOf("b", "nightly-build")),
            card("b", title = "Second", created = "2026-01-01T00:00:00Z"),
        )
        val chart = boardGantt(cards, now)
        val edges = chart.edges
        assertEquals(2, edges.size)
        val toCard = edges.single { it.label == "Second" }
        assertEquals("b", toCard.toId)
        val toJob = edges.single { it.label == "nightly-build" }
        assertNull(toJob.toId)
        assertEquals("a", toJob.fromId)
    }

    @Test fun ganttByStatusGroupsOnStatusKeys() {
        val cards = listOf(
            card("a", status = "doing", created = "2026-01-01T00:00:00Z"),
            card("b", status = "done", created = "2026-01-01T00:00:00Z", updated = "2026-01-02T00:00:00Z"),
        )
        val chart = boardGantt(cards, 1_000_000L, byOwner = false)
        assertEquals(listOf("doing", "done"), chart.lanes.map { it.label })
    }
}