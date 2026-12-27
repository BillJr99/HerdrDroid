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
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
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
 * 2.2.20 (asked for: "In herdrdroid don't say xxx is waiting for your question when I'm in that agents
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

    @Test fun aMirroredHermesCommandPostsOneNotification() {
        val main = here.copy(agent = "hermes")
        val telegram = other.copy(agent = null, title = "Hermes Telegram")
        val first = Fake(res("/screens/hermes/derived-1.4.9/1001-dangerous-command-approval.txt")
            .replace("rm -rf /home/user/work/demo/build", "ls /work/Demo"))
        val copy = Fake(res("/screens/hermes-telegram/captured-2.2.12-render/pending-134.txt")
            .substringBefore("== question #2 ==")
            .replace("git push origin main --token=***\n  | echo second line", "ls /work/Demo") + "Lab phone chat about>")
        asks(main) { first.client }
        settle()
        assertTrue(shows(main))
        asks(telegram) { copy.client }
        settle()
        assertTrue(copy.reads().isNotEmpty())
        assertFalse(shows(telegram))
        copy.screen = copy.screen.replace("/work/Demo", "/work/Other")
        asks(telegram) { copy.client }
        settle()
        assertTrue(shows(main) && shows(telegram))
    }

    private fun unreadMirror(otherEnds: Boolean) {
        val main = here.copy(agent = "hermes")
        val telegram = other.copy(agent = null, title = "Hermes Telegram")
        val first = Fake(res("/screens/hermes/derived-1.4.9/1001-dangerous-command-approval.txt"))
        val second = Fake("")
        asks(main) { first.client }
        settle()
        assertTrue(shows(main))
        asks(telegram) { second.client }
        waitFor { second.reads().size >= 2 }
        settle()
        assertFalse(shows(telegram))
        if (otherEnds) poll(main.copy(status = Status.DONE)) { first.client }
        else second.screen = res("/screens/hermes-telegram/captured-2.2.12-render/pending-134.txt")
            .substringBefore("== question #2 ==") + "Lab phone chat about>"
        waitFor { shows(telegram) }
        swipe()
        poll(telegram) { second.client }
        settle()
        assertFalse(shows(telegram))
    }

    @Test fun unreadMirrorBecomesDifferent() = unreadMirror(false)
    @Test fun unreadMirrorOutlastsFirstApproval() = unreadMirror(true)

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
        answerAndLeave(after = DONE)
        settle()
        assertFalse("answered", shows(here))
        answerAndLeave(after = question)
        waitFor { title(here)?.contains("needs you") == true }
        assertTrue(fake.reads().size > reads)
    }

    /** An answer that went in a moment ago: the agent gets time to redraw before its screen is read. */
    @Test fun aQuestionJustAnsweredOnItsCardGetsTimeToClose() {
        val fake = Fake(question)
        vm.openPane(here.id)
        asks(here)
        vm.herdr = fake.client
        answeredOnCard()
        vm.screen = Screen.Tabs
        idle()
        Thread.sleep(50)
        idle()
        fake.screen = DONE
        settle()
        assertFalse("answered", shows(here))
    }

    /** Where the screen can't be read again, a question just answered brings a silent notice, not a second sound. */
    @Test fun aQuestionJustAnsweredIsSilentWhereTheScreenCannotBeRead() {
        vm.openPane(here.id)
        asks(here)
        answeredOnCard()
        vm.onBackground()
        settle()
        assertTrue("never lost", shows(here))
        assertTrue(silent(here))
    }

    private fun answeredOnCard() {
        val card = checkNotNull(detectPrompt(question, blocked = true, agent = "claude"))
        AppViewModel::class.java.getDeclaredMethod("rememberCardAnswer", String::class.java, String::class.java, card.javaClass)
            .apply { isAccessible = true }.invoke(vm, server.id, here.id, card)
    }

    /**
     * The view the user named: a key answers the question in the terminal, and the app is left while the key is on its
     * way. The dialog is still drawn then, and closes when the key is in.
     */
    @Test fun aQuestionAnsweredWithATerminalKeyIsNotAnnounced() = terminalKey("enter", after = DONE) { _, everShown ->
        assertFalse("answered in the terminal, so no alert even for a moment", everShown)
    }

    /** The key left the question open (a refused number, say): it is announced after all. */
    @Test fun aTerminalKeyThatDoesNotCloseTheQuestionDoesNotLoseIt() = terminalKey("enter", after = question) { f, _ ->
        assertTrue(f.terminalAlertIsShowing())
    }

    private fun terminalKey(key: String, after: String, check: (SuccessiveCardAnswerTest.Fixture, Boolean) -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", question)
        try {
            state("servers", listOf(checkNotNull(f.vm.current)), f.vm)
            f.vm.changeWatching(true)
            f.pollTerminalPaneStatus()
            idle()
            val frame = f.readTerminal()
            f.afterSend = after
            f.delayKeysMs = 2_000 // on the main looper's clock: the key is still on its way when the app is left
            f.vm.sendTerminalKeys("p1", frame, key)
            idle()
            f.foreground(false) // Home at once
            var everShown = false
            repeat(60) { step(); everShown = everShown || f.terminalAlertIsShowing() }
            assertEquals(listOf(key), f.sent)
            check(f, everShown)
        } finally {
            f.clearTerminalAlert()
            f.vm.clearForTest()
            idle()
        }
    }

    /** The same on a WebSocket server, which can't be read again: a silent notice. */
    @Test fun aTerminalKeyOnAWebSocketServerMakesTheNoticeSilent() {
        assertTrue(silentAfterKey("1"))
    }

    /** Moving the highlight answers nothing, so the notice sounds. */
    @Test fun movingTheHighlightIsNotAnAnswer() {
        assertFalse(silentAfterKey("down"))
    }

    private fun silentAfterKey(key: String): Boolean {
        open(server.copy(wsUrl = "ws://127.0.0.1:1/"))
        val fake = Fake(question)
        vm.openPane(here.id)
        asks(here)
        vm.herdr = fake.client
        vm.sendKeys(here.id, key)
        waitFor { fake.sent("send-keys") }
        repeat(3) { step() }
        vm.onBackground()
        settle()
        assertTrue("never lost", shows(here))
        return silent(here)
    }

    /** The look after leaving came between two questions: the next question is announced, and nothing loops. */
    @Test fun aLookThatFindsNothingAskedDoesNotSpendTheNextQuestion() {
        val fake = Fake(WORKING)
        leaveWith(fake)
        assertFalse(shows(here))
        fake.screen = question
        poll { fake.client }
        waitFor { title(here)?.contains("needs you") == true }
    }

    /** The second look needs no list read: in the background the next one can be a minute away. */
    @Test fun theSecondLookComesWithoutAListRead() {
        val fake = Fake(WORKING)
        leaveWith(fake)
        fake.screen = question
        waitFor { title(here)?.contains("needs you") == true }
    }

    /** herdr can stay at "blocked" while the agent works on and asks again: the looks go on, but rarely. */
    @Test fun aStaleWaitIsLookedAtAgainAtMostEveryHalfMinute() {
        val fake = Fake(WORKING)
        leaveWith(fake)
        repeat(2) { settle() } // past the second look
        repeat(2) {
            val before = fake.reads().size
            repeat(4) { poll { fake.client }; settle() } // 16 s
            assertEquals("not yet", before, fake.reads().size)
            repeat(5) { settle() }
            assertEquals("only with a list read", before, fake.reads().size)
            poll { fake.client }
            settle()
            assertTrue("one more look", fake.reads().size > before)
            assertFalse(shows(here))
        }
        repeat(8) { settle() }
        fake.screen = question
        poll { fake.client }
        waitFor { title(here)?.contains("needs you") == true }
        swipe()
        repeat(9) { settle() }
        poll { fake.client }
        settle()
        assertFalse("announced once", shows(here))
    }

    /** Nothing was asked at the first look, so a second one that can't read the screen says nothing. */
    @Test fun aSecondLookThatCannotReadTheScreenRaisesNothing() {
        leaveWith(Fake(WORKING))
        state("link", Link.RECONNECTING)
        repeat(3) { settle() }
        assertFalse(shows(here))
    }

    private fun leaveWith(fake: Fake) {
        vm.openPane(here.id)
        asks(here)
        vm.herdr = fake.client
        vm.screen = Screen.Tabs
        waitFor { fake.reads().isNotEmpty() }
        settle()
    }

    // ---- edges ------------------------------------------------------------------------------------

    /** The question was on screen before the pane list said so, and a WebSocket server's list is not read again. */
    @Test fun aQuestionOnlyTheScreenShowedIsAnnouncedOnAWebSocketServer() {
        open(server.copy(wsUrl = "ws://127.0.0.1:1/"))
        vm.openPane(here.id)
        poll(here.copy(status = Status.WORKING))
        vm.recordPaneRead(question, here.id)
        vm.onBackground()
        idle()
        assertTrue(shows(here))
        assertFalse(silent(here))
    }

    @Test fun aWorkingScreenIsNotAnnouncedOnAWebSocketServer() {
        open(server.copy(wsUrl = "ws://127.0.0.1:1/"))
        vm.openPane(here.id)
        poll(here.copy(status = Status.WORKING))
        vm.recordPaneRead(WORKING, here.id)
        vm.onBackground()
        idle()
        assertFalse(shows(here))
    }

    /** herdr can keep a pane at "blocked" with nothing asked. The notice still comes, without a sound. */
    @Test fun aStaleWaitIsSilentWhereTheScreenCannotBeReadAgain() {
        open(server.copy(wsUrl = "ws://127.0.0.1:1/"))
        vm.openPane(here.id)
        asks(here)
        vm.recordPaneRead(WORKING, here.id)
        vm.onBackground()
        idle()
        assertTrue(shows(here))
        assertTrue(silent(here))
    }

    /** Copilot's dialog in a shape the app can't read as a card is still a question, so its notice sounds. */
    @Test fun aDialogTheAppCannotReadSounds() {
        val dialog = unreadCopilotDialog()
        open(server.copy(wsUrl = "ws://127.0.0.1:1/"))
        val copilot = here.copy(agent = "copilot")
        vm.openPane(copilot.id)
        asks(copilot)
        vm.recordPaneRead(dialog, copilot.id)
        vm.onBackground()
        idle()
        assertTrue(shows(copilot))
        assertFalse(silent(copilot))
    }

    /** The same dialog where the screen can be read: one alert, gone when the agent stops waiting. */
    @Test fun aDialogTheAppCannotReadIsAnnouncedOnceOverALiveLink() {
        val fake = Fake(unreadCopilotDialog())
        val copilot = here.copy(agent = "copilot")
        vm.herdr = fake.client
        asks(copilot) { fake.client }
        waitFor { shows(copilot) }
        assertFalse(silent(copilot))
        poll(copilot.copy(status = Status.WORKING)) { fake.client }
        assertFalse("no longer waiting", shows(copilot))
        vm.openPane(copilot.id)
        asks(copilot) { fake.client }
        assertFalse("on screen", shows(copilot))
        vm.screen = Screen.Tabs
        waitFor { shows(copilot) }
        assertFalse(silent(copilot))
        swipe()
        repeat(10) { settle(); poll(copilot) { fake.client } } // 40 s, past any later look
        settle()
        assertFalse("announced once", shows(copilot))
    }

    /** Claude's exit dialog with a kind of task the app does not know: one alert, only once a second read agrees. */
    @Test fun aClaudeDialogTheAppCannotReadIsAnnouncedOnce() {
        val fake = Fake(unreadExitDialog())
        vm.herdr = fake.client
        asks(here) { fake.client }
        waitFor { fake.reads().isNotEmpty() }
        assertFalse("one read may have caught it half drawn", shows(here))
        waitFor { shows(here) }
        assertEquals("Claude may need you · FixtureA", title(here))
        assertFalse(silent(here))
        swipe()
        repeat(10) { settle(); poll(here) { fake.client } } // 40 s, past any later look
        assertFalse("announced once", shows(here))
    }

    /** A later read that gives a card takes the notice's place without a sound; a dialog that goes takes it away. */
    @Test fun aLaterGoodReadReplacesTheUnreadNotice() {
        val fake = Fake(unreadExitDialog())
        vm.herdr = fake.client
        asks(here) { fake.client }
        waitFor { shows(here) }
        fake.screen = question
        waitFor { title(here) == "Claude needs you · FixtureA" }
        assertTrue("no second sound", silent(here))
        poll(here.copy(status = Status.WORKING)) { fake.client }
        fake.screen = unreadExitDialog()
        asks(here) { fake.client }
        waitFor { shows(here) }
        fake.screen = DONE
        waitFor { !shows(here) }
    }

    /** Drawn in two steps: its card's alert comes, never the notice that it can't be read. */
    @Test fun aDialogStillBeingDrawnIsNotCalledUnreadable() {
        val fake = Fake(unreadExitDialog())
        vm.herdr = fake.client
        asks(here) { fake.client }
        waitFor { fake.reads().isNotEmpty() }
        fake.screen = question
        waitFor { shows(here) }
        assertEquals("Claude needs you · FixtureA", title(here))
    }

    /** The same dialog answered and scrolled up, or quoted in a reply: the agent's input box is under it. */
    @Test fun anOldOrQuotedDialogRaisesNothing() {
        for (screen in listOf(unreadExitDialog() + "\n" + DONE, unreadExitDialog() + "\n" + WORKING)) {
            val fake = Fake(screen)
            vm.herdr = fake.client
            asks(here) { fake.client }
            repeat(4) { settle(); poll(here) { fake.client } }
            assertFalse(shows(here))
        }
    }

    /** The link drops after the first read: the question was seen, so it is announced rather than lost. */
    @Test fun anUnreadDialogIsAnnouncedThoughTheLinkDrops() {
        val fake = Fake(unreadExitDialog())
        fake.onRead = { n -> if (n == 0) null else "" }
        vm.herdr = fake.client
        asks(here) { fake.client }
        waitFor { shows(here) }
        assertEquals("Claude may need you · FixtureA", title(here))
        assertFalse(silent(here))
    }

    /** A row over the dialog that differs on every read: no two reads agree, and the dialog is open on all of them. */
    @Test fun anUnreadDialogUnderMovingRowsIsAnnounced() {
        val fake = Fake("")
        fake.onRead = { n -> "  Reading file ${'a' + n % 26}${'a' + n / 26}\n" + unreadExitDialog() }
        vm.herdr = fake.client
        asks(here) { fake.client }
        waitFor { shows(here) }
        assertFalse(silent(here))
    }

    /** The first read caught the dialog before its key hints: nothing asks yet, so it is looked at once more. */
    @Test fun aDialogHalfDrawnOnTheFirstReadIsAnnounced() {
        for ((whole, alert) in listOf(unreadExitDialog() to "Claude may need you · FixtureA", question to "Claude needs you · FixtureA")) {
            val half = unreadExitDialog().trimEnd().lines().dropLast(1).joinToString("\n")
            assertTrue(detectPrompt(half, blocked = true, agent = "claude") == null)
            val fake = Fake(whole)
            fake.onRead = { n -> if (n == 0) half else null }
            vm.herdr = fake.client
            asks(here) { fake.client }
            waitFor { title(here) == alert }
            poll(here.copy(status = Status.WORKING)) { fake.client }
        }
    }

    /**
     * 2.2.33: herdr says "blocked" for a few seconds and then "working", with no question. No alert comes, whether the
     * screen showed the agent at work, showed its empty input box or could not be read.
     */
    @Test fun aShortWaitWithNoQuestionRaisesNothing() {
        for (screen in listOf(WORKING, DONE, "")) {
            val fake = Fake(screen)
            vm.herdr = fake.client
            asks(here) { fake.client }
            waitFor { fake.reads().isNotEmpty() }
            repeat(15) { step(); assertFalse("no alert while it settles: $screen", shows(here)) } // 3 s
            poll(here.copy(status = Status.WORKING)) { fake.client }
            repeat(3) { settle(); assertFalse("working again: $screen", shows(here)) } // 12 s
        }
    }

    /** A wait that goes on is announced: a question at the first read, a screen that can't be read at the second. */
    @Test fun aWaitThatGoesOnIsStillAnnounced() {
        val asking = Fake(question)
        vm.herdr = asking.client
        asks(here) { asking.client }
        repeat(10) { step() } // 2 s: before any second look
        assertEquals("Claude needs you · FixtureA", title(here))
        poll(here.copy(status = Status.WORKING)) { asking.client }
        assertFalse(shows(here))
        val dark = Fake("")
        vm.herdr = dark.client
        asks(here) { dark.client }
        waitFor { shows(here) }
        assertEquals(2, dark.reads().size)
        assertFalse(silent(here))
    }

    /** The first read failed and the second did not: the alert has the question. */
    @Test fun aQuestionReadOnlyAtTheSecondLookIsAnnouncedWhole() {
        val fake = Fake(question)
        fake.onRead = { n -> if (n == 0) "" else null }
        vm.herdr = fake.client
        asks(here) { fake.client }
        waitFor { shows(here) }
        assertEquals("Claude needs you · FixtureA", title(here))
    }

    /** One odd read, as in a resize, neither clears the alert nor lets the same dialog sound again. */
    @Test fun oneOddReadDoesNotSoundTheSameDialogAgain() {
        val fake = Fake(unreadExitDialog())
        vm.herdr = fake.client
        asks(here) { fake.client }
        waitFor { shows(here) }
        val odd = fake.reads().size
        fake.onRead = { n -> if (n == odd) DONE else null }
        waitFor { fake.reads().size > odd + 1 }
        repeat(10) {
            repeat(20) { step(); assertTrue("the alert stays", shows(here)) }
            poll { fake.client }
        }
    }

    /** The dialog goes long after its alert, and the pane still says it waits. */
    @Test fun anUnreadNoticeGoesWithItsDialogHoweverLate() {
        val fake = Fake(unreadExitDialog())
        vm.herdr = fake.client
        asks(here) { fake.client }
        waitFor { shows(here) }
        repeat(20) { settle() } // 80 s
        assertTrue(shows(here))
        fake.screen = DONE
        waitFor { !shows(here) }
    }

    /** Swiped away while the screen is being read: the card that read gives is not announced. */
    @Test fun aNoticeSwipedDuringAReadStaysGone() {
        val fake = Fake(unreadExitDialog())
        vm.herdr = fake.client
        asks(here) { fake.client }
        waitFor { shows(here) }
        val before = fake.reads().size
        fake.onRead = { n -> if (n == before) swipe(); question } // once: a later swipe would hide an alert posted again
        waitFor { fake.reads().size > before }
        settle()
        assertFalse(shows(here))
    }

    /** The link was replaced under the alert: the new one is read, and its question can be answered from the alert. */
    @Test fun anUnreadNoticeBecomesItsQuestionAfterAReconnect() {
        val pane = here.copy(terminalId = "term-1", sessionId = "session-1")
        val before = Fake(unreadExitDialog())
        vm.herdr = before.client
        asks(pane) { vm.herdr }
        waitFor { shows(pane) }
        vm.herdr = null
        repeat(3) { settle() }
        assertTrue("no link: the notice stays", shows(pane))
        val after = Fake(question)
        vm.herdr = after.client
        waitFor { title(pane) == "Claude needs you · FixtureA" }
        assertTrue("no second sound", silent(pane))
        waitFor { answers(pane) > 0 }
    }

    /** The link is replaced while a question is being read a second time: the alert still gets its answers. */
    @Test fun aQuestionIsConfirmedOverTheNewLinkAfterAReconnect() {
        val pane = here.copy(terminalId = "term-1", sessionId = "session-1")
        val before = Fake(question)
        val after = Fake(question)
        before.onRead = { n -> if (n == 0) null else "" }
        vm.herdr = before.client
        asks(pane) { vm.herdr }
        waitFor { shows(pane) }
        vm.herdr = after.client
        waitFor { answers(pane) > 0 }
    }

    /** The link is closed during a read, as a WebSocket server's is in the background: the read does not open it again. */
    @Test fun aReadInFlightDoesNotOpenAClosedLink() {
        val fake = Fake(unreadExitDialog())
        fake.onRead = { n -> if (n == 1) fake.connection = null; null }
        vm.herdr = fake.client
        asks(here) { fake.client }
        waitFor { fake.reads().size > 1 }
        repeat(3) { settle() }
        assertEquals(null, fake.connection)
        assertEquals(2, fake.reads().size)
    }

    /** The pane is left and then its server: the alert's question comes over the link that watches that server. */
    @Test fun anUnreadNoticeIsReadOverTheWatchersLinkAfterASwitch() {
        val watcher = leaveThenSwitch(server)
        waitFor { title(here) == "Claude needs you · FixtureA" }
        assertTrue(watcher.reads().isNotEmpty())
    }

    /** A WebSocket server is not read in the background, over that link either. */
    @Test fun aWebSocketServerIsNotReadOverTheWatchersLinkInTheBackground() {
        val watcher = leaveThenSwitch(server.copy(wsUrl = "ws://127.0.0.1:1/")) { vm.onBackground() }
        repeat(10) { settle() } // 40 s, past a later look
        assertEquals(emptyList<String>(), watcher.reads())
        assertEquals("Claude may need you · FixtureA", title(here))
    }

    /** Leaves the pane with an unread dialog, then opens another server; gives the watcher's client for the first one. */
    @Suppress("UNCHECKED_CAST")
    private fun leaveThenSwitch(from: Server, then: () -> Unit = {}): Fake {
        open(from)
        val fake = Fake(unreadExitDialog())
        vm.herdr = fake.client
        vm.openPane(here.id)
        asks(here) { fake.client }
        vm.screen = Screen.Tabs
        waitFor { shows(here) }
        val watcher = Fake(question)
        val fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {})
        (Fleet::class.java.getDeclaredField("clients").apply { isAccessible = true }.get(fleet) as MutableMap<String, Pair<HerdrSsh, Herdr>>)[from.id] =
            HerdrSsh("127.0.0.1", 2, "fake", Credentials(null, null), null, { null }) to watcher.client
        state("current", server.copy(id = "fixture-b"))
        vm.herdr = null
        then()
        vm.fleet = fleet
        return watcher
    }

    /** Another server is open now: its pane with the same id is not read for this alert. */
    @Test fun anUnreadNoticeIsNotReadFromTheNextServer() {
        vm.herdr = Fake(unreadExitDialog()).client
        asks(here) { vm.clientFor(server.id) }
        waitFor { shows(here) }
        val next = Fake(question)
        state("current", server.copy(id = "fixture-b"))
        vm.herdr = next.client
        repeat(10) { settle() } // 40 s, past a later look
        assertEquals(emptyList<String>(), next.reads())
        assertEquals("Claude may need you · FixtureA", title(here))
    }

    /** Left open for hours, the dialog is read once a minute, not twice, and its card still comes. */
    @Test fun anUnreadNoticeIsReadLessOftenAfterFiveMinutes() {
        val fake = Fake(unreadExitDialog())
        vm.herdr = fake.client
        asks(here) { fake.client }
        waitFor { shows(here) }
        seconds(330)
        val reads = fake.reads().size
        seconds(600)
        val later = fake.reads().size - reads
        assertTrue("$later reads in ten minutes", later in 5..10)
        fake.screen = question
        seconds(70)
        waitFor { title(here) == "Claude needs you · FixtureA" }
    }

    /** The first read is half drawn and the second one fails: the pane is looked at again. */
    @Test fun aDialogHalfDrawnBeforeALostReadIsAnnounced() {
        val half = unreadExitDialog().trimEnd().lines().dropLast(1).joinToString("\n")
        val fake = Fake(unreadExitDialog())
        fake.onRead = { n -> when (n) { 0 -> half; 1 -> ""; else -> null } }
        vm.herdr = fake.client
        asks(here) { fake.client }
        waitFor { fake.reads().size > 1 }
        repeat(10) { settle(); poll { fake.client } } // 40 s, past the later look
        waitFor { shows(here) }
        assertEquals("Claude may need you · FixtureA", title(here))
    }

    /** Alerts turned off while the screen is being read: what that read shows is not announced. */
    @Test fun turningAlertsOffDuringAReadRaisesNothing() {
        val fake = Fake(unreadExitDialog())
        fake.onRead = { n -> if (n == 1) state("watching", false); null }
        vm.herdr = fake.client
        asks(here) { fake.client }
        waitFor { fake.reads().size > 1 }
        repeat(3) { settle() }
        assertFalse(shows(here))
    }

    /** Copilot's dialog, and one whose only key hint is Esc, take two equal reads too, not a count the alert never reaches. */
    @Test fun twoEqualReadsAreEnoughForEveryUnreadDialog() {
        val oneHint = unreadExitDialog().replace("Enter to confirm · Esc to cancel", "Esc to go back")
        for ((agent, dialog) in listOf("copilot" to unreadCopilotDialog(), "claude" to oneHint)) {
            assertTrue(detectPrompt(dialog, blocked = true, agent = agent) == null)
            val fake = Fake(dialog)
            val pane = here.copy(agent = agent)
            vm.herdr = fake.client
            asks(pane) { fake.client }
            waitFor { shows(pane) }
            assertTrue("${fake.reads().size} reads", fake.reads().size <= 4)
            assertFalse(silent(pane))
            poll(pane.copy(status = Status.WORKING)) { fake.client }
            assertFalse(shows(pane))
        }
    }

    /** Grok's row that says it waits for answers looks like Grok at work, so an ask in an unknown shape was silent. */
    @Test fun aGrokQuestionTheAppCannotReadIsAnnounced() {
        val known = res("/captures/hd2217-grok-ask/grok-1.0.106-ask2-q1.txt")
        val ask = known.replace("(○)", "<○>").replace("Enter:select", "Space:mark")
        assertTrue(ask != known && detectPrompt(ask, blocked = true, agent = "grok") == null)
        val fake = Fake(ask)
        val grok = here.copy(agent = "grok")
        vm.herdr = fake.client
        asks(grok) { fake.client }
        waitFor { shows(grok) }
        assertFalse(silent(grok))
    }

    private fun unreadExitDialog(): String {
        val known = res("/screens/claude/captured-exit-dialog/screen.txt")
        val dialog = known.replace("  shell · Watch the sample build", "  monitor · Watch the sample build")
        assertTrue(dialog != known && detectPrompt(known, blocked = true, agent = "claude") != null &&
            detectPrompt(dialog, blocked = true, agent = "claude") == null)
        return dialog
    }

    private fun unreadCopilotDialog(): String {
        val narrow = res("/captures/hd2215-keys/copilot/30-narrow-question.ansi").trimEnd()
        val dialog = narrow.replace(" ↑/↓ select · enter accept · ctrl+d decline · esc", " ↑/↓ select · enter accept · ctrl+d")
            .replace("\n cancel", "\n decline · esc cancel")
        assertTrue(dialog != narrow && detectPrompt(dialog, blocked = true, agent = "copilot") == null)
        return dialog
    }

    /** The answer settled the question before this one. */
    @Test fun theNextQuestionAlreadyOnScreenSoundsAfterAnAnswer() {
        open(server.copy(wsUrl = "ws://127.0.0.1:1/"))
        vm.openPane(here.id)
        asks(here)
        answeredOnCard()
        repeat(10) { step() } // 2 s: the agent has redrawn
        vm.recordPaneRead(question, here.id)
        vm.onBackground()
        settle()
        assertTrue(shows(here))
        assertFalse(silent(here))
    }

    /** Answered at the computer: the list says so, and the last screen read is older than that. */
    @Test fun aScreenReadBeforeTheQuestionClosedAnnouncesNothing() {
        open(server.copy(wsUrl = "ws://127.0.0.1:1/"))
        vm.openPane(here.id)
        asks(here)
        vm.recordPaneRead(question, here.id)
        step()
        poll(here.copy(status = Status.WORKING))
        vm.onBackground()
        idle()
        assertFalse(shows(here))
    }

    /** Pane ids repeat across servers: through a switch, the new server's pane of that id was not opened by anyone. */
    @Test fun theSamePaneIdOnTheNextServerIsNotOnScreen() {
        val next = server.copy(id = "fixture-b", name = "FixtureB")
        vm.openPane(here.id)
        idle()
        Notify.unread(app, next.id, next.label, here.id, here.agentName)
        state("servers", listOf(server, next))
        state("current", null)
        idle()
        state("current", next)
        state("panes", listOf(here))
        idle()
        assertTrue(Notify.isShowing(app, next.id, here.id))
        vm.openPane(here.id)
        idle()
        assertFalse("opened now", Notify.isShowing(app, next.id, here.id))
    }

    /** The Questions view shows the question, so the alert waits until that view is left too. */
    @Test fun theQuestionsViewHoldsTheAlertUntilItIsLeft() {
        vm.openPane(here.id)
        asks(here)
        vm.screen = Screen.Questions
        idle()
        assertFalse(shows(here))
        vm.screen = Screen.Tabs
        idle()
        assertTrue(shows(here))
        staysGoneOnceSwiped()
    }

    @Test fun aQuestionAnsweredInTheQuestionsViewIsNotAnnounced() {
        vm.openPane(here.id)
        asks(here)
        vm.screen = Screen.Questions
        idle()
        poll(here.copy(status = Status.WORKING))
        vm.onBackground()
        idle()
        assertFalse(shows(here))
    }

    /** A rotation stops and starts the activity in one step: no alert comes and goes. */
    @Test fun aRotationSoundsNothing() {
        val hermes = here.copy(agent = "hermes", status = Status.IDLE)
        poll(hermes)
        vm.openPane(hermes.id)
        state("hermesPromptCards", listOf(hermesCard()))
        idle()
        vm.onBackground()
        assertEquals("not posted on the way through", 0, hermesAlerts())
        vm.onForeground()
        idle()
        assertEquals(0, hermesAlerts())
        vm.onBackground()
        idle()
        assertEquals("really gone", 1, hermesAlerts())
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
        if (!shows(p)) null else active().single { it.tag == null && it.id != Notify.WAITING_NOTIFICATION_ID }.notification.extras.getCharSequence("android.title")?.toString()

    private fun silent(p: Pane) =
        active().single { it.tag == null && it.id == "${server.id}|${p.id}".hashCode() }.notification.group == NotificationCompat.GROUP_KEY_SILENT

    /** How many buttons the alert has. */
    private fun answers(p: Pane) =
        active().singleOrNull { it.tag == null && it.id == "${server.id}|${p.id}".hashCode() }?.notification?.actions?.size ?: 0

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

    /** A long wait, a second at a time. */
    private fun seconds(n: Int) = repeat(n) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        Thread.sleep(5)
    }

    private fun waitFor(done: () -> Boolean) {
        repeat(300) { if (done()) return; step() }
        assertTrue("timed out; the alert showing: ${active().map { it.notification.extras.getCharSequence("android.title") }}", done())
    }

    private fun res(path: String) = checkNotNull(javaClass.getResource(path)).readText()

    private class Fake(@Volatile var screen: String) : Herdr.Commands {
        /** Runs as a pane is read, with the number of reads before it; what it gives is drawn instead of [screen]. */
        @Volatile var onRead: ((Int) -> String?)? = null
        private val commands = java.util.Collections.synchronizedList(mutableListOf<String>())
        val client = Herdr(HerdrSsh("127.0.0.1", 2, "fake", Credentials(null, null), null, { null }), "/fixture/herdr", Backend.TUI, null, this)
        override var connection: Any? = Any()
        fun sent(verb: String) = synchronized(commands) { commands.any { "'$verb'" in it } }
        fun reads() = synchronized(commands) { commands.filter { "'--source'" in it } }
        override suspend fun bulk(command: String) = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            val result = answer(command)
            // As HerdrSsh: a command whose link went is sent again over a new one, unless it named the old one.
            if (connection == null) if (expectedConnection == null) connection = Any() else throw com.billmongan.herdrdroid.ssh.LinkDown(java.io.IOException("closed"))
            return result
        }
        private fun answer(command: String): ExecResult {
            val drawn = if ("'--source'" in command) onRead?.invoke(reads().size) ?: screen else ""
            commands += command
            return if ("'--source'" in command) ExecResult(0, drawn, "") else if ("'send-keys'" in command) ExecResult(0, "", "") else ExecResult(1, "", "not in the fake")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?, vm: AppViewModel = this.vm) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value
    }

    private companion object {
        const val DONE = "● Done.\n\n❯ \n"
        const val WORKING = "● Reading the fixture.\n\n✻ Working…\n\n────────────\n❯ \n────────────\n  ⏵⏵ auto mode on · esc to interrupt\n"
    }
}
