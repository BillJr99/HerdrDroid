package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.CrossServerNotice
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.UsageRequest
import com.billmongan.herdrdroid.herdr.NO_CHANNEL
import com.billmongan.herdrdroid.herdr.pollQuota
import com.billmongan.herdrdroid.providerusage.PROVIDER_USAGE_READ_COMMAND
import com.billmongan.herdrdroid.herdr.PANE_HOLD_SCRIPT
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneQuotaHold
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.quotaHeldLabel
import com.billmongan.herdrdroid.herdr.shownPaneQuota
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.SessionDrawer
import com.billmongan.herdrdroid.ui.TabsScreen
import com.billmongan.herdrdroid.ui.paneQuotaLabel
import com.billmongan.herdrdroid.ui.quotaStatus
import java.time.Instant
import java.time.ZonedDateTime
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.32 (asked for: "Make quota / hold info on title bar and agent menu refresh so it isn't unknown and keeps up
 * with changes"). A figure or hold follows the computer within about a minute while the app is in front, and one that
 * can't be read again stays with its age.
 */
@RunWith(AndroidJUnit4::class)
class QuotaRefresh2232Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()
    @get:Rule val home = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val server = Server(id = "fresh", name = "Fresh", host = "127.0.0.1", port = 3, user = "fake", herdrPath = "herdr",
        fingerprint = "fixture", passwordCipher = "fixture")
    private val hour = 3_600_000L
    private val vm = AppViewModel(app)

    @After fun tearDown() {
        listOf("fresh", "peer").forEach { AppPrefs(app).forgetQuotas(it) }
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun pane(agent: String, i: Int) = Pane("p$i", "t$i", "w1", agent, Status.IDLE, agent, "/fixture/$agent", scrollOffset = 0, terminalId = "term$i")
    private val panes = listOf("claude", "vibe", "muse").mapIndexed { i, a -> pane(a, i) }
    private val claude = panes.first()

    private inner class Fake : Herdr.Commands {
        val client = Herdr(HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, this)
        val sent: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        @Volatile var claudeUsed = 40
        @Volatile var vibeUsed = 50
        @Volatile var reportExit = 0
        var providerExit = 0
        var liveExit = 0
        var cancelProvider = false
        var cancelUsage = false
        override val connection: Any? = Any()
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any) = ExecResult(0, """{"ok":false,"why":"no log"}""", "")
        override suspend fun follow(command: String, input: ByteArray, onLine: suspend (String) -> Unit): Int = 0
        override suspend fun bulk(command: String) = ExecResult(0, """{"result":{"panes":[""" + panes.joinToString(",") {
            """{"pane_id":"${it.id}","tab_id":"${it.tabId}","workspace_id":"w1","agent":"${it.agent}","agent_status":"idle","cwd":"${it.cwd}","terminal_id":"${it.terminalId}"}"""
        } + """]}}
@@herdrdroid-tabs@@ 0
{"result":{"tabs":[]}}""", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            val now = System.currentTimeMillis()
            return when {
                command == PROVIDER_USAGE_READ_COMMAND -> {
                    sent += "provider"
                    if (cancelProvider) throw kotlinx.coroutines.CancellationException()
                    ExecResult(providerExit, "", "")
                }
                "--report" in command -> {
                    sent += "report"
                    if (cancelUsage) throw kotlinx.coroutines.CancellationException()
                    ExecResult(reportExit, if (reportExit != 0) "" else """{"observed_at":${now / 1000.0},"providers":{"claude":{"windows":[{"scope":"all","used_percent":$claudeUsed,"duration_seconds":604800,"reset_at":${(now + 72 * hour) / 1000}}]}}}""", "")
                }
                "muse usage" in command -> {
                    sent += "muse"
                    if (cancelUsage) throw kotlinx.coroutines.CancellationException()
                    if (liveExit != 0) return ExecResult(liveExit, "", "")
                    ExecResult(0, """{"allowance":{"weekly":{"resetsAtMs":${now + 72 * hour},"usedPercent":9}}}""", "")
                }
                "read" in command -> { sent += "screen"; ExecResult(liveExit, "~/fixture/vibe      usage █████ $vibeUsed% · ctx ███  147k/202k", "") }
                else -> ExecResult(0, "", "")
            }
        }
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

    private fun settle(ms: Long = 500) = repeat((ms / 50).toInt()) {
        rule.mainClock.advanceTimeBy(50)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
        Thread.sleep(2)
    }

    private fun connected(quotas: Map<String, QuotaReading> = emptyMap()): Fake {
        val fake = Fake()
        field("herdr").set(vm, fake.client)
        state("servers", listOf(server)); state("current", server); state("link", Link.CONNECTED)
        state("showQuotas", true); state("foreground", true); state("locked", false)
        state("quotas", quotas)
        state("panes", panes)
        return fake
    }

    /** As if [minutes] had passed since every check and reading. */
    private fun age(fake: Fake, minutes: Long) {
        val polls = fake.client.usagePolls
        val then = polls.now() + minutes * 60_000L
        polls.now = { then }
        state("quotas", vm.quotas.mapValues { (_, r) -> r.copy(at = r.at - minutes * 60_000L) })
        fake.sent.clear()
    }

    /** What the app's own half-minute tick asks for. */
    private fun tick() { vm.refreshQuotasSoon(force = false); settle() }

    private fun reading(percent: Double, at: Long, reset: String? = null) = QuotaReading(at, listOf(QuotaItem("Claude weekly", percent, reset)))
    private fun label(p: Pane = claude) = shownPaneQuota(vm.quotaFor(p), p)?.let { paneQuotaLabel(it, Instant.now()) }

    // ---- Reads follow the shortest reported window --------------------------------

    @Test fun weeklyFiguresWaitHalfAnHourWithoutATap() {
        val fake = connected()
        tick()
        assertEquals("Quota week 40%", label())
        age(fake, 2)
        tick()
        assertTrue("early reads: ${fake.sent}", fake.sent.isEmpty())
        age(fake, 28)
        fake.claudeUsed = 97; fake.vibeUsed = 61
        tick()
        assertEquals("one read of the report: ${fake.sent}", 1, fake.sent.count { it == "report" })
        assertEquals("Quota week 97%", label())
        assertEquals("Quota 61%", label(panes[1]))
        assertTrue("${fake.sent}", "muse" in fake.sent)
        assertNotNull("the same figure holds the pane", quotaHeldLabel(vm.quotaFor(claude), ZonedDateTime.now()))
    }

    @Test fun usageOpenAndPullIncludeTheCurrentServer() {
        val fake = connected()
        tick()
        age(fake, 3)
        val now = fake.client.usagePolls.now()
        vm.refreshUsageServers(com.billmongan.herdrdroid.herdr.UsageRequest.OPEN)
        settle()
        assertEquals(1, fake.sent.count { it == "report" })
        fake.client.usagePolls.now = { now + 14_999 }
        vm.refreshUsageServers(com.billmongan.herdrdroid.herdr.UsageRequest.PULL)
        settle()
        assertEquals(1, fake.sent.count { it == "report" })
        fake.client.usagePolls.now = { now + 15_000 }
        vm.refreshUsageServers(com.billmongan.herdrdroid.herdr.UsageRequest.PULL)
        settle()
        assertEquals(2, fake.sent.count { it == "report" })
    }

    @Test fun nothingIsReadEveryMinuteBehindAnotherApp() {
        val fake = connected()
        tick()
        age(fake, 2)
        state("foreground", false); state("watching", true)
        tick()
        assertEquals(emptyList<String>(), fake.sent.toList())
    }

    @Test fun aFirstReadThatGotNoAnswerIsTriedAgainAfterFiveMinutes() {
        val fake = connected()
        fake.reportExit = 1
        tick()
        assertNull(label())
        fake.reportExit = 0
        age(fake, 4)
        tick()
        assertTrue("report" !in fake.sent)
        age(fake, 1)
        tick()
        assertEquals("Quota week 40%", label())
    }

    @Test fun reconnectKeepsServerScheduleAndShownFiguresUntilAPull() {
        val first = connected()
        val lease = vm.serverLinks.acquire(server) { first.client.ssh }
        lease.client = first.client
        tick()
        vm.refreshProviderUsage()
        settle()
        assertTrue(first.sent.containsAll(listOf("provider", "muse", "screen", "report")))
        lease.release(park = false)
        val fresh = Fake()
        val next = vm.serverLinks.acquire(server) { fresh.client.ssh }
        next.client = fresh.client
        field("herdr").set(vm, fresh.client)
        age(fresh, 1)
        vm.refreshUsageServers()
        vm.refreshProviderUsage()
        settle()
        assertTrue("early reads: ${fresh.sent}", fresh.sent.isEmpty())
        assertEquals("Quota week 40%", label())
        fresh.claudeUsed = 64
        vm.refreshUsageServers(UsageRequest.PULL)
        vm.refreshProviderUsage(UsageRequest.PULL)
        settle()
        assertTrue("${fresh.sent}", fresh.sent.containsAll(listOf("provider", "muse", "screen", "report")))
        assertEquals("Quota week 64%", label())
        next.release(park = false)
    }

    @Test fun noChannelRetriesReportProviderCommandAndFooterInOneMinute() {
        val fake = connected()
        fake.reportExit = NO_CHANNEL
        fake.liveExit = NO_CHANNEL
        fake.providerExit = NO_CHANNEL
        fun read() {
            vm.refreshUsageServers()
            vm.refreshProviderUsage()
            settle()
        }
        read()
        val expected = listOf("report", "provider", "muse", "screen")
        assertTrue("${fake.sent}", fake.sent.containsAll(expected))
        age(fake, 0)
        read()
        assertTrue(fake.sent.isEmpty())
        age(fake, 1)
        read()
        assertTrue("${fake.sent}", fake.sent.containsAll(expected))
    }

    @Test fun cancelledServerReadsRetryNormallyAfterOneMinute() {
        val fake = connected()
        fake.cancelUsage = true
        fake.cancelProvider = true
        vm.refreshProviderUsage()
        settle()
        val muse = checkNotNull(com.billmongan.herdrdroid.herdr.QuotaProfiles.forAgent("muse"))
        fun read() = kotlinx.coroutines.runBlocking {
            try { fake.client.savedReport() } catch (_: kotlinx.coroutines.CancellationException) { }
            try { fake.client.pollQuota(emptyList(), muse, true, UsageRequest.NORMAL) }
            catch (_: kotlinx.coroutines.CancellationException) { }
        }
        read()
        val expected = setOf("provider", "report", "muse")
        assertTrue(fake.sent.toString(), fake.sent.containsAll(expected))
        age(fake, 1)
        fake.cancelUsage = false
        fake.cancelProvider = false
        read()
        vm.refreshProviderUsage()
        settle()
        assertTrue(fake.sent.toString(), fake.sent.containsAll(expected))
    }

    @Test fun cancelledProviderDoesNotBlockAPull() {
        val fake = connected()
        fake.cancelProvider = true
        vm.refreshProviderUsage()
        settle()
        assertTrue("provider" in fake.sent)
        age(fake, 1)
        fake.cancelProvider = false
        vm.refreshProviderUsage(UsageRequest.PULL)
        settle()
        assertTrue("provider" in fake.sent)
    }

    @Test fun aWatchedServersFiguresAreReadOnItsOwnConnection() {
        val open = connected()
        val peer = server.copy(id = "peer", name = "Peer")
        val fake = Fake()
        state("servers", listOf(server, peer))
        val fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {})
        fleet.seedForTest(peer, HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null }), fake.client,
            FleetState(peer, panes, null, System.currentTimeMillis()))
        vm.fleet = fleet
        val scope = kotlinx.coroutines.MainScope()
        scope.launch { vm.checkServers() }
        settle(1_500)
        assertEquals(40.0, vm.quotaFor(peer.id, claude, false)?.plan?.usedPercent)
        assertEquals("the open server is not asked for it", emptyList<String>(), open.sent.toList())
        scope.cancel()
    }

    @Test fun theOpenDrawerReusesTheReportUntilDue() {
        val fake = connected(mapOf("claude" to reading(40.0, System.currentTimeMillis())))
        state("panes", listOf(claude))
        rule.setContent { SessionDrawer(vm) }
        settle()
        age(fake, 0)
        fake.claudeUsed = 58
        settle(61_000)
        assertTrue("report" !in fake.sent)
        age(fake, 30)
        settle(61_000)
        assertTrue("${fake.sent}", "report" in fake.sent)
        // 2.3.11: the pace row replaces the old quota line; it still names the week and this figure.
        rule.onNodeWithTag("agent-pace-row-week", useUnmergedTree = true).assertExists()
        rule.onNodeWithContentDescription("58% used", substring = true, useUnmergedTree = true).assertExists()
    }

    // ---- What can't be read again stays, with its age --------------------------------------------

    @Test fun aFigureStaysWithItsAgeAfterItsResetOrTwoDays() {
        val now = System.currentTimeMillis()
        val past = Instant.ofEpochMilli(now - 60_000).toString()
        for ((r, want) in listOf(
            // After a reset only the dated, last known figure is available.
            reading(97.0, now - 30 * 60_000L, past) to "Quota week 97% · 30m ago",
            reading(97.0, now - 72 * hour) to "Quota week 97% · 3d ago",
        )) {
            val fake = connected(mapOf("claude" to r))
            fake.reportExit = 1
            tick()
            assertEquals(want, label())
            val shown = vm.quotaFor(claude)
            assertEquals("Was at limit", quotaStatus(shownPaneQuota(shown, claude), shown, null))
            assertNull("an old window holds nothing", quotaHeldLabel(shown, ZonedDateTime.now()))
            assertFalse("and skips nothing", CrossServerNotice.quotaSkips(shown, 95))
            assertEquals("Usage has the same figure", 97.0, vm.usageOverview().first { it.first == "claude" }.second.plan!!.usedPercent, 0.0)
            // The next good read replaces it.
            fake.reportExit = 0
            age(fake, 5)
            tick()
            assertEquals("Quota week 40%", label())
        }
    }

    @Test fun aReadingFromAnOldVersionIsStillNotShown() {
        connected(mapOf("claude" to reading(12.0, System.currentTimeMillis() - 30 * 24 * hour)))
        assertNull(label())
    }

    @org.robolectric.annotation.Config(qualifiers = "w411dp-h891dp")
    @Test fun aLostConnectionKeepsTheFigureAndTheHoldInEveryPlace() {
        connected(mapOf("claude" to reading(42.0, System.currentTimeMillis())))
        val held = claude.copy(quotaHold = PaneQuotaHold(Instant.now().plusSeconds(86_400), Instant.now()))
        state("panes", listOf(held))
        state("link", Link.RECONNECTING)
        assertNotNull(vm.holdFor(server.id, held))
        val place = androidx.compose.runtime.mutableStateOf("title")
        vm.openPane(held.id)
        rule.setContent {
            when (place.value) {
                "title" -> AgentScreen(vm, held.id, readScreen = {})
                "list" -> TabsScreen(vm)
                else -> SessionDrawer(vm)
            }
        }
        for (p in listOf("title", "list", "drawer")) {
            state("link", Link.RECONNECTING)
            place.value = p
            settle(200)
            assertTrue("$p has no figure", rule.onAllNodesWithText("Quota week 42%", substring = true).fetchSemanticsNodes().isNotEmpty())
            assertTrue("$p has no hold", rule.onAllNodesWithText("Held", substring = true).fetchSemanticsNodes().isNotEmpty())
        }
    }

    @Test fun aHoldNotReadAgainStaysWithItsAge() {
        val now = ZonedDateTime.now()
        fun label(until: Instant?) = quotaHeldLabel(null, now, PaneQuotaHold(until, now.toInstant().minusSeconds(300)))
        assertEquals("Held · 5m ago", label(null))
        assertTrue(label(now.toInstant().plusSeconds(3_600)).orEmpty().let { it.startsWith("Held until ") && it.endsWith(" · 5m ago") })
        assertNull("its reset has passed", label(now.toInstant().minusSeconds(1)))
    }

    @Test fun anAntigravityPaneWithNoKnownModelDoesNotSayUnknown() {
        val r = QuotaReading(System.currentTimeMillis(), listOf(
            QuotaItem("Gemini weekly", 99.0, null, "gemini-shared"), QuotaItem("Claude and GPT weekly", 10.0, null, "claude-gpt-shared")))
        val agy = pane("agy", 7)
        assertEquals("Quota depends on the model", quotaStatus(shownPaneQuota(r, agy), r, null, agent = "agy"))
    }

    // ---- The hold list -----------------------------------------------------------------------------

    /** Runs the app's own script against a hold file with [text]. */
    private fun script(text: String?): String {
        assumeTrue(runCatching { ProcessBuilder("python3", "--version").start().waitFor() == 0 }.getOrDefault(false))
        val file = home.root.resolve("agents/tasks/pane-cooldown.json")
        file.parentFile!!.mkdirs()
        if (text == null) file.delete() else file.writeText(text)
        val proc = ProcessBuilder("python3", "-IB", "-c", PANE_HOLD_SCRIPT).apply { environment()["HOME"] = home.root.path }.start()
        return proc.inputStream.bufferedReader().readText().also { proc.waitFor() }.trim()
    }

    @Test fun aHoldWhoseResetHasAFractionIsRead() {
        val until = Instant.now().epochSecond + 86_400
        assertEquals("""{"kiro": $until}""", script("""{"limit/kiro":{"tab":"kiro","sticky":true,"until":$until.0}}"""))
        assertEquals("{}", script("""{"limit/kiro":{"tab":"kiro","sticky":true,"until":Infinity}}"""))
        assertEquals("{}", script("""{"limit/kiro":{"tab":"kiro","sticky":true,"until":true}}"""))
    }

    @Test fun aHoldFileThatCantBeReadIsNotAnEmptyOne() {
        assertEquals("", script("""{"limit/kiro":{"tab":"ki"""))
        assertEquals("no file means no holds", "{}", script(null))
        val client = Fake().client
        fun held(holds: String) = client.parseTuiPaneList("""{"result":{"panes":[{"pane_id":"p1","tab_id":"a","agent":"kiro"}]}}
@@herdrdroid-tabs@@ 0
{"result":{"tabs":[{"tab_id":"a","label":"kiro"}]}}
@@herdrdroid-holds@@
$holds""").panes.single().quotaHold
        assertNotNull(held("""{"kiro":null}"""))
        assertNotNull("a read that failed keeps the hold", held(""))
        assertNull("a hold taken off at the computer goes", held("{}"))
        assertNull(held(""))
    }

    // ---- Last known, not live (the review of 0d881b174) ------------------------------------------

    @Test fun aHoldFileThatStaysUnreadableDoesNotHoldForEver() {
        val client = Fake().client
        fun pane(holds: String) = client.parseTuiPaneList("""{"result":{"panes":[{"pane_id":"p1","tab_id":"a","agent":"kiro"}]}}
@@herdrdroid-tabs@@ 0
{"result":{"tabs":[{"tab_id":"a","label":"kiro"}]}}
@@herdrdroid-holds@@
$holds""").panes.single()
        fun lastRead(minutesAgo: Long) = client.javaClass.getDeclaredField("lastHolds").apply { isAccessible = true }
            .set(client, mapOf("kiro" to PaneQuotaHold(null, Instant.now().minusSeconds(minutesAgo * 60))))
        lastRead(3)
        assertNotNull(pane("").quotaHold)
        lastRead(6)
        assertNull("lifted or not, nobody can say", pane("").quotaHold)
        assertNull("which is not the same as no hold", listedHold(pane("")))
        pane("{}")
        assertNull("no holds, then no answer", listedHold(pane("")))
    }

    @Test fun offlineAFigureAndAHoldShowTheirAge() {
        val fiveAgo = System.currentTimeMillis() - 5 * 60_000 - 1_000
        connected(mapOf("claude" to reading(97.0, fiveAgo)))
        val peer = server.copy(id = "peer", name = "Peer")
        state("servers", listOf(server, peer))
        state("serverQuotas", mapOf("peer" to mapOf("claude" to reading(42.0, fiveAgo))))
        fun peerLabel() = shownPaneQuota(vm.quotaFor("peer", claude, false), claude)?.let { paneQuotaLabel(it, Instant.now()) }
        fun held() = quotaHeldLabel(vm.quotaFor(claude), ZonedDateTime.now())
        assertEquals("Quota week 97%", label())
        assertEquals("Quota week 42%", peerLabel())
        assertEquals("Held", held())
        val listed = claude.copy(holdsRead = true)
        assertEquals(true, vm.holdFor(server.id, listed)?.none)

        state("link", Link.RECONNECTING)
        assertEquals("Quota week 97% · 5m ago", label())
        assertEquals("Held · 5m ago", held())
        assertNull("No hold can't be claimed now", vm.holdFor(server.id, listed))
        assertEquals("the other server still answers", "Quota week 42%", peerLabel())

        val fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {})
        fleet.seedForTest(peer, HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null }), Fake().client,
            FleetState(peer, panes, "unreachable", System.currentTimeMillis()))
        vm.fleet = fleet
        assertEquals("Quota week 42% · 5m ago", peerLabel())
        // A figure of the pane's own, from the server's quota command.
        val own = pane("sample", 9).copy(quotaReading = com.billmongan.herdrdroid.herdr.PaneQuotaReading(7.0, Instant.ofEpochMilli(fiveAgo)))
        assertEquals("Quota 7%", paneQuotaLabel(shownPaneQuota(null, own)!!, Instant.now()))
        assertEquals("Quota 7% · 5m ago", paneQuotaLabel(shownPaneQuota(null, own, offline = true)!!, Instant.now()))
    }

    @org.robolectric.annotation.Config(qualifiers = "w411dp-h891dp")
    @Test fun theTitleSaysHowOldItsHoldIs() {
        connected(mapOf("claude" to reading(42.0, System.currentTimeMillis())))
        val held = claude.copy(quotaHold = PaneQuotaHold(null, Instant.now().minusSeconds(301)))
        state("panes", listOf(held)); state("link", Link.RECONNECTING)
        vm.openPane(held.id)
        rule.setContent { AgentScreen(vm, held.id, readScreen = {}) }
        state("link", Link.RECONNECTING)
        settle(200)
        assertTrue(rule.onAllNodesWithText("Held · 5m ago", substring = true).fetchSemanticsNodes().isNotEmpty())
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun aNarrowTitleKeepsTheAgeOfAnOldFigure() {
        val old = com.billmongan.herdrdroid.herdr.PaneQuotaReading(42.0, Instant.now().minusSeconds(301), "week", past = true)
        rule.setContent {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.width(160.dp)) {
                com.billmongan.herdrdroid.ui.PaneTitleLines(name = "claude", server = "Fresh", model = null, quota = old)
            }
        }
        assertEquals(1, rule.onAllNodesWithText("42% · 5m ago").fetchSemanticsNodes().size)
    }
}
