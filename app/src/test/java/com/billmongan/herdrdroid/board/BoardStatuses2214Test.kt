package com.billmongan.herdrdroid.board

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

// the user, 2026-12-04: the board has no todo column and one waiting-on-user status. The
// app's list must equal the plugin's board states, in column order.
class BoardStatuses2214Test {
    @Test fun boardStatusesAreTheBoardStatesInColumnOrder() {
        assertEquals(
            listOf("backlog", "doing", "review", "waiting", "waiting-on-user", "blocked", "done"),
            boardStatuses,
        )
        assertFalse("todo" in boardStatuses)
        assertFalse("waiting-on-bill" in boardStatuses)
    }

    @Test fun aCardStoredAsTodoReadsAndFiltersAsBacklog() {
        val card = BoardCard(JSONObject().put("id", "old").put("status", LEGACY_TODO_STATUS))
        assertEquals("backlog", card.status)
        assertEquals("Backlog", boardStatusLabel(card.status))
    }
}
