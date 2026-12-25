package com.billmongan.herdrdroid.diag

import android.app.Application
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** The crash and freeze report files: one per event, sanitized, kept until deleted. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class CrashReportTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before fun reset() {
        // The goroutine-like guards live for the process; each test starts from a clean slate.
        com.billmongan.herdrdroid.diag.CrashReport.resetForTest()
        Thread.getAllStackTraces().keys.filter { it.isAlive && it.name == "herdrdroid-watchdog" }
            .forEach { it.interrupt() }
        Thread.setDefaultUncaughtExceptionHandler(null)
    }

    @After fun clean() { CrashReport.dir(app).deleteRecursively() }

    @Test fun theHandlerWritesOneSanitizedFilePerCrash() {
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(null)
        CrashReport.install(app) { "server: claude, pi" }
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(
            Thread.currentThread(),
            RuntimeException("boom for " + "user" + "@" + "example.com" + " token=secret-token"),
        )
        Thread.setDefaultUncaughtExceptionHandler(old)

        val pending = CrashReport.pending(app)
        assertEquals(1, pending.size)
        val text = pending.single().text
        assertTrue(text, text.contains("app version:"))
        assertTrue(text, text.contains("server: claude, pi"))
        assertTrue(text, text.contains("RuntimeException"))
        assertFalse(text, text.contains("user@example.com"))
        assertFalse(text, text.contains("secret-token"))
    }

    @Test fun freezeReportSaysWhetherTheAppWasOnScreen() {
        CrashReport.onSleep()
        CrashReport.writeFreeze(app, "main stack line", "agents: pi")
        var text = CrashReport.pending(app).single().text
        assertTrue(text, text.contains("shown: no"))
        CrashReport.onWake()
        CrashReport.writeFreeze(app, "main stack line", "agents: pi")
        text = CrashReport.pending(app).last().text
        assertTrue(text, text.contains("shown: yes"))
        assertTrue(text, text.contains("front ") && text.contains("s ago"))
    }

    @Test fun aFreezeReportIsWrittenAndListed() {
        CrashReport.writeFreeze(app, "main stack line", "agents: pi")
        val pending = CrashReport.pending(app)
        assertEquals(1, pending.size)
        assertEquals("freeze", pending.single().kind)
        assertTrue(pending.single().text.contains("main stack line"))
    }

    /** 2.3.2: enough to tell a crash apart, and only the kind of a page: never the pane, server or path it shows. */
    @Test fun theReportSaysWhichPagesWereOpenAndHowMuchMemoryIsUsed() {
        val vm = com.billmongan.herdrdroid.AppViewModel(app)
        vm.screen = com.billmongan.herdrdroid.Screen.Home
        repeat(9) {
            vm.screen = com.billmongan.herdrdroid.Screen.Files("/made-up/folder", com.billmongan.herdrdroid.Screen.Home)
            vm.screen = com.billmongan.herdrdroid.Screen.Agent("made-up-pane")
        }
        CrashReport.write(app, "crash", "stack", "agents")
        val text = CrashReport.pending(app).single().text
        assertTrue(text, text.lines().contains("screens: " + List(4) { "Files > Agent" }.joinToString(" > ")))
        assertTrue(text, Regex("""(?m)^android: \d+\nrunning for: \d+ s\nmemory: \d+ of \d+ MB$""").containsMatchIn(text))
        assertFalse(text, text.contains("made-up"))
    }

    @Test fun discardRemovesTheFile() {
        CrashReport.write(app, "crash", "stack", "agents")
        val report = CrashReport.pending(app).single()
        CrashReport.discard(report)
        assertTrue(CrashReport.pending(app).isEmpty())
    }

    /** M1: a rotated or recreated activity installs again; one crash must still write one file. */
    @Test fun aSecondInstallDoesNotWriteASecondFileForOneCrash() {
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(null)
        CrashReport.install(app) { "agents: claude" }
        CrashReport.install(app) { "agents: claude" }
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), RuntimeException("boom"))
        Thread.setDefaultUncaughtExceptionHandler(old)
        assertEquals(1, CrashReport.pending(app).size)
    }

    /** M1: the watchdog is started once per process, however often the activity is recreated. */
    @Test fun startingTheWatchdogTwiceRunsOneWorker() {
        CrashReport.startWatchdog(app) { "agents: claude" }
        CrashReport.startWatchdog(app) { "agents: claude" }
        val workers = Thread.getAllStackTraces().keys.count { it.isAlive && it.name == "herdrdroid-watchdog" }
        assertEquals(1, workers)
    }

    /** L1: a server label can hold an address; the report must not carry one. */
    @Test fun aServerLabelWithAnAddressIsNotInTheReport() {
        val home = "192.0.2.19"
        val lab = "192.0.2.4"
        CrashReport.write(app, "crash", "stack", "Home $home, Lab $lab")
        val text = CrashReport.pending(app).single().text
        assertFalse(text, text.contains(home))
        assertFalse(text, text.contains(lab))
    }

    /** M1: an exception message can hold a path or a bare hostname; neither may reach the report. */
    @Test fun aPathAndHostnameInAMessageIsNotInTheReport() {
        val e = RuntimeException("open /home/user/project/screen.txt on fixture-box failed")
        CrashReport.write(app, "crash", CrashReport.stackText(Thread.currentThread(), e), "agents: claude")
        val text = CrashReport.pending(app).single().text
        assertFalse(text, text.contains("/home/user"))
        assertFalse(text, text.contains("fixture-box"))
        assertTrue(text, text.contains("RuntimeException"))
        assertTrue(text, text.contains("CrashReportTest"))
    }

    /** M3: after a rotation the newest activity's agent list is the one reported. */
    @Test fun aReinstallUsesTheNewActivitysAgentList() {
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(null)
        CrashReport.resetForTest()
        CrashReport.install(app) { "agents: first-activity" }
        CrashReport.install(app) { "agents: second-activity" }
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), RuntimeException("boom"))
        Thread.setDefaultUncaughtExceptionHandler(old)
        val text = CrashReport.pending(app).single().text
        assertTrue(text, text.contains("second-activity"))
        assertFalse(text, text.contains("first-activity"))
    }

    /** L1: a reset seam, so the once-per-process guards do not leak between tests. */
    @Test fun theGuardsCanBeResetForTests() {
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(null)
        CrashReport.install(app) { "agents: one" }
        CrashReport.resetForTest()
        CrashReport.install(app) { "agents: two" }
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), RuntimeException("boom"))
        Thread.setDefaultUncaughtExceptionHandler(old)
        assertTrue(CrashReport.pending(app).single().text.contains("two"))
    }

    /** L2: a share that cannot prepare its copy keeps the report, so the next start offers it again. */
    @Test fun aFailedCopyKeepsTheReport() {
        CrashReport.write(app, "crash", "stack", "agents")
        val report = CrashReport.pending(app).single()
        val shared = java.io.File(app.cacheDir, "shared")
        try {
            // Block the shared directory with a regular file so copyTo fails while report.file stays intact.
            shared.deleteRecursively()
            shared.writeText("block")
            val sent = com.billmongan.herdrdroid.ui.shareCrashReport(app, report)
            assertFalse(sent)
            assertEquals("the report stays for a retry", 1, CrashReport.pending(app).size)
            assertTrue(report.file.exists())
        } finally {
            shared.deleteRecursively()
        }
    }

    /** Round 3 M1: an unnamed server label (user@host) must be redacted from the report. */
    @Test fun anUnnamedServerUserAtHostIsNotInTheReport() {
        val unnamed = "alice" + "@" + "workstation-01.local"
        CrashReport.write(app, "crash", "stack", "$unnamed: claude; $unnamed")
        val text = CrashReport.pending(app).single().text
        assertFalse(text, text.contains("alice"))
        assertFalse(text, text.contains("workstation-01"))
        assertTrue(text, text.contains("claude"))
        assertEquals("claude,pi; 2 servers", CrashReport.formatAgents(listOf("claude", "pi", "claude", ""), 2))
    }

    /** Step 9: a startup stall is a worker that really runs while the main thread never beats.
     * Small advances with no beats accumulate worker time; the arming look plus the confirming
     * look then report. (The old single-jump version of this test asserted the false freeze
     * step 9 removes: one look with a 5 s jump is a paused process, not a stuck main thread.) */
    @Test fun startWatchdogSetsBaselineSynchronouslySoAStartupStallIsReported() {
        val looper = Shadows.shadowOf(android.os.Looper.getMainLooper())
        looper.pause()
        val wd = CrashReport.startWatchdog(app) { "claude" }
        // Do not drain the main looper: the posted first beat never runs, the worker keeps checking.
        var stack: String? = null
        var now = SystemClock.uptimeMillis()
        repeat(10) {
            now += CrashReport.CHECK_MS
            // Keep driving the worker after the first report: later looks return null
            // (one report per freeze), which must not erase the stack already found.
            if (stack == null) stack = wd.check(now = now)
        }
        assertNotNull("a startup stall with the worker running must produce a freeze stack", stack)
    }

    /** Step 9: one look with a >5 s jump is a paused process with no worker runtime: no report. */
    @Test fun aSingleJumpWithoutWorkerTimeIsNotAStartupFreeze() {
        val looper = Shadows.shadowOf(android.os.Looper.getMainLooper())
        looper.pause()
        val wd = CrashReport.startWatchdog(app) { "claude" }
        val stack = wd.check(now = SystemClock.uptimeMillis() + CrashReport.FREEZE_AFTER_MS + 1)
        assertNull("a single time jump with no worker time between must not report a freeze", stack)
    }

    @Test fun theNewestTenStayAndTheNewestCrashIsNeverDropped() {
        CrashReport.write(app, "crash", "the crash", "a")
        val crash = CrashReport.pending(app).single()
        crash.file.setLastModified(1_000)
        for (i in 1..14) {
            CrashReport.write(app, "freeze", "freeze $i", "a")
            Thread.sleep(3)
        }
        val kept = CrashReport.pending(app)
        assertEquals(CrashReport.MAX_FILES, kept.size)
        assertEquals(10, CrashReport.MAX_FILES)
        assertTrue(kept.any { it.name == crash.name })
        assertTrue(kept.any { "freeze 14" in it.text })
        assertFalse(kept.any { "freeze 1\n" in it.text })
    }

    /** 2.3.1 wrote its reports in the cache, which Android may clear. */
    @Test fun aReportFromTheOldPlaceMovesAndShows() {
        val old = java.io.File(app.cacheDir, CrashReport.DIR).apply { mkdirs() }
        java.io.File(old, "crash-20260101-010101-001.txt").writeText("old report")
        val report = CrashReport.pending(app).single()
        assertEquals("old report", report.text)
        assertEquals("crash", report.kind)
        assertTrue(report.file.path.startsWith(app.filesDir.path))
        assertEquals(1, CrashReport.unoffered(app).size)
    }

    @Test fun whatIsKnownAboutAReportGoesWithIt() {
        CrashReport.write(app, "crash", "stack", "a")
        val report = CrashReport.pending(app).single()
        CrashReport.markOffered(report)
        CrashReport.setIssue(report, "")
        // A second look, as after a restart.
        assertEquals("", CrashReport.issue(CrashReport.pending(app).single()))
        assertTrue(CrashReport.unoffered(app).isEmpty())
        CrashReport.discard(report)
        assertEquals(null, CrashReport.issue(report))
    }
}
