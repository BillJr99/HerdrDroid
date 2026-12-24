package com.billmongan.herdrdroid.transcript

import org.junit.Assert.*
import org.junit.Test

class ReplyBoundaryTest {
    @Test fun activityDoesNotEndAReply() {
        val reply = TextItem("a", "continued")
        val rows = listOf(OneRow(TextItem("first", "start")), ActivityRow("tool", emptyList()), OneRow(reply))
        assertEquals(reply, rows.nextMessageAfter(0))
        assertNull(rows.nextMessageAfter(2))
    }

    @Test fun longChatReadsEachRowOnlyOnce() {
        var reads = 0
        val chat = List(1500) { OneRow(if (it % 3 == 0) UserItem("$it", "ask") else TextItem("$it", "reply")) }
        val rows = object : AbstractList<Row>() {
            override val size = chat.size
            override fun get(index: Int) = chat[index].also { reads++ }
        }
        for ((i, row) in chat.withIndex()) {
            if (row.item !is TextItem) continue
            val next = rows.nextMessageAfter(i)
            assertEquals(i % 3 == 2, next == null || next is UserItem)
            assertEquals(i == chat.lastIndex, next == null)
        }
        assertTrue("$reads row reads", reads <= chat.size)
    }
}
