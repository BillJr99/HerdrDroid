package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.PaneQuotaReading
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaProfiles
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.quotaHeldLabel
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.paneQuotaLabel
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.19: Claude's account usage comes from the server's saved quota report. The figure is as old as the report,
 * not as new as the app's read of it, and a failed or undated report gives no new figure at all.
 */
@RunWith(AndroidJUnit4::class)
class ClaudeQuotaAge2219Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val claude = QuotaProfiles.forAgent("claude")!!
    private val hour = 3_600_000L

    private fun report(atMs: Long?, error: String = "null", claudeAtMs: Long? = null) =
        """{"observed_at":${atMs?.let { it / 1000.0 }},"error":$error,"providers":{"claude":{${claudeAtMs?.let { "\"observed_at\":${it / 1000.0}," }.orEmpty()}""" +
            """"windows":[{"duration_seconds":604800.0,"reset_at":null,"scope":"all","used_percent":97.0}]}}}"""

    private class Fake(val out: String) : Herdr.Commands {
        val client = Herdr(HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, this)
        override val connection: Any? = Any()
        override suspend fun bulk(command: String) = ExecResult(0, """{"result":{"panes":[{"pane_id":"p1","tab_id":"t1","workspace_id":"w1","agent":"claude","agent_status":"idle","cwd":"/fixture","terminal_id":"term1"}]}}
@@herdrdroid-tabs@@ 0
{"result":{"tabs":[]}}""", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) =
            ExecResult(0, if ("--report" in command) out else "", "")
    }

    private fun read(out: String): QuotaReading? = runBlocking { Fake(out).client.readQuota(listOf("p1"), claude) }

    @Test fun theFigureIsAsOldAsTheReport() {
        val at = System.currentTimeMillis() - 5 * hour
        val r = checkNotNull(read(report(at)))
        assertEquals(97.0, r.items.single().usedPercent, 0.0)
        assertEquals(at, r.at)
    }

    @Test fun claudesOwnTimeInTheReportComesFirst() {
        val now = System.currentTimeMillis()
        assertEquals(now - 9 * hour, checkNotNull(read(report(now - hour, claudeAtMs = now - 9 * hour))).at)
    }

    @Test fun aFailedReportGivesNoNewFigure() =
        assertNull(read(report(System.currentTimeMillis(), error = "\"collect failed\"")))

    @Test fun aReportWithNoTimeGivesNoNewFigure() = assertNull(read(report(null)))

    @Test fun aReportFromTheFutureGivesNoNewFigure() = assertNull(read(report(System.currentTimeMillis() + hour)))

    @Test fun theOpenServersReadingKeepsTheReportsTime() {
        val at = System.currentTimeMillis() - 5 * hour
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            val server = Server(id = "fixture-q", name = "FixtureQ", host = "127.0.0.1", port = 3, user = "fake", herdrPath = "herdr")
            fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
            field("herdr").set(vm, Fake(report(at)).client)
            state("servers", listOf(server))
            state("current", server)
            state("link", Link.CONNECTED)
            state("showQuotas", true)
            vm.refreshQuotasSoon(force = true)
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline && vm.quotas["claude"] == null) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(at, checkNotNull(vm.quotas["claude"]).at)
        } finally {
            vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    // The report is read every 10 minutes but made every hour: one report is one point on the usage chart.
    @Test fun theSameReportReadAgainAddsNoSecondChartPoint() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = AppPrefs(app)
        prefs.quotaHistory = "{}"
        try {
            val first = QuotaReading(1_000_000L, listOf(QuotaItem("Claude weekly", 40.0, null)))
            repeat(2) { recordQuotaHistory(app, prefs, emptyList(), false, "s", "claude", first) }
            recordQuotaHistory(app, prefs, emptyList(), false, "s", "claude", first.copy(at = 2_000_000L))
            assertEquals(2, JSONObject(prefs.quotaHistory).getJSONArray("s|claude").length())
        } finally {
            prefs.quotaHistory = "{}"
        }
    }

    // Until the reset a window only fills, so an old 97% still holds; after it, the old figure says nothing.
    @Test fun anOldFigureHoldsThePaneOnlyUntilItsReset() {
        val reset = Instant.parse("2026-12-17T12:00:00Z")
        val r = QuotaReading(0L, listOf(QuotaItem("Claude weekly", 97.0, reset.toString())))
        assertEquals("Held until 12:00p", quotaHeldLabel(r, reset.minusSeconds(3600).atZone(ZoneOffset.UTC)))
        assertNull(quotaHeldLabel(r, reset.plusSeconds(60).atZone(ZoneOffset.UTC)))
    }

    @Test fun thePaneFigureHasTheSameFormatInEveryLocale() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val at = Instant.parse("2026-12-17T08:00:00Z")
            assertEquals("Quota 97.3% · 3h ago", paneQuotaLabel(PaneQuotaReading(97.3, at), at.plusSeconds(3 * 3600)))
        } finally {
            Locale.setDefault(before)
        }
    }
}
