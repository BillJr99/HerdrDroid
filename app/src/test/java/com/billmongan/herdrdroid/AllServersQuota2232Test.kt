package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.CrossServerNotice
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneQuotaHold
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaProfiles
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.quotaHeldLabel
import com.billmongan.herdrdroid.herdr.shownPaneQuota
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.PaneTitleLines
import com.billmongan.herdrdroid.ui.SessionDrawer
import com.billmongan.herdrdroid.ui.paneQuotaLabel
import com.billmongan.herdrdroid.ui.quotaStatus
import java.time.Instant
import java.time.ZonedDateTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** 2.2.32 (asked for: "make sure all agent panes show the quota and hold regardless of server"). */
@RunWith(AndroidJUnit4::class)
class AllServersQuota2232Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val alpha = Server(id = "alpha", name = "Alpha", host = "127.0.0.1", port = 1, user = "fix", herdrPath = "herdr")
    private val beta = alpha.copy(id = "beta", name = "Beta")
    private val now = System.currentTimeMillis()

    @After fun tearDown() = vm.clearForTest()

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) =
        run { (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value }

    private fun pane(agent: String, id: String = "p1") = Pane(id, "t$id", "w1", agent, Status.IDLE, agent, "/fixture", tabLabel = agent, scrollOffset = 0, terminalId = "term$id")
    private fun reading(percent: Double) = QuotaReading(now, listOf(QuotaItem("Claude weekly", percent, null)))
    private fun label(serverId: String, p: Pane) =
        shownPaneQuota(vm.quotaFor(serverId, p, serverId == "alpha"), p)?.let { paneQuotaLabel(it, Instant.now()) }

    /** Alpha is open and has a reading; Beta has [betas]. */
    private fun servers(alphas: Double = 97.0, betas: Map<String, QuotaReading> = emptyMap(), link: String? = null) {
        state("servers", listOf(alpha, beta.copy(sameAccountsAs = link)))
        state("current", alpha); state("link", Link.CONNECTED); state("showQuotas", true)
        state("quotas", mapOf("claude" to reading(alphas)))
        state("serverQuotas", mapOf("beta" to betas))
    }

    @Test fun aServerWithNoReadingShowsAnothersWithItsName() {
        servers()
        assertEquals("Quota week 97%", label("alpha", pane("claude")))
        for (agent in listOf("claude", "claude-tmp4", "claude2", "claude-3")) assertEquals(agent, "Quota week 97% from Alpha", label("beta", pane(agent)))
    }

    @Test fun staleLocalPaceUsesAFreshNamedPeerAcrossProfilesAndRecovers() {
        servers()
        val fresh = QuotaReading(now, listOf(QuotaItem("Weekly", 97.0, Instant.ofEpochMilli(now + 86400000L).toString(), durationSeconds = 604800L)))
        val old = reading(40.0).copy(at = now - 3 * 3600000L)
        for ((key, agent) in listOf("claude" to "claude-tmp4", "codex" to "codex")) {
            state("quotas", mapOf(key to old))
            state("serverQuotas", mapOf("beta" to mapOf(key to fresh)))
            val borrowed = requireNotNull(vm.panePaceFor("alpha", pane(agent), true))
            assertEquals("Beta", borrowed.from)
            assertFalse(borrowed.own)
            assertEquals(old, vm.quotaFor(pane(agent)))
            assertNull(quotaHeldLabel(borrowed, ZonedDateTime.now()))
            state("quotas", mapOf(key to fresh))
            assertNull(vm.panePaceFor("alpha", pane(agent), true)?.from)
        }
    }

    @Test fun theDrawerNamesTheSourceWhenLocalPaceHasExpired() {
        val fresh = QuotaReading(now, listOf(QuotaItem("Weekly", 20.0, Instant.ofEpochMilli(now + 86400000L).toString(), durationSeconds = 604800L)))
        servers(betas = mapOf("claude" to fresh))
        state("quotas", mapOf("claude" to fresh.copy(at = now - 3 * 3600000L)))
        state("panes", listOf(pane("claude")))
        rule.setContent { SessionDrawer(vm) }
        rule.onNodeWithText("from Beta").assertExists()
        rule.onNodeWithText("Behind pace").assertExists()
        rule.onNodeWithText("Pace unavailable").assertDoesNotExist()
    }

    @Test fun onlyAFreshPeerWithAnActiveWindowReplacesStaleLocalHistory() {
        servers()
        val old = reading(45.0).copy(at = now - 3 * 3600000L)
        state("quotas", mapOf("claude" to old))
        val weekly = QuotaItem("Weekly", 20.0, Instant.ofEpochMilli(now + 86400000L).toString(), durationSeconds = 604800L)
        val live = QuotaReading(now, listOf(weekly))
        for (peer in listOf(live.copy(at = old.at), live.copy(offline = true), reading(30.0),
                live.copy(items = listOf(weekly.copy(resets = Instant.ofEpochMilli(now - 60000L).toString()))))) {
            state("serverQuotas", mapOf("beta" to mapOf("claude" to peer)))
            assertEquals(old, vm.panePaceFor("alpha", pane("claude"), true))
        }
        state("servers", listOf(alpha, beta, beta.copy(id = "gamma", name = "Gamma")))
        state("serverQuotas", mapOf("beta" to mapOf("claude" to reading(25.0)),
            "gamma" to mapOf("claude" to live.copy(at = now - 60000L))))
        assertEquals("Gamma", vm.panePaceFor("alpha", pane("claude"), true)?.from)
    }

    @Test fun anothersLimitIsNotThisPanesHold() {
        servers()
        val r = vm.quotaFor("beta", pane("claude"), false)
        assertEquals("At limit on Alpha · Hold unknown", quotaStatus(shownPaneQuota(r, pane("claude")), r, null, agent = "claude"))
        assertNull(quotaHeldLabel(r, ZonedDateTime.now()))
        assertFalse(CrossServerNotice.quotaSkips(r, 95))
    }

    @Test fun aServersOwnReadingAndASharedAccountShowPlainNumbers() {
        servers(betas = mapOf("claude" to reading(12.0)))
        assertEquals("Quota week 12%", label("beta", pane("claude")))
        servers(link = "alpha")
        assertEquals("Quota week 97%", label("beta", pane("claude")))
    }

    @Test fun aHoldOnOneServerDoesNotReachTheSameAgentOnAnother() {
        servers(alphas = 40.0)
        state("panes", listOf(pane("claude").copy(quotaHold = PaneQuotaHold(null, Instant.now()))))
        state("serverPanes", mapOf("beta" to listOf(pane("claude2"))))
        val rows = vm.sessions().associate { it.server.id to vm.holdFor(it.server.id, it.pane)?.active(Instant.now()) }
        assertEquals(true, rows["alpha"])
        assertFalse(rows["beta"] == true)
        rule.setContent { SessionDrawer(vm) }
        // The held pane keeps its compact label. The other pane has a pace row with the source.
        assertEquals(1, rule.onAllNodesWithText("Quota week 40%").fetchSemanticsNodes().size)
        rule.onNodeWithText("40%").assertExists()
        rule.onNodeWithContentDescription("from Alpha", substring = true).assertExists()
        rule.onNodeWithText("Held").assertExists()
    }

    @Test fun aServerThatListsNoHoldSaysSo() {
        servers(alphas = 40.0)
        val client = Herdr(HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null)
        fun listed(holds: String) = client.parseTuiPaneList("""{"result":{"panes":[{"pane_id":"p1","tab_id":"a","agent":"claude"}]}}
@@herdrdroid-tabs@@ 0
{"result":{"tabs":[{"tab_id":"a","label":"claude2"}]}}
@@herdrdroid-holds@@
$holds""").panes
        state("serverPanes", mapOf("beta" to listed("")))
        rule.setContent { SessionDrawer(vm) }
        rule.onNodeWithText("Hold unknown").assertExists()
        rule.runOnIdle { state("serverPanes", mapOf("beta" to listed("{}"))) }
        rule.onNodeWithText("No hold").assertExists()
        rule.runOnIdle { state("serverPanes", mapOf("beta" to listed("""{"claude2":null}"""))) }
        rule.onNodeWithText("Held").assertExists()
    }

    @Test fun agentsWithoutAQuotaSayThatInsteadOfUnknown() {
        servers()
        for (agent in listOf("pi", "omp-tmp1", "opencode-2", "freehand", "pi2"))
            assertEquals(agent, "No plan quota", quotaStatus(null, vm.quotaFor("beta", pane(agent), false), null, agent = agent))
        for (agent in listOf("hermes", "junie"))
            assertEquals(agent, "No quota to read · Hold unknown", quotaStatus(null, null, null, agent = agent))
        assertEquals("Quota unknown · Hold unknown", quotaStatus(null, null, null, agent = "codex"))
        assertNull("another tool is not a numbered claude", QuotaProfiles.key("other-claude2"))
    }

    // Native graphics: the default test renderer gives every letter one pixel, so nothing is ever too wide.
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun aNarrowTitleKeepsThePercentAndWhereItIsFrom() {
        servers()
        val p = pane("claude")
        val figure = shownPaneQuota(vm.quotaFor("beta", p, false), p)
        rule.setContent { PaneTitleLines(name = "claude", server = "Beta", model = null, quota = figure, modifier = androidx.compose.ui.Modifier.width(170.dp)) }
        rule.onNodeWithText("97% from Alpha").assertExists()
    }

    /** The left menu drops the server name to save room; the figure and its percent sign still fit on a narrow phone at 1.5x. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @org.robolectric.annotation.Config(qualifiers = "w240dp-h1400dp")
    @Test fun aNarrowDrawerKeepsTheWholeFigure() {
        servers()
        state("panes", listOf(pane("claude")))
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                SessionDrawer(vm)
            }
        }
        val quota = rule.onNodeWithText("Quota week 97%").fetchSemanticsNode().boundsInRoot
        val list = rule.onNodeWithTag("session-drawer-list").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue("quota $quota runs outside the drawer $list", quota.left >= list.left - 1f && quota.right <= list.right + 1f)
    }
}
