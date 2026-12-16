package com.billmongan.herdrdroid.notify

import android.Manifest
import android.app.Application
import android.app.Notification
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QuestionParts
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** 2.2.17: the quick-settings tile and the lock-screen-safe summary notification. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TileLockscreen2217Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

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

    @Test fun commandProposalsStayGenericInTheWaitingSummary() {
        add("p1", "Please run `git status`", "Yes", "No")
        val n = Notify.waitingSummary(app, agg, locked = false)!!
        assertEquals("A pane proposes a command", n.extras.getCharSequence(NotificationCompat.EXTRA_BIG_TEXT).toString())
        assertFalse(n.publicVersion!!.extras.toString().contains("git status"))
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

    @Test fun unboundAndLockedSummariesHaveNoActions() {
        add("p1", "List files?", "Yes, proceed", "No")
        add("p2", "Delete the tree?", "Yes, proceed", "No")
        add("p3", "List files?", "Yes, allow all edits during this session", "No")
        val unlocked = Notify.waitingSummary(app, agg, locked = false)!!
        assertEquals("read-only summary has no phone actions when unlocked", 0, unlocked.actions.orEmpty().size)
        assertEquals("read-only summary has no wearable actions when unlocked", 0, NotificationCompat.WearableExtender(unlocked).actions.size)
        val locked = Notify.waitingSummary(app, agg, locked = true, originFor = { "bound" })!!
        assertEquals("read-only summary has no phone actions when locked", 0, locked.actions.orEmpty().size)
        assertEquals("read-only summary has no wearable actions when locked", 0, NotificationCompat.WearableExtender(locked).actions.size)
    }

    @Test fun thePrivateTextKeepsThePaneAndCommand() {
        add("p1", "List files?", "Yes, proceed", "No")
        val n = Notify.waitingSummary(app, agg)!!
        val text = n.extras.getCharSequence(NotificationCompat.EXTRA_BIG_TEXT)?.toString()
            ?: n.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString()
        assertTrue(text.contains("List files?") || text.contains("claude"))
    }

    /** Release audit M1 (2.2.17): the unlocked summary shows command text, so it is masked like every other command view. */
    @Test fun theSummaryTextMasksSecretsInTheCommand() {
        val token = "ghp_" + "A".repeat(36)
        add("p1", "Run: curl -H 'Authorization: Bearer $token' https://example.test --password hunter2?", "Yes, proceed", "No")
        val n = Notify.waitingSummary(app, agg, locked = false)!!
        val text = (n.extras.getCharSequence(NotificationCompat.EXTRA_BIG_TEXT)
            ?: n.extras.getCharSequence(NotificationCompat.EXTRA_TEXT)).toString()
        assertFalse("the summary must not show the token: $text", text.contains(token))
        assertFalse("the summary must not show the password: $text", text.contains("hunter2"))
        assertTrue("the summary still shows the masked command: $text", text.contains("Run: curl"))
    }

    /** First review M2: a structured command is masked whole before the 80-character cut, so a token across the cut never leaks. */
    @Test fun theSummaryMasksAStructuredCommandBeforeTheCut() {
        val token = "ghp_" + "B".repeat(30)
        val command = "deploy " + "x".repeat(62) + " " + token // the token starts at offset 70, across the cut at 80
        val src = source("p2")
        sources += src
        agg.update(sources)
        val p = Prompt("Allow the deploy step?", listOf(Choice("Yes", "1", false), Choice("No", "2", false)),
            parts = QuestionParts(emptyList(), listOf(QBlock(QKind.COMMAND, command))))
        agg.applyRead(src, QuestionRead(p, Any()))
        val text = Notify.waitingSummary(app, agg, locked = false)!!
            .extras.getCharSequence(NotificationCompat.EXTRA_BIG_TEXT).toString()
        assertFalse("no part of the token may show: $text", text.contains("ghp_B"))
        assertTrue("the masked command shows its safe prefix: $text", text.contains("deploy xxxx"))
        assertTrue("the token is replaced by the mask: $text", text.contains("gh•••"))
        assertFalse("the command is shown, not the question fallback: $text", text.contains("Allow the deploy step?"))
    }

    @Test fun tappingTheSummaryOpensQuestions() {
        add("p1", "List files?", "Yes, proceed", "No")
        val n = Notify.waitingSummary(app, agg)!!
        assertEquals(0, n.actions.orEmpty().size)
        val contentIntent = Shadows.shadowOf(n.contentIntent).savedIntent
        assertTrue(contentIntent.getBooleanExtra(Notify.EXTRA_QUESTIONS, false))
    }

    @Test fun aPermissionFailureReadsAsOffRatherThanThrowing() {
        // POST_NOTIFICATIONS is the one failure post must absorb, and it reads as "notifications are
        // off" so the tile can show that. A SecurityException from the manager is simulated here by
        // revoking the permission; on API 33+ the manager throws it and postWaiting returns false.
        org.robolectric.shadows.ShadowApplication.getInstance()
            .denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        add("p1", "List files?", "Yes, proceed", "No")
        assertFalse("a revoked permission is off, not a crash", Notify.postWaiting(app, agg))
    }

    @Test fun anApproveActionCarriesTheExactOriginForALowItem() {
        add("p1", "List files?", "Yes, proceed", "No")
        add("p2", "Delete the tree?", "Yes, proceed", "No")
        val n = Notify.waitingSummary(app, agg, locked = false, originFor = { if (it.key == "srv|p1") "tok-1" else null })!!
        assertEquals(1, n.actions.orEmpty().size)
        assertTrue(n.publicVersion.actions.isNullOrEmpty())
        val action = n.actions.single()
        assertTrue("the lock-screen approve requires authentication", action.isAuthenticationRequired)
        assertEquals("tok-1", Shadows.shadowOf(action.actionIntent).savedIntent.getStringExtra("origin"))
    }

    @Test fun summaryIntentsAreDistinctImmutableAndSingleUse() {
        add("p1", "List files?", "Yes, proceed", "No")
        fun action(token: String) = Notify.waitingSummary(app, agg, locked = false, originFor = { token })!!.actions.single().actionIntent
        val first = action("a")
        val second = action("b")
        val shadow = Shadows.shadowOf(first)
        assertTrue(first.isImmutable)
        assertTrue(shadow.flags and android.app.PendingIntent.FLAG_ONE_SHOT != 0)
        assertTrue(shadow.requestCode != Shadows.shadowOf(second).requestCode)
        assertEquals(ActionReceiver::class.java.name, shadow.savedIntent.component?.className)
        assertFalse(shadow.savedIntent.hasExtra("keys"))
        assertFalse(shadow.savedIntent.hasExtra("question"))
    }

    @Test fun aHighRiskItemGetsNoApproveAction() {
        add("p1", "Delete the tree?", "Yes, proceed", "No")
        val n = Notify.waitingSummary(app, agg, locked = false, originFor = { "tok-1" })!!
        assertEquals(0, n.actions.orEmpty().size)
    }

    @Test fun anApproveAllItemGetsNoApproveAction() {
        add("p1", "List files?", "Yes, allow all edits during this session", "No")
        val n = Notify.waitingSummary(app, agg, locked = false, originFor = { "tok-1" })!!
        assertEquals(0, n.actions.orEmpty().size)
    }

    @Test fun anEntryWithNoVerifiedOriginGetsNoApproveAction() {
        add("p1", "List files?", "Yes, proceed", "No")
        val n = Notify.waitingSummary(app, agg, locked = false, originFor = { null })!!
        assertEquals(0, n.actions.orEmpty().size)
    }

    @Test fun theWearableExtenderHoldsTheSameApproveAction() {
        add("p1", "List files?", "Yes, proceed", "No")
        val n = Notify.waitingSummary(app, agg, locked = false, originFor = { "tok-1" })!!
        assertEquals(n.actions.single().actionIntent, NotificationCompat.WearableExtender(n).actions.single().actionIntent)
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
