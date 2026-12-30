package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardDetail
import com.billmongan.herdrdroid.board.BoardServer
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1100dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BoardDispatchFields2310Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    /** The released BoardProgress renders review_due as a short local date-time, not the raw ISO instant. */
    private fun reviewDue(iso: String) = java.text.DateFormat.getDateTimeInstance(
        java.text.DateFormat.SHORT, java.text.DateFormat.SHORT,
    ).format(java.util.Date.from(java.time.Instant.parse(iso)))

    @Test fun aDispatchCardShowsReasonCriteriaAndReviewDue() {
        val card = BoardCard(JSONObject()
            .put("id", "dispatch-1").put("title", "Recover the dispatch board").put("status", "doing").put("owner", "pi")
            .put("extra", JSONObject()
                .put("reason", "the dispatch board lost its sync")
                .put("release_criteria", "all tests pass")
                .put("review_due", "2030-01-05T12:00:00Z")))
        rule.setContent { Board(listOf(card)) }
        rule.onNodeWithText(card.title).performClick()
        rule.onNodeWithText("Reason: the dispatch board lost its sync").assertExists()
        rule.onNodeWithText("Release criteria: all tests pass").assertExists()
        rule.onNodeWithText("Review due: " + reviewDue("2030-01-05T12:00:00Z")).assertExists()
    }

    @Test fun aPlainCardFallsBackToNextAndDoneTest() {
        val card = BoardCard(JSONObject()
            .put("id", "plain-1").put("title", "Keep the plain card working").put("status", "doing").put("owner", "pi")
            .put("next", "write the fixture")
            .put("done_test", "all tests pass"))
        rule.setContent { Board(listOf(card)) }
        rule.onNodeWithText(card.title).performClick()
        rule.onNodeWithText("Next: write the fixture").assertExists()
        rule.onNodeWithText("Done when: all tests pass").assertExists()
        rule.onNodeWithText("Reason:", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Release criteria:", substring = true).assertDoesNotExist()
    }

    @Test fun aDispatchCardWithoutReviewDueHidesTheLine() {
        val card = BoardCard(JSONObject()
            .put("id", "partial-1").put("title", "A partial dispatch card").put("status", "doing").put("owner", "pi")
            .put("extra", JSONObject().put("reason", "only a reason").put("done_test", "tests pass")
                .put("review_due", "  ").put("custom", "keep this")))
        rule.setContent { Board(listOf(card)) }
        rule.onNodeWithText(card.title).performClick()
        rule.onNodeWithText("Reason: only a reason").assertExists()
        rule.onNodeWithText("Done when: tests pass").assertExists()
        rule.onNodeWithText("Additional fields: " + JSONObject().put("custom", "keep this")).assertExists()
        rule.onNodeWithText("Review due:", substring = true).assertDoesNotExist()
    }

    @Test fun reasonAndNextStepRemainDistinct() {
        val card = BoardCard(JSONObject()
            .put("id", "mixed-1").put("title", "A card with both").put("status", "doing").put("owner", "pi")
            .put("next", "old next")
            .put("done_test", "old done test")
            .put("extra", JSONObject().put("reason", "new reason")))
        rule.setContent { Board(listOf(card)) }
        rule.onNodeWithText(card.title).performClick()
        rule.onNodeWithText("Reason: new reason").assertExists()
        rule.onNodeWithText("Next: old next").assertExists()
        rule.onNodeWithText("Done when: old done test").assertExists()
    }

    @androidx.compose.runtime.Composable
    private fun Board(cards: List<BoardCard>) = BoardScreen(
        servers = listOf(BoardSource("one", "First", online = true)),
        state = mapOf("one" to BoardServer("sample-board", cards = cards.associateBy(BoardCard::id))),
        onMenu = {}, onBack = {}, onRefresh = {},
        onDetail = { _, id -> cards.firstOrNull { it.id == id }?.let { BoardDetail(it, emptyList(), emptyList(), emptyList()) } },
        onCreate = { _, _ -> }, onEdit = { _, _, _ -> }, onNote = { _, _, _ -> }, onResolve = { _, _, _ -> },
    )
}
