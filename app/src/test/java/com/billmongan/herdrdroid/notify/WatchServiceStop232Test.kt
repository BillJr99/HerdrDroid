package com.billmongan.herdrdroid.notify

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** 2.3.2: Android crashes an app that stops a foreground service before that service called startForeground. */
@RunWith(AndroidJUnit4::class)
class WatchServiceStop232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val service = Robolectric.buildService(WatchService::class.java)

    @After fun clean() { service.destroy(); WatchService.running = false }

    @Test fun aStopRightAfterTheStartWaitsForTheService() {
        WatchService.start(app, "text")
        WatchService.stop(app)
        assertNull("stopped before startForeground", shadowOf(app).nextStoppedService)
        val s = service.create().startCommand(0, 1).get()
        // The stop takes the notification away again; its number stays.
        assertEquals("startForeground came first", 7, shadowOf(s).lastForegroundNotificationId)
        assertTrue(shadowOf(s).isStoppedBySelf)
        assertFalse(WatchService.running)
    }

    @Test fun aNewStartTakesBackTheStop() {
        WatchService.start(app, "text")
        WatchService.stop(app)
        WatchService.start(app, "text")
        val s = service.create().startCommand(0, 1).get()
        assertFalse(shadowOf(s).isStoppedBySelf)
        assertTrue(WatchService.running)
        WatchService.stop(app)
        assertNotNull("a running service is stopped at once", shadowOf(app).nextStoppedService)
        WatchService.start(app, "text")
        WatchService.stop(app)
        assertNull("started again before the old one was gone: this stop waits too", shadowOf(app).nextStoppedService)
        service.startCommand(0, 2)
        assertFalse(WatchService.running)
    }
}
