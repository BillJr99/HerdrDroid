package com.billmongan.herdrdroid

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.hermes.HermesNativePrompt
import com.billmongan.herdrdroid.hermes.HermesNativePromptKind
import com.billmongan.herdrdroid.hermes.HermesNativePromptTarget
import com.billmongan.herdrdroid.hermes.HermesSession
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.questions.GatewayPromptKey
import com.billmongan.herdrdroid.questions.HermesPromptCard
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * 2.2.20 (Bill, 2026-12-18: "In herdrdroid don't say xxx is waiting for your question when I'm in that agents
 * terminal view"): the phone's alert for the agent on screen goes away, and comes once when its pane leaves
 * the screen with the question still open.
 */
@RunWith(AndroidJUnit4::class)
class ShownPaneAlerts2220Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val vm = AppViewModel(app)
    private val server = Server(id = "fixture-a", name = "FixtureA", host = "127.0.0.1", port = 1, user = "fixa", herdrPath = "herdr")
    private val here = Pane("w1:p1", "w1:t1", "w1", "claude", Status.NEEDS_YOU, "", "/fixture")
    private val other = here.copy(id = "w1:p2", tabId = "w1:t2")
    private val question = res("/screens/claude/captured-2026-11-13/bash-permission.txt")
    private val rateLimit = res("/screens/claude/errors-1.4.2/rate.txt")

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Notify.channels(app)
        vm.holdReconnectForTest()
        vm.changeWatching(true)
        open(server)
    }

    @After fun close() {
        vm.clearForTest()
        app.getSystemService(NotificationManager::class.java).cancelAll()
        listOf(here, other).forEach { Notify.clear(app, server.id, it.id) }
        idle()
    }

    // ---- on screen, and off again ---------------------------------------------------------------

    @Test fun openingThePaneTakesItsAlertBackAndLeavingItBringsItOnce() {
        asks(here)
        asks(other)
        assertTrue(shows(here) && shows(other))
        vm.openPane(here.id)
        idle()
        assertFalse("no alert for the agent on screen", shows(here))
        assertTrue("another agent's alert stays", shows(other))
        poll()
        assertFalse(shows(here))
        vm.screen = Screen.Tabs
        idle()
        assertTrue("left with its question open", shows(here))
        staysGoneOnceSwiped()
    }

    @Test fun aQuestionThatComesUpOnScreenIsAnnouncedWhenThePaneIsLeft() {
        vm.openPane(here.id)
        asks(here)
        assertFalse(shows(here))
        vm.openPane(other.id)
        idle()
        assertTrue(shows(here))
        staysGoneOnceSwiped()
    }

    @Test fun theBackgroundBringsTheAlertAndReturningTakesItBack() {
        vm.openPane(here.id)
        asks(here)
        vm.onBackground()
        idle()
        assertTrue(shows(here))
        vm.onForeground()
        idle()
        assertFalse(shows(here))
    }

    /** L2: the lock hides the pane, so the question is announced; unlocking on the pane clears the alert at once. */
    @Test fun theLockBringsTheAlertAndUnlockingOnThePaneClearsIt() {
        vm.openPane(here.id)
        asks(here)
        state("locked", true)
        idle()
        assertTrue(shows(here))
        vm.unlocked()
        idle()
        assertFalse(shows(here))
    }

    @Test fun anAlertStillBeingReadIsDroppedWhenItsPaneOpens() {
        poll(here.copy(status = Status.WORKING))
        state("panes", listOf(here))
        vm.noticeChanges(server.id, server.label, listOf(here)) { null }
        vm.openPane(here.id)
        idle()
        assertFalse(shows(here))
        vm.screen = Screen.Tabs
        idle()
        assertTrue(shows(here))
    }

    @Test fun aQuestionAnsweredOnScreenIsNotAnnounced() {
        vm.openPane(here.id)
        asks(here)
        poll(here.copy(status = Status.WORKING))
        vm.screen = Screen.Tabs
        idle()
        assertFalse(shows(here))
    }

    /** The result of an answer tapped on the alert shares the pane's notification, and is not an announcement. */
    @Test fun theOutcomeOfAnAnswerTappedOnTheAlertStays() {
        Notify.sending(app, server.id, here.id, "Not sent", "The question changed.")
        vm.openPane(here.id)
        asks(here)
        assertTrue(shows(here))
    }

    // ---- the question is never lost --------------------------------------------------------------

    /** M1: a tapped or swiped alert is gone before the pane opens, so nothing is there to take back. */
    @Test fun aTappedOrSwipedAlertDoesNotLoseTheQuestion() {
        asks(here)
        swipe()
        vm.openPane(here.id)
        idle()
        vm.screen = Screen.Tabs // before the next read of the pane list
        idle()
        assertTrue(shows(here))
        staysGoneOnceSwiped()
    }

    /** M2: a WebSocket server is not read in the background, so the alert comes at once, without a read. */
    @Test fun aWebSocketServerAnnouncesOnTheWayToTheBackgroundWithoutARead() {
        open(server.copy(wsUrl = "ws://127.0.0.1:1/"))
        val fake = Fake(question)
        vm.openPane(here.id)
        asks(here)
        vm.herdr = fake.client
        vm.onBackground()
        idle()
        assertTrue(shows(here))
        assertEquals("a read would open the connection again", emptyList<String>(), fake.reads())
    }

    /** M2: a server switch clears the open server and its list before the screen changes. */
    @Test fun switchingServersAnnouncesTheQuestionLeftBehind() {
        vm.openPane(here.id)
        asks(here)
        state("current", null)
        state("panes", emptyList<Pane>())
        idle()
        assertTrue(shows(here))
        swipe()
        state("current", server.copy(id = "fixture-b"))
        vm.screen = Screen.Tabs
        idle()
        assertFalse("once", shows(here))
    }

    @Test fun aPaneLeftWhileTheLinkIsDownIsAnnouncedOnceAcrossTheReconnect() {
        vm.openPane(here.id)
        asks(here)
        state("link", Link.RECONNECTING)
        vm.screen = Screen.Tabs
        idle()
        assertTrue(shows(here))
        swipe()
        state("link", Link.CONNECTED)
        poll()
        assertFalse(shows(here))
    }

    /** Opened from an alert and left before the list was read: the first read that shows it waiting announces it. */
    @Test fun aPaneLeftBeforeItsFirstReadIsAnnouncedByThatRead() {
        vm.openPane(here.id)
        idle()
        vm.screen = Screen.Tabs
        idle()
        poll()
        assertTrue(shows(here))
        staysGoneOnceSwiped()
    }

    @Test fun aPaneClosedOnScreenIsNotAnnounced() {
        vm.openPane(here.id)
        asks(here)
        state("panes", emptyList<Pane>())
        vm.noticeChanges(server.id, server.label, emptyList(), complete = true) { null }
        vm.screen = Screen.Tabs
        idle()
        assertFalse(shows(here))
    }

    // ---- not again, and not too soon ---------------------------------------------------------------

    /** M3: leaving a pane that stopped on an error says nothing new; a question in its place still does. */
    @Test fun anErrorIsNotAnnouncedAgainOnLeavingButAQuestionInItsPlaceIs() {
        val fake = Fake(rateLimit)
        vm.herdr = fake.client
        asks(here) { fake.client }
        waitFor { title(here)?.contains("stopped on an error") == true }
        swipe()
        repeat(2) {
            val reads = fake.reads().size
            vm.openPane(here.id)
            idle()
            vm.screen = Screen.Tabs
            waitFor { fake.reads().size > reads }
            settle()
            assertFalse(shows(here))
        }
        vm.openPane(here.id)
        idle()
        fake.screen = question
        vm.screen = Screen.Tabs
        waitFor { title(here)?.contains("needs you") == true }
    }

    /** M4: no alert while an answer is on its way. Once it ended, only a question that is still there. */
    @Test fun aQuestionBeingAnsweredWaitsForTheAnswerAndComesOnlyIfItIsStillOpen() {
        val fake = Fake(question)
        vm.openPane(here.id)
        asks(here)
        vm.herdr = fake.client
        fun answerAndLeave(after: String) {
            vm.openPane(here.id)
            idle()
            vm.answeringCards = setOf(server.id to here.id)
            vm.screen = Screen.Tabs
            settle()
            assertFalse("the answer is on its way", shows(here))
            fake.screen = after
            vm.answeringCards = emptySet()
        }
        val reads = fake.reads().size
        answerAndLeave(after = "● Done.\n\n❯ \n")
        settle()
        assertFalse("answered", shows(here))
        answerAndLeave(after = question)
        waitFor { title(here)?.contains("needs you") == true }
        assertTrue(fake.reads().size > reads)
    }

    // ---- Hermes -------------------------------------------------------------------------------------

    /** Hermes's chat prompts have their own alert, and herdr does not report them as a wait. */
    @Test fun aHermesPromptIsTreatedTheSame() {
        val hermes = here.copy(agent = "hermes", status = Status.IDLE)
        poll(hermes)
        state("hermesPromptCards", listOf(hermesCard()))
        vm.changeWatching(true)
        idle()
        assertEquals(1, hermesAlerts())
        vm.openPane(hermes.id)
        idle()
        assertEquals("its pane is on screen", 0, hermesAlerts())
        vm.screen = Screen.Tabs
        idle()
        assertEquals(1, hermesAlerts())
        assertFalse("one alert, not two", shows(hermes))
    }

    @Test fun aHermesPromptOnAWebSocketServerIsAnnouncedOnTheWayToTheBackground() {
        open(server.copy(wsUrl = "ws://127.0.0.1:1/"))
        val hermes = here.copy(agent = "hermes", status = Status.IDLE)
        poll(hermes)
        vm.openPane(hermes.id)
        state("hermesPromptCards", listOf(hermesCard()))
        idle()
        assertFalse(shows(hermes))
        vm.herdr = Fake("").client
        vm.onBackground()
        idle()
        assertTrue(shows(hermes))
    }

    private fun hermesCard() = HermesPromptCard(
        server.id, GatewayPromptKey("example-conversation", "example-prompt", 1L),
        HermesSession("example-conversation", "Gateway conversation", "", 0.0, "telegram", true, null), true, 1L,
        HermesNativePrompt(HermesNativePromptTarget("example-conversation", "example-prompt", 1L, 0, Any(), Any()),
            HermesNativePromptKind.APPROVAL, "Approval", "ls", null, listOf("once", "deny"), false),
    )

    private fun hermesAlerts() = active().count { it.tag?.startsWith("hermes-prompt:") == true }

    // ---- helpers ------------------------------------------------------------------------------------

    private fun open(s: Server) {
        state("servers", listOf(s))
        state("current", s)
        state("link", Link.CONNECTED)
        idle()
    }

    /** [p] works, then waits for an answer, as two polls see it. */
    private fun asks(p: Pane, client: () -> Herdr? = { null }) {
        poll(p.copy(status = Status.WORKING), client)
        poll(p, client)
    }

    private fun poll(p: Pane = here, client: () -> Herdr? = { null }) {
        state("panes", vm.panes.filterNot { it.id == p.id } + p)
        vm.noticeChanges(server.id, server.label, listOf(p), client = client)
        idle()
    }

    private fun active() = app.getSystemService(NotificationManager::class.java).activeNotifications.toList()

    private fun shows(p: Pane) = Notify.isShowing(app, server.id, p.id)

    /** The title of the one untagged alert showing. */
    private fun title(p: Pane): String? =
        if (!shows(p)) null else active().single { it.tag == null }.notification.extras.getCharSequence("android.title")?.toString()

    /** The user swipes the alert away (a tap removes it the same way): the app is not told. */
    private fun swipe() = app.getSystemService(NotificationManager::class.java).cancelAll()

    private fun staysGoneOnceSwiped() {
        swipe()
        poll()
        vm.onBackground()
        idle()
        poll()
        assertFalse("announced once", shows(here))
    }

    private fun idle() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Runs the looper, its clock and the reads on other threads for a while. */
    private fun settle() = repeat(20) { step() }

    private fun step() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        Thread.sleep(10)
    }

    private fun waitFor(done: () -> Boolean) {
        repeat(300) { if (done()) return; step() }
        assertTrue("timed out; the alert showing: ${active().map { it.notification.extras.getCharSequence("android.title") }}", done())
    }

    private fun res(path: String) = checkNotNull(javaClass.getResource(path)).readText()

    private class Fake(@Volatile var screen: String) : Herdr.Commands {
        private val commands = java.util.Collections.synchronizedList(mutableListOf<String>())
        val client = Herdr(HerdrSsh("127.0.0.1", 2, "fake", Credentials(null, null), null, { null }), "/fixture/herdr", Backend.TUI, null, this)
        override var connection: Any? = Any()
        fun reads() = synchronized(commands) { commands.filter { "'--source'" in it } }
        override suspend fun bulk(command: String) = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = answer(command)
        private fun answer(command: String): ExecResult {
            commands += command
            return if ("'--source'" in command) ExecResult(0, screen, "") else ExecResult(1, "", "not in the fake")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value
    }
}
