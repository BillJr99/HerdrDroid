package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardServer
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.QuestionSource
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ReplyDestination2310Test {
    @get:Rule val rule = createComposeRule()

    @Test fun firstReplyGoesOnlyToTheServerWithSharedBlockers() {
        val now = System.currentTimeMillis()
        val pane = Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = "garden")
        fun question(server: String, age: Long) = QuestionEntry(
            QuestionSource(server, server, server == "Desk", pane), EntryState.READY, now - age,
            Prompt("Use the smaller layout?", listOf(Choice("Yes", "1", false), Choice("No", "2", false)), selected = "1"),
            target = Any(),
        )
        fun task(id: String, owner: String) = BoardCard(JSONObject().put("id", id).put("owner", owner)
            .put("status", if (id == "layout") "waiting-on-user" else "waiting")
            .put("depends_on", if (id == "layout") JSONArray() else JSONArray().put("layout")))
        val cards = listOf(task("layout", "garden"), task("a", "builder"), task("b", "tester"))
        val board = BoardServer("demo", cards = cards.associateBy { it.id }, loaded = true, lastSync = now)
        val replies = mutableListOf<String>()
        rule.setContent {
            Column {
                QuestionsList(
                    listOf(question("Desk", 60_000), question("Laptop", 5_000)), now,
                    boards = mapOf("Laptop" to board), sending = { false }, onOpen = {}, onPress = { _, _ -> },
                    onChoice = { entry, _, choice -> replies += entry.source.serverId + choice.keys },
                    onKey = { _, _, _ -> }, onType = { _, _, _ -> }, onReconnect = {},
                )
            }
        }
        rule.onNodeWithText("2 agents waiting on layout").assertIsDisplayed()
        rule.onNodeWithText("Reply to garden on Laptop").assertIsDisplayed()
        rule.onAllNodesWithText("No")[0].performClick()
        rule.runOnIdle { assertEquals(listOf("Laptop2"), replies) }
    }
}
