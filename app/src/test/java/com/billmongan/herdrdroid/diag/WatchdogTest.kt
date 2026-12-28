package com.billmongan.herdrdroid.diag

import org.junit.Assert.assertFalse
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
        // The worker looks every second, as the watchdog thread does; the first look only arms.
        for (t in 1..5) {
            now = t * 1_000L
            assertNull(wd.check(now = now))
        }
        now = 6_000
        assertNull("the first over-limit look only arms", wd.check(now = now))
        now = 7_000
        val stack = wd.check(now = now)
        assertNotNull(stack)
        assertTrue(stack!!.contains("WatchdogTest"))
        // The same freeze is not reported twice.
        now = 8_000
        assertNull(wd.check(now = now))
        // A later beat clears it, so a new freeze is reported again.
        now = 20_000
        wd.beat()
        for (t in 21..24) {
            now = t * 1_000L
            assertNull(wd.check(now = now))
        }
        now = 25_000
        assertNotNull(wd.check(now = now))
    }

    @Test fun noBeatYetIsNotAFreeze() {
        var now = 0L
        val wd = Watchdog(freezeAfterMs = 5_000, mainThread = { Thread.currentThread() }, clock = { now })
        assertNull(wd.check(now = 60_000))
    }

    /** M2: a background pause or doze is not a freeze; the wake re-base clears the gap. */
    @Test fun aWakeGapIsNotAFreeze() {
        var now = 0L
        val wd = Watchdog(freezeAfterMs = 5_000, mainThread = { Thread.currentThread() }, clock = { now })
        wd.beat()
        // The app sat in the background for an hour; nothing beat, and nothing was busy.
        now = 3_600_000
        wd.onWake()
        assertNull(wd.check(now = 3_601_000))
    }

    /** M2: after the re-base a real freeze is still reported. */
    @Test fun aRealFreezeAfterAWakeIsStillReported() {
        var now = 0L
        val wd = Watchdog(freezeAfterMs = 5_000, mainThread = { Thread.currentThread() }, clock = { now })
        now = 3_600_000
        wd.onWake()
        for (t in 1..4) assertNull(wd.check(now = 3_600_000L + t * 1_000))
        assertNull("the first over-limit look only arms", wd.check(now = 3_605_000))
        assertNotNull(wd.check(now = 3_606_000))
    }

    /** 2.3.5 step 9: a 60 s pause with the worker checking first is no report. */
    @Test fun pauseThenResumeWithWorkerFirstIsNoReport() {
        var now = 0L
        val wd = Watchdog(freezeAfterMs = 5_000, mainThread = { Thread.currentThread() }, clock = { now })
        wd.beat()
        now = 1_000
        assertNull(wd.check(now = now))
        // The process freezes for a minute; the worker's first check after counts at most 2 s.
        now = 61_000
        assertNull(wd.check(now = now))
        // The main thread beats again before the next look: nothing was ever stuck.
        wd.beat()
        now = 62_000
        assertNull(wd.check(now = now))
        now = 67_000
        assertNull(wd.check(now = now))
    }

    /** 2.3.5 step 9: the same pause with a main thread that stays stuck afterwards reports. */
    @Test fun pauseThenMainStuckAfterwardsIsReported() {
        var now = 0L
        val wd = Watchdog(freezeAfterMs = 5_000, mainThread = { Thread.currentThread() }, clock = { now })
        wd.beat()
        now = 1_000
        assertNull(wd.check(now = now))
        now = 61_000
        assertNull(wd.check(now = now))
        // No beat comes: the worker keeps counting its own checks.
        now = 62_000
        assertNull(wd.check(now = now))
        now = 63_000
        assertNull(wd.check(now = now))
        now = 64_000
        assertNull("the first over-limit look only arms", wd.check(now = now))
        assertNotNull(wd.check(now = 65_000))
    }

    /** 2.3.5 step 9: two pauses in a row still add only capped time each. */
    @Test fun twoPausesInARowIsNoReport() {
        var now = 0L
        val wd = Watchdog(freezeAfterMs = 5_000, mainThread = { Thread.currentThread() }, clock = { now })
        wd.beat()
        now = 1_000
        assertNull(wd.check(now = now))
        now = 61_000
        assertNull(wd.check(now = now))
        now = 121_000
        assertNull(wd.check(now = now))
        wd.beat()
        now = 122_000
        assertNull(wd.check(now = now))
    }

    /** 2.3.5 step 9: a main thread stalled from the start is reported, on the worker's cadence. */
    private fun idleMainThread() = object : Thread("idle-main") {
        override fun getStackTrace(): Array<StackTraceElement> = arrayOf(
            StackTraceElement("android.os.MessageQueue", "nativePollOnce", "MessageQueue.java", 1),
            StackTraceElement("android.os.MessageQueue", "next", "MessageQueue.java", 2),
        )
    }

    /** Step 9b: an idle stack at the first look, then a beat before the second, is no report. */
    @Test fun idleStackThenBeatIsNoReport() {
        var now = 0L
        val wd = Watchdog(freezeAfterMs = 5_000, mainThread = { idleMainThread() }, clock = { now })
        wd.beat()
        for (t in 1..5) {
            now = t * 1_000L
            assertNull(wd.check(now = now))
        }
        now = 6_000
        assertNull("the first over-limit look only arms", wd.check(now = now))
        wd.beat()
        now = 7_000
        assertNull(wd.check(now = now))
    }

    /** Step 9b: an idle stack with unhandled beats at both looks reports, naming the idle hold. */
    @Test fun idleStackWithNoBeatReportsIdleHeld() {
        var now = 0L
        val wd = Watchdog(freezeAfterMs = 5_000, mainThread = { idleMainThread() }, clock = { now })
        wd.beat()
        for (t in 1..5) {
            now = t * 1_000L
            assertNull(wd.check(now = now))
        }
        now = 6_000
        assertNull("the first over-limit look only arms", wd.check(now = now))
        val stack = wd.check(now = 7_000)
        assertNotNull(stack)
        assertTrue(stack!!, stack.contains("main thread idle, messages held"))
    }

    @Test fun startUpStallIsReported() {
        var now = 0L
        val main = Thread.currentThread()
        val wd = Watchdog(freezeAfterMs = 5_000, mainThread = { main }, clock = { now })
        wd.beat()
        for (t in 1..5) {
            now = t * 1_000L
            assertNull(wd.check(now = now))
        }
        now = 6_000
        assertNull("the first over-limit look only arms", wd.check(now = now))
        val stack = wd.check(now = 7_000)
        assertNotNull(stack)
        assertTrue(stack!!.contains("WatchdogTest"))
        assertFalse("a running stack is not an idle hold", stack.contains("main thread idle"))
    }
}
