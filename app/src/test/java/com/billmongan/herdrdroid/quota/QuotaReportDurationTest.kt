package com.billmongan.herdrdroid.quota

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.5 (hd235-usage): a provider's saved windows keep their reset and their duration, so pace can be read. */
class QuotaReportDurationTest {
    @Test fun bothWindowsArriveWithResetAndDuration() {
        val json = """{"providers":{"claude":{"observed_at":1735000000,"windows":[""" +
            """{"used_percent":35,"reset_at":1735000000,"duration_seconds":604800,"scope":"all","period":"weekly"},""" +
            """{"used_percent":23,"reset_at":1735000000,"duration_seconds":18000,"scope":"all","period":"5-hour"}]}}}"""
        val r = savedReportReading(json, "claude")
        assertNotNull(r)
        assertEquals(2, r!!.items.size)
        assertTrue(r.items.all { it.durationSeconds != null && it.resets != null })
        assertEquals(604_800L, r.items.first { it.durationSeconds == 604_800L }!!.durationSeconds)
    }
}