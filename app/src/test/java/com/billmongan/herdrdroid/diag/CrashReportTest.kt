package com.billmongan.herdrdroid.diag

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The crash and freeze report files: one per event, sanitized, deleted after send or dismiss. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class CrashReportTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @After fun clean() { CrashReport.dir(app).deleteRecursively() }

    @Test fun theHandlerWritesOneSanitizedFilePerCrash() {
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(null)
        CrashReport.install(app) { "server: claude, pi" }
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(
            Thread.currentThread(),
            RuntimeException("boom for alice@example.com token=abcdefghijklmnop"),
        )
        Thread.setDefaultUncaughtExceptionHandler(old)

        val pending = CrashReport.pending(app)
        assertEquals(1, pending.size)
        val text = pending.single().text
        assertTrue(text, text.contains("app version:"))
        assertTrue(text, text.contains("server: claude, pi"))
        assertTrue(text, text.contains("RuntimeException"))
        assertFalse(text, text.contains("alice@example.com"))
        assertFalse(text, text.contains("abcdefghijklmnop"))
    }

    @Test fun aFreezeReportIsWrittenAndListed() {
        CrashReport.writeFreeze(app, "main stack line", "agents: pi")
        val pending = CrashReport.pending(app)
        assertEquals(1, pending.size)
        assertEquals("freeze", pending.single().kind)
        assertTrue(pending.single().text.contains("main stack line"))
    }

    @Test fun discardRemovesTheFileSoTheOfferIsShownOnce() {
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
        CrashReport.write(app, "crash", "stack", "Home 10.0.0.19, Lab 192.168.1.4")
        val text = CrashReport.pending(app).single().text
        assertFalse(text, text.contains("10.0.0.19"))
        assertFalse(text, text.contains("192.168.1.4"))
    }
}
