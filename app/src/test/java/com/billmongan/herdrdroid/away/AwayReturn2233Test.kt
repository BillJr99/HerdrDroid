package com.billmongan.herdrdroid.away

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.2.33: leaving and coming back, with the app alive or ended in between. */
@RunWith(AndroidJUnit4::class)
class AwayReturn2233Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val a = server("fixture-a", "Alpha")
    private val b = server("fixture-b", "Beta")
    private var vm = AppViewModel(app)
    private var now = System.currentTimeMillis()
    private val min = 60_000L

    private fun server(id: String, name: String) = Server(id = id, name = name, host = "127.0.0.1", port = 1, user = "fixa", herdrPath = "herdr")
    private fun pane(status: Status) = Pane("w1:p1", "w1:t1", "w1", "claude", status, "", "/fixture", terminalId = "term-1")

    @Before fun setUp() = prepare()
    @After fun close() { vm.clearForTest(); idle() }

    private fun prepare() {
        vm.holdReconnectForTest()
        state("servers", listOf(a, b))
        vm.away.now = { now }
        idle()
    }

    private fun list(s: Server, status: Status, client: Herdr? = null) {
        vm.noticeChanges(s.id, s.label, listOf(pane(status)), complete = true) { client }
        idle()
    }

    private fun awayFor(minutes: Long) {
        vm.onBackground()
        now += minutes * min
        vm.onForeground()
        idle()
    }

    @Test fun aShortTimeAwayBringsNoCard() {
        list(a, Status.WORKING)
        awayFor(29)
        list(a, Status.DONE)
        settle(1)
        assertNull(vm.away.card)
    }

    @Test fun theCardComesWhenEveryServerWasRead() {
        list(a, Status.WORKING); list(b, Status.NEEDS_YOU)
        awayFor(30)
        list(a, Status.DONE)
        assertNull("one server is still to come", vm.away.card)
        list(b, Status.NEEDS_YOU)
        settle(1)
        val card = checkNotNull(vm.away.card)
        assertEquals(listOf(AwayKind.NEEDS_YOU, AwayKind.FINISHED), card.events.map { it.kind })
        assertTrue(card.gaps.isEmpty())
        assertTrue("not opened yet", vm.away.unread)
        vm.away.opened()
        assertFalse(vm.away.unread)
        assertNotNull("readable until the next one", vm.away.card)
    }

    @Test fun aServerThatStaysSilentIsNamedAndAddedWhenItAnswers() {
        list(a, Status.WORKING); list(b, Status.WORKING)
        awayFor(60)
        list(a, Status.DONE)
        settle(50)
        assertEquals(listOf("Beta"), checkNotNull(vm.away.card).gaps.map { it.server })
        list(b, Status.DONE)
        settle(1)
        assertTrue(checkNotNull(vm.away.card).gaps.isEmpty())
        assertEquals(2, checkNotNull(vm.away.card).events.size)
    }

    /** Idle at both ends, and a whole turn in between: only the log knows. */
    @Test fun aTurnThatBeganAndEndedInTheGapIsFoundInTheLog() {
        list(a, Status.IDLE)
        awayFor(60)
        val end = now - 20 * min
        list(a, Status.IDLE, Fake("""{"ok":true,"now":$now,"items":[{"k":"1","t":"text","text":"done","ts":$end}]}""", "All 12 tests passed.").client)
        settle(1)
        val e = checkNotNull(vm.away.card).events.single()
        assertEquals(AwayKind.FINISHED, e.kind)
        assertEquals(AwayWhen.EXACT, e.on)
        assertEquals(end, e.at)
        // 2.3.2: the first line of its last message in the log, not the last line on the screen.
        assertEquals("done", e.text)
    }

    @Test fun aLogWithoutWordsLeavesTheScreensLastLine() {
        list(a, Status.IDLE)
        awayFor(60)
        val end = now - 20 * min
        list(a, Status.IDLE, Fake("""{"ok":true,"now":$now,"items":[{"k":"1","t":"tool","ts":$end}]}""", "All 12 tests passed.").client)
        settle(1)
        val e = checkNotNull(vm.away.card).events.single()
        assertTrue(e.text, e.text.contains("12 tests passed"))
    }

    @Test fun anErrorOnTheScreenMakesItAFailure() {
        val screen = checkNotNull(javaClass.getResource("/screens/claude/errors-1.4.2/rate.txt")).readText()
        list(a, Status.WORKING)
        awayFor(60)
        list(a, Status.IDLE, Fake("""{"ok":false,"why":"no log"}""", screen).client)
        settle(1)
        assertEquals(AwayKind.FAILED, checkNotNull(vm.away.card).events.single().kind)
    }

    @Test fun aFailedMessageIsPartOfIt() {
        list(a, Status.WORKING)
        vm.onBackground()
        vm.noteSendProblem(a.id, "w1:p1", "Not sent to claude: a question is open.")
        now += 40 * min
        vm.onForeground()
        list(a, Status.WORKING)
        settle(1)
        assertEquals(AwayKind.SEND_FAILED, checkNotNull(vm.away.card).events.single().kind)
    }

    @Test fun itGoesOnAfterAndroidEndedTheApp() {
        list(a, Status.WORKING)
        vm.onBackground()
        idle()
        vm.clearForTest()
        now += 90 * min
        vm = AppViewModel(app)
        prepare()
        vm.onForeground()
        list(a, Status.DONE)
        settle(1)
        assertEquals(AwayKind.FINISHED, checkNotNull(vm.away.card).events.single().kind)
        vm.clearForTest()
        vm = AppViewModel(app)
        assertNotNull("the summary too, until the next one", vm.away.card)
    }

    /** Android may end the app between your return and the card. */
    @Test fun aReturnCutOffBeforeItsCardIsTakenUpAgain() {
        list(a, Status.WORKING); list(b, Status.WORKING)
        awayFor(60)
        list(a, Status.DONE)
        assertNull(vm.away.card)
        vm.clearForTest()
        vm = AppViewModel(app)
        prepare()
        vm.onForeground()
        list(a, Status.DONE); list(b, Status.DONE)
        settle(1)
        assertEquals(2, checkNotNull(vm.away.card).events.size)
    }

    @Test fun nothingToSayEndsTheTimeAwayToo() {
        list(a, Status.IDLE)
        awayFor(60)
        list(a, Status.IDLE)
        settle(1)
        assertNull(vm.away.card)
        assertEquals(AwayLog(), AwayLog.read(AppPrefs(app).awayLog))
    }

    @Test fun aLookThatEndsAfterTheNextLeaveBringsNothing() {
        val gate = CompletableDeferred<Unit>()
        val end = now + 20 * min
        list(a, Status.WORKING); list(b, Status.WORKING)
        awayFor(60)
        list(b, Status.DONE)
        list(a, Status.IDLE, Fake(done(end), "Old words.") { gate.await() }.client)
        settle(2)
        vm.onBackground(); idle()
        val saved = AppPrefs(app).awayLog
        gate.complete(Unit)
        settle(2)
        assertNull(vm.away.card)
        assertEquals(saved, AppPrefs(app).awayLog)
    }

    @Test fun whatWasWrittenAfterYourReturnIsNotFromYourAbsence() {
        list(a, Status.IDLE)
        awayFor(60)
        val back = now
        now += min
        list(a, Status.IDLE, Fake(done(back + min / 2), "After.").client)
        settle(1)
        assertNull(vm.away.card)
    }

    @Test fun anAgentThatWorksAgainDuringTheLookIsNotReadForIt() {
        val gate = CompletableDeferred<Unit>()
        list(a, Status.WORKING)
        awayFor(60)
        list(a, Status.IDLE, Fake(done(now - 20 * min), "Words of the next turn.") { gate.await() }.client)
        settle(1)
        list(a, Status.WORKING)
        gate.complete(Unit)
        settle(1)
        val e = checkNotNull(vm.away.card).events.single()
        assertEquals(AwayKind.FINISHED to "", e.kind to e.text)
    }

    /** The pane is done before and after, but the screen may show the turn in between. */
    @Test fun aWholeTurnDuringTheLookIsNoticedToo() {
        val gate = CompletableDeferred<Unit>()
        val client = Fake(done(now + 20 * min), "Words of the next turn.") { gate.await() }.client
        list(a, Status.WORKING)
        awayFor(60)
        list(a, Status.IDLE, client)
        settle(1)
        list(a, Status.WORKING, client); list(a, Status.IDLE, client)
        gate.complete(Unit)
        settle(1)
        val e = checkNotNull(vm.away.card).events.single()
        assertEquals(AwayKind.FINISHED to "", e.kind to e.text)
    }

    @Test fun aClientReplacedDuringTheLookIsNotUsed() {
        val gate = CompletableDeferred<Unit>()
        list(a, Status.WORKING)
        awayFor(60)
        var client = Fake(done(now - 20 * min), "Old connection.") { gate.await() }.client
        vm.noticeChanges(a.id, a.label, listOf(pane(Status.IDLE)), complete = true) { client }
        settle(1)
        client = Fake("", "").client
        gate.complete(Unit)
        settle(1)
        val e = checkNotNull(vm.away.card).events.single()
        assertEquals(AwayKind.FINISHED to "", e.kind to e.text)
    }

    @Test fun aCardOnlyAboutAGapGoesWhenThatServerIsReadAndNothingHappened() {
        list(a, Status.IDLE)
        awayFor(60)
        settle(50)
        assertEquals(1, checkNotNull(vm.away.card).gaps.size)
        list(a, Status.IDLE)
        settle(1)
        assertNull(vm.away.card)
        assertEquals("", AppPrefs(app).awayCard)
    }

    /** The tap may come before the card is drawn again. */
    @Test fun aTapOpensOnlyTheAgentItsLineNames() {
        list(a, Status.WORKING)
        awayFor(60)
        list(a, Status.DONE)
        settle(1)
        val e = checkNotNull(vm.away.card).events.single()
        state("current", a)
        state("panes", listOf(pane(Status.DONE).copy(terminalId = "term-2")))
        assertFalse(vm.away.open(e))
        state("panes", listOf(pane(Status.DONE)))
        assertTrue(vm.away.open(e))
    }

    /** With no gap the card is up at once; the screen is read five seconds later. */
    @Test fun anErrorFoundAfterTheCardIsUpChangesItsLine() {
        val screen = checkNotNull(javaClass.getResource("/screens/claude/errors-1.4.2/rate.txt")).readText()
        vm.changeWatching(true)
        list(a, Status.WORKING)
        vm.onBackground()
        now += 60 * min
        list(a, Status.WORKING)
        vm.onForeground()
        idle()
        now += min
        list(a, Status.IDLE, Fake("", screen).client)
        settle(1)
        assertEquals(AwayKind.FINISHED, checkNotNull(vm.away.card).events.single().kind)
        settle(21)
        assertEquals(AwayKind.FAILED, checkNotNull(vm.away.card).events.single().kind)
        assertEquals(AwayKind.FAILED, checkNotNull(readAwaySummary(AppPrefs(app).awayCard)).events.single().kind)
    }

    @Test fun leavingAgainBeforeAServerWasReadKeepsTheFirstLeave() {
        list(a, Status.WORKING)
        awayFor(60)
        awayFor(1)
        list(a, Status.DONE)
        settle(1)
        assertEquals(AwayKind.FINISHED, checkNotNull(vm.away.card).events.single().kind)
    }

    private fun idle() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun settle(seconds: Int) = repeat(maxOf(seconds, 20)) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(if (seconds > 20) 1_000 else 50))
        Thread.sleep(5)
    }

    /** A log whose last output was at [end]. */
    private fun done(end: Long) = """{"ok":true,"now":$now,"items":[{"k":"1","t":"text","text":"done","ts":$end}]}"""

    private class Fake(private val log: String, private val screen: String, private val wait: suspend () -> Unit = {}) : Herdr.Commands {
        val client = Herdr(HerdrSsh("127.0.0.1", 2, "fake", Credentials(null, null), null, { null }), "/fixture/herdr", Backend.TUI, null, this)
        override var connection: Any? = Any()
        override suspend fun bulk(command: String) = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = answer(command)
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult { wait(); return ExecResult(0, log, "") }
        private fun answer(command: String) =
            if ("'--source'" in command) ExecResult(0, screen, "") else ExecResult(1, "", "not in the fake")
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value
    }
}
