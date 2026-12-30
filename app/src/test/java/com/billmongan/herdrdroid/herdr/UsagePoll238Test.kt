package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsagePoll238Test {
    private val minute = 60_000L
    private val normal = UsageRequest.NORMAL
    private val weekly = UsageWindow(604_800, 40.0)

    @Test fun dayOfHalfMinuteTicksBeforeAndAfter() {
        for ((seconds, expected) in listOf(18_000L to 288, 86_400L to 96, 604_800L to 48, 2_592_000L to 24)) {
            val poll = UsagePoll()
            var last = -minute
            var before = 0
            var after = 0
            repeat(24 * 120) { tick ->
                val now = tick * 30_000L
                if (now - last >= minute) {
                    before++
                    last = now
                }
                if (poll.start(now, normal)) {
                    after++
                    poll.finish(now, listOf(UsageWindow(seconds, 50.0)))
                }
            }
            assertEquals(1440, before)
            assertEquals(expected, after)
        }
    }

    @Test fun everyProviderCountsEvenWithoutAPane() {
        val polls = UsagePolls()
        val now = 1_800_000_000_000L
        polls.now = { now }
        polls.reportRead("""{"observed_at":1800000000,"providers":{
            "claude":{"windows":[{"duration_seconds":604800,"used_percent":15}]},
            "other":{"windows":[{"duration_seconds":86400,"used_percent":4}]}}}""")
        assertFalse(polls.report.due(now + 15 * minute - 1, normal))
        assertTrue(polls.report.due(now + 15 * minute, normal))
    }

    @Test fun missingOrStaleClaudeRetriesUntilAFreshWindowArrives() {
        val polls = UsagePolls()
        val now = 1_800_000_000_000L
        polls.now = { now }
        val week = """[{"duration_seconds":604800,"used_percent":15}]"""
        fun read(at: Long, windows: String) = polls.reportRead("""{"observed_at":1800000000,"providers":{
            "claude":{"observed_at":$at,"windows":$windows},"other":{"windows":$week}}}""")
        for (windows in listOf("[]", week)) {
            read(1799928000, windows)
            assertFalse(polls.report.due(now + 5 * minute - 1, normal))
            assertTrue(polls.report.due(now + 5 * minute, normal))
        }
        read(1800000000, week)
        assertFalse(polls.report.due(now + 30 * minute - 1, normal))
        assertTrue(polls.report.due(now + 30 * minute, normal))
    }

    @Test fun shortestWindowAndLongerSourceFloor() {
        val poll = UsagePoll()
        poll.finish(0, listOf(weekly, UsageWindow(18_000, 1.0)))
        assertFalse(poll.due(5 * minute - 1, normal))
        assertTrue(poll.due(5 * minute, normal))
        assertFalse(poll.due(5 * minute, normal, 30 * minute))
        assertTrue(poll.due(30 * minute, normal, 30 * minute))
        assertFalse(poll.due(2 * minute, UsageRequest.OPEN))
        assertTrue(poll.due(2 * minute + 1, UsageRequest.OPEN))
    }

    @Test fun aResetOnlyTriggersOnceAndNinetyPercentSpeedsUpAWeeklyRead() {
        val poll = UsagePoll()
        val reset = weekly.copy(reset = minute)
        poll.finish(0, listOf(reset))
        assertFalse(poll.due(minute - 1, normal))
        assertTrue(poll.start(minute, normal))
        assertFalse(poll.start(minute, UsageRequest.PULL))
        poll.finish(minute, listOf(reset))
        assertFalse(poll.due(2 * minute, normal))
        poll.finish(0, listOf(weekly.copy(percent = 90.0)))
        assertFalse(poll.due(5 * minute - 1, normal))
        assertTrue(poll.due(5 * minute, normal))
    }

    @Test fun clockRollbackAndBusyChannelDoNotBlockLaterReads() {
        val poll = UsagePoll()
        poll.finish(minute, emptyList())
        assertTrue(poll.due(0, normal))
        poll.finish(6 * minute, emptyList(), noChannel = true)
        assertFalse(poll.due(7 * minute - 1, normal))
        assertTrue(poll.due(7 * minute, normal, 30 * minute))
        poll.finish(7 * minute, emptyList())
        assertFalse(poll.due(22 * minute - 1, normal))
        assertTrue(poll.due(22 * minute, normal))
    }

    @Test fun emptyAnswersBackOffUntilSuccessAndPullHasOnlyAFifteenSecondFloor() {
        val poll = UsagePoll()
        var now = 0L
        for (minutes in listOf(5, 15, 30, 30)) {
            poll.finish(now, emptyList())
            assertFalse(poll.due(now + 14_999, UsageRequest.PULL))
            assertTrue(poll.due(now + 15_000, UsageRequest.PULL))
            now += minutes * minute
            assertFalse(poll.due(now - 1, UsageRequest.OPEN))
            assertTrue(poll.due(now, normal))
        }
        poll.finish(now, listOf(weekly))
        poll.finish(now + 30 * minute, emptyList())
        assertTrue(poll.due(now + 35 * minute, normal))
    }
}
