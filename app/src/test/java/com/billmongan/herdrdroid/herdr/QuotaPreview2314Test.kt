package com.billmongan.herdrdroid.herdr

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuotaPreview2314Test {
    private val now = Instant.parse("2028-01-31T12:00:00Z").toEpochMilli()
    private val utc = ZoneOffset.UTC

    @Test fun eachAllowanceUsesItsOwnLength() {
        for ((label, hours) in listOf(
            "Gemini 5-hour" to 5, "Claude and GPT weekly" to 168, "Muse window" to 5,
            "Grok weekly" to 168, "Codex daily" to 24, "3 day limit" to 72, "hourly" to 1,
        )) {
            val item = QuotaItem(label, 0.0, null)
            assertEquals(label, now + hours * 3_600_000L, item.pacePreviewEnd(now, utc))
        }
        val monthly = QuotaItem("Kiro monthly", 0.0, null)
        assertEquals(Instant.parse("2028-02-29T12:00:00Z").toEpochMilli(), monthly.pacePreviewEnd(now, utc))
        assertEquals(now + 7200_000L, monthly.copy(durationSeconds = 7200L).pacePreviewEnd(now, utc))
    }

    @Test fun allGroupsUseTheSameRuleAndARealDeadlineAlwaysWins() {
        for (group in listOf("gemini-shared", "claude-gpt-shared", null)) {
            val item = QuotaItem("Plan", 0.0, null, group, durationSeconds = 18000L)
            assertEquals(now + 18_000_000L, item.pacePreviewEnd(now, utc))
            val active = item.copy(resets = "2028-01-31T13:00:00Z")
            assertNull(active.pacePreviewEnd(now, utc))
            assertEquals(now - 14_400_000L, usageWindowStart(active, now + 3_600_000L, utc))
        }
    }

    @Test fun missingEvidenceCannotCreateAPreview() {
        val item = QuotaItem("Plan", 0.0, null, durationSeconds = 18000L)
        for (invalid in listOf(
            item.copy(usedPercent = 1.0), item.copy(estimated = true), item.copy(manual = true),
            item.copy(durationSeconds = null), item.copy(durationSeconds = -1L),
            item.copy(durationSeconds = Long.MAX_VALUE), item.copy(label = "Context window"),
            item.copy(label = "This session"),
        )) assertNull(invalid.toString(), invalid.pacePreviewEnd(now, utc))
    }
}
