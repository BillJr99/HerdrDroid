package com.billmongan.herdrdroid.diag

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.billmongan.herdrdroid.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One pending crash or freeze report file. */
data class PendingCrashReport(val file: File, val kind: String) {
    val name: String get() = file.name
    val text: String get() = runCatching { file.readText() }.getOrElse { "" }
}

/**
 * Crash and freeze reports: an uncaught-exception handler and a main-thread watchdog, each writing
 * one sanitized file per event under [DIR]. 2.3.2: the files stay on the phone until the user deletes one, or newer ones
 * push it past [MAX_FILES].
 * Nothing here reads a screen; a report is the stack, the app version, the agent list and [facts], with
 * secrets taken out by [Redact].
 */
object CrashReport {
    const val DIR = "crash"
    const val MAX_FILES = 10
    const val MAX_SCREENS = 8
    const val FREEZE_AFTER_MS = 5_000L
    const val BEAT_MS = 1_000L
    const val CHECK_MS = 1_000L

    private val stamp = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US)
    }

    @Volatile private var installedHandler: Thread.UncaughtExceptionHandler? = null
    @Volatile private var watchdog: Watchdog? = null
    /** Every handler this object installed, so a reinstall after [resetForTest] never chains to one of ours. */
    private val installedHandlers = mutableSetOf<Thread.UncaughtExceptionHandler>()
    /** M3: the newest activity's provider, so a once-per-process handler never holds a dead activity. */
    @Volatile private var agentsProvider: () -> String = { "" }

    /** 2.3.2: the kinds of the last screens, the newest last. A kind is the app's own name for a page, never what is on it. */
    @Volatile private var screens: List<String> = emptyList()

    /** 2.3.5 step 9: whether the app is on the screen, and when it last came to the front (uptime ms). */
    @Volatile private var onScreen = false
    @Volatile private var frontUptimeMs = -1L

    fun screen(kind: String) { screens = (screens + kind).takeLast(MAX_SCREENS) }

    /** 2.3.2: what a stack alone does not tell: Android's version, how long the app ran, its memory and the last screens. */
    private fun facts(): String {
        val rt = Runtime.getRuntime()
        fun mb(bytes: Long) = bytes / (1024 * 1024)
        return "android: ${android.os.Build.VERSION.SDK_INT}\n" +
            "running for: ${(android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()) / 1000} s\n" +
            "memory: ${mb(rt.totalMemory() - rt.freeMemory())} of ${mb(rt.maxMemory())} MB\n" +
            "screens: ${screens.joinToString(" > ").ifEmpty { "none" }}\n" +
            "shown: ${if (onScreen) "yes" else "no"}" +
            (if (frontUptimeMs < 0) "" else " (front ${(android.os.SystemClock.uptimeMillis() - frontUptimeMs) / 1000} s ago)")
    }

    /** Installs the uncaught-exception handler once per process. [agents] is read only when a crash happens. */
    fun install(context: Context, agents: () -> String): Thread.UncaughtExceptionHandler? {
        synchronized(this) {
            agentsProvider = agents
            installedHandler?.let { return null }
            val app = context.applicationContext
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            // A reset leaves the old handler on the thread; never chain to it, or one crash writes twice.
            val chain = if (previous in installedHandlers) null else previous
            val ours = Thread.UncaughtExceptionHandler { thread, error ->
                runCatching { write(app, "crash", stackText(thread, error), runCatching { agentsProvider() }.getOrElse { "" }) }
                chain?.uncaughtException(thread, error)
            }
            installedHandler = ours
            installedHandlers.add(ours)
            Thread.setDefaultUncaughtExceptionHandler(ours)
            return previous
        }
    }

    /** Starts the freeze watchdog once per process. The main thread beats once a second; a worker checks it. */
    fun startWatchdog(context: Context, agents: () -> String): Watchdog {
        synchronized(this) {
            agentsProvider = agents
            watchdog?.let { return it }
            val app = context.applicationContext
            val wd = Watchdog(FREEZE_AFTER_MS, mainThread = { Looper.getMainLooper().thread })
            // Round 3 M2: set the initial baseline synchronously so a startup stall before the
            // first queued beat runs still triggers a freeze report.
            wd.beat()
            watchdog = wd
            val handler = Handler(Looper.getMainLooper())
            val beat = object : Runnable {
                override fun run() {
                    wd.beat()
                    handler.postDelayed(this, BEAT_MS)
                }
            }
            handler.post(beat)
            val worker = Thread {
                while (true) {
                    try {
                        Thread.sleep(CHECK_MS)
                    } catch (_: InterruptedException) {
                        break
                    }
                    val stack = wd.check() ?: continue
                    runCatching { writeFreeze(app, stack, runCatching { agentsProvider() }.getOrElse { "" }) }
                }
            }
            worker.isDaemon = true
            worker.name = "herdrdroid-watchdog"
            worker.start()
            return wd
        }
    }

    /** M2: called when the app returns to the foreground, so a doze or background pause is not a freeze. */
    fun onWake() {
        watchdog?.onWake()
        onScreen = true
        frontUptimeMs = android.os.SystemClock.uptimeMillis()
    }

    /** 2.3.5 step 9: called when the app leaves the foreground (MainActivity.onStop). */
    fun onSleep() {
        onScreen = false
    }

    /** Writes a freeze report with the main thread's stack. */
    fun writeFreeze(context: Context, mainStack: String, agents: String) {
        write(context.applicationContext, "freeze", mainStack, agents)
    }

    /** The reports on this phone, oldest first. */
    fun pending(context: Context): List<PendingCrashReport> = files(dir(context)).map { PendingCrashReport(it, kindOf(it.name)) }

    private fun files(dir: File): List<File> =
        dir.listFiles()?.filter { it.isFile && (it.name.startsWith("crash-") || it.name.startsWith("freeze-")) }
            ?.sortedWith(compareBy({ it.lastModified() }, { it.name.substringAfter('-') })).orEmpty()

    /** Those the box at the start has not shown yet. */
    fun unoffered(context: Context): List<PendingCrashReport> = pending(context).filterNot { mark(it, "offered").exists() }

    fun markOffered(report: PendingCrashReport) = write(mark(report, "offered"), "")

    /** The public issue's address, "" when a post may or may not have gone, null when none was tried. */
    fun issue(report: PendingCrashReport): String? = mark(report, "issue").takeIf { it.isFile }?.let { runCatching { it.readText() }.getOrNull() }

    fun setIssue(report: PendingCrashReport, url: String?) {
        if (url == null) mark(report, "issue").delete() else write(mark(report, "issue"), url)
    }

    /** What is known about a report sits in a folder beside it, so the report itself stays as it was written. */
    private fun mark(report: PendingCrashReport, what: String) = File(File(report.file.parentFile, what), report.name)

    private fun write(file: File, text: String) {
        runCatching { file.parentFile?.mkdirs(); file.writeText(text) }
    }

    /** Deletes one report, on the user's word. */
    fun discard(report: PendingCrashReport) {
        report.file.delete()
        mark(report, "offered").delete()
        mark(report, "issue").delete()
    }

    internal fun write(context: Context, kind: String, stack: String, agents: String) {
        val dir = dir(context)
        dir.mkdirs()
        // Keep the newest [MAX_FILES]. The newest crash stays, however many freezes come after it.
        val kept = files(dir)
        val crash = if (kind == "crash") null else kept.lastOrNull { it.name.startsWith("crash-") }
        kept.filter { it != crash }.take((kept.size - (MAX_FILES - 1)).coerceAtLeast(0))
            .forEach { discard(PendingCrashReport(it, kindOf(it.name))) }
        val name = "$kind-${stamp.get()!!.format(Date())}.txt"
        val body = buildString {
            appendLine("HerdrDroid ${BuildConfig.VERSION_NAME} $kind report")
            appendLine("app version: ${BuildConfig.VERSION_NAME}")
            // Round 3 M1: redact bare IPv4 addresses and user@host labels so unnamed servers never leak.
            val noUserHost = Regex("""\b[\w.+-]+@[\w.-]+(?::\d+)?\b""").replace(agents, "[server redacted]")
            val safeAgents = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\b""").replace(noUserHost, "[address redacted]")
            appendLine("agents: ${safeAgents.ifBlank { "none" }}")
            appendLine(runCatching { facts() }.getOrElse { "facts: not read" })
            appendLine()
            appendLine(stack)
        }
        File(dir, name).writeText(Redact.text(body))
    }

    /** Formats agent names and server count without server labels (which may contain private hostnames). */
    internal fun formatAgents(agents: Collection<String>, serverCount: Int): String = buildString {
        val clean = agents.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (clean.isNotEmpty()) append(clean.joinToString(","))
        if (serverCount > 0) {
            if (isNotEmpty()) append("; ")
            append("$serverCount server").append(if (serverCount == 1) "" else "s")
        }
    }

    /** L1: clears the once-per-process guards so a test can install again. Never called by the app. */
    fun resetForTest() {
        synchronized(this) {
            installedHandler = null
            watchdog = null
            screens = emptyList()
            onScreen = false
            frontUptimeMs = -1L
        }
    }

    /** In the app's files, which Android never clears by itself. Reports that 2.3.1 left in the cache move here. */
    fun dir(context: Context): File = File(context.filesDir, DIR).also { now ->
        File(context.cacheDir, DIR).listFiles()?.forEach { old -> now.mkdirs(); old.renameTo(File(now, old.name)) }
    }

    private fun kindOf(name: String) = if (name.startsWith("crash-")) "crash" else "freeze"

    /**
     * M1: class names and frames only. An exception message can hold a file path or a bare host name
     * (`open /home/user/x on some-box failed`), which [Redact] does not know, so it is never written.
     */
    internal fun stackText(thread: Thread, error: Throwable): String = buildString {
        append("thread ").append(thread.name).append(": ").append(error.javaClass.name).append('\n')
        var e: Throwable? = error
        var depth = 0
        while (e != null && depth < 8) {
            if (depth > 0) append("caused by ").append(e.javaClass.name).append('\n')
            for (frame in e.stackTrace) append("\tat ").append(frame).append('\n')
            val next = e.cause
            e = if (next === e) null else next
            depth++
        }
    }
}
