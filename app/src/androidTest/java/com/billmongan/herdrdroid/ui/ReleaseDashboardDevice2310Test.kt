package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardServer
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test

class ReleaseDashboardDevice2310Test {
    @get:Rule val rule = createComposeRule()

    @Test fun pickRepositoryAndCheckOnlyItsEvidence() {
        fun feature(name: String) = BoardCard(JSONObject().put("id", name).put("repo", "demo/$name")
            .put("title", "Feature $name").put("status", "blocked").put("review", "Pending"))
        val cards = listOf(feature("alpha"), feature("beta")).associateBy { it.id }
        val boards = mapOf("desk" to BoardServer("demo", loaded = true, cards = cards))
        rule.setContent {
            ReleaseDashboard(boards, mapOf("desk" to "Desk"), {}, { DashboardEvidence("v2", "main · success") })
        }
        rule.onNodeWithTag("dashboard-repo").performClick()
        rule.onNodeWithTag("dashboard-repo-demo/beta").performClick()
        rule.onNodeWithText("Feature beta").assertExists()
        rule.onNodeWithText("Feature alpha").assertDoesNotExist()
        rule.onNodeWithText("Latest release: Unknown").assertExists()
        rule.onNodeWithTag("dashboard-check").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Latest release: v2").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("CI: main · success").assertExists()
        rule.onNodeWithTag("dashboard-repo").performClick()
        rule.onNodeWithTag("dashboard-repo-demo/alpha").performClick()
        rule.onNodeWithText("Latest release: Unknown").assertExists()
        rule.onNodeWithText("Feature beta").assertDoesNotExist()
    }

    @Test fun discoverFromNamesIncludingDoneCardsAndCheckAnotherRepository() {
        val cards = listOf("alpha", "beta").associateWith { name ->
            BoardCard(JSONObject().put("id", "task-$name").put("title", "Ship $name").put("status", "done"))
        }
        val boards = mapOf("desk" to BoardServer("demo", loaded = true, cards = cards))
        rule.setContent {
            ReleaseDashboard(boards, mapOf("desk" to "Desk"), {}, { DashboardEvidence(release = it) },
                { listOf("demo/alpha", "demo/beta", "demo/unused") })
        }
        rule.onNodeWithTag("dashboard-find").performClick()
        rule.onNodeWithTag("dashboard-load").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("demo/alpha").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("dashboard-repo").performClick()
        rule.onNodeWithTag("dashboard-repo-demo/unused").assertDoesNotExist()
        rule.onNodeWithTag("dashboard-repo-demo/beta").performClick()
        rule.onNodeWithText("Saved boards · 1 of 1 done").assertExists()
        rule.onNodeWithTag("dashboard-check").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Latest release: demo/beta").fetchSemanticsNodes().isNotEmpty() }
    }
}
