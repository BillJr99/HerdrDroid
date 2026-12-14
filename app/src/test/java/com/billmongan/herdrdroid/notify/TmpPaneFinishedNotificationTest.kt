package com.billmongan.herdrdroid.notify

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * S5 finished-offer notification (design 2.5): its own namespaced tag per server and exact tab, so it
 * never overwrites a normal done/needs-you alert; tapping opens the exact pane on its exact server;
 * while the vault is locked neither title nor text names the pane or its server. Synthetic only.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class TmpPaneFinishedNotificationTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    @Test fun lockedTextNamesNothing() {
        assertEquals("A temporary pane finished", Notify.tmpFinishedTitle("Fixture Server", "pi-tmp1", locked = true))
        assertEquals(Notify.LOCKED_TEXT, Notify.tmpFinishedBody("pi-tmp1", locked = true))
        assertFalse(Notify.tmpFinishedTitle("Fixture Server", "pi-tmp1", locked = true).contains("pi-tmp1"))
        assertFalse(Notify.tmpFinishedTitle("Fixture Server", "pi-tmp1", locked = true).contains("Fixture"))
    }

    @Test fun unlockedTextNamesLabelAndServer() {
        assertEquals("pi-tmp1 finished · Fixture Server", Notify.tmpFinishedTitle("Fixture Server", "pi-tmp1", locked = false))
        assertEquals(
            "pi-tmp1 has finished. Open it, or close it when you're done.",
            Notify.tmpFinishedBody("pi-tmp1", locked = false),
        )
    }

    @Test fun postedFinishedOfferUsesItsOwnTagAndExactOpenIntent() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Notify.channels(app)
        val mgr = app.getSystemService(NotificationManager::class.java)

        Notify.tmpPaneFinished(app, "srv-a", "Fixture", "p1", "w2:t101", "pi-tmp1")
        // A normal done alert for the same pane is a different notification, not overwritten.
        Notify.done(app, "srv-a", "Fixture", "p1", "pi", "preview")

        val posted = mgr.activeNotifications
        assertEquals("offer and done coexist", 2, posted.size)
        val offer = posted.single { it.tag == "${Notify.TMP_OFFER_TAG}|srv-a|w2:t101" }
        val done = posted.single { it.tag == null }
        assertEquals(0x7A5, offer.id)
        assertTrue("no action or Reply button on the offer", offer.notification.actions.isNullOrEmpty())
        assertEquals("pi-tmp1 finished · Fixture", offer.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(
            "pi-tmp1 has finished. Open it, or close it when you're done.",
            offer.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )
        assertNotNull(done)
        val intent = shadowOf(offer.notification.contentIntent).savedIntent
        assertEquals("srv-a", intent.getStringExtra(Notify.EXTRA_SERVER))
        assertEquals("p1", intent.getStringExtra(Notify.EXTRA_PANE))
    }

    @Test fun sameTabOnAnotherServerIsAnotherNotification() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Notify.channels(app)
        val mgr = app.getSystemService(NotificationManager::class.java)
        Notify.tmpPaneFinished(app, "srv-a", "Fixture A", "p1", "w2:t101", "pi-tmp1")
        Notify.tmpPaneFinished(app, "srv-b", "Fixture B", "p9", "w2:t101", "pi-tmp1")
        assertEquals(2, mgr.activeNotifications.size)
        assertEquals(
            setOf("${Notify.TMP_OFFER_TAG}|srv-a|w2:t101", "${Notify.TMP_OFFER_TAG}|srv-b|w2:t101"),
            mgr.activeNotifications.map { it.tag }.toSet(),
        )
        val b = mgr.activeNotifications.single { it.tag == "${Notify.TMP_OFFER_TAG}|srv-b|w2:t101" }
        val intent = shadowOf(b.notification.contentIntent).savedIntent
        assertEquals("srv-b", intent.getStringExtra(Notify.EXTRA_SERVER))
        assertEquals("p9", intent.getStringExtra(Notify.EXTRA_PANE))
    }

    @Test fun clearTmpOfferCancelsOnlyTheExactOffer() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Notify.channels(app)
        val mgr = app.getSystemService(NotificationManager::class.java)

        // Two offers on the same tab (different servers) plus a normal untagged done alert.
        Notify.tmpPaneFinished(app, "srv-a", "Fixture A", "p1", "w2:t101", "pi-tmp1")
        Notify.tmpPaneFinished(app, "srv-b", "Fixture B", "p9", "w2:t101", "pi-tmp1")
        Notify.done(app, "srv-a", "Fixture A", "p1", "pi", "preview")
        assertEquals(3, mgr.activeNotifications.size)

        // Clearing srv-a's offer leaves srv-b's offer and the untagged done alert untouched.
        Notify.clearTmpOffer(app, "srv-a", "w2:t101")
        assertEquals(
            setOf("${Notify.TMP_OFFER_TAG}|srv-b|w2:t101", null),
            mgr.activeNotifications.map { it.tag }.toSet(),
        )

        // Clearing again is a no-op: exactly the one offer is gone, nothing else moves.
        Notify.clearTmpOffer(app, "srv-a", "w2:t101")
        assertEquals(2, mgr.activeNotifications.size)
        assertTrue(mgr.activeNotifications.any { it.tag == "${Notify.TMP_OFFER_TAG}|srv-b|w2:t101" })
        assertTrue(mgr.activeNotifications.any { it.tag == null })
    }
}
