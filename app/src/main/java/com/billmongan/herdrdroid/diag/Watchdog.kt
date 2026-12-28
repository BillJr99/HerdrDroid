package com.billmongan.herdrdroid.diag

import android.os.SystemClock

/**
 * Detects a main-thread freeze. The main thread calls [beat] about every second, and a worker
 * thread calls [check] about every [CrashReport.CHECK_MS]. Pure, so a test can drive it with a
 * fake clock and a chosen thread.
 *
 * The worker counts only time in which it ran itself: each check adds at most twice the check
 * interval since its last check, so a paused process (doze, a frozen cached process, heavy GC)
 * adds at most 2 s no matter how long the real gap was (2.3.5, from a 60 s pause that reported a
 * freeze at second 24 of uptime). A beat sets the count to 0.
 *
 * A single look never reports: once the count reaches [freezeAfterMs] the next check arms, and
 * only a second over-limit check with no beat in between reports the main thread's stack. A real
 * freeze (worker running, main thread stuck past 5 s) is still reported within about 7 s. A main
 * thread parked in the message queue at both looks is a real stall too (a sync barrier left
 * behind), and its report starts with the words "main thread idle, messages held".
 */
class Watchdog(
    private val freezeAfterMs: Long = CrashReport.FREEZE_AFTER_MS,
    private val mainThread: () -> Thread? = { null },
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
) {
    private val maxGapMs = 2 * CrashReport.CHECK_MS
    @Volatile private var lastCheck = -1L
    @Volatile private var stuckMs = 0L
    @Volatile private var unconfirmed = false
    @Volatile private var reported = false

    /** The main thread is alive and handling turns: nothing stuck is counted. */
    fun beat() {
        stuckMs = 0
        unconfirmed = false
        reported = false
    }

    /** The app is back in the foreground after sleep or a process freeze; re-base, do not report. */
    fun onWake() {
        lastCheck = clock()
        stuckMs = 0
        unconfirmed = false
        reported = false
    }

    /**
     * The main thread's stack when it has not beaten for [freezeAfterMs] of worker time, once per
     * freeze; null while it is beating, while the count is below the limit, on the arming look, or
     * when this freeze was already reported.
     */
    fun check(now: Long = clock()): String? {
        val prev = lastCheck
        lastCheck = now
        if (reported) return null
        if (prev >= 0) stuckMs += (now - prev).coerceIn(0, maxGapMs)
        if (stuckMs < freezeAfterMs) {
            unconfirmed = false
            return null
        }
        // At the limit the worker looks again after CHECK_MS; only a second over-limit look reports.
        if (!unconfirmed) {
            unconfirmed = true
            return null
        }
        reported = true
        val t = mainThread() ?: return "main thread not found"
        val stack = t.stackTrace
        val idle = stack.firstOrNull()?.methodName == "nativePollOnce"
        val head = if (idle) "main thread idle, messages held\n" else ""
        return head + stack.joinToString("\n") { it.toString() }
    }
}
