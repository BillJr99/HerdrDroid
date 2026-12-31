package com.billmongan.herdrdroid

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.notify.QuietSummary
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.2.33: what the app itself sees, from the pane list to an alert or a quiet line. */
@RunWith(AndroidJUnit4::class)
class QuietAlerts2233Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = AppPrefs(app)
    private val vm = AppViewModel(app)
    private val server = Server(id = "fixture-q", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixa", herdrPath = "herdr")
    private val pane = Pane("w1:p1", "w1:t1", "w1", "claude", Status.WORKING, "", "/fixture", terminalId = "term-1")
    private val manager = app.getSystemService(NotificationManager::class.java)

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Notify.channels(app)
        vm.holdReconnectForTest()
        vm.changeWatching(true)
        state("servers", listOf(server))
        state("current", server)
        state("link", Link.CONNECTED)
        vm.onBackground()
        idle()
        manager.cancelAll()
    }

    @After fun close() {
        vm.clearForTest()
        Notify.clear(app, server.id, pane.id)
        manager.cancelAll()
        idle()
    }

    @Test fun cachedMuseMenuCannotConfirmANewBriefBlock() {
        val blocked = pane.copy(agent = "muse", status = Status.NEEDS_YOU)
        val working = blocked.copy(status = Status.WORKING)
        poll(working)
        val old = com.billmongan.herdrdroid.herdr.Prompt("Previous menu", emptyList())
        vm.cardCache.put(server.id, CachedCard(blocked, old, "", android.os.SystemClock.elapsedRealtime()))
        assertEquals(Status.WORKING, vm.shownStatus(blocked, server.id))
        poll(blocked)
        assertTrue(vm.questionSources().any { it.pane.id == pane.id && it.candidate })
        assertEquals(0, vm.openQuestionCount())
        assertTrue(vm.visibleInboxQuestions().none { it.source.pane.id == pane.id })
        poll(working)
        settle()
        assertFalse(Notify.isShowing(app, server.id, pane.id))
        assertEquals(0, vm.serverWaitingCount(server.id))
    }

    @Test fun aBriefMuseBlockWithoutAnOpenFeedNeverRaisesTheBadge() {
        val blocked = pane.copy(agent = "muse", status = Status.NEEDS_YOU)
        poll(blocked.copy(status = Status.WORKING))
        poll(blocked)
        assertEquals(0, vm.openQuestionCount())
        assertTrue(vm.questionSources().any { it.pane.id == pane.id && it.candidate })
        poll(blocked.copy(status = Status.WORKING))
        settle()
        assertEquals(0, vm.serverWaitingCount(server.id))
        assertFalse(Notify.isShowing(app, server.id, pane.id))
        poll(blocked)
        settle()
        assertEquals(1, vm.openQuestionCount())
        poll(blocked.copy(terminalId = "other"))
        assertEquals(0, vm.openQuestionCount())
    }

    @Test fun resumedMuseDoesNotAlertButItsNextWaitDoes() {
        val muse = pane.copy(agent = "muse")
        val blocked = muse.copy(status = Status.NEEDS_YOU)
        val review = "◆ Reviewing approval request (59s · esc to interrupt)\n  shell command: git status"
        val working = com.billmongan.herdrdroid.herdr.markScreenNeedsYou(
            listOf(blocked), mapOf(muse.id to review),
        ).single()
        assertFalse(vm.questionsFeed.visible)
        poll(muse)
        poll(working)
        settle()
        assertEquals(0, vm.serverWaitingCount(server.id))
        assertEquals(0, vm.openQuestionCount())
        assertTrue(titles().toString(), titles().isEmpty())
        // The server never changed its blocked status. Only the live screen changed.
        poll(blocked)
        settle()
        assertTrue(Notify.isShowing(app, server.id, muse.id))
        assertEquals(1, vm.serverWaitingCount(server.id))
        poll(working)
        settle()
        assertEquals(0, vm.openQuestionCount())
        assertFalse(Notify.isShowing(app, server.id, muse.id))
    }

    @Test fun aFinishedAgentIsAQuietLine() {
        turn("All done.")
        assertTrue(titles().toString(), titles().isEmpty())
        assertEquals("Claude finished · fixture · Fixture", lines().single())
    }

    @Test fun aPauseBetweenTwoTurnsIsNotAFinish() {
        poll(pane)
        poll(pane.copy(status = Status.IDLE))
        poll(pane)
        settle()
        assertTrue(lines().isEmpty())
    }

    @Test fun aFollowedAgentAlertsOnceWithItsLastLine() {
        Follows.set(prefs, server.id, pane, true)
        turn("Release 1.2 is published and every check passed.")
        val n = manager.activeNotifications.single { it.tag == null }.notification
        assertTrue(n.extras.getCharSequence("android.title").toString().startsWith("Claude finished"))
        assertTrue(n.extras.getCharSequence("android.text").toString().contains("every check passed"))
        assertFalse(n.group == NotificationCompat.GROUP_KEY_SILENT)
        assertTrue(lines().isEmpty())
        assertFalse("only the next finish", Follows.has(prefs, server.id, pane))
        Notify.clear(app, server.id, pane.id)
        turn("More.")
        assertEquals(1, lines().size)
        assertTrue(titles().isEmpty())
    }

    /** herdr gives a closed pane's id to a later one. */
    @Test fun anotherAgentInTheSamePlaceIsNotFollowed() {
        Follows.set(prefs, server.id, pane, true)
        assertFalse(Follows.has(prefs, server.id, pane.copy(terminalId = "term-2")))
        assertFalse(Follows.has(prefs, server.id, pane.copy(agent = "pi")))
        assertFalse(Follows.has(prefs, "other", pane))
    }

    @Test fun anAgentThatStopsOnAnErrorAlertsAlsoWhenHerdrCallsItIdle() {
        turn(checkNotNull(javaClass.getResource("/screens/claude/errors-1.4.2/rate.txt")).readText())
        assertTrue(titles().toString(), titles().single().contains("stopped on an error"))
        assertTrue(lines().isEmpty())
    }

    @Test fun aSendThatFailsBehindAlertsAndOneInFrontDoesNot() {
        vm.noteSendProblem(server.id, pane.id, "Waiting to send /usage to claude: it opens its usage screen.")
        assertTrue(titles().isEmpty())
        vm.noteSendProblem(server.id, pane.id, "Not sent to claude: a question is open.")
        assertTrue(titles().single().startsWith("A message didn't go through"))
        vm.onForeground()
        idle()
        assertEquals("not seen yet", 1, titles().size)
        open()
        assertTrue("the chat says it now", titles().isEmpty())
        vm.noteSendProblem(server.id, pane.id, "Not sent to claude: something else.")
        assertTrue(titles().isEmpty())
    }

    /** Only the chat of the pane says what failed, so another pane or the lock leaves the alert. */
    @Test fun aFailedSendStaysUntilItsOwnPaneIsSeenUnlocked() {
        vm.noteSendProblem(server.id, pane.id, "Not sent to claude: a question is open.")
        state("locked", true)
        vm.onForeground()
        open()
        assertEquals("locked", 1, titles().size)
        open("w1:p2")
        state("locked", false)
        idle()
        assertEquals("another pane", 1, titles().size)
        open()
        assertTrue(titles().isEmpty())
    }

    /** Done, working, done: five seconds from the second done, and one line. */
    @Test fun theWaitStartsAgainWithEachTurn() {
        poll(pane)
        poll(pane.copy(status = Status.DONE))
        pass(3)
        poll(pane)
        poll(pane.copy(status = Status.DONE))
        pass(3)
        assertTrue("only three seconds done", lines().isEmpty())
        pass(3)
        assertEquals(1, lines().size)
    }

    @Test fun aTurnThatStartsDuringTheReadEndsIt() {
        val stuck = Fake("All done.") { awaitCancellation() }.client
        poll(pane) { stuck }
        poll(pane.copy(status = Status.DONE)) { stuck }
        pass(6)
        // Both lists before the cancelled read can run again.
        for (s in listOf(Status.WORKING, Status.DONE)) vm.noticeChanges(server.id, server.label, listOf(pane.copy(status = s))) { null }
        pass(1)
        assertTrue("the first turn's read is over", lines().isEmpty())
        pass(5)
        assertEquals(1, lines().size)
    }

    @Test fun aReadCutOffWithTheAppSaysNothing() {
        val stuck = Fake("All done.") { awaitCancellation() }.client
        poll(pane) { stuck }
        poll(pane.copy(status = Status.DONE)) { stuck }
        pass(6)
        vm.clearForTest()
        pass(1)
        assertTrue(lines().isEmpty())
    }

    @Test fun anotherAgentInThePaneNeverGetsTheFinish() {
        val other = pane.copy(status = Status.DONE, agent = "pi", terminalId = "term-2")
        poll(pane)
        poll(other)
        settle()
        assertTrue("it never worked", lines().isEmpty())
        poll(pane)
        poll(pane.copy(status = Status.DONE))
        poll(other)
        settle()
        assertTrue("it came while the first one settled", lines().isEmpty())
    }

    @Test fun anAgentReplacedDuringTheReadDoesNotAlert() {
        Follows.set(prefs, server.id, pane, true)
        val client = Fake("All done.") {
            withContext(Dispatchers.Main) {
                vm.noticeChanges(server.id, server.label, listOf(pane.copy(status = Status.DONE, terminalId = "term-2"))) { null }
            }
        }.client
        poll(pane) { client }
        poll(pane.copy(status = Status.DONE)) { client }
        settle()
        assertTrue(titles().toString(), titles().isEmpty())
        assertTrue(lines().isEmpty())
    }

    /** The pane id may belong to something else then. The follow is kept for a finish that is sure. */
    @Test fun aReconnectBeforeOrDuringTheReadEndsIt() {
        Follows.set(prefs, server.id, pane, true)
        for (during in listOf(false, true)) {
            var reads = 0
            lateinit var fake: Fake
            fake = Fake("The old screen.") { reads++; if (during) fake.connection = Any() }
            poll(pane) { fake.client }
            poll(pane.copy(status = Status.DONE)) { fake.client }
            if (!during) fake.connection = Any()
            settle()
            assertEquals("during: $during", during, reads > 0)
            assertTrue("during: $during", titles().isEmpty() && lines().isEmpty())
            assertTrue("during: $during", Follows.has(prefs, server.id, pane))
        }
    }

    /** Android ended the app, and its note with it: the alert is the only word left about the failure. */
    @Test fun aFailedSendThePaneNoLongerShowsKeepsItsAlert() {
        vm.noteSendProblem(server.id, pane.id, "Not sent to claude: a question is open.")
        state("sendNotices", emptyList<AppViewModel.SendNotice>())
        vm.onForeground()
        open()
        assertEquals(1, titles().size)
    }

    @Test fun openingTheAppEmptiesTheSummary() {
        turn("All done.")
        vm.onForeground()
        idle()
        assertTrue(lines().isEmpty())
        assertTrue(manager.activeNotifications.none { it.tag == QuietSummary.TAG })
    }

    @Test fun withAlertsOffNothingIsSaid() {
        vm.changeWatching(false)
        turn("All done.")
        vm.noteSendProblem(server.id, pane.id, "Not sent to claude: a question is open.")
        assertTrue(lines().isEmpty())
        assertTrue(titles().isEmpty())
    }

    private fun lines() = QuietSummary.read(prefs.quietLines).map { it.text }

    /** The titles of everything but the summaries. */
    private fun titles() = manager.activeNotifications.filter { it.tag != QuietSummary.TAG && it.id != Notify.WAITING_NOTIFICATION_ID }
        .map { it.notification.extras.getCharSequence("android.title").toString() }

    /** One turn of the agent that ends with [screen] showing. */
    private fun turn(screen: String) {
        val client = Fake(screen).client
        poll(pane) { client }
        poll(pane.copy(status = Status.DONE)) { client }
        settle()
    }

    private fun poll(p: Pane, client: () -> Herdr? = { null }) {
        state("panes", listOf(p))
        vm.noticeChanges(server.id, server.label, listOf(p), client = client)
        idle()
    }

    /** Puts [id] on screen, as opening its chat does. */
    private fun open(id: String = pane.id) {
        vm.screen = Screen.Agent(id)
        idle()
    }

    private fun pass(seconds: Long) {
        idle()
        repeat(5) { Thread.sleep(5); shadowOf(Looper.getMainLooper()).idle() }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
        repeat(5) { Thread.sleep(5); shadowOf(Looper.getMainLooper()).idle() }
        idle()
    }

    private fun idle() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun settle() = repeat(40) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        Thread.sleep(5)
    }

    private class Fake(private val screen: String, private val onRead: suspend () -> Unit = {}) : Herdr.Commands {
        val client = Herdr(HerdrSsh("127.0.0.1", 2, "fake", Credentials(null, null), null, { null }), "/fixture/herdr", Backend.TUI, null, this)
        override var connection: Any? = Any()
        override suspend fun bulk(command: String) = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = answer(command)
        private suspend fun answer(command: String) =
            if ("'--source'" in command) { onRead(); ExecResult(0, screen, "") } else ExecResult(1, "", "not in the fake")
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value
    }
}
