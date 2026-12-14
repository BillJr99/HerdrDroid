package com.billmongan.herdrdroid.notify

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 2.2.17: Notify.needsYou posts the actionable alert once, leaves it alone on a repeat of the same
 *  prompt, and collapses a rate-limited new prompt into a grouped card naming the server and count. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class NotifyGroupPosting2217Test {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private fun mgr() = app.getSystemService(NotificationManager::class.java)
    private fun title(): String =
        mgr().activeNotifications.single().notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    private val choices = listOf(Choice("Yes", "1", false), Choice("No", "2", false))

    @Before fun perms() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Notify.channels(app)
    }

    @Test fun aRepeatOfTheShownPromptKeepsTheActionableNotification() {
        Notify.needsYou(app, "srv", "Fixture", "p1", "pi", "Continue?", choices)
        val first = title()
        assertTrue(first.contains("pi needs you · Fixture"))
        Notify.needsYou(app, "srv", "Fixture", "p1", "pi", "Continue?", choices)
        assertEquals(first, title())
    }

    @Test fun aRateLimitedNewPromptPostsTheGroupedCardWithServerAndPlural() {
        Notify.needsYou(app, "srv", "Fixture", "p1", "pi", "First?", choices)
        Notify.needsYou(app, "srv", "Fixture", "p1", "pi", "Second?", choices)
        Notify.needsYou(app, "srv", "Fixture", "p1", "pi", "Third?", choices)
        assertEquals("pi: 3 prompts waiting · Fixture", title())
    }

    @Test fun aGroupedCardWithOnePendingPromptSaysPromptSingular() {
        val now = System.currentTimeMillis()
        AlertGrouping.offer("srv|p1", "a", now)
        AlertGrouping.offer("srv|p1", "b", now + 1)
        AlertGrouping.answered("srv|p1", "a")
        AlertGrouping.answered("srv|p1", "b")
        Notify.needsYou(app, "srv", "Fixture", "p1", "pi", "Next?", choices)
        assertEquals("pi: 1 prompt waiting · Fixture", title())
    }

    @Test fun aQuietUpdateRetargetsTheTrackedIdentity() {
        Notify.needsYou(app, "srv", "Fixture", "p1", "pi", "Neutral?", choices)
        val confirmed = alertIdentity(Prompt("Confirmed?", choices))
        Notify.needsYou(app, "srv", "Fixture", "p1", "pi", "Confirmed?", choices, quietUpdate = true)
        assertEquals(1, AlertGrouping.pending("srv|p1"))
        AlertGrouping.answered("srv|p1", confirmed)
        assertEquals(0, AlertGrouping.pending("srv|p1"))
    }

    @Test fun aButtonAnswerRemovesThePromptFromTheGroup() {
        Notify.needsYou(app, "srv", "Fixture", "p1", "pi", "Continue?", choices)
        val identity = alertIdentity(Prompt("Continue?", choices))
        assertEquals(1, AlertGrouping.pending("srv|p1"))
        val intent = Intent(app, ActionReceiver::class.java)
            .putExtra(Notify.EXTRA_SERVER, "srv").putExtra(Notify.EXTRA_PANE, "p1").putExtra("identity", identity)
        ActionReceiver().onReceive(app, intent)
        assertEquals(0, AlertGrouping.pending("srv|p1"))
    }
}
