package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** hd238 B: the context-breakdown reply from the server script, parsed without inventing a number. */
class ContextPartsParseTest {
    @Test fun last_request_total_and_character_parts() {
        val p = parseContextParts("""{"ok":true,"agent":"claude","total":220,"cut":false,"parts":[
            {"label":"/work/a.kt","chars":40},{"label":"Your messages","chars":8},
            {"label":"Pictures","count":2}]}""")!!
        assertEquals(220L, p.total)
        assertEquals(48L, p.held)
        assertEquals(12L, p.estimated)
        assertEquals(2L, p.parts[2].count)
        assertNull(p.parts[0].count)
        assertFalse(p.cut)
    }

    @Test fun a_log_without_numbers_stays_null_and_unknown() {
        val p = parseContextParts("""{"ok":true,"agent":"junie","total":null,"parts":[],"why":"no session log in this folder"}""")!!
        assertNull(p.total)
        assertTrue(p.parts.isEmpty())
        assertEquals("no session log in this folder", p.why)
        assertTrue(ContextParts.NO_NUMBERS.contains("doesn't say"))
    }

    @Test fun a_failed_or_foreign_reply_is_null() {
        assertNull(parseContextParts("""{"ok":false,"why":"boom"}"""))
        assertNull(parseContextParts("not json"))
    }
}
