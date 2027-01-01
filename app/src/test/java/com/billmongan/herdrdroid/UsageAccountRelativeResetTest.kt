package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import org.junit.Assert.assertEquals
import org.junit.Test

/** A shared plan label read at two times is one account while the resets agree within the label's precision (2.3.23). */
class UsageAccountRelativeResetTest {
    private fun reading(at: Long, reset: String) = QuotaReading(at, listOf(QuotaItem("Week", 20.0, reset)))
    private fun source(sid: String, r: QuotaReading) = SourcedQuota(sid, r)

    private fun accounts(first: QuotaReading, second: QuotaReading, nowMs: Long) = buildUsageAccounts(
        listOf("a" to mapOf("claude" to source("a", first)),
            "b" to mapOf("claude" to source("b", second))),
        "", emptyMap(), nowMs,
    )

    @Test fun coarseHourLabelsReadThirtyMinutesApartAreOneAccount() {
        val first = reading(1_000_000L, "in 5h")
        // Thirty minutes later the provider still says "in 5h", so the reset it names is thirty minutes later too.
        val second = reading(2_800_000L, "in 5h")
        assertEquals(1, accounts(first, second, 2_800_000L).single().readings.size)
    }

    @Test fun coarseHourLabelsMoreThanAnHourApartAreTwoAccounts() {
        val first = reading(1_000_000L, "in 5h")
        val second = reading(4_660_000L, "in 5h") // 61 minutes later, so its reset is 61 minutes later
        assertEquals(2, accounts(first, second, 4_660_000L).single().readings.size)
    }

    @Test fun coarseDayLabelsWithinADayAreOneAccount() {
        val first = reading(1_000_000L, "in 2 days")
        val second = reading(83_800_000L, "in 2 days") // 23 hours later
        assertEquals(1, accounts(first, second, 83_800_000L).single().readings.size)
    }

    @Test fun coarseDayLabelsMoreThanADayApartAreTwoAccounts() {
        val first = reading(1_000_000L, "in 2 days")
        val second = reading(91_000_000L, "in 2 days") // 25 hours later
        assertEquals(2, accounts(first, second, 91_000_000L).single().readings.size)
    }

    @Test fun minuteLabelsKeepTheTenMinuteTolerance() {
        val first = reading(1_000_000L, "in 12m")
        val close = reading(1_300_000L, "in 12m") // 5 minutes later
        assertEquals(1, accounts(first, close, 1_300_000L).single().readings.size)
        val far = reading(1_660_000L, "in 12m") // 11 minutes later
        assertEquals(2, accounts(first, far, 1_660_000L).single().readings.size)
    }
}
