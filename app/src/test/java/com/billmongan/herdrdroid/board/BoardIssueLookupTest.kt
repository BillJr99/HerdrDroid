package com.billmongan.herdrdroid.board

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BoardIssueLookupTest {
    @Test fun onePassForAllCards() {
        var reads = 0
        val pending = List(300) { BoardEdit("$it", BoardEditKind.Update, "$it", null, JSONObject(), if (it % 2 == 0) "review" else null) }
        val board = BoardServer("store", edits = object : AbstractList<BoardEdit>() {
            override val size = pending.size
            override fun get(index: Int) = pending[index].also { reads++ }
        })
        val issues = board.pendingIssueIds()
        for (id in 0 until 500) {
            assertEquals(id < 300 && id % 2 == 0, "$id" in issues)
        }
        assertTrue("$reads edit reads", reads <= pending.size)
    }
}
