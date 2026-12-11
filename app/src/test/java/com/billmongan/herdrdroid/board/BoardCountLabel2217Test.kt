package com.billmongan.herdrdroid.board

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class BoardCountLabel2217Test {
    @Test fun boardCountLabelReturnsCorrectSingularPluralForms() {
        assertEquals("1 card", boardCountLabel(1, "card"))
        assertEquals("0 cards", boardCountLabel(0, "card"))
        assertEquals("3 cards", boardCountLabel(3, "card"))
        assertEquals("1 task", boardCountLabel(1, "task"))
        assertEquals("2 tasks", boardCountLabel(2, "task"))
        assertEquals("0 tasks", boardCountLabel(0, "task"))
    }

    @Test fun boardColumnDescriptionUsesSingularForOneCard() {
        assertEquals("Waiting column, 1 card", boardColumnDescription("Waiting", 1))
        assertEquals("Review column, 0 cards", boardColumnDescription("Review", 0))
        assertEquals("Doing column, 3 cards", boardColumnDescription("Doing", 3))
    }

    @Test fun waitingChipNamesTheCardCount() {
        val card = BoardCard(JSONObject().put("id", "a").put("status", "waiting")
            .put("waiting_on", JSONArray().put("b").put("c").put("d")))
        val byId = mapOf(
            "b" to BoardCard(JSONObject().put("id", "b").put("status", "waiting")),
            "c" to BoardCard(JSONObject().put("id", "c").put("status", "review")),
            "d" to BoardCard(JSONObject().put("id", "d").put("status", "doing")),
        )
        assertEquals("Waiting on 3 cards: 1 waiting, 1 review, 1 doing", waitingChipText(card, byId))
        assertEquals(null, waitingChipText(BoardCard(JSONObject().put("id", "solo").put("status", "doing")), byId))
    }
}