package com.billmongan.herdrdroid.questions

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.notify.Notify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class HermesPromptAlert2212Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    @Test fun onlyTheOpaqueOpenHandleCrossesTheIntentBoundary() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Notify.channels(app)
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        val key = "opaque-open-handle"
        assertTrue(Notify.hermesPrompt(app, key, "Hermes asks a Telegram question."))
        val alert = manager.allNotifications.single()
        assertTrue(alert.actions.isNullOrEmpty())
        val intent = shadowOf(alert.contentIntent).savedIntent
        assertEquals(setOf(Notify.EXTRA_HERMES_QUESTION), intent.extras?.keySet())
        assertEquals(key, intent.getStringExtra(Notify.EXTRA_HERMES_QUESTION))
        assertEquals(key, intent.data?.lastPathSegment)
        assertFalse(intent.hasExtra(Notify.EXTRA_SERVER))
        assertFalse(intent.hasExtra(Notify.EXTRA_PANE))
        Notify.clearHermesPrompt(app, key)
        assertTrue(manager.allNotifications.isEmpty())
    }
}
