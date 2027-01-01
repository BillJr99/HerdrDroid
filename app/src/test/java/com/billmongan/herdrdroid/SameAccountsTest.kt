package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.quotaHeldLabel
import com.billmongan.herdrdroid.quota.parseQuotaReport
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.ServersScreen
import java.time.Instant
import java.time.ZonedDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A server can be set to share another saved server's agent
 * accounts ("Same accounts as"). With it set, every pane of an agent kind shows the newer of the
 * two servers' own readings; without it, another server's figure is only shown under that server's name (2.2.32).
 */
@RunWith(AndroidJUnit4::class)
class SameAccountsTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @After fun tearDown() {
        vm.clearForTest()
    }

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val vm = AppViewModel(app)
    private val nextReset = Instant.now().plusSeconds(3 * 86_400).toString()

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        val f = vm.javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (f.get(vm) as MutableState<Any?>).value = value
    }

    private fun server(id: String, name: String, same: String? = null) =
        Server(id = id, name = name, host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "herdr", sameAccountsAs = same)

    private fun pane(id: String, agent: String) =
        Pane(id, "t$id", "w1", agent, Status.IDLE, "", "", terminalId = "t$id")

    private fun reading(percent: Double, reset: String? = nextReset, at: Long = System.currentTimeMillis()) =
        QuotaReading(at, listOf(QuotaItem("Weekly limit", percent, reset)))

    // ---- The held badge from a saved report -------------------------------------------------

    /** A saved subscription report with one weekly window per provider. */
    private fun report(vararg providers: Triple<String, Double, String?>): String {
        val at = System.currentTimeMillis() / 1000.0
        val ps = JSONObject()
        for ((name, used, reset) in providers) {
            val w = JSONObject().put("used_percent", used)
            reset?.let { w.put("reset_label", it) }
            ps.put(name, JSONObject().put("observed_at", at).put("windows", JSONArray().put(w)))
        }
        return JSONObject().put("observed_at", at).put("providers", ps).toString()
    }

    @Test fun everyProviderOverTheHoldShowsItsBadgeAnd949DoesNot() {
        val now = ZonedDateTime.now()
        val parsed = parseQuotaReport(report(
            Triple("claude", 95.0, "in 2h"),
            Triple("codex", 95.0, null),
            Triple("copilot", 100.0, null),
            Triple("kiro", 100.0, now.toLocalDate().plusDays(2).toString()),
            Triple("vibe", 98.0, null),
        ))
        val held = parsed.readings.mapValues { (_, r) -> quotaHeldLabel(r, now) }
        assertEquals(setOf("claude", "codex", "copilot", "kiro", "vibe"), held.keys)
        assertTrue("every provider at or over the hold shows a badge: $held", held.values.all { it != null })
        assertTrue("a known reset is named: ${held["claude"]}", held.getValue("claude")!!.startsWith("Held until "))
        assertTrue("a known reset is named: ${held["kiro"]}", held.getValue("kiro")!!.startsWith("Held until "))
        assertEquals("Held", held.getValue("codex"))
        assertEquals("Held", held.getValue("copilot"))
        assertEquals("Held", held.getValue("vibe"))
        // Just below the hold: nothing.
        assertNull(quotaHeldLabel(parsed.readings.getValue("claude").copy(
            items = listOf(QuotaItem("Claude weekly", 94.9, "in 2h"))), now))
    }

    @Test fun antigravityIsHeldOnlyWhenEveryModelGroupIsFull() {
        val now = ZonedDateTime.now()
        val oneFull = QuotaReading(System.currentTimeMillis(), listOf(
            QuotaItem("Gemini weekly", 99.0, null, "gemini-shared"),
            QuotaItem("Claude and GPT weekly", 0.0, null, "claude-gpt-shared"),
        ))
        assertNull(quotaHeldLabel(oneFull, now))
        val bothFull = QuotaReading(System.currentTimeMillis(), listOf(
            QuotaItem("Gemini weekly", 99.0, null, "gemini-shared"),
            QuotaItem("Claude and GPT weekly", 95.0, null, "claude-gpt-shared"),
        ))
        assertNotNull(quotaHeldLabel(bothFull, now))
    }

    @Test fun theLinkRoundTripsThroughTheSavedServer() {
        val saved = server("s1", "One", same = "s2")
        assertEquals("s2", Server.fromJson(saved.toJson()).sameAccountsAs)
        val json = saved.toJson()
        json.remove("sameAccountsAs")
        assertNull("a server saved before the setting has no link", Server.fromJson(json).sameAccountsAs)
    }

    // ---- Sharing another server's accounts --------------------------------------------------

    @Test fun aLinkedServerShowsTheSameFigureForEveryPaneOfThatKind() {
        val s1 = server("s1", "One")
        val s2 = server("s2", "Two", same = "s1")
        val claude1 = pane("p1", "claude")
        val claude2 = pane("p2", "claude")
        val codex2 = pane("p3", "codex")
        val claude = reading(97.3)
        val codex = reading(96.0)
        state("servers", listOf(s1, s2))
        state("current", s1)
        // s1 is open, so its live readings are the ones the link reads.
        state("quotas", mapOf("claude" to claude, "codex" to codex))
        state("serverQuotas", mapOf(s1.id to mapOf("claude" to claude, "codex" to codex), s2.id to emptyMap()))

        assertEquals(claude, vm.quotaFor(s2.id, claude1, false))
        assertEquals(claude, vm.quotaFor(s2.id, claude2, false))
        assertEquals(codex, vm.quotaFor(s2.id, codex2, false))
    }

    @Test fun linkedPaneUsesTheReportingServersTokenHistory() {
        val source = server("source", "One")
        val other = server("other", "Two", same = source.id)
        val now = System.currentTimeMillis()
        val first = now - 20 * 60_000
        val second = now - 5 * 60_000
        state("servers", listOf(source, other))
        state("current", source)
        state("quotas", mapOf("claude" to reading(30.0, at = second)))
        vm.quotaPrevious[source.id] = mutableMapOf("claude" to reading(20.0, at = first))
        for ((at, count) in listOf(first to 100L, second to 300L, now to 400L)) {
            val row = com.billmongan.herdrdroid.herdr.AgentUseRow("2026-01-01", "opus", count, 0, 0, 0, 0.0, 1)
            val totals = com.billmongan.herdrdroid.herdr.AgentUse("claude", listOf(row), true)
            vm.agentUse.samples.record(source.id, "/repo", totals, at)
        }
        val shown = checkNotNull(vm.quotaFor(other.id, pane("p", "claude-tmp2"), false))
        assertTrue(shown.estimated)
        assertEquals(35.0, shown.items.single().usedPercent, 0.0)
    }

    @Test fun aNewerSessionRowCannotHideAPlanFromEitherLinkedServer() {
        val source = server("source", "One")
        val other = server("other", "Two", same = source.id)
        val agent = pane("p", "claude-tmp2")
        val now = System.currentTimeMillis()
        val plan = reading(97.0, at = now - 60_000)
        val session = QuotaReading(now, listOf(QuotaItem("Current session", 10.0, null)))
        state("servers", listOf(source, other))
        state("current", source)
        for ((live, saved) in listOf(plan to session, session to plan)) {
            state("quotas", mapOf("claude" to live))
            state("serverQuotas", mapOf(other.id to mapOf("claude" to saved)))
            val result = vm.quotaFor(other.id, agent, false)
            assertEquals(plan, result)
            assertTrue(quotaHeldLabel(result, java.time.ZonedDateTime.now()) != null)
        }
    }

    @Test fun temporaryClaudeCodeSessionsUseTheKnownAccountAndHold() {
        val server = server("s1", "One")
        val plan = reading(97.3)
        state("servers", listOf(server))
        state("current", server)
        state("quotas", mapOf("claude" to plan))
        for (name in listOf("claude", "Claude Code", "claude-code-tmp2", "claude_code_tmp4", "/usr/bin/claude")) {
            val resolved = vm.quotaFor(pane("p1", name))
            assertEquals(name, plan, resolved)
            assertTrue(name, quotaHeldLabel(resolved, java.time.ZonedDateTime.now()) != null)
        }
        assertNull(vm.quotaFor(pane("p1", "other-claude")))
    }

    @Test fun aServerWithNoLinkNeverBorrowsAnotherServersFigure() {
        val s1 = server("s1", "One")
        val s2 = server("s2", "Two")
        state("servers", listOf(s1, s2))
        state("current", s1)
        state("serverQuotas", mapOf(s1.id to mapOf("claude" to reading(97.3)), s2.id to emptyMap()))
        assertNull(vm.accountQuota(s2.id, pane("p1", "claude"), false, null))
        // 2.2.32: it is shown, but named after the server it was read on.
        assertEquals(s1.label, vm.quotaFor(s2.id, pane("p1", "claude"), false)?.from)
    }

    @Test fun theNewerReadingWinsInEitherDirection() {
        val s1 = server("s1", "One")
        val s2 = server("s2", "Two", same = "s1")
        state("servers", listOf(s1, s2, server("s0", "Zero")))
        // Neither linked server is open, so each is read from its stored copy.
        state("current", server("s0", "Zero"))
        val now = System.currentTimeMillis()
        val linked = reading(97.0, at = now - 10 * 60_000)
        val ownNewer = reading(42.0, at = now)
        state("serverQuotas", mapOf(s1.id to mapOf("claude" to linked), s2.id to mapOf("claude" to ownNewer)))
        assertEquals("the server's own newer reading stands", ownNewer, vm.quotaFor(s2.id, pane("p1", "claude"), false))
        // And the linked one wins when it is the newer.
        val linkedNewer = reading(99.0, at = now)
        val ownOlder = reading(42.0, at = now - 10 * 60_000)
        state("serverQuotas", mapOf(s1.id to mapOf("claude" to linkedNewer), s2.id to mapOf("claude" to ownOlder)))
        assertEquals(linkedNewer, vm.quotaFor(s2.id, pane("p1", "claude"), false))
    }

    @Test fun aLinkedReadingWhoseResetHasPassedIsDropped() {
        val s1 = server("s1", "One")
        val s2 = server("s2", "Two", same = "s1")
        state("servers", listOf(s1, s2, server("s0", "Zero")))
        state("current", server("s0", "Zero"))
        val gone = reading(97.0, reset = Instant.now().minusSeconds(60).toString(), at = System.currentTimeMillis() - 60_000)
        state("serverQuotas", mapOf(s1.id to mapOf("claude" to gone), s2.id to emptyMap()))
        val shown = vm.quotaFor(s2.id, pane("p1", "claude"), false)
        assertNull("a reset linked window is unknown again", shown)
        assertNull("and so no badge", quotaHeldLabel(shown, ZonedDateTime.now()))
    }

    @Test fun aLinkToAServerThatIsGoneCountsAsNone() {
        val s2 = server("s2", "Two", same = "s1")
        state("servers", listOf(s2))
        state("current", s2)
        state("serverQuotas", mapOf("s1" to mapOf("claude" to reading(97.3)), s2.id to emptyMap()))
        val shown = vm.quotaFor(s2.id, pane("p1", "claude"), false)
        assertNull(shown)
        assertNull("a removed server's figure is not borrowed", quotaHeldLabel(shown, ZonedDateTime.now()))
    }

    @Test fun aChainUsesOnlyTheLinkedServersOwnReadings() {
        val a = server("a", "A", same = "b")
        val b = server("b", "B", same = "c")
        val c = server("c", "C")
        state("servers", listOf(a, b, c))
        state("current", c)
        val cOwn = reading(97.0)
        state("quotas", mapOf("claude" to cOwn))
        state("serverQuotas", mapOf("a" to emptyMap<String, QuotaReading>(), "b" to emptyMap<String, QuotaReading>(), "c" to emptyMap<String, QuotaReading>()))
        // A reads B's own readings (nothing), never C's through B; B reads C's own.
        assertNull("a chain must not pass a figure on", vm.accountQuota("a", pane("p1", "claude"), false, null))
        assertEquals(cOwn, vm.quotaFor("b", pane("p2", "claude"), false))
    }

    @Test fun aLoopDoesNotPassAFigureBack() {
        val a = server("a", "A", same = "b")
        val b = server("b", "B", same = "a")
        state("servers", listOf(a, b, server("s0", "Zero")))
        state("current", server("s0", "Zero"))
        val aOwn = reading(97.0)
        state("serverQuotas", mapOf("a" to mapOf("claude" to aOwn), "b" to emptyMap()))
        // A reads B's own (nothing), so it keeps its own; B reads A's own, so the loop stops at one hop.
        assertEquals(aOwn, vm.quotaFor("a", pane("p1", "claude"), false))
        assertEquals(aOwn, vm.quotaFor("b", pane("p2", "claude"), false))
    }

    @Test fun aSelfLinkIsIgnored() {
        val s = server("s", "Self", same = "s")
        state("servers", listOf(s))
        state("current", s)
        state("serverQuotas", mapOf("s" to emptyMap<String, QuotaReading>()))
        assertNull(vm.quotaFor("s", pane("p1", "claude"), false))
    }

    @Test fun theLinkedServersLiveReadingIsUsedWhileItIsTheOpenOne() {
        val s1 = server("s1", "One")
        val s2 = server("s2", "Two", same = "s1")
        state("servers", listOf(s1, s2))
        state("current", s1)
        val live = reading(98.0)
        state("quotas", mapOf("claude" to live))
        state("serverQuotas", mapOf(s2.id to emptyMap<String, QuotaReading>()))
        assertEquals(live, vm.quotaFor(s2.id, pane("p1", "claude"), false))
    }

    @Test fun savedServerListRestoresOnlyValidAccountLinks() {
        val store = com.billmongan.herdrdroid.store.ServerStore(app)
        val source = server("a", "Source")
        val target = server("b", "Target", same = "a")
        store.save(source)
        store.save(target)
        val restored = com.billmongan.herdrdroid.store.ServerStore(app).all()
        assertEquals("a", restored.accountLink("b", restored.single { it.id == "b" }.sameAccountsAs))
        assertNull(restored.accountLink("b", "b"))
        store.delete("a")
        assertNull(store.all().accountLink("b", "a"))
    }

    @Test fun theUsageScreenUsesTheLinkedServersReading() {
        val s1 = server("s1", "One")
        val s2 = server("s2", "Two", same = "s1")
        state("servers", listOf(s1, s2))
        state("current", s2)
        val linked = reading(97.3)
        val own = reading(12.0)
        state("quotas", mapOf("codex" to own))
        state("serverQuotas", mapOf(s1.id to mapOf("claude" to linked)))
        vm.prefs.quotaHistory = """{"s1|claude":[{"at":1,"used":{"Weekly":80}}],"s2|claude":[{"at":2,"used":{"Weekly":7}}],"s2|codex":[{"at":3,"used":{"Weekly":12}}]}"""
        val times = vm.usageOverview().associate { (agent, _, history) -> agent to history.single().at }
        assertEquals(mapOf("claude" to 1L, "codex" to 3L), times)
        val overview = vm.usageOverview().associate { (agent, r, _) -> agent to r.plan?.usedPercent }
        assertEquals(97.3, overview.getValue("claude")!!, 0.0)
        assertEquals(12.0, overview.getValue("codex")!!, 0.0)
    }

    // ---- The agent list row on a server that is not the open one ----------------------------

    @Test fun theServerListShowsALinkedServersBadgeOnANonOpenServer() {
        val s1 = server("s1", "One")
        val s2 = server("s2", "Two", same = "s1")
        state("servers", listOf(s1, s2))
        state("current", s1)
        state("quotas", mapOf("claude" to reading(97.3)))
        state("serverPanes", mapOf(s2.id to listOf(pane("p1", "claude"))))
        state("serverQuotas", mapOf(s1.id to mapOf("claude" to reading(97.3)), s2.id to emptyMap()))
        rule.setContent { ServersScreen(vm) }
        rule.onNodeWithText("Held until", substring = true).assertIsDisplayed()
    }

    @Test fun theServerListShowsNoBorrowedBadgeWithoutALink() {
        val s1 = server("s1", "One")
        val s2 = server("s2", "Two")
        state("servers", listOf(s1, s2))
        state("current", s1)
        state("serverPanes", mapOf(s2.id to listOf(pane("p1", "claude"))))
        state("serverQuotas", mapOf(s1.id to mapOf("claude" to reading(97.3)), s2.id to emptyMap()))
        rule.setContent { ServersScreen(vm) }
        rule.onNodeWithText("Held", substring = true).assertDoesNotExist()
    }
}
