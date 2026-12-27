package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.AgentUse
import com.billmongan.herdrdroid.herdr.AgentUseRow
import com.billmongan.herdrdroid.quota.TokenSamples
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
            "", emptyMap(), 3_000L,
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
            "", emptyMap(), 3_000L,
        )
        assertEquals(1, accounts.size)
        assertEquals(2, accounts.single().readings.size)
        assertTrue(accounts.single().readings.any { it.serverId == "a" })
        assertTrue(accounts.single().readings.any { it.serverId == "b" })
    }

    @Test fun sharedWindowsMakeOneAccountEvenWhenTheTightestWindowDiffers() {
        val reset = "2027-01-01T00:00:00Z"
        fun multi(at: Long, week: Double, five: Double) = QuotaReading(at, listOf(
            QuotaItem("Claude weekly", week, reset), QuotaItem("Claude 5-hour", five, reset)))
        val accounts = buildUsageAccounts(
            listOf("a" to mapOf("claude" to source("a", multi(1_000L, 80.0, 90.0))),
                "b" to mapOf("claude" to source("b", multi(2_000L, 82.0, 95.0)))),
            "", emptyMap(), 3_000L,
        )
        assertEquals(1, accounts.single().readings.size)
        assertEquals(95.0, accounts.single().readings.single().reading.tightest!!.usedPercent, 0.0)
    }

    @Test fun futureResetsThatDisagreeOnASharedWindowAreDifferentAccounts() {
        val early = "2027-01-01T00:00:00Z"
        val late = "2027-01-01T01:00:00Z"
        fun multi(at: Long, resetAt: String) = QuotaReading(at, listOf(
            QuotaItem("Claude weekly", 80.0, resetAt), QuotaItem("Claude 5-hour", 20.0, resetAt)))
        val accounts = buildUsageAccounts(
            listOf("a" to mapOf("claude" to source("a", multi(1_000L, early))),
                "b" to mapOf("claude" to source("b", multi(2_000L, late)))),
            "", emptyMap(), 3_000L,
        )
        assertEquals(2, accounts.single().readings.size)
    }

    @Test fun aDifferentPlanNameIsADifferentAccount() {
        val accounts = buildUsageAccounts(
            listOf("a" to mapOf("claude" to source("a", reading(1_000L, 20.0, window = "Week"))),
                "b" to mapOf("claude" to source("b", reading(2_000L, 30.0, window = "5-hour")))),
            "", emptyMap(), 3_000L,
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
            history, emptyMap(), 4_000L,
        )
        assertEquals(listOf(1_000L, 2_000L, 3_000L), accounts.single().histories.single().map { it.at })
    }

    @Test fun differentAccountsKeepTheirOwnHistory() {
        fun arr(vararg points: Pair<Long, Double>) = JSONArray().apply {
            points.forEach { (at, used) -> put(JSONObject().put("at", at).put("used", JSONObject().put("Week", used))) }
        }
        val history = JSONObject()
            .put("a|claude", arr(1_000L to 20.0))
            .put("b|claude", arr(9_000L to 90.0))
            .toString()
        val later = "2027-01-01T00:30:00Z"
        val accounts = buildUsageAccounts(
            listOf("a" to mapOf("claude" to source("a", reading(1_000L, 20.0))),
                "b" to mapOf("claude" to source("b", reading(2_000L, 30.0, resetAt = later)))),
            history, emptyMap(), 4_000L,
        )
        val byServer = accounts.single().readings.associate { it.serverId to it }
        assertEquals(listOf(1_000L), accounts.single().histories[accounts.single().readings.indexOf(byServer["a"]!!)].map { it.at })
        assertEquals(listOf(9_000L), accounts.single().histories[accounts.single().readings.indexOf(byServer["b"]!!)].map { it.at })
    }

    @Test fun aNewerReadingOnAnotherServerWinsWithinOneAccount() {
        val accounts = buildUsageAccounts(
            listOf("a" to mapOf("claude" to source("a", reading(5_000L, 80.0))),
                "b" to mapOf("claude" to source("b", reading(4_000L, 40.0)))),
            "", emptyMap(), 6_000L,
        )
        assertEquals(80.0, accounts.single().readings.single().reading.tightest!!.usedPercent, 0.0)
    }

    private fun tokens(model: String, total: Long) = AgentUseRow("2026-01-01", model, total, 0, 0, 0, 0.0, 1)

    @Test fun recordedTokenGrowthPredictsTheNextReadingWithinFivePoints() {
        // Five-hour Codex samples, using relative times, token counts and percentages.
        val samples = TokenSamples()
        for ((time, total) in listOf(0L to 0L, 907000L to 14896040L, 1211000L to 18064909L)) {
            val use = AgentUse("codex", listOf(tokens("gpt", 100 + total)), true)
            samples.record("one", "/repo", use, time)
            samples.record("one", "/repo/", use, time)
            samples.record("two", "/repo", AgentUse("codex", listOf(tokens("gpt", time * time)), true), time)
        }
        val accounts = buildUsageAccounts(
            listOf("linked" to mapOf("codex" to source("one", reading(907000, 21.0, "5-hour"))),
                "one" to mapOf("codex" to source("one", reading(907000, 21.0, "5-hour"))),
                "two" to mapOf("codex" to source("two", reading(900000, 21.0, "5-hour")))),
            "", mapOf("one" to mapOf("codex" to reading(0, 20.0, "5-hour"))), 1211000, samples)
        val shown = accounts.single().readings.single().reading.items.single()
        assertTrue(shown.estimated)
        assertEquals(21.0 + 3168869.0 / 14896040, shown.usedPercent, 1e-6)
        assertEquals(21.0, shown.usedPercent, 5.0)
        assertEquals(21.0, shown.realPercent!!, 0.0)
    }

    @Test fun modelWindowsUseOnlyTheirOwnCompleteCounts() {
        val samples = TokenSamples()
        fun record(time: Long, opus: Long, sonnet: Long, complete: Boolean = true) =
            samples.record("one", "/repo", AgentUse("claude",
                listOf(tokens("claude-opus", opus), tokens("claude-sonnet", sonnet)), complete), time)
        record(0, 100, 20)
        record(900000, 300, 120)
        fun growth(label: String) = samples.growth("one", "claude", QuotaItem(label, 25.0, reset), 0, 900000, 1200000)
        assertEquals(null, growth("Claude weekly"))
        record(1200000, 350, 320)
        assertEquals(0.25, growth("Claude opus weekly")!!, 0.0)
        assertEquals(2.0, growth("Claude sonnet weekly")!!, 0.0)
        assertEquals(250.0 / 300, growth("Claude weekly")!!, 1e-6)
        assertEquals(null, growth("Claude haiku weekly"))
        record(1200000, 350, 320, false)
        assertEquals(null, growth("Claude weekly"))
    }
}
