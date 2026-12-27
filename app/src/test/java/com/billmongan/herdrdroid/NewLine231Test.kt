package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.transcript.ActivityRow
import com.billmongan.herdrdroid.transcript.NewLine
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.ReadMarks
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ThinkItem
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.transcript.newLineAt
import com.billmongan.herdrdroid.transcript.readUpTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 2.3.1: where a chat's "New" line goes, and what counts as read. */
class NewLine231Test {
    private fun text(k: String) = OneRow(TextItem(k, k))
    private val rows = listOf(text("a"), OneRow(UserItem("u", "hi")), ActivityRow("act:t1", listOf(ThinkItem("t1", "", null), ThinkItem("t2", "", null))), text("b"))

    @Test fun theLineIsAboveTheFirstUnreadReply() {
        assertEquals(NewLine(2, older = false), newLineAt(rows, "a", more = false))
        assertEquals(NewLine(3, older = false), newLineAt(rows, "t1", more = false))
    }

    @Test fun nothingWhenAllIsReadOrTheChatWasNeverRead() {
        assertNull(newLineAt(rows, "b", more = false))
        assertNull(newLineAt(rows, null, more = true))
        assertNull(newLineAt(rows.take(2), "a", more = false))
        assertNull(newLineAt(rows, "gone", more = false))
    }

    @Test fun anUnreadStartAboveTheLoadedPartIsSaidAtTheTop() {
        assertEquals(NewLine(0, older = true), newLineAt(rows, "gone", more = true))
    }

    @Test fun readingOnlyMovesForward() {
        assertEquals("t2", readUpTo(rows, 2, "a"))
        assertNull(readUpTo(rows, 0, "b"))
        assertEquals("a", readUpTo(rows, 0, "gone"))
        assertNull(readUpTo(rows, 3, "b"))
    }

    @Test fun marksArePerChatAndNotFromAnotherSession() {
        val saved = ReadMarks.put(ReadMarks.put("", "s|p1", "one", "a"), "s|p2", null, "b")
        assertEquals("a", ReadMarks.of(saved, "s|p1", "one"))
        assertEquals("a", ReadMarks.of(saved, "s|p1", null))
        assertNull(ReadMarks.of(saved, "s|p1", "two"))
        assertEquals("b", ReadMarks.of(saved, "s|p2", "any"))
        assertEquals("c", ReadMarks.of(ReadMarks.put(saved, "s|p1", "one", "c"), "s|p1", "one"))
    }
}
