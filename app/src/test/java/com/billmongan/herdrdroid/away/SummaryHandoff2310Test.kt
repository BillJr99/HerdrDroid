package com.billmongan.herdrdroid.away

import android.app.Application
import android.content.Context
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardServer
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Instant
import java.time.ZoneOffset

/** 2.3.10: the handoff group of the Summary page, from a seeded Board cache. */
@RunWith(AndroidJUnit4::class)
class SummaryHandoff2310Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val alpha = server("fixture-a", "Alpha")
    private lateinit var vm: AppViewModel
    private var now = System.currentTimeMillis()
    private val hour = 60 * 60_000L

    private fun server(id: String, name: String) = Server(id = id, name = name, host = "127.0.0.1", port = 1, user = "fixa", herdrPath = "herdr")

    private fun iso(at: Long) = Instant.ofEpochMilli(at).atOffset(ZoneOffset.UTC).toString()

    private fun card(id: String, updated: Long, status: String = "doing", owner: String = "", next: String = "") =
        BoardCard(JSONObject().put("id", id).put("title", "Card $id").put("status", status).put("owner", owner)
            .put("next", next).put("updated", iso(updated)))

    private fun seed(serverId: String, board: BoardServer) {
        val boards = JSONObject().put(serverId, board.json()).toString()
        app.getSharedPreferences("plugin-boards", Context.MODE_PRIVATE).edit()
            .clear().putString("boards", boards).commit()
    }

    private fun start() {
        vm = AppViewModel(app)
        vm.holdReconnectForTest()
        state("servers", listOf(alpha))
        vm.away.now = { now }
        idle()
    }

    @Before fun setUp() {
        val prefs = AppPrefs(app)
        prefs.summaryDone = ""
        prefs.summaryNews = ""
        prefs.summaryRead = 0
        prefs.awayCard = ""
        prefs.awayLog = ""
        prefs.morningOn = false
        prefs.morningCounts = ""
    }

    @After fun close() { if (::vm.isInitialized) { vm.clearForTest(); idle() } }

    private fun summary() = vm.summary(now) { "23:10" }

    @Test fun thePageListsTheCardsChangedSinceTheLastVisit() {
        seed(alpha.id, BoardServer("store-a", cards = mapOf(
            "new" to card("new", now - hour, owner = "omp", next = "wait for review"),
            "old" to card("old", now - 3 * hour),
        ), loaded = true))
        AppPrefs(app).summaryRead = now - 2 * hour
        start()
        val rows = summary().handoff
        assertEquals(listOf("Card new · owner omp · Doing · next: wait for review · 23:10"), rows.map { it.text })
        assertEquals(listOf("Open board"), rows.map { it.opens })
    }

    @Test fun blockedWorkIsUrgentAndAnOfflineBoardSaysSo() {
        seed(alpha.id, BoardServer("store-a", cards = mapOf(
            "stuck" to card("stuck", now - hour, status = "blocked"),
        ), loaded = true, available = false))
        AppPrefs(app).summaryRead = now - 2 * hour
        start()
        val rows = summary().handoff
        assertEquals(listOf("Board for Alpha is offline"), rows.map { it.text })
        assertTrue(rows.single().urgent)
    }

    @Test fun aTapOpensTheBoardOfThatServer() {
        seed(alpha.id, BoardServer("store-a", cards = mapOf(
            "new" to card("new", now - hour),
        ), loaded = true))
        AppPrefs(app).summaryRead = now - 2 * hour
        start()
        summary().handoff.single().open?.invoke()
        idle()
        assertEquals(alpha.id, vm.boardTab)
    }

    @Test fun markingTheSummaryReadMovesTheHandoffWindow() {
        seed(alpha.id, BoardServer("store-a", cards = mapOf(
            "new" to card("new", now - hour, owner = "omp"),
        ), loaded = true))
        AppPrefs(app).summaryRead = now - 2 * hour
        start()
        assertEquals(1, summary().handoff.size)
        vm.away.markRead()
        idle()
        assertTrue(summary().handoff.isEmpty())
    }

    private fun idle() {
        Snapshot.sendApplyNotifications()
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value
    }
}
