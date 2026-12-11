package com.billmongan.herdrdroid.diag

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The freeze watchdog: a main thread that stops beating is reported once per freeze. */
class WatchdogTest {
    @Test fun aMainThreadThatStopsBeatingIsReportedOncePerFreeze() {
        var now = 0L
        val main = Thread.currentThread()
        val wd = Watchdog(freezeAfterMs = 5_000, mainThread = { main }, clock = { now })
        wd.beat()
        assertNull(wd.check(now = 4_999))
        val stack = wd.check(now = 5_001)
        assertNotNull(stack)
        assertTrue(stack!!.contains("WatchdogTest"))
        // The same freeze is not reported twice.
        assertNull(wd.check(now = 10_000))
        // A later beat clears it, so a new freeze is reported again.
        now = 20_000
        wd.beat()
        assertNull(wd.check(now = 21_000))
        assertNotNull(wd.check(now = 26_001))
    }

    @Test fun noBeatYetIsNotAFreeze() {
        var now = 0L
        val wd = Watchdog(freezeAfterMs = 5_000, mainThread = { Thread.currentThread() }, clock = { now })
        assertNull(wd.check(now = 60_000))
    }
}
