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
import com.billmongan.herdrdroid.herdr.resetsInZone
import com.billmongan.herdrdroid.herdr.shownPaneQuota
import com.billmongan.herdrdroid.herdr.withNewest
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.ServersScreen
import com.billmongan.herdrdroid.ui.SessionDrawer
import com.billmongan.herdrdroid.ui.paneQuotaLabel
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.20 (asked for: "Quota reporting in title and agent view is still not right"). The saved quota report and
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
            quotaReading = PaneQuotaReading(20.0 + i, Instant.ofEpochMilli(start)).takeIf { a in noPlan + setOf("agy", "hermes") })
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

    private inner class Fake(val report: String, val local: List<Pane> = panes) : Herdr.Commands {
        val client = Herdr(HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, this)
        var reportReads = 0
        /** Every command in order: "list" (the panes), "check" (their questions), "log", "muse", "omp", "report", "screen" or "other". */
        val sent: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        /** Set to hold the chat's log read, or the report, until it completes. */
        var logGate: CompletableDeferred<Unit>? = null
        var reportGate: CompletableDeferred<Unit>? = null
        var ompAnswer: ExecResult? = null
        var reportAnswer: () -> ExecResult = { ExecResult(0, report, "") }
        val quotaReads get() = sent.toList().filter { it in setOf("muse", "omp", "report") }
        override val connection: Any? = Any()
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if ("__" !in command) { sent += "log"; logGate?.await() }
            return ExecResult(0, """{"ok":false,"why":"no log"}""", "")
        }
        override suspend fun follow(command: String, input: ByteArray, onLine: suspend (String) -> Unit): Int = 0
        override suspend fun bulk(command: String) = ExecResult(0, """{"result":{"panes":[""" + local.joinToString(",") {
            """{"pane_id":"${it.id}","tab_id":"${it.tabId}","workspace_id":"w1","agent":"${it.agent}","agent_status":"idle","cwd":"${it.cwd}","terminal_id":"${it.terminalId}"}"""
        } + """]}}
@@herdrdroid-tabs@@ 0
{"result":{"tabs":[]}}""", "").also { sent += if ("'pane' 'list'" in command) "list" else "check" }
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            sent += when { "--report" in command -> "report"; "muse usage" in command -> "muse"; "omp usage" in command -> "omp"; "read" in command -> "screen"; else -> "other" }
            if ("--report" in command) { reportReads++; reportGate?.await(); return reportAnswer() }
            if ("omp usage" in command) ompAnswer?.let { return it }
            return answer(command)
        }
        private fun answer(command: String) = ExecResult(0, when {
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

    @Test fun aNewerContextReadingDoesNotDisplaceTheSavedPlan() {
        val plan = mapOf("claude" to QuotaReading(start - 60_000, listOf(QuotaItem("Weekly", 96.0, null))))
        val context = mapOf("claude" to QuotaReading(start, listOf(QuotaItem("Context", 8.0, null))))
        assertEquals(plan, plan.withNewest(context, start))
        assertEquals(plan, context.withNewest(plan, start))
        val expired = mapOf("claude" to old(96.0))
        assertEquals(context, expired.withNewest(context, start))
    }

    @Test fun linkedRefreshIsLimitedToTheSourceAndSharesThePollingInterval() {
        val other = server.copy(id = "other", sameAccountsAs = server.id)
        state("servers", listOf(server, other))
        state("showQuotas", true)
        val attempts = mutableMapOf<String, Long>()
        assertFalse(vm.linkedReportDue(other.id, start, attempts))
        assertTrue(vm.linkedReportDue(server.id, start, attempts))
        assertFalse(vm.linkedReportDue(server.id, start + 119_999, attempts))
        assertTrue(vm.linkedReportDue(server.id, start + 120_000, attempts))
    }

    @Test fun linkedAccountsDoNotRequireALocalPaneOfTheSameKind() {
        val other = server.copy(id = "other", sameAccountsAs = server.id)
        val fake = Fake(report(), emptyList())
        field("herdr").set(vm, fake.client)
        state("servers", listOf(server, other))
        state("current", server)
        state("link", Link.CONNECTED)
        state("showQuotas", true)
        vm.refreshQuotasSoon()
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && vm.quotas["claude"] == null) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        val remote = panes.first { it.agent == "claude" }.copy(agent = "claude-tmp2")
        assertEquals(55.0, vm.quotaFor(other.id, remote, false)?.plan?.usedPercent)
        assertEquals(1, fake.reportReads)
    }

    @Test fun everyAgentTogetherCostsOneReadOfTheReport() = assertEquals(1, round().reportReads)

    @Test fun theDrawersHoldListHasTheSameFiguresAndOneFetch() {
        val fake = round()
        // Muse's own reading is newer than the report's, and the list must not go back to the older one.
        state("quotas", vm.quotas + ("muse" to QuotaReading(System.currentTimeMillis(), listOf(QuotaItem("Muse weekly", 12.0, null)))))
        val report = runBlocking { vm.savedQuotaReport() }.showing(vm.quotas, System.currentTimeMillis())
        assertEquals(1, fake.reportReads)
        assertEquals(mapOf("claude" to 55.0, "codex" to 87.0, "copilot" to 100.0, "grok" to 60.0, "kiro" to 100.0, "muse" to 12.0, "vibe" to 98.0),
            report.holds.associate { it.pane to it.usedPercent }.toSortedMap())
        assertEquals(listOf("copilot", "kiro", "vibe"), report.holds.filter { it.held }.map { it.pane })
    }

    @Test fun aFigureLeavesEveryPlaceWhenItsWindowResets() {
        val now = System.currentTimeMillis()
        fun at(ms: Long) = Instant.ofEpochMilli(ms).toString()
        val r = QuotaReading(now - 60_000, listOf(QuotaItem("Muse window", 90.0, at(now + 5_000)), QuotaItem("Muse weekly", 9.0, at(now + day))))
        assertEquals(90.0, r.current(now)!!.plan!!.usedPercent, 0.0)
        assertEquals(9.0, r.current(now + 6_000)!!.plan!!.usedPercent, 0.0)
        assertNull(r.current(now + 2 * day))
        // "in 2h 23m" counts from the reading, not from now.
        assertNull(QuotaReading(now - 3 * 3_600_000, listOf(QuotaItem("Gemini 5-hour", 90.0, "in 2h 23m"))).current(now))
    }

    @Test fun aReadingOlderThanTwoDaysIsNotShownAtAll() {
        val now = System.currentTimeMillis()
        val r = QuotaReading(now - 47 * 3_600_000L, listOf(QuotaItem("Grok weekly", 60.0, null)))
        assertEquals(r, r.current(now))
        assertNull(r.current(now + 2 * 3_600_000L))
    }

    @Test fun aFigureNamesItsWindowAndItsAgeOnlyWhenOld() {
        val at = Instant.parse("2026-12-18T12:00:00Z")
        fun label(name: String, minutes: Long) =
            paneQuotaLabel(PaneQuotaReading(55.0, at, com.billmongan.herdrdroid.herdr.quotaWindowName(name)), at.plusSeconds(minutes * 60))
        assertEquals("Quota week 55%", label("Claude weekly", 119))
        assertEquals("Quota week 55% · 2h ago", label("Claude weekly", 121))
        assertEquals("Quota Claude/GPT 5h 55%", label("Claude and GPT 5-hour", 0))
        assertEquals("Quota Gemini week 55%", label("Gemini weekly", 0))
        assertEquals("Quota Sonnet week 55%", label("Claude sonnet weekly", 0))
        assertEquals("Quota 55%", label("Vibe usage", 0))
        assertEquals("Quota 30 days 55%", label("30-day limit", 0))
        assertEquals("Quota week 55%", label("7-day limit", 0))
    }

    @Test fun antigravitysGroupsAreReadFromTheReportAndTheFullestIsNamed() {
        val json = checkNotNull(javaClass.getResource("/quota/sample-report.json")).readText()
        val r = checkNotNull(com.billmongan.herdrdroid.quota.savedReportReading(json, "gemini"))
        assertEquals(listOf("Gemini weekly", "Gemini 5-hour", "Claude and GPT weekly", "Claude and GPT 5-hour"), r.items.map { it.label })
        val agy = panes.first { it.agent == "agy" }
        assertEquals("Quota Gemini week 59.8%", paneQuotaLabel(shownPaneQuota(r, agy, "Gemini 4 Neon · high")!!, Instant.ofEpochMilli(r.at)))
        assertEquals(Instant.ofEpochMilli(r.at).plusSeconds(2 * 3600 + 23 * 60), Instant.parse(r.items[1].resets))
    }

    @Test fun aNewerReadingIsNeverReplacedByAnOlderOne() {
        val newer = mapOf("vibe" to QuotaReading(2_000, listOf(QuotaItem("Vibe usage", 98.0, null))))
        val older = mapOf("vibe" to QuotaReading(1_000, listOf(QuotaItem("Vibe usage", 90.0, null))))
        assertEquals(newer, newer.withNewest(older, 3_000))
        assertEquals(newer, older.withNewest(newer, 3_000))
        // A reading from a phone clock that was ahead doesn't block every later one.
        assertEquals(older, mapOf("vibe" to newer.getValue("vibe").copy(at = 900_000_000)).withNewest(older, 3_000))
    }

    /** Moves every quota check and reading [minutes] back, as if that long had passed. */
    private fun age(fake: Fake, minutes: Long) {
        @Suppress("UNCHECKED_CAST") val tries = field("lastQuotaTry").get(vm) as MutableMap<String, Long>
        tries.keys.toList().forEach { tries[it] = tries.getValue(it) - minutes * 60_000L }
        state("quotas", vm.quotas.mapValues { (_, r) -> r.copy(at = r.at - minutes * 60_000L) })
        fake.client.javaClass.getDeclaredField("lastReport").apply { isAccessible = true }.set(fake.client, null)
    }

    private fun settle(ms: Long) = repeat((ms / 50).toInt()) {
        rule.mainClock.advanceTimeBy(50)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
        Thread.sleep(2)
    }

    /** Opens the pane of [agent] on the chat screen and lets [ms] pass. */
    private fun open(fake: Fake, agent: String, ms: Long) {
        state("foreground", true); state("locked", false)
        state("panes", panes)
        fake.sent.clear()
        val id = panes.first { it.agent == agent }.id
        vm.openPane(id)
        rule.setContent { AgentScreen(vm, id, readScreen = {}) }
        state("paneViewSettled", true)
        settle(ms)
    }

    @Test fun openingAnAgentAsksForItsUsageOnlyAfterTheChatsFirstRead() {
        val fake = round()
        age(fake, 5)
        fake.logGate = CompletableDeferred()
        open(fake, "codex", 2_500)
        val before = fake.sent.toList()
        println("SSH commands while the chat's first read runs: $before")
        assertTrue("the chat must have started its first read: $before", "log" in before)
        assertEquals("quota reads started before the chat's first read was done: $before", emptyList<String>(), fake.quotaReads)
        fake.logGate!!.complete(Unit)
        settle(1_500)
        assertEquals("only the opened agent's own source: ${fake.sent}", listOf("report"), fake.quotaReads)
    }

    @Test fun openingAnAgentWithAFreshFigureCostsNoExtraRead() {
        val fake = round()
        open(fake, "codex", 1_500)
        println("SSH commands on an open with a fresh figure: ${fake.sent}")
        assertEquals("${fake.sent}", emptyList<String>(), fake.sent.filter { it == "list" } + fake.quotaReads)
    }

    @Test fun anAgentWithoutAnAccountIsNotAskedAgainOnEveryOpen() {
        val fake = round()
        assertTrue("the round must have asked once", "omp" in fake.sent)
        age(fake, 5)
        open(fake, "omp", 2_500)
        assertEquals("${fake.sent}", emptyList<String>(), fake.quotaReads)
    }

    @Test fun aReadThatFailedIsNotTakenForAnAgentWithoutAnAccount() {
        val fake = round()
        // The answer without an account is older than half an hour; the last try failed.
        @Suppress("UNCHECKED_CAST") val empty = field("lastQuotaEmpty").get(vm) as MutableMap<String, Long>
        empty.clear()
        age(fake, 5)
        fake.ompAnswer = ExecResult(-3, "", "The computer has no free channel.")
        vm.refreshQuotasSoon(force = true)
        settle(500)
        fake.ompAnswer = null
        age(fake, 5)
        open(fake, "omp", 2_500)
        assertEquals("${fake.sent}", listOf("omp"), fake.quotaReads)
    }

    @Test fun aRoundThatHangsOnTheOldServerDoesNotHoldUpTheNewOne() {
        val old = round()
        age(old, 5)
        old.reportGate = CompletableDeferred()
        vm.refreshQuotasSoon(force = true)
        settle(300)
        val other = server.copy(id = "other", name = "Other")
        val fresh = Fake(report())
        state("servers", listOf(server, other)); state("current", other); state("quotas", emptyMap<String, QuotaReading>())
        @Suppress("UNCHECKED_CAST") (field("lastQuotaTry").get(vm) as MutableMap<String, Long>).clear()
        field("herdr").set(vm, fresh.client)
        vm.refreshQuotasSoon(force = true)
        settle(1_000)
        assertEquals("the old server's report is still not back", false, old.reportGate!!.isCompleted)
        assertEquals(87.0, vm.quotas["codex"]?.plan?.usedPercent ?: 0.0, 0.5)
        old.reportGate!!.complete(Unit)
        settle(500)
    }

    @Test fun roundsNeverQueueUp() {
        val fake = round()
        age(fake, 5)
        state("foreground", true); state("locked", false)
        fake.sent.clear()
        fake.reportGate = CompletableDeferred()
        repeat(6) { vm.refreshQuotasSoon(force = true); settle(100); age(fake, 5) }
        fake.reportGate!!.complete(Unit)
        settle(2_000)
        val lists = fake.sent.count { it == "list" }
        assertTrue("one round running and one waiting at most, but $lists ran: ${fake.sent}", lists in 1..2)
    }

    @Test fun aNamedOpenCodeLaunchHasNoPlanEither() {
        val p = panes.first { it.agent == "opencode" }
        assertNull(shownPaneQuota(null, p.copy(agent = "opencode-work")))
        assertNull(shownPaneQuota(null, p.copy(agent = "OpenCode-2")))
    }

    @Test fun aReportThatFailsIsBrokenOrTooLongGivesNoFigureAndIsNotReadAgainForAMinute() {
        val codex = checkNotNull(com.billmongan.herdrdroid.herdr.QuotaProfiles.forAgent("codex"))
        val good = report()
        for ((name, answer) in mapOf(
            "failed" to ExecResult(1, good, "boom"), "missing" to ExecResult(2, "", "No such file"), "cut off" to ExecResult(0, good.take(400), ""),
            "not a report" to ExecResult(0, "[]", ""), "empty" to ExecResult(0, "", ""), "too long" to ExecResult(0, good + " ".repeat(256 * 1024), ""),
        )) {
            val fake = Fake(good)
            fake.reportAnswer = { answer }
            repeat(2) { assertNull(name, runBlocking { fake.client.readQuota(emptyList(), codex) }) }
            assertEquals(name, 1, fake.reportReads)
        }
    }

    @Test fun aReportThatArrivesAfterAServerSwitchIsDropped() {
        val fake = round()
        age(fake, 5)
        fake.reportGate = CompletableDeferred()
        vm.refreshQuotasSoon(force = true)
        settle(300)
        val other = server.copy(id = "other", name = "Other")
        state("servers", listOf(server, other)); state("current", other); state("quotas", emptyMap<String, QuotaReading>())
        field("herdr").set(vm, null)
        fake.reportGate!!.complete(Unit)
        settle(500)
        assertEquals(emptySet<String>(), vm.quotas.keys)
    }

    @Test fun aResetWithoutAZoneIsInTheServersTime() {
        val phone = java.time.ZonedDateTime.parse("2026-12-22T09:00:00-08:00")
        fun at(resets: String, minutes: Int?) = com.billmongan.herdrdroid.herdr.resetTime(
            QuotaReading(0L, listOf(QuotaItem("Weekly limit", 1.0, resets))).resetsInZone(minutes).items.single().resets!!, phone)?.toInstant()?.toString()
        assertEquals("2026-12-22T17:44:00Z", at("December 22, 12:44", -300))
        assertEquals("2026-12-22T12:44:00Z", at("December 22, 12:44", 0))
        assertEquals("2026-12-22T20:44:00Z", at("December 22, 12:44", null))
        assertEquals("a zone of its own stays", "2026-12-22T20:44:00Z", at("December 22, 12:44 (America/Los_Angeles)", -300))
    }

    @Test fun beforeTheFirstCheckNoStandInFigureShows() {
        state("servers", listOf(server)); state("current", server); state("link", Link.CONNECTED); state("showQuotas", true)
        val agy = panes.first { it.agent == "agy" }
        assertNull(shownPaneQuota(vm.quotaFor(agy), agy))
    }
}
