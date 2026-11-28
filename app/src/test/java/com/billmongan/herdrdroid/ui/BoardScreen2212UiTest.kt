package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardDetail
import com.billmongan.herdrdroid.board.BoardServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1100dp")
class BoardScreen2212UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun pullingOnTheListRefreshesAllThenOnlyTheSelectedBoard() {
        val refreshes = mutableListOf<List<String>>()
        val first = card("sketch", "Sketch layout", "doing")
        val second = card("review", "Review layout", "review")
        val done = card("complete", "Build layout", "done")
        rule.setContent {
            BoardScreen(
                servers = listOf(BoardSource("one", "First"), BoardSource("two", "Second")),
                state = mapOf(
                    "one" to BoardServer("first-store", cards = mapOf(first.id to first)),
                    "two" to BoardServer("second-store", cards = mapOf(second.id to second, done.id to done)),
                ),
                onMenu = {}, onBack = {}, onRefresh = { refreshes += it },
                onDetail = { _, _ -> null }, onCreate = { _, _ -> },
                onEdit = { _, _, _ -> }, onNote = { _, _, _ -> }, onResolve = { _, _, _ -> },
            )
        }

        rule.onNodeWithText(first.title).assertExists()
        rule.onNodeWithText(second.title).assertExists()
        rule.onNodeWithTag("board-list").performTouchInput { swipeDown() }
        rule.runOnIdle { assertEquals(listOf(setOf("one", "two")), refreshes.map { it.toSet() }) }

        rule.onNodeWithTag("board-server-two").performClick()
        rule.onNodeWithText(first.title).assertDoesNotExist()
        rule.onNodeWithText(second.title).assertExists()
        rule.onNodeWithTag("board-list").performTouchInput { swipeDown() }
        rule.runOnIdle { assertEquals(listOf(setOf("one", "two"), setOf("two")), refreshes.map { it.toSet() }) }

        rule.onNodeWithTag("board-status-filter").performClick()
        rule.onNodeWithText("Doing").performClick()
        rule.onNodeWithText(done.title).assertDoesNotExist()
        rule.onNodeWithTag("board-status-filter").performClick()
        rule.onNodeWithText("Done").performClick()
        rule.onNodeWithText(second.title).assertDoesNotExist()
        rule.onNodeWithText(done.title).assertExists()
    }

    @Test fun tappingADependentOpensItsDetailOnTheSameBoard() {
        val opened = mutableListOf<Pair<String, String>>()
        val primary = card("sketch", "Sketch layout", "doing")
        val dependent = card("review", "Review the layout", "review")
        dependent.data.put("depends_on", JSONArray(listOf(primary.id)))
        val details = mapOf(
            primary.id to BoardDetail(primary, listOf(dependent), emptyList()),
            dependent.id to BoardDetail(dependent, emptyList(), emptyList()),
        )
        rule.setContent {
            BoardScreen(
                servers = listOf(BoardSource("one", "First", online = true)),
                state = mapOf("one" to BoardServer("first-store", cards = mapOf(primary.id to primary))),
                onMenu = {}, onBack = {}, onRefresh = {},
                onDetail = { server, id ->
                    opened += server to id
                    details[id]
                },
                onCreate = { _, _ -> }, onEdit = { _, _, _ -> },
                onNote = { _, _, _ -> }, onResolve = { _, _, _ -> },
            )
        }

        rule.onNodeWithText(primary.title).performClick()
        rule.onNodeWithText(dependent.title, substring = true).performClick()
        rule.runOnIdle {
            assertEquals(listOf("one" to primary.id, "one" to dependent.id), opened)
        }
    }

    @Test fun aLiveUnlinkRemovesTheDependentWithoutChangingTheOpenCard() {
        val primary = card("sketch", "Sketch layout", "doing")
        val dependent = card("review", "Review the layout", "review")
        dependent.data.put("depends_on", JSONArray(listOf(primary.id)))
        val current = mutableStateOf(BoardServer("first-store", loaded = true,
            cards = listOf(primary, dependent).associateBy(BoardCard::id)))
        rule.setContent {
            BoardScreen(
                servers = listOf(BoardSource("one", "First", online = true)),
                state = mapOf("one" to current.value),
                onMenu = {}, onBack = {}, onRefresh = {},
                onDetail = { _, _ -> BoardDetail(primary, listOf(dependent), emptyList()) },
                onCreate = { _, _ -> }, onEdit = { _, _, _ -> }, onNote = { _, _, _ -> }, onResolve = { _, _, _ -> },
            )
        }
        rule.onNodeWithText(primary.title).performClick()
        rule.onNodeWithText(dependent.title).assertExists()
        rule.runOnIdle {
            current.value = current.value.copy(cards = current.value.cards +
                (dependent.id to card(dependent.id, dependent.title, dependent.status)))
        }
        rule.onNodeWithText(dependent.title).assertDoesNotExist()
        rule.onNodeWithText(primary.title).assertExists()
    }

    private fun card(id: String, title: String, status: String) = BoardCard(
        JSONObject().put("id", id).put("title", title).put("status", status).put("owner", "editor"),
    )
}
