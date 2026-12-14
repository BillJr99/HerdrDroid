package com.billmongan.herdrdroid.diag

import android.os.SystemClock

/**
 * Detects a main-thread freeze. The main thread calls [beat] on every turn of its loop, and [check]
 * returns the main thread's stack once the beats have stopped for [freezeAfterMs]. Pure, so a test
 * can drive it with a fake clock and a chosen thread.
 *
 * The clock is uptime, not wall time: [SystemClock.uptimeMillis] does not advance while the device
 * sleeps, so a doze pause never reads as a busy main thread. [onWake] re-bases when the app returns
 * to the foreground; if the OS freezes the cached process and the worker thread wakes to run [check]
 * before the main thread reaches onStart/[onWake], one benign freeze report may be written and
 * dismissed once.
 */
class Watchdog(
    private val freezeAfterMs: Long = CrashReport.FREEZE_AFTER_MS,
    private val mainThread: () -> Thread? = { null },
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
) {
    @Volatile private var lastBeat = -1L
    @Volatile private var reported = false

    /** The main thread is alive and handling turns. */
    fun beat() {
        lastBeat = clock()
        reported = false
    }

    /** M2: the app is back in the foreground after sleep or a process freeze; re-base, do not report. */
    fun onWake() {
        lastBeat = clock()
        reported = false
    }

    /**
     * The main thread's stack when it has not beaten for [freezeAfterMs], once per freeze; null
     * while it is beating, or when this freeze was already reported.
     */
    fun check(now: Long = clock()): String? {
        if (lastBeat < 0 || reported) return null
        if (now - lastBeat <= freezeAfterMs) return null
        reported = true
        val t = mainThread() ?: return "main thread not found"
        return t.stackTrace.joinToString("\n") { it.toString() }
    }
}
