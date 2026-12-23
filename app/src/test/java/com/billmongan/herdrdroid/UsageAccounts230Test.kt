package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.0: the Usage screen takes one entry per agent across servers, and one per account when they differ. */
class UsageAccounts230Test {
    private val reset = "2027-01-01T00:00:00Z"
    private fun reading(at: Long, percent: Double, window: String = "Week", resetAt: String = reset) =
        QuotaReading(at, listOf(QuotaItem(window, percent, resetAt)))
    private fun source(sid: String, r: QuotaReading) = SourcedQuota(sid, r)

    @Test fun twoServersOfTheSameAccountGiveOneEntryWithTheNewestFigure() {
        val accounts = buildUsageAccounts(
            listOf("a" to mapOf("claude" to source("a", reading(1_000L, 20.0))),
                "b" to mapOf("claude" to source("b", reading(2_000L, 30.0)))),
            "", 3_000L,
        )
        assertEquals(1, accounts.size)
        assertEquals(1, accounts.single().readings.size)
        assertEquals(30.0, accounts.single().readings.single().reading.tightest!!.usedPercent, 0.0)
    }

    @Test fun clearlyDifferentResetsGiveTwoNamedEntries() {
        val later = "2027-01-01T00:30:00Z"
        val accounts = buildUsageAccounts(
            listOf("a" to mapOf("claude" to source("a", reading(1_000L, 20.0))),
                "b" to mapOf("claude" to source("b", reading(2_000L, 30.0, resetAt = later)))),
            "", 3_000L,
        )
        assertEquals(1, accounts.size)
        assertEquals(2, accounts.single().readings.size)
        assertTrue(accounts.single().readings.any { it.serverId == "a" })
        assertTrue(accounts.single().readings.any { it.serverId == "b" })
    }

    @Test fun aDifferentPlanNameIsADifferentAccount() {
        val accounts = buildUsageAccounts(
            listOf("a" to mapOf("claude" to source("a", reading(1_000L, 20.0, window = "Week"))),
                "b" to mapOf("claude" to source("b", reading(2_000L, 30.0, window = "5-hour")))),
            "", 3_000L,
        )
        assertEquals(2, accounts.single().readings.size)
    }

    @Test fun historyIsMergedAndIdenticalPointsAreKeptOnce() {
        fun arr(vararg points: Pair<Long, Double>) = JSONArray().apply {
            points.forEach { (at, used) ->
                put(JSONObject().put("at", at).put("used", JSONObject().put("Week", used)))
            }
        }
        val history = JSONObject()
            .put("a|claude", arr(1_000L to 20.0, 2_000L to 30.0))
            .put("b|claude", arr(2_000L to 30.0, 3_000L to 40.0))
            .toString()
        val accounts = buildUsageAccounts(
            listOf("a" to mapOf("claude" to source("a", reading(1_000L, 20.0))),
                "b" to mapOf("claude" to source("b", reading(3_000L, 40.0)))),
            history, 4_000L,
        )
        assertEquals(listOf(1_000L, 2_000L, 3_000L), accounts.single().history.map { it.at })
    }

    @Test fun aNewerReadingOnAnotherServerWinsWithinOneAccount() {
        val accounts = buildUsageAccounts(
            listOf("a" to mapOf("claude" to source("a", reading(5_000L, 80.0))),
                "b" to mapOf("claude" to source("b", reading(4_000L, 40.0)))),
            "", 6_000L,
        )
        assertEquals(80.0, accounts.single().readings.single().reading.tightest!!.usedPercent, 0.0)
    }
}
