package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.5: the agent token reader's reply is numbers and model names only. */
class AgentUseParseTest {
    @Test fun readsRowsAndTheCompleteFlag() {
        val reply = """{"ok":true,"agent":"claude","rows":[""" +
            """{"day":"2026-12-25","model":"claude-sonnet-4-5","input":150,"cached":10,"write":5,"output":27,"cost":0.0,"replies":2}],"" +
            """"complete":true}"""
        val u = parseAgentUse(reply, "claude")!!
        assertEquals("claude", u.agent)
        assertTrue(u.complete)
        assertNull(u.why)
        assertEquals(1, u.rows.size)
        val row = u.rows[0]
        assertEquals("2026-12-25", row.day)
        assertEquals("claude-sonnet-4-5", row.model)
        assertEquals(150L, row.input)
        assertEquals(10L, row.cached)
        assertEquals(5L, row.write)
        assertEquals(27L, row.output)
        assertEquals(2L, row.replies)
        assertEquals(192L, row.kinds())
    }

    @Test fun aFailedReplyIsIgnored() {
        assertNull(parseAgentUse("""{"ok":false,"why":"no session log in this folder"}""", "claude"))
    }

    @Test fun aMarkerFromTheLogNeverComesOut() {
        val reply = """{"ok":true,"agent":"claude","rows":[""" +
            """{"day":"2026-12-25","model":"claude-sonnet-4-5","input":1,"cached":0,"write":0,"output":1,"cost":0,"replies":1}],"" +
            """"complete":true}"""
        val u = parseAgentUse(reply, "claude")!!
        assertFalse(u.toString().contains("MARKER-XYZ"))
        assertFalse(u.rows.toString().contains("MARKER-XYZ"))
    }
}
