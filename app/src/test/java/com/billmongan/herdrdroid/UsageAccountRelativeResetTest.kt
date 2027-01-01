package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 2.3.24: a label read at time t names a span of possible reset times, and two readings are one
 * account while those spans overlap. A rough label (hours or days) reaches at most one minute past
 * its span; a precise label (minutes or a clock time) reaches ten.
 */
class UsageAccountRelativeResetTest {
    private val t = 1_000_000L
    private fun reading(at: Long, reset: String) = QuotaReading(at, listOf(QuotaItem("Week", 20.0, reset)))
    private fun source(sid: String, r: QuotaReading) = SourcedQuota(sid, r)

    private fun accounts(vararg readings: Pair<String, QuotaReading>) = buildUsageAccounts(
        readings.map { (sid, r) -> sid to mapOf("claude" to source(sid, r)) },
        "", emptyMap(), t,
    )

    private fun one(left: Pair<Long, String>, right: Pair<Long, String>) =
        accounts("a" to reading(left.first, left.second), "b" to reading(right.first, right.second))
            .single().readings.size

    private fun bothOrders(left: Pair<Long, String>, right: Pair<Long, String>, expected: Int) {
        assertEquals(expected, one(left, right))
        assertEquals(expected, one(right, left))
    }

    @Test fun hourLabelsThatOnlyTouchAreTwoAccounts() {
        bothOrders(t to "in 4h", t to "in 3h", 2)
    }

    @Test fun anHourLabelAndAShorterLabelReadInsideItsSpanAreOneAccount() {
        bothOrders(t to "in 5h", t + 30 * 60_000L to "in 4h", 1)
    }

    @Test fun dayLabelsThatOnlyTouchAreTwoAccounts() {
        bothOrders(t to "in 5d", t to "in 4d", 2)
    }

    @Test fun aDayLabelAndAShorterLabelReadInsideItsSpanAreOneAccount() {
        bothOrders(t to "in 5d", t + 20 * 3_600_000L to "in 4d", 1)
    }

    @Test fun anHourLabelAgainstAMinuteLabelJustOutsideItsSpanIsTwoAccounts() {
        bothOrders(t to "in 4h", t to "in 3h 50m", 2)
    }

    @Test fun anHourLabelAgainstAMinuteLabelInsideItsSpanIsOneAccount() {
        bothOrders(t to "in 4h", t to "in 4h 40m", 1)
    }

    @Test fun clockTimesKeepTheTenMinuteTolerance() {
        bothOrders(t to "2027-01-01T00:00:00Z", t to "2027-01-01T00:05:00Z", 1)
        bothOrders(t to "2027-01-01T00:00:00Z", t to "2027-01-01T00:20:00Z", 2)
    }

    @Test fun minuteLabelsKeepTheTenMinuteTolerance() {
        bothOrders(t to "in 12m", t + 5 * 60_000L to "in 12m", 1)
        bothOrders(t to "in 12m", t + 12 * 60_000L to "in 12m", 2)
    }

    @Test fun aChainDoesNotJoinItsTwoEnds() {
        // A [4h,5h), B [4h59m30s,5h00m30s), C [5h,6h): B overlaps both, A and C only touch.
        val a = reading(t, "in 4h")
        val b = reading(t + 30_000L, "in 4h 59m")
        val c = reading(t, "in 5h")
        assertEquals(2, accounts("a" to a, "b" to b, "c" to c).single().readings.size)
    }
}
