package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardServer
import com.billmongan.herdrdroid.board.buildReleasePlan
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** hd237-release-page: the screen shows the model's counts, rows and marks, and opens a card on tap. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class ReleaseScreen237Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun card(id: String, title: String, status: String, owner: String = "", waitingOn: List<String> = emptyList()) =
        BoardCard(JSONObject().put("id", id).put("title", title).put("status", status).put("owner", owner)
            .put("waiting_on", org.json.JSONArray(waitingOn)))

    private fun plan() = buildReleasePlan(
        "2.3.7",
        mapOf("s1" to BoardServer("store", cards = mapOf(
            "a" to card("a", "[2.3.7] Done", "done"),
            "b" to card("b", "[2.3.7] Blocked", "blocked", waitingOn = listOf("c")),
            "c" to card("c", "[2.3.7] Needs user", "waiting-on-user", owner = "w1:p1"),
        ))),
    ) { _, _ -> false }

    @Test fun countsAndRowsComeFromThePlan() {
        rule.setContent {
            ReleaseScreen(
                releases = listOf("2.3.6", "2.3.7"), selected = "2.3.7", onSelect = {}, plan = plan(),
                age = "Updated 10:00", onRefresh = {}, onOpen = { _, _ -> }, onBack = {},
            )
        }
        rule.onNodeWithTag("release-counts").assertIsDisplayed()
        rule.onNodeWithText("1 of 3 done - 1 blocked - 1 needs you").assertIsDisplayed()
        rule.onNodeWithTag("release-row-c").assertIsDisplayed()
        // The row is clickable, so its marks merge into the row's semantics node; read the unmerged tree.
        rule.onNodeWithTag("release-needs-you-c", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("release-blocker-b", useUnmergedTree = true).assertExists()
    }

    @Test fun tappingARowOpensThatCard() {
        var opened: Pair<String, String>? = null
        rule.setContent {
            ReleaseScreen(
                releases = listOf("2.3.7"), selected = "2.3.7", onSelect = {}, plan = plan(),
                age = null, onRefresh = {}, onOpen = { server, id -> opened = server to id }, onBack = {},
            )
        }
        rule.onNodeWithTag("release-row-b").performClick()
        assertEquals("s1" to "b", opened)
    }

    @Test fun noReleasesIsAPlainSentence() {
        rule.setContent {
            ReleaseScreen(releases = emptyList(), selected = "", onSelect = {}, plan = null, age = null,
                onRefresh = {}, onOpen = { _, _ -> }, onBack = {})
        }
        rule.onNodeWithTag("release-empty").assertIsDisplayed()
        rule.onNodeWithText("No releases on this board.").assertIsDisplayed()
    }

    @Test fun aReleaseWithNoCardsIsAPlainSentence() {
        rule.setContent {
            ReleaseScreen(releases = listOf("2.3.7"), selected = "2.3.7", onSelect = {}, plan = null, age = null,
                onRefresh = {}, onOpen = { _, _ -> }, onBack = {})
        }
        rule.onNodeWithText("No cards for 2.3.7.").assertIsDisplayed()
    }

    @Test fun backFromACardReturnsToTheReleaseAndThenToTheBoards() {
        val cards = mapOf("s1" to BoardServer("store", cards = listOf("a" to "First", "b" to "Second")
            .associate { (id, title) -> id to card(id, "[2.3.7] $title", "doing") }))
        rule.setContent {
            BoardScreen(
                servers = listOf(BoardSource("s1", "Server one", true)), state = cards,
                onMenu = {}, onBack = {}, onRefresh = {}, onDetail = { _, _ -> null }, onCreate = { _, _ -> },
                onEdit = { _, _, _ -> }, onNote = { _, _, _ -> }, onResolve = { _, _, _ -> },
                releaseNames = listOf("2.3.7"), releaseSelected = "2.3.7",
                releasePlan = buildReleasePlan("2.3.7", cards) { _, _ -> false },
            )
        }
        rule.onNodeWithTag("board-release").performClick()
        rule.onNodeWithTag("release-row-b").performClick()
        rule.onNodeWithTag("release-screen").assertDoesNotExist()
        rule.onNodeWithText("Back to release").performClick()
        rule.onNodeWithTag("release-screen").assertIsDisplayed()
        rule.onNodeWithTag("release-close").performClick()
        rule.onNodeWithTag("release-screen").assertDoesNotExist()
    }
}
