package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneQuotaReading
import com.billmongan.herdrdroid.herdr.paneSnapshot
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.store.Server
import java.time.Instant
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2.17 (the user, 2026-12-10): a pane at or over its quota hold shows a "Held until <reset>" badge in
 * the session drawer and beside its agent in the server list. Both read the same usage reading the
 * app already parses, so a pane below the hold shows no badge. The exact text is pinned in
 * QuotaHeld2217Test with an injected clock. Verified 2/7 failing on pre-fix commit 64394fc47 before ab24bd48a.
 */
@RunWith(AndroidJUnit4::class)
class QuotaHeldBadge2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @After fun tearDown() {
        vm.clearForTest()
    }

    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "hd2217-held", name = "Usage", host = "127.0.0.1", port = 1, user = "fix", herdrPath = "/fixture/herdr")
    private val claude = Pane("w1:p1", "w1:t1", "w1", "claude", Status.IDLE, "Claude", "/fixture", scrollOffset = 0, terminalId = "t1")

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        val f = vm.javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (f.get(vm) as MutableState<Any?>).value = value
    }

    private val nextReset = Instant.now().plusSeconds(3 * 86_400).toString()

    private fun quotas(percent: Double, reset: String?) =
        mapOf("claude" to QuotaReading(at = System.currentTimeMillis(), items = listOf(QuotaItem("Current week", percent, reset))))

    @Test fun defaultInventoryRequestsTheProjectionAndRejectsAmbiguousTabs() {
        val transport = object : Herdr.Commands {
            override val connection = Any()
            var projection = "{}"
            var extra = ""
            override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = error("unexpected command")
            override suspend fun bulk(command: String): com.billmongan.herdrdroid.ssh.ExecResult {
                check("'pane' 'list'" in command && "'tab' 'list'" in command)
                check("@@herdrdroid-holds@@" in command && "pane-cooldown.json" in command)
                return com.billmongan.herdrdroid.ssh.ExecResult(0, """{"result":{"panes":[{"pane_id":"p1","tab_id":"a","agent":"gemini"},{"pane_id":"p2","tab_id":"b","label":"custom","agent":"gemini"},{"pane_id":"p3","tab_id":"c","agent":"custom"}$extra]}}
@@herdrdroid-tabs@@ 0
{"result":{"tabs":[{"tab_id":"a","label":"agy"},{"tab_id":"b","label":"agy-tmp1"},{"tab_id":"c","label":"custom"}]}}
@@herdrdroid-holds@@
$projection""", "")
            }
        }
        val ssh = HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "herdr", Backend.TUI, null, transport)
        fun read() = kotlinx.coroutines.runBlocking { client.paneSnapshot().panes.filter { it.quotaHold != null }.map { it.id } }
        transport.projection = """{"agy":${Instant.parse(nextReset).epochSecond},"custom":null}"""
        org.junit.Assert.assertEquals(listOf("p1", "p3"), read())
        transport.extra = """,{"pane_id":"p4","tab_id":"a","agent":"gemini"}"""
        org.junit.Assert.assertEquals(listOf("p3"), read())
        transport.projection = "{}"
        org.junit.Assert.assertTrue(read().isEmpty())
    }

    @get:Rule val home = org.junit.rules.TemporaryFolder()

    @Test fun inventoryProjectsOnlyActiveLimitsAndReplacesTheSnapshot() {
        org.junit.Assume.assumeTrue(runCatching { ProcessBuilder("python3", "--version").start().waitFor() == 0 }.getOrDefault(false))
        val root = home.root
        val stub = home.newFile("fixture-herdr").apply {
            writeText("""#!/bin/sh
case "${'$'}1 ${'$'}2" in
  "pane list") echo '{"result":{"panes":[{"pane_id":"p1","tab_id":"a","agent":"gemini"},{"pane_id":"p2","tab_id":"b","agent":"gemini"},{"pane_id":"p3","tab_id":"c","agent":"custom"}]}}';;
  "tab list") echo '{"result":{"tabs":[{"tab_id":"a","label":"agy"},{"tab_id":"b","label":"agy-tmp1"},{"tab_id":"c","label":"custom"}]}}';;
  *) exit 1;;
esac
""")
            check(setExecutable(true))
        }
        val until = Instant.parse(nextReset).epochSecond
        val file = home.newFolder("agents", "tasks").resolve("pane-cooldown.json")
        file.writeText("""{
            "limit/agy":{"tab":"agy","sticky":true,"until":$until,"reason":"fixture-only"},
            "limit/custom":{"tab":"custom","sticky":true,"until":null},
            "limit/agy-tmp1":{"tab":"agy-tmp1","sticky":true,"until":1},
            "limit/mismatch":{"tab":"agy-tmp1","sticky":true,"until":$until},
            "other":{"tab":"other","sticky":true,"until":$until}
        }""")
        val transport = object : Herdr.Commands {
            override val connection = Any()
            override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = error("unexpected command")
            override suspend fun bulk(command: String): com.billmongan.herdrdroid.ssh.ExecResult {
                check("'pane' 'list'" in command && "'tab' 'list'" in command)
                val proc = ProcessBuilder("sh", "-c", command).apply { environment()["HOME"] = root.path }.start()
                val out = proc.inputStream.bufferedReader().readText()
                check("fixture-only" !in out && "mismatch" !in out && "other" !in out)
                return com.billmongan.herdrdroid.ssh.ExecResult(proc.waitFor(), out, "")
            }
        }
        val ssh = HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, stub.path, Backend.TUI, null, transport)
        fun read() = kotlinx.coroutines.runBlocking { client.paneSnapshot().panes }
        val first = read()
        org.junit.Assert.assertEquals(listOf("agy", "agy-tmp1", "custom"), first.map { it.tabLabel })
        file.writeText("{}")
        val second = read()
        org.junit.Assert.assertEquals(Instant.ofEpochSecond(until), first[0].quotaHold?.until)
        org.junit.Assert.assertTrue(second.all { it.quotaHold == null })
        org.junit.Assert.assertEquals(first[1], second[1])
        org.junit.Assert.assertNotNull(first[2].quotaHold)
    }

    private val groups = QuotaReading(System.currentTimeMillis(), listOf(
        QuotaItem("Gemini weekly", 99.0, null, "gemini-shared"),
        QuotaItem("Claude and GPT weekly", 0.0, null, "claude-gpt-shared"),
    ))

    private fun agent(holds: String): Pane {
        val ssh = HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null })
        return Herdr(ssh, "herdr", Backend.TUI, null).parseTuiPaneList("""{"result":{"panes":[{"pane_id":"w1:p1","tab_id":"w1:t1","agent":"antigravity","agent_status":"idle"}]}}
@@herdrdroid-tabs@@ 0
{"result":{"tabs":[{"tab_id":"w1:t1","label":"agy"}]}}
@@herdrdroid-holds@@
$holds""").panes.single()
    }

    @Test fun explicitHoldExpiresWithoutChangingTheGroupRule() {
        val observed = Instant.ofEpochSecond(1798298200)
        val now = observed.atZone(java.time.ZoneOffset.UTC)
        val holds = com.billmongan.herdrdroid.herdr.paneHolds(
            """{"agy":1798298280,"custom":null,"old":1798298200,"wrong":"unknown","millis":1798298280000}""", observed,
        )!!
        org.junit.Assert.assertEquals(setOf("agy", "custom"), holds.keys)
        fun label(seconds: Long, tab: String) = com.billmongan.herdrdroid.herdr.quotaHeldLabel(groups, now.plusSeconds(seconds), holds[tab])
        org.junit.Assert.assertEquals("Held until " + com.billmongan.herdrdroid.herdr.shortReset(Instant.ofEpochSecond(1798298280).toString(), now), label(0, "agy"))
        org.junit.Assert.assertNull(label(80, "agy"))
        org.junit.Assert.assertEquals("Held", label(80, "custom"))
        // 2.2.32: a hold not read again for two minutes stays, with its age.
        org.junit.Assert.assertEquals("Held · 2m ago", label(120, "custom"))
        org.junit.Assert.assertNull(label(0, "agy-tmp1"))
    }

    @Test fun equalPaneIdsOnOtherServersDoNotShareHolds() {
        val held = agent("""{"agy":null}""")
        val other = agent("{}")
        org.junit.Assert.assertEquals(held.id, other.id)
        org.junit.Assert.assertNotNull(held.quotaHold)
        org.junit.Assert.assertNull(other.quotaHold)
        org.junit.Assert.assertNull(agent("""{"agy-tmp1":null}""").quotaHold)
        org.junit.Assert.assertNull(agent("""{"agy":null} trailing""").quotaHold)
    }

    @Test fun agentCardShowsExplicitHoldDespiteSpareGroupAndClearsOnRemoval() {
        val pane = androidx.compose.runtime.mutableStateOf(agent("""{"agy":${Instant.parse(nextReset).epochSecond}}"""))
        rule.setContent { PaneCard(pane.value, "", "Claude", groups, false) {} }
        rule.onNodeWithText("Held until", substring = true).assertIsDisplayed()
        rule.runOnIdle { pane.value = agent("{}") }
        rule.onNodeWithText("Held", substring = true).assertDoesNotExist()
    }

    @Test fun oneClaudeHoldCoversItsOtherTabsButNotOtherAgentsOrProbes() {
        val ssh = HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "herdr", Backend.TUI, null)
        fun held(tab: String) = client.parseTuiPaneList("""{"result":{"panes":[
            {"pane_id":"1","tab_id":"a","agent":"claude"},
            {"pane_id":"2","tab_id":"b","agent":"claude-code"},
            {"pane_id":"3","tab_id":"c","agent":"codex"},
            {"pane_id":"4","tab_id":"d","agent":"claude"}]}}
@@herdrdroid-tabs@@ 0
{"result":{"tabs":[{"tab_id":"a","label":"claude"},{"tab_id":"b","label":"claude-tmp2"},
{"tab_id":"c","label":"codex"},{"tab_id":"d","label":"probe-claude"}]}}
@@herdrdroid-holds@@
{"$tab":null}""").panes.filter { it.quotaHold != null }.map { it.id }
        org.junit.Assert.assertEquals(listOf("1", "2"), held("claude"))
        org.junit.Assert.assertEquals(listOf("1", "2"), held("claude-tmp2"))
        org.junit.Assert.assertTrue(held("probe-claude").isEmpty())
    }

    @Test fun aFullSelectedGroupHoldsOnlyItsOwnPanes() {
        val model = androidx.compose.runtime.mutableStateOf("Gemini")
        rule.setContent { QuotaHeldBadge(groups, model.value) }
        rule.onNodeWithText("Held").assertIsDisplayed()
        rule.runOnIdle { model.value = "Claude" }
        rule.onNodeWithText("Held").assertDoesNotExist()
    }

    @Test fun oldLowReadingDoesNotClaimThatAHoldIsClear() {
        val old = Instant.now().minusSeconds(3 * 3600)
        val reading = quotas(42.0, null).getValue("claude").copy(at = old.toEpochMilli())
        rule.setContent { AgentQuota(PaneQuotaReading(42.0, old), reading, null, null) }
        rule.onNodeWithText("Quota 42% · 3h ago").assertIsDisplayed()
        rule.onNodeWithText("Was 42% used").assertIsDisplayed()
        rule.onNodeWithText("Below limit").assertDoesNotExist()
    }

    @Test fun aFreeRouteNeedsNoPlanFigureButCanStillBeHeld() {
        val agent = claude.copy(agent = "pi-tmp2", quotaReading = PaneQuotaReading(55.0, Instant.now()))
        val held = androidx.compose.runtime.mutableStateOf<com.billmongan.herdrdroid.herdr.PaneQuotaHold?>(null)
        rule.setContent { PaneCard(agent.copy(quotaHold = held.value), "", null, null, false, paneQuota = com.billmongan.herdrdroid.herdr.shownPaneQuota(null, agent)) {} }
        rule.onNodeWithText("No plan quota").assertDoesNotExist()
        rule.onNodeWithText("Quota 55%", substring = true).assertDoesNotExist()
        rule.runOnIdle { held.value = com.billmongan.herdrdroid.herdr.PaneQuotaHold(null, Instant.now()) }
        rule.onNodeWithText("Held").assertIsDisplayed()
    }

    @Test fun missingQuotaDoesNotImplyAFreeAgent() {
        rule.setContent { PaneCard(claude, "", null, null, false) {} }
        rule.onNodeWithText("Quota unknown · Hold unknown").assertIsDisplayed()
    }

    @Test fun drawerShowsAnUndatedHoldWithoutAUsageReading() {
        state("current", server)
        state("link", com.billmongan.herdrdroid.Link.CONNECTED)
        state("panes", listOf(agent("""{"agy":null}""")))
        rule.setContent { SessionDrawer(vm) }
        rule.onNodeWithText("Held").assertIsDisplayed()
    }

    @Test fun serverListShowsTheExplicitResetEvenWithRoomInAnotherGroup() {
        state("servers", listOf(server))
        state("serverPanes", mapOf(server.id to listOf(agent("""{"agy":${Instant.parse(nextReset).epochSecond}}"""))))
        state("serverQuotas", mapOf(server.id to mapOf("agy" to groups)))
        rule.setContent { ServersScreen(vm) }
        rule.onNodeWithText("Held until", substring = true).assertIsDisplayed()
    }

    @Test fun drawerShowsTheHeldBadgeWithItsReset() {
        state("current", server)
        state("panes", listOf(claude))
        state("quotas", quotas(97.3, nextReset))
        rule.setContent { SessionDrawer(vm) }
        rule.onNodeWithText("Held until", substring = true).assertIsDisplayed()
    }

    @Test fun drawerShowsNoBadgeBelowTheHold() {
        state("current", server)
        state("panes", listOf(claude))
        state("quotas", quotas(42.0, nextReset))
        rule.setContent { SessionDrawer(vm) }
        rule.onNodeWithText("Held", substring = true).assertDoesNotExist()
    }

    @Test fun serverListShowsTheHeldBadgeBesideTheAgent() {
        state("servers", listOf(server))
        state("serverPanes", mapOf(server.id to listOf(claude)))
        state("serverQuotas", mapOf(server.id to quotas(97.3, nextReset)))
        rule.setContent { ServersScreen(vm) }
        rule.onNodeWithText("Held until", substring = true).assertIsDisplayed()
    }

    @Test fun serverListShowsNoBadgeBelowTheHold() {
        state("servers", listOf(server))
        state("serverPanes", mapOf(server.id to listOf(claude)))
        state("serverQuotas", mapOf(server.id to quotas(42.0, null)))
        rule.setContent { ServersScreen(vm) }
        rule.onNodeWithText("Held", substring = true).assertDoesNotExist()
    }

    @Test fun usageShowsTheHeldAntigravityTabEvenWithRoomInAnotherGroup() {
        state("current", server)
        state("link", com.billmongan.herdrdroid.Link.CONNECTED)
        state("panes", listOf(agent("""{"agy":null}""")))
        state("quotas", mapOf("agy" to groups))
        rule.setContent { UsageScreen(vm) }
        rule.onNodeWithText("Held").assertIsDisplayed()
    }

    @Test fun usageIncludesAnExplicitClaudeHoldBelowTheThreshold() {
        state("current", server)
        state("link", com.billmongan.herdrdroid.Link.CONNECTED)
        state("panes", listOf(claude.copy(quotaHold = com.billmongan.herdrdroid.herdr.PaneQuotaHold(null, Instant.now()))))
        state("quotas", quotas(42.0, null))
        rule.setContent { UsageScreen(vm) }
        rule.onNodeWithText("Held").assertIsDisplayed()
    }

    @Test fun usageScreenShowsTheHeldBadgeForAHeldAgent() {
        state("current", server)
        state("quotas", quotas(97.3, nextReset))
        rule.setContent { UsageScreen(vm) }
        rule.onNodeWithText("Held until", substring = true).assertIsDisplayed()
    }

    @Test fun usageScreenShowsNoBadgeBelowTheHold() {
        state("current", server)
        state("quotas", quotas(42.0, null))
        rule.setContent { UsageScreen(vm) }
        rule.onNodeWithText("Held", substring = true).assertDoesNotExist()
    }

    @Test fun drawerBadgeAndQuotaTextReadTheSameReading() {
        state("current", server)
        state("panes", listOf(claude.copy(quotaReading = PaneQuotaReading(12.0, Instant.now()))))
        state("quotas", quotas(97.3, nextReset))
        rule.setContent { SessionDrawer(vm) }
        rule.onNodeWithText("Quota week 97", substring = true).assertIsDisplayed()
        rule.onNodeWithText("12%", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Held until", substring = true).assertIsDisplayed()
    }

    @Test fun theDrawerKeepsTheReadingsOwnDecimal() {
        // The drawer reads the same reading as the server list, so it must not round a 97.3 window
        // down to 97: the pane's own reading is shown to one decimal and the two surfaces must agree.
        state("current", server)
        state("panes", listOf(claude))
        state("quotas", quotas(97.3, nextReset))
        rule.setContent { SessionDrawer(vm) }
        rule.onNodeWithText("Quota week 97.3", substring = true).assertIsDisplayed()
    }

    @Test fun paceUsesSecondaryTextInBothDirections() {
        rule.setContent {
            androidx.compose.foundation.layout.Column {
                for (used in listOf(90.0, 10.0)) {
                    val reading = quotas(used, nextReset).getValue("claude")
                    AgentQuota(PaneQuotaReading(used, Instant.ofEpochMilli(reading.at)), reading, null, null, "claude", withServer = false)
                }
            }
        }
        for (label in listOf("Ahead of pace (week)", "Behind pace (week)")) {
            rule.onNodeWithContentDescription(label, substring = true).assertIsDisplayed()
            rule.onNodeWithText(label).assertDoesNotExist()
        }
    }

    @Test fun compactHoldUsesTheLocalDayEvenAcrossMidnight() {
        val now = java.time.ZonedDateTime.parse("2026-12-31T08:00:00-05:00")
        fun label(end: String): String? {
            val hold = com.billmongan.herdrdroid.herdr.PaneQuotaHold(Instant.parse(end), now.toInstant())
            return com.billmongan.herdrdroid.herdr.quotaHeldLabel(null, now, hold, compact = true)
        }
        org.junit.Assert.assertEquals("Held until 11 AM", label("2026-12-31T16:00:00Z"))
        org.junit.Assert.assertEquals("Held until 3:05 PM", label("2026-12-31T20:05:00Z"))
        org.junit.Assert.assertEquals("Held until Fri 01/01 12:05 AM", label("2027-01-01T05:05:00Z"))
    }

    @Test fun holdPrecisionAndClockPreference() {
        val now = java.time.ZonedDateTime.parse("2026-12-31T08:00:00-05:00")
        fun reset(raw: String, clock24: Boolean = false) = com.billmongan.herdrdroid.herdr.holdReset(raw, now, clock24)
        org.junit.Assert.assertEquals("Tue 12/29", reset("2026-12-29"))
        org.junit.Assert.assertEquals("Fri 01/01", reset("2027-01-01"))
        org.junit.Assert.assertEquals("Fri 01/01 3 PM", reset("2027-01-01T20:00:00Z"))
        org.junit.Assert.assertEquals("Fri 01/01 15:05", reset("2027-01-01T20:05:00Z", true))
        org.junit.Assert.assertEquals("15:00", reset("2026-12-31T20:00:00Z", true))
        org.junit.Assert.assertEquals("Held", com.billmongan.herdrdroid.herdr.quotaHeldLabel(
            quotas(99.0, "unknown").getValue("claude"), now, compact = true))
        val app = vm.getApplication<Application>()
        org.junit.Assert.assertEquals("Tue 29/12 15:05", com.billmongan.herdrdroid.herdr.holdReset(
            "2026-12-29T20:05:00Z", now, true, dayFirst = true))
        org.junit.Assert.assertFalse(vm.prefs.dayFirst)
        org.junit.Assert.assertFalse(vm.prefs.quotaClock24)
        try {
            vm.prefs.dayFirst = true
            org.junit.Assert.assertTrue(com.billmongan.herdrdroid.store.AppPrefs(app).dayFirst)
            vm.prefs.quotaClock24 = true
            org.junit.Assert.assertTrue(com.billmongan.herdrdroid.store.AppPrefs(app).quotaClock24)
        } finally {
            vm.prefs.dayFirst = false
            vm.prefs.quotaClock24 = false
        }
    }

    @Test fun claudeAgentRowPrioritizesAHoldAndStillAnnouncesPace() {
        val reading = quotas(99.0, nextReset).getValue("claude")
        rule.setContent {
            androidx.compose.foundation.layout.Column {
                AgentQuota(PaneQuotaReading(99.0, Instant.ofEpochMilli(reading.at)), reading, null, null, "claude", withServer = false)
            }
        }
        rule.onNodeWithContentDescription("Ahead of pace (week)", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Held until", substring = true).assertIsDisplayed()
    }
}
