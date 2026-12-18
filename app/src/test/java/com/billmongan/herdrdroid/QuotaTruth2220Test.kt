package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneQuotaReading
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.shownPaneQuota
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.ServersScreen
import com.billmongan.herdrdroid.ui.SessionDrawer
import com.billmongan.herdrdroid.ui.paneQuotaLabel
import java.time.Instant
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.20 (Bill, 2026-12-18: "Quota reporting in title and agent view is still not right"). The saved quota report and
 * the screens of 2026-12-18 (sanitized) go through the app's own round, on a phone that still has the readings an
 * old version saved a month ago and with a pane quota command that reports each pane's context use. Every place must
 * then show the account's true figure, or nothing.
 */
@RunWith(AndroidJUnit4::class)
class QuotaTruth2220Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val server = Server(id = "truth", name = "Truth", host = "127.0.0.1", port = 3, user = "fake", herdrPath = "herdr")
    private val day = 86_400_000L
    private val start = System.currentTimeMillis()
    private val vm = AppViewModel(app)

    @After fun tearDown() {
        AppPrefs(app).forgetQuotas(server.id)
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** What each agent's account had used when the captures were made; null where it has no plan quota or nobody could read it. */
    private val truth = linkedMapOf(
        "claude" to "Quota week 55%",
        "codex" to "Quota week 87%",
        "copilot" to "Quota month 100%",
        "grok" to "Quota week 60% · 19h ago",
        "kiro" to "Quota month 100% · 8h ago",
        "vibe" to "Quota 98%",
        "muse" to "Quota week 9%",
        "agy" to null,
        "junie" to null,
        "hermes" to null,
        "pi" to null,
        "omp" to null,
        "opencode" to null,
        "freehand" to null,
    )
    private val noPlan = setOf("pi", "omp", "opencode", "freehand")

    private val panes = truth.keys.mapIndexed { i, a ->
        // The pane quota command's figure: this pane's context use, which is nobody's quota.
        Pane("p$i", "t$i", "w1", a, Status.IDLE, a, "/fixture/$a", scrollOffset = 0, terminalId = "term$i",
            quotaReading = PaneQuotaReading(20.0 + i, Instant.ofEpochMilli(start)).takeIf { a in noPlan })
    }

    /** The captured report, with every time moved so that it was made two minutes ago. */
    private fun report(): String {
        val root = JSONObject(checkNotNull(javaClass.getResource("/quota/live-1218-report.json")).readText())
        val shift = (start - 2 * 60_000L) / 1000.0 - root.getDouble("observed_at")
        fun move(o: JSONObject) = listOf("observed_at", "reset_at").forEach { k ->
            if (!o.isNull(k)) o.put(k, o.getDouble(k) + shift)
        }
        move(root)
        val providers = root.getJSONObject("providers")
        for (key in providers.keys()) {
            val p = providers.getJSONObject(key)
            move(p)
            val windows = p.getJSONArray("windows")
            for (i in 0 until windows.length()) windows.getJSONObject(i).let { w ->
                move(w)
                // "December 22, 12:44" and "2027-01-01": four and fourteen days after the capture.
                val ahead = mapOf("grok" to 4L, "kiro" to 14L)[key] ?: return@let
                val at = java.time.ZonedDateTime.now().plusDays(ahead)
                w.put("reset_label", if (key == "kiro") at.toLocalDate().toString()
                    else at.format(java.time.format.DateTimeFormatter.ofPattern("MMMM d, HH:mm", java.util.Locale.US)))
            }
        }
        return root.toString()
    }

    private inner class Fake(val report: String) : Herdr.Commands {
        val client = Herdr(HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, this)
        var reportReads = 0
        override val connection: Any? = Any()
        override suspend fun bulk(command: String) = ExecResult(0, """{"result":{"panes":[""" + panes.joinToString(",") {
            """{"pane_id":"${it.id}","tab_id":"${it.tabId}","workspace_id":"w1","agent":"${it.agent}","agent_status":"idle","cwd":"${it.cwd}","terminal_id":"${it.terminalId}"}"""
        } + """]}}
@@herdrdroid-tabs@@ 0
{"result":{"tabs":[]}}""", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, when {
            "--report" in command -> report.also { reportReads++ }
            "muse usage" in command -> """{"allowance":{"asOfMs":$start,"source":"mint","tier":"Muse Code","weekly":{"resetsAtMs":${start + 2 * day},"usedPercent":9},"window":{"resetsAtMs":${start + day / 6},"usedPercent":0}},"hint":null,"reason":null,"schemaVersion":1}"""
            "omp usage" in command -> """{"generatedAt": $start, "reports": [], "accountsWithoutUsage": [], "disabledCredentials": [], "capacity": {}}"""
            "read" in command -> "← sessions · ~/agents/vibe                             usage █████▉ 98% · ctx ████▍  147k/202k"
            else -> ""
        }, "")
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

    private fun old(percent: Double, label: String = "Weekly limit", reset: String? = null) =
        QuotaReading(start - 30 * day, listOf(QuotaItem(label, percent, reset)))

    /** What versions before 1.3 saved from each agent's own /usage screen, and nothing has replaced since. */
    private val savedLongAgo = mapOf(
        "claude" to old(12.0, "Current week (all models)"), "codex" to old(31.0), "copilot" to old(41.0, "Plan"),
        "grok" to old(44.0, "Weekly limit (SuperGrok)"), "agy" to old(79.0, "Gemini Models · Weekly Limit Remaining"),
        "kiro" to old(0.1, "Credits (0.06 of 50 covered in plan)"), "hermes" to old(33.0), "omp" to old(21.0, "anthropic Weekly"),
    )

    private fun round(saved: Map<String, QuotaReading> = savedLongAgo): Fake {
        val fake = Fake(report())
        AppPrefs(app).saveQuotas(server.id, saved)
        field("herdr").set(vm, fake.client)
        state("servers", listOf(server))
        state("current", server)
        state("link", Link.CONNECTED)
        state("showQuotas", true)
        state("quotas", AppPrefs(app).quotas(server.id))
        vm.refreshQuotasSoon(force = true)
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && (vm.quotas["muse"] == null || vm.quotas["vibe"] == null || vm.quotas["claude"]?.at == saved["claude"]?.at)) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
        state("panes", panes)
        state("serverPanes", mapOf(server.id to panes))
        return fake
    }

    private fun title(p: Pane) = shownPaneQuota(vm.quotaFor(p), p)?.let { paneQuotaLabel(it, Instant.now()) }
    private fun drawer(p: Pane) = shownPaneQuota(vm.quotaFor(server.id, p, true), p)?.let { paneQuotaLabel(it, Instant.now()) }

    private fun assertTruth(place: String, shown: (Pane) -> String?) {
        val wrong = panes.filter { shown(it) != truth[it.agent] }
        assertTrue("$place:\n" + wrong.joinToString("\n") { "| ${it.agent} | shows ${shown(it)} | true ${truth[it.agent]} |" }, wrong.isEmpty())
    }

    @Test fun theTitleAndTheAgentListShowTheTrueFigure() { round(); assertTruth("title and agent list", ::title) }

    @Test fun theDrawerShowsTheTrueFigure() { round(); assertTruth("drawer", ::drawer) }

    @Test fun theUsageScreenShowsOnlyTrueFigures() {
        round()
        val usage = vm.usageOverview().associate { (agent, r, _) -> agent to r.plan?.usedPercent }
        assertEquals(mapOf("claude" to 55.0, "codex" to 87.0, "copilot" to 100.0, "grok" to 60.0, "kiro" to 100.0, "muse" to 9.0, "vibe" to 98.0),
            usage.toSortedMap())
    }

    @Test fun theServersListShowsTheSameFigures() {
        round()
        state("serverQuotas", mapOf(server.id to vm.quotas))
        rule.setContent { ServersScreen(vm) }
        val line = rule.onNodeWithText("freehand", substring = true, ignoreCase = true).fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.Text)!!.joinToString { it.text }
        val wrong = panes.filter { p ->
            val part = line.split(" · ${p.agentName}", "${p.agentName} ").drop(1).firstOrNull().orEmpty()
            val want = truth[p.agent]?.let { Regex("""\d+%""").find(it)!!.value }
            (want != null && !part.startsWith(want) && !Regex("""^\s*(week|month)?\s*$want""").containsMatchIn(part)) ||
                (want == null && Regex("""^\s*(week |month )?\d+%""").containsMatchIn(part))
        }
        assertTrue("servers list wrong for ${wrong.map { it.agent }}: $line", wrong.isEmpty())
    }

    @Test fun theDrawerOnScreenHasNoOldOrContextFigure() {
        round()
        state("panes", panes.filter { it.agent in setOf("codex", "agy", "pi") })
        rule.setContent { SessionDrawer(vm) }
        rule.onNodeWithText("Quota week 87%").assertExists()
        rule.onNodeWithText("Quota 79", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Quota 30", substring = true).assertDoesNotExist()
    }

    @Test fun aPhoneWithNothingSavedShowsTheSame() { round(saved = emptyMap()); assertTruth("title, nothing saved", ::title) }
}
