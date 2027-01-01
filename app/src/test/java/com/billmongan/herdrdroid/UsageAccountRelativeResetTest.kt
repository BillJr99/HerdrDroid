package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import org.junit.Assert.assertEquals
import org.junit.Test

/** A shared plan label with the same relative reset text on two readings still names two accounts when the resets themselves differ. */
class UsageAccountRelativeResetTest {
    private fun reading(at: Long, percent: Double) = QuotaReading(at, listOf(QuotaItem("Week", percent, "in 5h")))
    private fun source(sid: String, r: QuotaReading) = SourcedQuota(sid, r)

    @Test fun theSameRelativeTextReadAtDifferentTimesIsTwoAccountsWhenTheResetsDiffer() {
        val first = reading(1_000_000L, 20.0)
        // Thirty minutes later the provider still says "in 5h", so the reset it names is thirty minutes later too.
        val second = reading(2_800_000L, 30.0)
        val accounts = buildUsageAccounts(
            listOf("a" to mapOf("claude" to source("a", first)),
                "b" to mapOf("claude" to source("b", second))),
            "", emptyMap(), 2_800_000L,
        )
        assertEquals(2, accounts.single().readings.size)
    }
}
