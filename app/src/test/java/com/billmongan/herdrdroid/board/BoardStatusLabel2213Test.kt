package com.billmongan.herdrdroid.board

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardStatusLabel2213Test {
    @Test fun waitingOnUserShowsAsNeedsUserAndTheOtherWaitsStayDistinct() {
        assertEquals("Needs User", boardStatusLabel("waiting-on-user"))
        assertEquals("Waiting", boardStatusLabel("waiting"))
        assertEquals("Blocked", boardStatusLabel("blocked"))
        assertEquals(3, setOf("waiting-on-user", "waiting", "blocked").map(::boardStatusLabel).toSet().size)
        assertEquals("Doing", boardStatusLabel("doing"))
        assertEquals("Backlog", boardStatusLabel("backlog"))
    }

    @Test fun theStoredKeysAreUnchanged() {
        assertTrue("waiting-on-user" in boardStatuses)
        assertTrue("waiting-on-bill" !in boardStatuses)
    }

    @Test fun theLegacyStatusStillDecodesToTheKeyAndDisplaysNeedsUser() {
        val card = BoardCard(JSONObject().put("id", "old").put("status", "waiting-on-bill"))
        assertEquals("waiting-on-user", card.status)
        assertEquals("Needs User", boardStatusLabel(card.status))
        assertEquals("Needs User", boardStatusLabel("waiting-on-bill"))
    }
}
