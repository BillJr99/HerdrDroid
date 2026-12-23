package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.*

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.*
import com.billmongan.herdrdroid.ssh.*
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.CrossServerNoticeSettings
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.1.4 (the user: "Herdrdroid should tell the panes about the instructions and other panes and
 * servers when the cross server feature is enabled"). The phone has laptop open, with Claude in p1,
 * and watches server1, with Hermes and a reviewer. Every notice goes through the guarded send paths.
 */
@RunWith(AndroidJUnit4::class)
class CrossServerNoticeDeliveryTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var vm: AppViewModel
    private val laptop = Endpoint("laptop", listOf(Row("p1", "w1:t1", "claude", "claude", "s-claude")))
    private val server1 = Endpoint("server1", listOf(
        Row("w2:p9", "w2:t6", "hermes", "claude", "s-hermes"),
        Row("w2:p5", "w2:t2", "reviewer", "claude", "s-review"),
    ))
    private lateinit var fleet: Fleet
    private var now = 10_000_000_000L

    // This class renders Compose, so it lives in ui with the suite's other Compose classes. In the
    // root package it ran before GrokRcReviewFixesTest, OpenCodeAlert212Test and the other view
    // model tests there; Compose started that early left every later Compose test unable to go
    // idle (AppNotIdleException from PanePrefetchTest on). The view model is made inside the rule,
    // on the UI thread, as ComposeUiTest makes its own.
    // The loop's wait never sleeps for real here.
    @Before fun open() {
        rule.runOnUiThread {
            vm = AppViewModel(app)
            fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {})
            vm.noticeLoopAllowed = false
            vm.noticeTicker = { awaitCancellation() }
            vm.noticeClock = { now }
            vm.onForeground()
            field(vm, "herdr").set(vm, laptop.client)
            state(vm, "servers", listOf(laptop.server, server1.server))
            state(vm, "current", laptop.server)
            state(vm, "panes", laptop.panes())
            vm.screen = Screen.Tabs
            watch()
            field(fleet, "clients").set(fleet, mutableMapOf(server1.server.id to (server1.ssh to server1.client)))
            field(vm, "fleet").set(vm, fleet)
        }
    }

    private fun watch() = state(fleet, "states", mapOf(server1.server.id to FleetState(server1.server, server1.panes(), null, 0)))

    @After fun close() {
        rule.runOnUiThread { vm.clearForTest() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun tick() = runBlocking { vm.noticeTick() }

    @Test fun enablingTellsEveryAgentOnceWithTheAgentsOnOtherServers() {
        vm.changeAgentMessaging(true)
        tick()
        assertEquals(1, laptop.writes.size)
        assertTrue(laptop.writes[0], laptop.writes[0].contains("Agents on other servers: Claude · hermes on server1, Claude · reviewer on server1."))
        assertEquals(server1.writes.toString(), 2, server1.writes.size)
        server1.writes.forEach {
            assertTrue(it, it.contains("Agents on other servers: Claude on laptop."))
            assertFalse(it, it.contains("hermes on server1"))
            assertFalse(it, it.contains("127.0.0.1") || it.contains(":${laptop.server.port}") || it.contains(":${server1.server.port}"))
        }
        tick()
        assertEquals(1, laptop.writes.size)
        assertEquals(2, server1.writes.size)
    }

    // 2.2.15 (the user: the notice reopened Grok's limit dialog): an agent out of usage, or with a question open, is told nothing.
    @Test fun agentsOutOfUsageOrWithAQuestionOpenAreSkippedOnBothServersAndSaidSo() {
        server1.rows += Row("w2:p6", "w2:t5", "fresh", "claude", "s-fresh")
        laptop.screen["p1"] = "  some output\n  Weekly limit left: 0% \u00b7 Grok 4.7 (high) \u00b7 auto-review\n\u276f "
        server1.screen["w2:p9"] = "  \u26a0 Usage exhausted\n\u276f "
        server1.status["w2:p5"] = "blocked"
        server1.screen["w2:p5"] = "Do you want to proceed?\n\u276f 1. Yes\n  2. No\n"
        state(vm, "panes", laptop.panes())
        watch()

        vm.changeAgentMessaging(true)
        tick()
        assertTrue("limited laptop pane got nothing: ${laptop.writes}", laptop.writes.isEmpty())
        assertEquals("only the free, idle pane was told: ${server1.writes}", 1, server1.writes.size)
        assertTrue(server1.writes.single(), "'w2:p6'" in server1.writes.single())
        val laptopSum = checkNotNull(vm.noticeSummary["laptop"])
        assertEquals(0, laptopSum.sent); assertEquals(1, laptopSum.limited.size)
        val sum = checkNotNull(vm.noticeSummary["server1"])
        assertEquals(1, sum.sent)
        assertEquals("one out of usage", 1, sum.limited.size)
        assertEquals("one waiting on a question", 1, sum.waiting.size)

        // The per-send toggle includes the limited panes; the question is still never interrupted.
        vm.noticeIncludeLimited = true
        vm.tellAgentsNow()
        tick()
        assertTrue("the limited laptop pane is told once included: ${laptop.writes}", laptop.writes.size == 1)
        assertTrue(server1.writes.any { "'w2:p9'" in it })
        assertTrue(server1.writes.none { "'w2:p5'" in it })
        assertFalse("the toggle clears after the pass it was set for", vm.noticeIncludeLimited)
    }

    // delta2 N2: an unreadable remote screen fails closed and is said so; once it reads, the pane is told and the name clears.
    @Test fun aRemoteScreenThatCannotBeReadIsSkippedAndSaidSoThenToldOnceReadable() {
        server1.unreadable += "w2:p1"
        server1.rows.forEach { server1.unreadable += it.id }
        watch()
        vm.changeAgentMessaging(true)
        tick()
        assertTrue("nothing written to an unreadable screen: ${server1.writes}", server1.writes.isEmpty())
        assertTrue("said so: ${vm.noticeSummary["server1"]}", checkNotNull(vm.noticeSummary["server1"]).unread.isNotEmpty())
        server1.unreadable.clear()
        vm.tellAgentsNow()
        tick()
        assertTrue(server1.writes.isNotEmpty())
        assertTrue("cleared once sent", checkNotNull(vm.noticeSummary["server1"]).unread.isEmpty())
    }

    @Test fun disposableProbePanesAreNeitherNotifiedNorAdvertised() {
        laptop.rows += Row("p2", "w1:t2", "probe-local", "claude", "s-probe-local")
        server1.rows += Row("w2:p7", "w2:t7", "probe-remote", "claude", "s-probe-remote")
        state(vm, "panes", laptop.panes())
        watch()

        vm.changeAgentMessaging(true)
        tick()
        assertEquals(1, laptop.writes.size)
        assertEquals(2, server1.writes.size)
        val writes = laptop.writes + server1.writes
        assertTrue(writes.none { "probe-" in it || "'p2'" in it || "'w2:p7'" in it })
    }

    @Test fun openCodeAndAnAliasReceiveAndConfirmTheExactMultilineNotice() {
        val primary = Row("w2:p8", "w2:t8", "opencode", "opencode", "s-primary")
        val alias = Row("w2:p9", "w2:t9", "opencode-demo", "opencode-demo", "s-alias")
        server1.rows.clear()
        val rows = listOf(primary, alias)
        server1.rows.addAll(rows)
        val empty = checkNotNull(javaClass.getResource(
            "/screens/opencode/live-2026-11-20-composer/empty.ansi")).readText()
        val notice = checkNotNull(CrossServerNotice.text(listOf("Claude on laptop")))
        assertTrue(notice.contains('\n'))
        rows.forEach { row ->
            server1.screen[row.id] = empty
            server1.noticeHistory[row.id] = notice
        }
        watch()

        vm.changeAgentMessaging(true)
        tick()
        val ledger = JSONObject(AppPrefs(app).crossServerNoticeLedger)
        rows.forEach { row ->
            val write = server1.writes.single { "'${row.id}'" in it }
            assertTrue(write.contains(notice))
            assertEquals(2, server1.noticeReads.count { it == row.id })
            assertTrue(ledger.getJSONObject("${server1.server.id}|${row.id}").getBoolean("confirmed"))
        }
        tick()
        assertEquals(2, server1.writes.size)
    }

    /** herdr names pi's session by its log's path: the notice is confirmed in that log, not in the newest of the folder. */
    @Test fun aPiPaneNamedByItsLogConfirmsTheNoticeInIt() {
        val pi = Row("w2:p8", "w2:t8", "pi", "pi", "s-pi", log = "/home/u/.pi/agent/sessions/--fixture--/2026-01-10T10-00-00-000Z_s-pi.jsonl")
        server1.rows.clear()
        server1.rows += pi
        server1.screen[pi.id] = checkNotNull(javaClass.getResource("/screens/pi/live-2026-11-22-menus/empty.ansi")).readText()
        server1.noticeHistory[pi.id] = checkNotNull(CrossServerNotice.text(listOf("Claude on laptop")))
        watch()

        vm.changeAgentMessaging(true)
        tick()
        assertEquals(server1.writes.toString(), 1, server1.writes.size)
        assertEquals(listOf(pi.id, pi.id), server1.noticeReads)
        assertTrue(JSONObject(AppPrefs(app).crossServerNoticeLedger).getJSONObject("${server1.server.id}|${pi.id}").getBoolean("confirmed"))
    }

    /** Grok's RC review 4: an unnamed server is "server N" in the notice, with no account, host or port. */
    @Test fun anUnnamedServerIsNamedOnlyByItsPlaceInTheNotice() {
        val unnamed = server1.server.copy(name = "")
        assertEquals("fixture@127.0.0.1", unnamed.label)
        state(vm, "servers", listOf(laptop.server, unnamed))
        state(fleet, "states", mapOf(unnamed.id to FleetState(unnamed, server1.panes(), null, 0)))
        vm.changeAgentMessaging(true)
        tick()
        assertEquals(1, laptop.writes.size)
        // Only the notice itself: the command around it holds the fixture's herdr path.
        val told = laptop.writes[0].substringAfter("'agent' 'prompt' 'p1' ")
        assertTrue(told, told.contains("Agents on other servers: Claude · hermes on server 2, Claude · reviewer on server 2."))
        assertFalse(told, told.contains("fixture") || told.contains("127.0.0.1") || told.contains(":${server1.server.port}") || told.contains("@"))
        // The named server is still named.
        assertEquals(2, server1.writes.size)
        server1.writes.forEach { assertTrue(it, it.contains("Agents on other servers: Claude on laptop.")) }
    }

    @Test fun enablingRunsTheFirstTickAtOnce() {
        vm.noticeLoopAllowed = true
        vm.changeAgentMessaging(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, laptop.writes.size)
        assertEquals(2, server1.writes.size)
    }

    @Test fun switchOffSendsNothing() {
        vm.changeCrossServerNotice(false)
        vm.changeAgentMessaging(true)
        tick()
        vm.tellAgentsNow()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(laptop.writes.isEmpty() && server1.writes.isEmpty())
        // Cross-server messaging off: nothing either, whatever the switch says.
        vm.changeCrossServerNotice(true)
        vm.changeAgentMessaging(false)
        tick()
        assertTrue(laptop.writes.isEmpty() && server1.writes.isEmpty())
    }

    @Test fun aReachableSetChangeIsToldButAStatusFlipIsNot() {
        vm.changeAgentMessaging(true)
        tick()
        now += 2 * 3_600_000
        // Status flips: working and back, for every agent on server1.
        server1.status["w2:p9"] = "working"; watch(); tick()
        server1.status["w2:p9"] = "idle"; watch(); tick()
        assertEquals(1, laptop.writes.size)
        assertEquals(2, server1.writes.size)
        // A new agent on server1: laptop's Claude hears of it; server1's agents' list is unchanged.
        server1.rows += Row("w2:p7", "w2:t7", "codex", "claude", "s-new")
        watch(); tick()
        assertEquals(2, laptop.writes.size)
        assertTrue(laptop.writes[1].contains("Claude · codex on server1"))
        assertEquals(listOf("w2:p9", "w2:p5", "w2:p7"), server1.writes.map { it.substringAfter("'prompt' '").substringBefore("'") })
    }

    @Test fun aChangeWithinTheHourWaitsAndTellAgentsNowBypassesOnlyThat() {
        vm.changeAgentMessaging(true)
        tick()
        server1.rows += Row("w2:p7", "w2:t7", "codex", "claude", "s-new")
        watch()
        now += 10 * 60_000
        tick()
        assertEquals(1, laptop.writes.size)
        vm.tellAgentsNow()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, laptop.writes.size)
        // Already told this session about this set: the tap sends nothing more.
        vm.tellAgentsNow()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, laptop.writes.size)
        assertEquals(3, server1.writes.size)
    }

    @Test fun heldWhileWorkingOrWithADialogThenSent() {
        server1.status["w2:p9"] = "working"
        server1.status["w2:p5"] = "blocked"
        watch()
        vm.changeAgentMessaging(true)
        repeat(8) { tick() }
        assertTrue(server1.writes.isEmpty())
        server1.status["w2:p9"] = "idle"
        server1.status["w2:p5"] = "idle"
        watch(); tick()
        assertEquals(2, server1.writes.size)
    }

    private fun shellsScreen(name: String) =
        checkNotNull(javaClass.getResource("/screens/claude/derived-2.1.330-shells/$name")).readText()

    /**
     * 2.2.1 (Grok's review of the Claude exemption): on the open server, a Claude herdr calls idle
     * with background shells is no longer held for that work alone, so a turn its screen shows
     * running ("esc to interrupt" among the footer chips) must still hold the notice. With only
     * shells and an empty box, the notice goes once.
     */
    @Test fun theOpenServersClaudeWithShellsIsHeldWhileItsFooterSaysWorkingThenToldOnce() {
        state(vm, "panes", withBusy(laptop.panes(), mapOf("p1" to 3)))
        laptop.screen["p1"] = shellsScreen("working-3-shells.ansi")
        vm.changeAgentMessaging(true)
        tick()
        assertTrue(laptop.writes.toString(), laptop.writes.isEmpty())
        laptop.screen["p1"] = shellsScreen("idle-3-shells-suggestion.ansi")
        // A refused notice is tried again after the notifier's two-minute gap.
        now += 120_001
        tick()
        assertEquals(1, laptop.writes.size)
        tick()
        assertEquals(1, laptop.writes.size)
    }

    /** The same on a watched server, through the relay: held while the footer says working, then told once. */
    @Test fun aWatchedClaudeWithShellsIsHeldWhileItsFooterSaysWorkingThenToldOnce() {
        state(fleet, "states", mapOf(server1.server.id to FleetState(server1.server,
            withBusy(server1.panes(), mapOf("w2:p9" to 3, "w2:p5" to 0)), null, 0, mapOf("w2:p9" to 3))))
        server1.screen["w2:p9"] = shellsScreen("working-3-shells.ansi")
        vm.changeAgentMessaging(true)
        tick()
        assertEquals("only the reviewer is told", 1, server1.writes.size)
        assertFalse(server1.writes.single().contains("'w2:p9'"))
        server1.screen["w2:p9"] = shellsScreen("idle-3-shells.ansi")
        now += 120_001
        tick()
        assertEquals(2, server1.writes.size)
        assertTrue(server1.writes.last().contains("'w2:p9'"))
        tick()
        assertEquals(2, server1.writes.size)
    }

    @Test fun heldForTheOpenChatsDraft() {
        vm.screen = Screen.Agent("p1")
        vm.noteVoiceComposerDraft(laptop.server.id, "p1", true)
        vm.changeAgentMessaging(true)
        tick()
        assertTrue(laptop.writes.isEmpty())
        assertEquals(2, server1.writes.size)
        vm.noteVoiceComposerDraft(laptop.server.id, "p1", false)
        tick()
        assertEquals(1, laptop.writes.size)
    }

    @Test fun aDraftAtTheComputerDoesNotProduceAFailedDeliveryWarning() {
        server1.screen["w2:p9"] = "❯ half typed"
        vm.changeAgentMessaging(true)
        for (i in 1..vm.notifier.maxTries) { tick(); now += 121_000 }
        assertEquals(listOf("w2:p5"), server1.writes.map { it.substringAfter("'prompt' '").substringBefore("'") })
        assertFalse(vm.sendNotices.any { it.serverId == "server1" && it.paneId == "w2:p9" })
        server1.screen["w2:p9"] = "❯ "
        tick()
        assertEquals(2, server1.writes.size)
    }

    @Test fun aProvenMissingTargetGetsOneRetryThenAPaneSpecificWarning() {
        server1.promptResult["w2:p9"] = ExecResult(1,
            """{"id":"cli:agent:prompt","error":{"code":"agent_not_found","message":"agent target not found"}}""", "")
        vm.changeAgentMessaging(true)
        tick()
        assertFalse(vm.sendNotices.any { it.paneId == "w2:p9" })
        now += 121_000
        tick()
        val notice = vm.sendNotices.single { it.serverId == "server1" && it.paneId == "w2:p9" }
        assertTrue(notice.text.contains("hermes on server1"))
        assertTrue(notice.text.contains("did not recognize"))
        now += 121_000
        tick()
        assertEquals(2, server1.writes.count { "'w2:p9'" in it })
    }

    @Test fun anUnknownWriteFailureNeverRetriesOrClaimsVerifiedRefusal() {
        server1.promptResult["w2:p9"] = ExecResult(1, "", "unexpected disconnect")
        vm.changeAgentMessaging(true)
        tick()
        now += 121_000
        tick()
        assertEquals(1, server1.writes.count { "'w2:p9'" in it })
        assertFalse(vm.sendNotices.any { it.paneId == "w2:p9" })
    }

    @Test fun agentsOverTheQuotaLimitWaitAndUnknownUsageIsSent() {
        fun reading(p: Double) = QuotaReading(System.currentTimeMillis(), listOf(QuotaItem("week", p, null)))
        state(vm, "serverQuotas", mapOf("server1" to mapOf("claude" to reading(95.0))))
        vm.changeAgentMessaging(true)
        tick()
        assertTrue(server1.writes.isEmpty())
        // laptop's Claude has no reading: it is not skipped.
        assertEquals(1, laptop.writes.size)
        state(vm, "serverQuotas", mapOf("server1" to mapOf("claude" to reading(94.0))))
        tick()
        assertEquals(2, server1.writes.size)
    }

    @Test fun theThresholdIsASettingThatPersists() {
        assertEquals(95, vm.crossServerNoticeQuota)
        fun reading(p: Double) = QuotaReading(System.currentTimeMillis(), listOf(QuotaItem("week", p, null)))
        state(vm, "serverQuotas", mapOf("server1" to mapOf("claude" to reading(85.0))))
        vm.changeCrossServerNoticeQuota(80)
        vm.changeAgentMessaging(true)
        tick()
        assertTrue(server1.writes.isEmpty())
        vm.changeCrossServerNoticeQuota(100)
        state(vm, "serverQuotas", mapOf("server1" to mapOf("claude" to reading(100.0))))
        tick()
        assertEquals(2, server1.writes.size)
        vm.changeCrossServerNoticeQuota(80)
        vm.changeCrossServerNotice(false)
        assertEquals(80, AppPrefs(app).crossServerNoticeQuota)
        val restarted = AppViewModel(app)
        assertEquals(80, restarted.crossServerNoticeQuota)
        assertFalse(restarted.crossServerNotice)
        restarted.clearForTest()
    }

    @Test fun whatWasSentIsNotSentAgainAfterARestart() {
        vm.changeAgentMessaging(true)
        tick()
        assertEquals(3, laptop.writes.size + server1.writes.size)
        now += 5 * 3_600_000
        val restarted = AppViewModel(app)
        restarted.noticeLoopAllowed = false
        restarted.noticeTicker = { awaitCancellation() }
        restarted.noticeClock = { now }
        restarted.onForeground()
        field(restarted, "herdr").set(restarted, laptop.client)
        state(restarted, "servers", listOf(laptop.server, server1.server))
        state(restarted, "current", laptop.server)
        state(restarted, "panes", laptop.panes())
        field(restarted, "fleet").set(restarted, fleet)
        runBlocking { restarted.noticeTick() }
        assertEquals(3, laptop.writes.size + server1.writes.size)
        restarted.clearForTest()
    }

    @Test fun settingsControls() {
        rule.setContent { Column { CrossServerNoticeSettings(vm) } }
        rule.onNodeWithText("Tell agents about cross-server messaging").assertIsNotEnabled()
        rule.onNodeWithText("Tell agents now").assertIsNotEnabled()
        vm.changeAgentMessaging(true)
        rule.waitForIdle()
        rule.onNodeWithText("Tell agents about cross-server messaging").assertIsEnabled().assertIsOn()
        rule.onNodeWithText("Tell agents now").assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(3, laptop.writes.size + server1.writes.size)
        rule.onNodeWithText("Skip agents at or above 95% of quota").assertExists()
        rule.onNodeWithText("An agent whose usage is unknown is not skipped", substring = true).assertExists()
        rule.onNodeWithContentDescription("Lower quota limit").performClick()
        rule.onNodeWithText("Skip agents at or above 90% of quota").assertExists()
        rule.onNodeWithContentDescription("Raise quota limit").performClick()
        rule.onNodeWithContentDescription("Raise quota limit").performClick()
        rule.onNodeWithText("Skip agents at or above 100% of quota (never skip)").assertExists()
        rule.onNodeWithContentDescription("Raise quota limit").assertIsNotEnabled()
        assertEquals(100, AppPrefs(app).crossServerNoticeQuota)
        rule.onNodeWithText("Tell agents about cross-server messaging").performClick()
        rule.onNodeWithText("Tell agents about cross-server messaging").assertIsOff()
        assertFalse(vm.crossServerNotice)
        rule.onNodeWithText("Tell agents now").assertIsNotEnabled()
    }

    // ---- 2.2.33: the notice about questions and approvals ----

    private fun readQueues() = runBlocking { vm.waiting.round() }
    /** The questions notice leaves Hermes out, so its tests need another agent in that pane. */
    private fun noHermes() { server1.rows[0] = server1.rows[0].copy(label = "writer"); watch() }
    private fun toldCards(e: Endpoint) = e.writes.count { "answers approval requests" in it }

    /** What the look at the plugins finds on [server1]. */
    private fun look(approvals: Boolean) {
        server1.plugins = if (approvals) """{"plugin_id":"herdrdroid.approvals","version":"1.0.0","enabled":true,"plugin_root":"/work/mine"}""" else ""
        val job = vm.pluginChecks.check("server1")
        repeat(500) { shadowOf(Looper.getMainLooper()).idle(); if (job.isCompleted) return; Thread.sleep(10) }
        throw AssertionError("the look did not end")
    }

    @Test fun hermesIsNeverToldAboutQuestions() {
        server1.queue = true
        vm.changeApprovalNotice("server1", true)
        readQueues(); tick(); vm.tellApprovalNoticeNow(); shadowOf(Looper.getMainLooper()).idle(); tick()
        assertEquals(listOf("w2:p5"), server1.writes.map { it.substringAfter("'prompt' '").substringBefore("'") })
    }

    @Test fun aServerWithoutAQueueGetsOnlyThePartAboutQuestions() {
        noHermes()
        look(approvals = true)
        vm.changeApprovalNotice("server1", true)
        tick()
        assertEquals("not before it is known whether there is a queue", 0, server1.writes.size)
        readQueues(); tick()
        assertEquals(2, server1.writes.size); assertEquals(0, laptop.writes.size)
        for (w in server1.writes) {
            assertTrue(w, "question tool (for example AskUserQuestion or ask)" in w && "list the choices" in w)
            assertFalse(w, "approval" in w.lowercase() || "a code" in w)
        }
        server1.connection = Any()
        vm.changeApprovalNoticeText("My own words."); readQueues()
        vm.tellApprovalNoticeNow(); shadowOf(Looper.getMainLooper()).idle(); tick()
        assertTrue("what the user wrote goes as it is", server1.writes.drop(2).size == 2 && server1.writes.drop(2).all { "My own words." in it })
    }

    @Test fun theReminderDoesNothingWithoutItsPluginAndKeepsItsValue() {
        noHermes()
        server1.queue = true
        look(approvals = false)
        vm.changeApprovalNotice("server1", true)
        readQueues(); tick(); vm.tellApprovalNoticeNow(); shadowOf(Looper.getMainLooper()).idle(); tick()
        assertEquals(0, server1.writes.size)
        assertEquals(setOf("server1"), vm.approvalNoticeServers)
        look(approvals = true); tick()
        assertEquals(2, toldCards(server1))
    }

    @Test fun onlyAgentsOnAServerWithAQueueAreToldAboutApprovalsAndOnce() {
        noHermes()
        vm.changeApprovalNotice("server1", true)
        server1.queue = true
        server1.status["w2:p5"] = "working"; watch()
        server1.connection = Any()
        readQueues(); tick()
        assertEquals(0, laptop.writes.size)
        assertEquals("not in the middle of a turn", listOf("w2:p9"), server1.writes.map { it.substringAfter("'prompt' '").substringBefore("'") })
        server1.status["w2:p5"] = "idle"; watch()
        repeat(3) { tick() }
        assertEquals(2, server1.writes.size); assertEquals(2, toldCards(server1))
        // Another text is told once, after the hour or with the button.
        vm.changeApprovalNoticeText("My own words\u202E.")
        tick()
        assertEquals(2, server1.writes.size)
        vm.tellApprovalNoticeNow(); shadowOf(Looper.getMainLooper()).idle(); tick()
        assertEquals(4, server1.writes.size)
        assertTrue(server1.writes.last(), "My own words." in server1.writes.last())
        vm.changeApprovalNotice("server1", false); vm.changeApprovalNoticeText(""); now += 2 * 3_600_000
        tick()
        assertEquals(4, server1.writes.size)
        assertEquals(ApprovalNotice.DEFAULT, vm.approvalNoticeText)
        assertEquals("", AppPrefs(app).approvalNoticeText)
    }

    @Test fun aPaneGetsOneOfTheTwoNoticesInAPass() {
        noHermes()
        server1.queue = true; readQueues()
        tick()
        assertEquals("off until it is turned on for that server", 0, server1.writes.size)
        vm.changeApprovalNotice("server1", true)
        vm.changeAgentMessaging(true)
        tick()
        assertEquals(2, server1.writes.size); assertEquals(0, toldCards(server1))
        tick()
        assertEquals(4, server1.writes.size); assertEquals(2, toldCards(server1))
        tick()
        assertEquals(4, server1.writes.size); assertEquals(1, laptop.writes.size)
    }

    @Test fun theApprovalNoticeWaitsForADraftAndAQuestion() {
        server1.queue = true
        vm.changeApprovalNotice("server1", true)
        server1.screen["w2:p9"] = "\u276f half typed"
        server1.screen["w2:p5"] = "Do you want to proceed?\n\u276f 1. Yes\n  2. No\n"
        readQueues(); tick()
        assertEquals(emptyList<String>(), server1.writes)
        assertEquals(1, checkNotNull(vm.approvalNoticeSummary["server1"]).waiting.size)
    }

    @Test fun theApprovalNoticesTextIsEditedAndResetInSettings() {
        rule.setContent { Column(androidx.compose.ui.Modifier.verticalScroll(rememberScrollState())) { ApprovalNoticeSettings(vm) } }
        rule.onNodeWithTag("approval-notice-server1").performScrollTo().assertIsOff().performClick().assertIsOn()
        rule.onNodeWithTag("approval-notice-reset").assertDoesNotExist()
        rule.onNodeWithTag("approval-notice-edit").performScrollTo().performClick()
        rule.onNodeWithTag("approval-notice-field").performTextReplacement("Ask one thing at a time.")
        assertEquals("not before Save", ApprovalNotice.DEFAULT, vm.approvalNoticeText)
        rule.onNodeWithTag("approval-notice-save").performScrollTo().performClick()
        assertEquals("Ask one thing at a time.", AppPrefs(app).approvalNoticeText)
        rule.onNodeWithTag("approval-notice-reset").performScrollTo().performClick()
        assertEquals(ApprovalNotice.DEFAULT, vm.approvalNoticeText)
        assertEquals(setOf("server1"), AppPrefs(app).approvalNoticeServers)
        rule.onNodeWithTag("approval-notice-server1").performScrollTo().performClick()
        assertEquals(emptySet<String>(), AppPrefs(app).approvalNoticeServers)
        assertTrue(ApprovalNotice.DEFAULT.length <= CrossServerNotice.MAX_CHARS)
    }

    private data class Row(val id: String, val tab: String, val label: String, val agent: String, val session: String,
        val log: String? = null)

    /** A herdr server with claude-style panes: lists, `pane get`, screens, and recorded prompts. */
    private class Endpoint(name: String, initial: List<Row>) : Herdr.Commands {
        val server = Server(id = name, name = name, host = "127.0.0.1", port = if (name == "laptop") 1 else 2, user = "fixture", herdrPath = "/fixture/herdr")
        val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        val client = Herdr(ssh, server.herdrPath, Backend.TUI, null, this)
        override var connection: Any? = Any()
        val rows = initial.toMutableList()
        val status = mutableMapOf<String, String>()
        val screen = mutableMapOf<String, String>()
        val unreadable = mutableSetOf<String>()
        val writes = mutableListOf<String>()
        val promptResult = mutableMapOf<String, ExecResult>()
        val noticeHistory = mutableMapOf<String, String>()
        val noticeReads = mutableListOf<String>()
        var queue = false
        /** The rows of `herdr plugin list`; null: the list can't be read. */
        var plugins: String? = null

        private fun json(r: Row) = """{"pane_id":"${r.id}","workspace_id":"${r.id.substringBefore(':', "w1")}","tab_id":"${r.tab}","agent":"${r.agent}","agent_session":{"agent":"${r.agent}","kind":"${if (r.log == null) "id" else "path"}","source":"herdr:${r.agent}","value":"${r.log ?: r.session}"},"agent_status":"${status[r.id] ?: "idle"}","cwd":"/fixture","terminal_id":"term-${r.id}","scroll":{"offset_from_bottom":0}}"""
        private fun tabs() = rows.joinToString(",") { """{"tab_id":"${it.tab}","label":"${it.label}"}""" }
        fun panes(): List<Pane> = runBlocking { client.panes() }

        override suspend fun bulk(command: String): ExecResult =
            if ("'pane' 'list'" in command) ExecResult(0, """{"result":{"panes":[${rows.joinToString(",") { json(it) }}]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[${tabs()}]}}""", "")
            else ExecResult(1, "", "not in this fixture")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if ("__workcounts__" in command)
                return ExecResult(0, """{"ok":true,"busy":{${rows.joinToString(",") { "\"${it.id}\":0" }}}}""", "")
            val row = rows.firstOrNull { "'${it.agent}'" in command && "\"hsid\":\"${it.session}\"" in command }
                ?: return ExecResult(1, "", "no synthetic history for this request")
            val text = noticeHistory[row.id] ?: return ExecResult(1, "", "no synthetic history for this pane")
            noticeReads += row.id
            val sent = writes.any { "'${row.id}'" in it }
            val items = JSONArray()
            if (sent) items.put(JSONObject().put("t", "user").put("text", text).put("k", "new-user-row"))
            return ExecResult(0, JSONObject().put("ok", true).put("items", items)
                .put("cur", JSONObject().put("pos", if (sent) 2 else 1))
                .put("live", JSONObject().put("sid", row.session).put("db", "synthetic")).toString(), "")
        }
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            val id = rows.firstOrNull { "'${it.id}'" in command }?.id
            return when {
                "'plugin' 'list'" in command && plugins != null -> ExecResult(0, """{"result":{"plugins":[$plugins]}}""", "")
                "probe-done" in command -> ExecResult(0, "python3\nprobe-done", "")
                " ask-queue " in command && "'list'" in command -> if (queue) ExecResult(0, """{"v":1,"now":1,"items":[]}""", "") else ExecResult(127, "", "")
                "'pane' 'get'" in command && id != null ->
                    ExecResult(0, """{"result":{"pane":${json(rows.single { it.id == id })}}}""", "")
                "'agent' 'prompt'" in command -> { writes += command; id?.let(promptResult::get) ?: ExecResult(0, "", "") }
                "'pane' 'read'" in command && id != null && id in unreadable -> ExecResult(1, "", "no screen")
                "'pane' 'read'" in command && id != null -> ExecResult(0, screen[id] ?: "❯ ", "")
                else -> ExecResult(1, "", "not in this fixture: $command")
            }
        }
    }

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(owner: Any, name: String, value: Any?) {
        (field(owner, "$name\$delegate").get(owner) as MutableState<Any?>).value = value
    }
}
