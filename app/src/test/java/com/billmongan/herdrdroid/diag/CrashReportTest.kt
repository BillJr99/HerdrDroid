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
            RuntimeException("boom for alice@example.com token=ghp_abcdefghijklmnopqrstuvwxyz0123"),
        )
        Thread.setDefaultUncaughtExceptionHandler(old)

        val pending = CrashReport.pending(app)
        assertEquals(1, pending.size)
        val text = pending.single().text
        assertTrue(text, text.contains("app version:"))
        assertTrue(text, text.contains("server: claude, pi"))
        assertTrue(text, text.contains("RuntimeException"))
        assertFalse(text, text.contains("alice@example.com"))
        assertFalse(text, text.contains("ghp_abcdefghijklmnopqrstuvwxyz0123"))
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
}
