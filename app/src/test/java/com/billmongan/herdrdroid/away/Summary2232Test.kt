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
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.3.2: what the Summary page lists, over several servers, without a connection. */
@RunWith(AndroidJUnit4::class)
class Summary2232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val a = server("fixture-a", "Alpha")
    private val b = server("fixture-b", "Beta")
    private lateinit var vm: AppViewModel
    private var now = System.currentTimeMillis()
    private val min = 60_000L

    private fun server(id: String, name: String) = Server(id = id, name = name, host = "127.0.0.1", port = 1, user = "fixa", herdrPath = "herdr")
    private fun pane(status: Status, agent: String = "claude", id: String = "w1:p1") =
        Pane(id, "w1:t1", "w1", agent, status, "", "/fixture", terminalId = "term-$id")

    @Before fun setUp() {
        val prefs = AppPrefs(app)
        prefs.summaryDone = ""
        prefs.summaryNews = ""
        prefs.summaryRead = 0
        prefs.awayCard = ""
        prefs.awayLog = ""
        prefs.morningOn = false
        prefs.morningCounts = ""
        start()
    }

    @After fun close() { vm.clearForTest(); idle() }

    private fun start() {
        vm = AppViewModel(app)
        vm.holdReconnectForTest()
        state("servers", listOf(a, b))
        vm.away.now = { now }
        idle()
    }

    private fun list(s: Server, vararg panes: Pane) {
        vm.noticeChanges(s.id, s.label, panes.toList(), complete = true) { null }
        @Suppress("UNCHECKED_CAST")
        state("serverPanes", vm.serverPanes + (s.id to panes.toList()))
        idle()
    }

    private fun summary() = vm.summary(now) { "23:10" }

    @Test fun withNothingKnownEveryGroupIsEmptyAndEachServerIsNamed() {
        val s = summary()
        assertEquals(Triple(0, 0, 0), Triple(s.waiting.size, s.stuck.size, s.finished.size))
        assertEquals(listOf("No news from Alpha yet", "No news from Beta yet"), s.noNews)
    }

    @Test fun waitingAndFinishedComeFromEveryServer() {
        list(a, pane(Status.WORKING))
        list(b, pane(Status.NEEDS_YOU))
        now += min
        list(a, pane(Status.DONE))
        val s = summary()
        assertEquals(listOf("Beta: Claude needs you"), s.waiting.map { it.text })
        assertEquals(1, s.waitingCount)
        assertEquals(listOf("Alpha: Claude finished at 23:10"), s.finished.map { it.text })
        assertEquals(listOf("No news from Alpha since 23:10", "No news from Beta since 23:10"), s.noNews)
    }

    @Test fun markAsReadClearsFinishedAndLaterFinishesShow() {
        list(a, pane(Status.WORKING))
        list(a, pane(Status.DONE))
        now += min
        vm.away.markRead()
        assertTrue(summary().finished.isEmpty())
        now += min
        list(a, pane(Status.WORKING))
        now += min
        list(a, pane(Status.DONE))
        assertEquals(1, summary().finished.size)
    }

    @Test fun anAgentAtWorkAgainHasNotFinished() {
        list(a, pane(Status.WORKING))
        list(a, pane(Status.DONE))
        list(a, pane(Status.WORKING))
        assertTrue(summary().finished.isEmpty())
    }

    @Test fun theRecordOutlivesTheApp() {
        list(a, pane(Status.WORKING))
        list(a, pane(Status.DONE))
        vm.onBackground()
        vm.clearForTest()
        idle()
        start()
        val s = summary()
        assertEquals(1, s.finished.size)
        assertEquals("No news from Alpha since 23:10", s.noNews.first())
    }

    @Test fun wordsShowOnlyForAPaneKnownNotToBePrivate() {
        list(a, pane(Status.WORKING, "hermes"), pane(Status.WORKING, id = "w1:p2"))
        list(a, pane(Status.DONE, "hermes"), pane(Status.DONE, id = "w1:p2"))
        for (id in listOf("w1:p1", "w1:p2")) vm.away.ending(a.id, pane(Status.DONE, if (id == "w1:p1") "hermes" else "claude", id))(null, "secret words")
        val s = summary()
        assertEquals(2, s.finished.size)
        // Hermes is private; for the other one the server has not said, which counts the same.
        assertTrue(s.finished.none { "secret words" in it.text })
    }

    @Test fun anErrorIsStuckNotFinished() {
        list(a, pane(Status.WORKING))
        list(a, pane(Status.DONE))
        vm.away.ending(a.id, pane(Status.DONE))("API error", "")
        val s = summary()
        assertTrue(s.finished.isEmpty())
        assertEquals(listOf("Alpha: Claude stopped on an error at 23:10"), s.stuck.map { it.text })
    }

    @Test fun theCountsAreSavedForTheMorningOnlyWhenItIsOn() {
        list(a, pane(Status.NEEDS_YOU))
        assertEquals("", AppPrefs(app).morningCounts)
        AppPrefs(app).morningOn = true
        list(a, pane(Status.NEEDS_YOU))
        assertEquals(SummaryCounts(1, 0, 0, now), SummaryCounts.read(AppPrefs(app).morningCounts))
    }

    @Test fun aRemovedServerLeavesNothingBehind() {
        list(a, pane(Status.WORKING))
        list(a, pane(Status.DONE))
        list(b, pane(Status.WORKING))
        list(b, pane(Status.DONE))
        vm.deleteServer(a)
        idle()
        assertTrue("Alpha" !in AppPrefs(app).summaryDone)
        assertTrue(a.id !in AppPrefs(app).summaryNews)
        assertEquals(listOf(b.id), vm.away.done.map { it.serverId })
    }

    @Test fun onlyTheLastDayCountsUntilMarkedAsRead() {
        val day = SUMMARY_DAY_MS
        fun done(at: Long, pane: String) = AwayEvent(AwayKind.FINISHED, "s", "S", pane, "agent", at, AwayWhen.EXACT)
        val list = listOf(done(now - day - 1, "p1"), done(now - 1, "p2"))
        assertEquals(listOf("p2"), list.finishedSince(0, now).map { it.paneId })
        assertEquals(listOf("p2", "p1"), list.finishedSince(now - 2 * day, now).map { it.paneId })
    }

    private fun idle() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value
    }
}
