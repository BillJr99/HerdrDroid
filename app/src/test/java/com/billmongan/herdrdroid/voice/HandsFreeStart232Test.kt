package com.billmongan.herdrdroid.voice

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** 2.3.2: Android crashes an app whose foreground service stops before it called startForeground. */
@RunWith(AndroidJUnit4::class)
class HandsFreeStart232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @After fun clean() { HandsFreeService.command = null; HandsFreeService.admitStart = null }

    @Test fun aRefusedStartGoesToTheForegroundFirstAndLeavesNoNotification() {
        HandsFreeService.command = {}
        HandsFreeService.admitStart = { false }
        val service = Robolectric.buildService(HandsFreeService::class.java, Intent(app, HandsFreeService::class.java)).create().startCommand(0, 1).get()
        assertNotEquals("startForeground came first", 0, shadowOf(service).lastForegroundNotificationId)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertNull(shadowOf(service).lastForegroundNotification)
        assertFalse(HandsFreeService.active)
    }

    @Test fun aStopBeforeItBeganLeavesTheRefusalToTheService() {
        ContextCompat.startForegroundService(app, Intent(app, HandsFreeService::class.java))
        HandsFreeService.stop(app)
        assertNull(shadowOf(app).nextStoppedService)
    }
}
