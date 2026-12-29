package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardDetail
import com.billmongan.herdrdroid.board.BoardServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.13: the Board shows one column per status in a sideways-scrolling row of cards. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h900dp")
class BoardColumnsUiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun card(id: String, title: String, status: String, owner: String = "claude") = BoardCard(
        JSONObject().put("id", id).put("title", title).put("status", status).put("owner", owner)
            .put("next", "Do the next thing").put("updated", "2026-11-30T10:15:00")
            .put("rev", "a".repeat(40)).put("incarnation", "i1"),
    )

    private val cards = listOf(
        card("a", "Alpha", "backlog"), card("b", "Bravo", "doing"), card("c", "Charlie", "doing"),
        card("d", "Delta", "blocked"), card("e", "Echo", "done"),
    )

    private fun show(columns: Boolean = true, onColumns: (Boolean) -> Unit = {}, opened: MutableList<String> = mutableListOf()) {
        rule.setContent {
            BoardScreen(
                servers = listOf(BoardSource("one", "First", online = true)),
                state = mapOf("one" to BoardServer("store", loaded = true, cards = cards.associateBy { it.id })),
                onMenu = {}, onBack = {}, onRefresh = {},
                onDetail = { _, id -> opened += id; cards.firstOrNull { it.id == id }?.let { BoardDetail(it, emptyList(), emptyList(), emptyList()) } },
                onCreate = { _, _ -> }, onEdit = { _, _, _ -> }, onNote = { _, _, _ -> }, onResolve = { _, _, _ -> },
                columns = columns, onColumns = onColumns,
            )
        }
    }

    private fun showPlan(columns: Boolean) {
        cards.first().data.put("goal", "Publish the build")
            .put("last_note", JSONObject().put("text", "Emulator passed"))
            .put("extra", JSONObject().put("coordinator", "lead").put("reason", "Awaiting tests")
                .put("release_criteria", "Green suite").put("review_due", "2020-01-01T00:00:00Z")
                .put("done_test", "Check output").put("job", "kept"))
        show(columns = columns)
        for (text in listOf("Goal: Publish the build", "Card coordinator: lead", "Reason: Awaiting tests",
                "Release criteria: Green suite", "Done when: Check output", "Latest note: Emulator passed")) {
            rule.onNodeWithText(text, useUnmergedTree = true).assertExists()
        }
        rule.onNodeWithText("Review overdue:", substring = true, useUnmergedTree = true).assertExists()
    }

    @Test fun columnsShowPlanAndReview() = showPlan(true)

    @Test fun listShowsPlanAndReview() = showPlan(false)

    @Test fun columnsRenderWithCountsInPluginOrder() {
        show()
        rule.onNodeWithTag("board-columns").assertExists()
        rule.onNodeWithTag("board-column-count-backlog").assertTextEquals("1 card")
        rule.onNodeWithTag("board-column-count-doing").assertTextEquals("2 cards")
        rule.onNodeWithText("Bravo").assertExists()
        rule.onAllNodesWithText("Next: Do the next thing")[0].assertExists()
    }

    @Test fun scrollingSidewaysReachesTheLastColumn() {
        show()
        rule.onNodeWithTag("board-columns").performScrollToNode(hasTestTag("board-column-done"))
        rule.onNodeWithTag("board-column-count-done").assertTextEquals("1 card")
        rule.onNodeWithTag("board-card-e").assertIsDisplayed()
    }

    @Test fun tappingACardOpensItsDetail() {
        show()
        rule.onNodeWithTag("board-card-b").performClick()
        rule.onNodeWithText("Back to boards").assertExists()
        rule.onNodeWithText("Next: Do the next thing").assertExists()
    }

    @Test fun toggleSwitchesToTheListAndReportsTheChoice() {
        val choices = mutableListOf<Boolean>()
        show(onColumns = { choices += it })
        rule.onNodeWithTag("board-view-toggle").assertTextEquals("List view").performClick()
        rule.onAllNodesWithTag("board-columns").assertCountEquals(0)
        rule.onNodeWithText("Alpha").assertExists()
        rule.onNodeWithTag("board-view-toggle").assertTextEquals("Column view")
        assertEquals(listOf(false), choices)
    }

    @Test fun listViewIsReachableWhenColumnsAreOff() {
        show(columns = false)
        rule.onAllNodesWithTag("board-columns").assertCountEquals(0)
        rule.onNodeWithText("Echo").assertExists()
    }

    @Test fun theChoiceIsRemembered() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertTrue(BoardViewPrefs.columns(app))
        BoardViewPrefs.setColumns(app, false)
        assertFalse(BoardViewPrefs.columns(app))
        BoardViewPrefs.setColumns(app, true)
        assertTrue(BoardViewPrefs.columns(app))
    }

    @Test fun unknownStatusesGetTheirOwnColumnAfterTheKnownOnes() {
        val entries = listOf(card("x", "X", "weird"), card("y", "Y", "done")).map { BoardColumnEntry("one", null, it, false) }
        assertEquals(listOf("done", "weird"), boardColumnStatuses(entries))
    }

    @Test fun identicalCardsOnTwoServersHaveDistinctDescriptionsAndOpenTheirOwnRecord() {
        val opened = mutableListOf<String>()
        val one = card("p1", "Same title", "doing")
        val two = card("p2", "Same title", "doing")
        rule.setContent {
            BoardScreen(
                servers = listOf(BoardSource("one", "First", online = true), BoardSource("two", "Second", online = true)),
                state = mapOf(
                    "one" to BoardServer("store", loaded = true, cards = mapOf(one.id to one)),
                    "two" to BoardServer("store", loaded = true, cards = mapOf(two.id to two)),
                ),
                onMenu = {}, onBack = {}, onRefresh = {},
                onDetail = { s, id -> opened += "$s:$id"; BoardDetail(if (id == "p1") one else two, emptyList(), emptyList(), emptyList()) },
                onCreate = { _, _ -> }, onEdit = { _, _, _ -> }, onNote = { _, _, _ -> }, onResolve = { _, _, _ -> },
                columns = true, onColumns = {},
            )
        }
        fun desc(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()
        val d1 = desc("board-card-p1")
        val d2 = desc("board-card-p2")
        assertTrue(d1, d1.contains("First"))
        assertTrue(d2, d2.contains("Second"))
        assertTrue(d1 != d2)
        rule.onNodeWithTag("board-card-p2").performClick()
        rule.onNodeWithText("Back to boards").assertExists()
        assertEquals(listOf("two:p2"), opened)
    }
}
