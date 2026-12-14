package com.billmongan.herdrdroid.notify

import android.Manifest
import android.app.Application
import android.app.Notification
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.QuestionRead
import com.billmongan.herdrdroid.questions.QuestionSource
import com.billmongan.herdrdroid.questions.QuestionsAggregator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** 2.2.17: the quick-settings tile and the lock-screen-safe summary notification. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TileLockscreen2217Test {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var now = 0L
    private val agg = QuestionsAggregator { now }

    @Before fun grantNotifications() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun source(id: String, agent: String = "claude") =
        QuestionSource("srv", "Server", true, Pane(id, "tab-$id", "w1", agent, Status.NEEDS_YOU, "", "/work"))

    private fun prompt(question: String, vararg labels: String) =
        Prompt(question, labels.mapIndexed { i, l -> Choice(l, "${i + 1}", false) })

    private val sources = mutableListOf<QuestionSource>()

    private fun add(id: String, question: String, vararg labels: String) {
        val src = source(id)
        sources += src
        // The aggregator's update takes the whole list each time; a single-source update would retire
        // the previous panes as gone.
        agg.update(sources)
        agg.applyRead(src, QuestionRead(prompt(question, *labels), Any()))
    }

    @Test fun theTileLabelFollowsTheCount() {
        assertEquals("2 waiting", WaitingTile.tileLabel(2))
        assertEquals("1 waiting", WaitingTile.tileLabel(1))
        assertEquals("0 waiting", WaitingTile.tileLabel(0))
    }

    @Test fun thePublicTextIsExactlyTheCountAndHoldsNoPaneOrCommand() {
        add("p1", "List files?", "Yes, proceed", "No")
        add("p2", "Delete the tree?", "Yes, proceed", "No")
        val n = Notify.waitingSummary(app, agg)
        assertNotNull(n)
        val public = n!!.publicVersion!!
        val text = public.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString()
        assertEquals("2 waiting", text)
        assertFalse("public text must not name the command", text.contains("Delete"))
        assertFalse("public text must not name the pane", text.contains("agent"))
    }

    @Test fun aLowRiskItemGetsApproveAndAHIGHOneGetsNone() {
        add("p1", "List files?", "Yes, proceed", "No")
        add("p2", "Delete the tree?", "Yes, proceed", "No")
        val n = Notify.waitingSummary(app, agg, originFor = { "tok-${it.key}" })!!
        val actions = n.actions
        assertNotNull(actions)
        // H1: only the LOW item gets a lock-screen approve; the HIGH one unlocks in the app.
        assertEquals(1, actions!!.size)
        assertTrue("the LOW approve requires authentication", actions.single().isAuthenticationRequired)
    }

    @Test fun theWearableExtenderHoldsTheSameActionCount() {
        add("p1", "List files?", "Yes, proceed", "No")
        add("p2", "Delete the tree?", "Yes, proceed", "No")
        val n = Notify.waitingSummary(app, agg, originFor = { "tok-${it.key}" })!!
        val wearable = NotificationCompat.WearableExtender(n).actions
        assertEquals(n.actions.orEmpty().size, wearable.size)
    }

    @Test fun thePrivateTextKeepsThePaneAndCommand() {
        add("p1", "List files?", "Yes, proceed", "No")
        val n = Notify.waitingSummary(app, agg)!!
        val text = n.extras.getCharSequence(NotificationCompat.EXTRA_BIG_TEXT)?.toString()
            ?: n.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString()
        assertTrue(text.contains("List files?") || text.contains("claude"))
    }

    @Test fun aHighRiskItemGetsNoApproveAction() {
        add("p1", "Delete the tree?", "Yes, proceed", "No")
        val n = Notify.waitingSummary(app, agg, originFor = { "tok-${it.key}" })!!
        assertEquals("HIGH items get no lock-screen approve action", 0, n.actions.orEmpty().size)
        assertEquals(0, NotificationCompat.WearableExtender(n).actions.size)
    }

    @Test fun anApproveAllItemGetsNoApproveAction() {
        add("p1", "List files?", "Yes, allow all edits during this session", "No")
        val n = Notify.waitingSummary(app, agg, originFor = { "tok-${it.key}" })!!
        assertEquals("approve-from-now-on items open the card, never a direct approve", 0, n.actions.orEmpty().size)
    }

    @Test fun theApproveIntentCarriesItsExactVerifiedOriginAndUnboundOmitsAction() {
        add("p1", "List files?", "Yes, proceed", "No")
        val unbound = Notify.waitingSummary(app, agg)!!
        assertEquals("unbound entries must not emit an approve action", 0, unbound.actions.orEmpty().size)
        val n = Notify.waitingSummary(app, agg, originFor = { "tok-${it.key}" })!!
        assertEquals(1, n.actions!!.size)
        // The intent extras ride on the action's PendingIntent; read them back via the shadow.
        val shadow = Shadows.shadowOf(n.actions.single().actionIntent)
        assertEquals("tok-srv|p1", shadow.savedIntent.getStringExtra("origin"))
    }

    @Test fun zeroCountCancelsThePostedSummary() {
        add("p1", "List files?", "Yes, proceed", "No")
        assertTrue(Notify.postWaiting(app, agg))
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        fun summary() = nm.activeNotifications.firstOrNull {
            it.notification.extras.getCharSequence(NotificationCompat.EXTRA_TITLE) == "1 waiting"
        }
        assertNotNull(summary())
        sources.clear()
        agg.update(sources)
        assertEquals(null, Notify.waitingSummary(app, agg))
        assertNull(summary())
    }

    @Test
    fun aLockedVaultRedactsTheSummaryAndDropsItsActions() {
        add("p1", "List files?", "Yes, proceed", "No")
        val n = Notify.waitingSummary(app, agg, locked = true)!!
        assertEquals(0, n.actions.orEmpty().size)
        assertEquals(0, NotificationCompat.WearableExtender(n).actions.size)
        assertEquals(Notify.LOCKED_TEXT, n.extras.getCharSequence(NotificationCompat.EXTRA_BIG_TEXT)?.toString())
        val public = n.publicVersion!!.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString()
        assertEquals("1 waiting", public)
        assertFalse("the locked public text must not name the command", public.contains("List files"))
    }

    @Test fun pendingIntentCarriesNewTaskFlag() {
        val intent = WaitingTile.openQuestionsIntent(app)
        assertTrue(
            "tile click must carry NEW_TASK from a Service context",
            intent.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK != 0,
        )
    }

    @Test fun waitingTileDeclaresActiveTileMetadata() {
        val info = app.packageManager.getServiceInfo(
            android.content.ComponentName(app, WaitingTile::class.java),
            android.content.pm.PackageManager.GET_META_DATA,
        )
        assertTrue(
            "WaitingTile must declare ACTIVE_TILE=true so requestListeningState takes effect",
            info.metaData?.getBoolean("android.service.quicksettings.ACTIVE_TILE") == true,
        )
    }
}
