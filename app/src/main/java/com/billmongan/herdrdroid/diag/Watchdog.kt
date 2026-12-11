package com.billmongan.herdrdroid.diag

/**
 * Detects a main-thread freeze. The main thread calls [beat] on every turn of its loop, and [check]
 * returns the main thread's stack once the beats have stopped for [freezeAfterMs]. Pure, so a test
 * can drive it with a fake clock and a chosen thread.
 */
class Watchdog(
    private val freezeAfterMs: Long = CrashReport.FREEZE_AFTER_MS,
    private val mainThread: () -> Thread? = { null },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    @Volatile private var lastBeat = -1L
    @Volatile private var reported = false

    /** The main thread is alive and handling turns. */
    fun beat() {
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
