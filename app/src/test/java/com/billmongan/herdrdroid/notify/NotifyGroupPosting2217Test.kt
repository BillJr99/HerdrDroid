package com.billmongan.herdrdroid.notify

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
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
    @get:Rule val idleMainLooper = IdleMainLooperRule()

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
        val first = mgr().activeNotifications.single { it.id == ("srv|p-repeat").hashCode() }.notification
        val firstTitle = first.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        val firstBody = first.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        val firstActions = first.actions?.map { it.title.toString() }.orEmpty()
        assertTrue(firstTitle.contains("pi needs you · Fixture"))
        assertTrue(firstBody.contains("Continue?"))
        assertEquals(listOf("Yes", "No"), firstActions.take(2))
        Notify.needsYou(app, "srv", "Fixture", "p-repeat", "pi", "Continue?", choices)
        val after = mgr().activeNotifications.single { it.id == ("srv|p-repeat").hashCode() }.notification
        assertEquals(firstTitle, after.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(firstBody, after.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(firstActions, after.actions?.map { it.title.toString() }.orEmpty())
    }

    @Test fun aRateLimitedNewPromptPostsTheGroupedCardWithServerAndPlural() {
        Notify.needsYou(app, "srv", "Fixture", "p-grouped", "pi", "First?", choices)
        Notify.needsYou(app, "srv", "Fixture", "p-grouped", "pi", "Second?", choices)
        Notify.needsYou(app, "srv", "Fixture", "p-grouped", "pi", "Third?", choices)
        assertEquals("pi: 3 prompts waiting · Fixture", title("p-grouped"))
    }

    @Test fun aGroupedCardWithOnePendingPromptSaysPromptSingular() {
        assertEquals("pi: 1 prompt waiting · Fixture", Notify.groupedWaitingTitle("pi", 1, "Fixture"))
        assertEquals("pi: 3 prompts waiting · Fixture", Notify.groupedWaitingTitle("pi", 3, "Fixture"))
        // After every prior prompt is answered, a new prompt starts a fresh actionable alert.
        val pane = "p-singular"
        val now = System.currentTimeMillis()
        AlertGrouping.offer("srv|$pane", "a", now)
        AlertGrouping.offer("srv|$pane", "b", now + 1)
        AlertGrouping.answered("srv|$pane", "a")
        AlertGrouping.answered("srv|$pane", "b")
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", "Next?", choices)
        assertEquals("pi needs you · Fixture", title(pane))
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
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", "Continue?", choices, origin = "orig-btn")
        val identity = alertIdentity(Prompt("Continue?", choices))
        assertEquals(1, AlertGrouping.pending("srv|$pane"))
        // The posted card really carries the question body and an answer action; exercising the
        // actual posted PendingIntent delivers the answer with origin and removes the prompt.
        val posted = mgr().activeNotifications.single { it.id == ("srv|$pane".hashCode()) }.notification
        assertTrue(posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString().contains("pi needs you"))
        assertTrue(posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Continue?"))
        assertTrue(posted.actions != null && posted.actions.isNotEmpty())
        val savedIntent = shadowOf(posted.actions[0].actionIntent).savedIntent
        assertEquals("srv", savedIntent.getStringExtra(Notify.EXTRA_SERVER))
        assertEquals(pane, savedIntent.getStringExtra(Notify.EXTRA_PANE))
        assertEquals(identity, savedIntent.getStringExtra("identity"))
        assertEquals("orig-btn", savedIntent.getStringExtra("origin"))
        assertEquals("1", savedIntent.getStringExtra("keys"))
        assertEquals("Continue?", savedIntent.getStringExtra("question"))
        assertEquals(alertOptionsSig(choices), savedIntent.getStringExtra("options"))
        val received = mutableListOf<NotifyAction>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch { AppBus.actions.collect { received += it } }
        try {
            ActionReceiver().onReceive(app, savedIntent)
        } finally {
            job.cancel()
        }
        assertEquals(1, received.size)
        assertEquals("orig-btn", received.single().origin)
        assertEquals("1", received.single().keys)
        assertEquals(identity, received.single().identity)
        assertEquals(0, AlertGrouping.pending("srv|$pane"))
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
        assertEquals(3, AlertGrouping.pending("srv|$pane"))
        val posted = mgr().activeNotifications.filter { it.id == ("srv|$pane").hashCode() }
        assertEquals(1, posted.size)
        val n = posted.single().notification
        assertEquals("HerdrDroid is locked", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(Notify.LOCKED_TEXT, n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue(n.actions == null || n.actions.isEmpty())
    }

    @Test fun unlockAfterLockedOfferPostsTheActionableCard() {
        val pane = "p-unlock-repost"
        com.billmongan.herdrdroid.store.Vaults.setLockedOverrideForTest(true)
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", "Continue?", choices)
        assertEquals("HerdrDroid is locked", title(pane))
        com.billmongan.herdrdroid.store.Vaults.setLockedOverrideForTest(false)
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", "Continue?", choices)
        val n = mgr().activeNotifications.single { it.id == ("srv|$pane").hashCode() }.notification
        assertTrue(n.extras.getCharSequence(Notification.EXTRA_TITLE).toString().contains("pi needs you"))
        assertTrue(n.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Continue?"))
        assertTrue(n.actions != null && n.actions.isNotEmpty())
    }

    @Test fun dismissedNotificationRepostsOnIdenticalOffer() {
        val pane = "p-dismiss-repost"
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", "Continue?", choices)
        assertTrue(title(pane).contains("pi needs you"))
        mgr().cancel(("srv|$pane").hashCode())
        assertTrue(mgr().activeNotifications.none { it.id == ("srv|$pane").hashCode() })
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", "Continue?", choices)
        val n = mgr().activeNotifications.single { it.id == ("srv|$pane").hashCode() }.notification
        assertTrue(n.extras.getCharSequence(Notification.EXTRA_TITLE).toString().contains("pi needs you"))
        assertTrue(n.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Continue?"))
        assertTrue(n.actions != null && n.actions.isNotEmpty())
    }

    @Test fun lateQuietUpdateAfterAnswerDoesNotRepostNotification() {
        val pane = "p-quiet-answered"
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", "Old?", choices)
        val identity = alertIdentity(Prompt("Old?", choices))
        AlertGrouping.answered("srv|$pane", identity)
        mgr().cancel(("srv|$pane").hashCode())
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", "Old?", choices, quietUpdate = true)
        assertTrue(mgr().activeNotifications.none { it.id == ("srv|$pane").hashCode() })
        assertEquals(0, AlertGrouping.pending("srv|$pane"))
    }

    /**
     * hd2218-lows-4 L1: the duplicate check recognises the actionable card by a typed marker in its
     * extras, never by its title text. The grouped card, the locked card and an unrelated card whose
     * title happens to read "needs you" are not actionable.
     */
    @Test fun theActionableCardIsRecognisedByItsMarkerNotItsTitle() {
        fun posted(pane: String) = mgr().activeNotifications.single { it.id == ("srv|$pane").hashCode() }.notification
        Notify.needsYou(app, "srv", "Fixture", "p-kind", "pi", "First?", choices)
        assertTrue(Notify.isActionableCard(posted("p-kind")))
        Notify.needsYou(app, "srv", "Fixture", "p-kind", "pi", "Second?", choices)
        Notify.needsYou(app, "srv", "Fixture", "p-kind", "pi", "Third?", choices)
        assertEquals("pi: 3 prompts waiting · Fixture", title("p-kind"))
        assertFalse(Notify.isActionableCard(posted("p-kind")))
        val lookalike = androidx.core.app.NotificationCompat.Builder(app, Notify.ATTENTION)
            .setSmallIcon(com.billmongan.herdrdroid.R.drawable.ic_notify)
            .setContentTitle("pi needs you · Fixture")
            .build()
        assertFalse(Notify.isActionableCard(lookalike))
    }
}
