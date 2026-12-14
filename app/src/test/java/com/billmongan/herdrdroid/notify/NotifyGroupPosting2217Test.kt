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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 2.2.17: Notify.needsYou posts the actionable alert once, leaves it alone on a repeat of the same
 *  prompt, and collapses a rate-limited new prompt into a grouped card naming the server and count.
 *  AlertGrouping is a process-wide singleton, so every test uses its own pane key. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class NotifyGroupPosting2217Test {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private fun mgr() = app.getSystemService(NotificationManager::class.java)
    private fun title(pane: String): String =
        mgr().activeNotifications.single { it.id == ("srv|$pane").hashCode() }
            .notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    private val choices = listOf(Choice("Yes", "1", false), Choice("No", "2", false))

    @Before fun perms() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Notify.channels(app)
    }

    @After fun resetVault() { com.billmongan.herdrdroid.store.Vaults.setLockedOverrideForTest(null) }

    @Test fun aRepeatOfTheShownPromptKeepsTheActionableNotification() {
        Notify.needsYou(app, "srv", "Fixture", "p-repeat", "pi", "Continue?", choices)
        val first = title("p-repeat")
        assertTrue(first.contains("pi needs you · Fixture"))
        Notify.needsYou(app, "srv", "Fixture", "p-repeat", "pi", "Continue?", choices)
        assertEquals(first, title("p-repeat"))
    }

    @Test fun aRateLimitedNewPromptPostsTheGroupedCardWithServerAndPlural() {
        Notify.needsYou(app, "srv", "Fixture", "p-grouped", "pi", "First?", choices)
        Notify.needsYou(app, "srv", "Fixture", "p-grouped", "pi", "Second?", choices)
        Notify.needsYou(app, "srv", "Fixture", "p-grouped", "pi", "Third?", choices)
        assertEquals("pi: 3 prompts waiting · Fixture", title("p-grouped"))
    }

    @Test fun aGroupedCardWithOnePendingPromptSaysPromptSingular() {
        val pane = "p-singular"
        val now = System.currentTimeMillis()
        AlertGrouping.offer("srv|$pane", "a", now)
        AlertGrouping.offer("srv|$pane", "b", now + 1)
        AlertGrouping.answered("srv|$pane", "a")
        AlertGrouping.answered("srv|$pane", "b")
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", "Next?", choices)
        assertEquals("pi: 1 prompt waiting · Fixture", title(pane))
    }

    @Test fun aQuietUpdateRetargetsTheTrackedIdentity() {
        val pane = "p-quiet"
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", "Neutral?", choices)
        val confirmed = alertIdentity(Prompt("Confirmed?", choices))
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", "Confirmed?", choices, quietUpdate = true)
        assertEquals(1, AlertGrouping.pending("srv|$pane"))
        AlertGrouping.answered("srv|$pane", confirmed)
        assertEquals(0, AlertGrouping.pending("srv|$pane"))
    }

    @Test fun aButtonAnswerRemovesThePromptFromTheGroup() {
        val pane = "p-button"
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", "Continue?", choices)
        val identity = alertIdentity(Prompt("Continue?", choices))
        assertEquals(1, AlertGrouping.pending("srv|$pane"))
        // The posted card really carries the question body and an answer action; answering from it
        // removes the prompt and clears the notification.
        val posted = mgr().activeNotifications.single { it.id == ("srv|$pane".hashCode()) }.notification
        assertEquals("pi needs you · Fixture", posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("Continue?", posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue(posted.actions != null && posted.actions.isNotEmpty())
        val intent = Intent(app, ActionReceiver::class.java)
            .putExtra(Notify.EXTRA_SERVER, "srv").putExtra(Notify.EXTRA_PANE, pane).putExtra("identity", identity)
            .putExtra("keys", "1").putExtra("question", "Continue?").putExtra("agent", "pi")
            .putExtra("options", Notify.alertOptionsSig(choices))
        ActionReceiver().onReceive(app, intent)
        assertEquals(0, AlertGrouping.pending("srv|$pane"))
        assertEquals(0, mgr().activeNotifications.count { it.id == ("srv|$pane".hashCode()) })
    }

    // Fix round 2 review findings (High): a vault that locks after an actionable alert is posted
    // must replace the visible notification body, not keep the old one.

    @Test fun lockingAfterAnActionableAlertReplacesTheNotificationBody() {
        val pane = "p-lock-after"
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", "Continue?", choices)
        assertTrue(title(pane).contains("pi needs you"))
        com.billmongan.herdrdroid.store.Vaults.setLockedOverrideForTest(true)
        try {
            Notify.needsYou(app, "srv", "Fixture", pane, "pi", "Continue?", choices)
            val n = mgr().activeNotifications.single { it.id == ("srv|$pane".hashCode()) }.notification
            assertEquals("HerdrDroid is locked", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals(Notify.LOCKED_TEXT, n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertTrue(n.actions == null || n.actions.isEmpty())
        } finally {
            com.billmongan.herdrdroid.store.Vaults.setLockedOverrideForTest(null)
        }
    }

    @Test fun relockingOnADuplicateKeepsTheCardClearAndUnactionable() {
        val pane = "p-relock"
        com.billmongan.herdrdroid.store.Vaults.setLockedOverrideForTest(true)
        try {
            Notify.needsYou(app, "srv", "Fixture", pane, "pi", "First?", choices)
            Notify.needsYou(app, "srv", "Fixture", pane, "pi", "First?", choices)
            val n = mgr().activeNotifications.single { it.id == ("srv|$pane".hashCode()) }.notification
            assertTrue(n.actions == null || n.actions.isEmpty())
            assertTrue("HerdrDroid is locked" == n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        } finally {
            com.billmongan.herdrdroid.store.Vaults.setLockedOverrideForTest(null)
        }
    }

    @Test fun lockedBurstsStillCollapseIntoTheGroup() {
        val pane = "p-locked"
        com.billmongan.herdrdroid.store.Vaults.setLockedOverrideForTest(true)
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", "First?", choices)
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", "Second?", choices)
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", "Third?", choices)
        assertEquals("pi: 3 prompts waiting · Fixture", title(pane))
    }
}
