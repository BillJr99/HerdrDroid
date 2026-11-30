package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.*

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.*
import com.billmongan.herdrdroid.ssh.*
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
 * 2.1.4 (Bill: "Herdrdroid should tell the panes about the instructions and other panes and
 * servers when the cross server feature is enabled"). The phone has laptop open, with Claude in p1,
 * and watches laptop2, with Hermes and a reviewer. Every notice goes through the guarded send paths.
 */
@RunWith(AndroidJUnit4::class)
class CrossServerNoticeDeliveryTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var vm: AppViewModel
    private val laptop = Endpoint("laptop", listOf(Row("p1", "w1:t1", "claude", "claude", "s-claude")))
    private val laptop2 = Endpoint("laptop2", listOf(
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
            state(vm, "servers", listOf(laptop.server, laptop2.server))
            state(vm, "current", laptop.server)
            state(vm, "panes", laptop.panes())
            vm.screen = Screen.Tabs
            watch()
            field(fleet, "clients").set(fleet, mutableMapOf(laptop2.server.id to (laptop2.ssh to laptop2.client)))
            field(vm, "fleet").set(vm, fleet)
        }
    }

    private fun watch() = state(fleet, "states", mapOf(laptop2.server.id to FleetState(laptop2.server, laptop2.panes(), null, 0)))

    @After fun close() {
        rule.runOnUiThread { vm.clearForTest() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun tick() = runBlocking { vm.noticeTick() }

    @Test fun enablingTellsEveryAgentOnceWithTheAgentsOnOtherServers() {
        vm.changeAgentMessaging(true)
        tick()
        assertEquals(1, laptop.writes.size)
        assertTrue(laptop.writes[0], laptop.writes[0].contains("Agents on other servers: Claude · hermes on laptop2, Claude · reviewer on laptop2."))
        assertEquals(laptop2.writes.toString(), 2, laptop2.writes.size)
        laptop2.writes.forEach {
            assertTrue(it, it.contains("Agents on other servers: Claude on laptop."))
            assertFalse(it, it.contains("hermes on laptop2"))
            assertFalse(it, it.contains("127.0.0.1") || it.contains(":${laptop.server.port}") || it.contains(":${laptop2.server.port}"))
        }
        tick()
        assertEquals(1, laptop.writes.size)
        assertEquals(2, laptop2.writes.size)
    }

    @Test fun disposableProbePanesAreNeitherNotifiedNorAdvertised() {
        laptop.rows += Row("p2", "w1:t2", "probe-local", "claude", "s-probe-local")
        laptop2.rows += Row("w2:p7", "w2:t7", "probe-remote", "claude", "s-probe-remote")
        state(vm, "panes", laptop.panes())
        watch()

        vm.changeAgentMessaging(true)
        tick()
        assertEquals(1, laptop.writes.size)
        assertEquals(2, laptop2.writes.size)
        val writes = laptop.writes + laptop2.writes
        assertTrue(writes.none { "probe-" in it || "'p2'" in it || "'w2:p7'" in it })
    }

    @Test fun openCodeAndAnAliasReceiveAndConfirmTheExactMultilineNotice() {
        val primary = Row("w2:p8", "w2:t8", "opencode", "opencode", "s-primary")
        val alias = Row("w2:p9", "w2:t9", "opencode-demo", "opencode-demo", "s-alias")
        laptop2.rows.clear()
        val rows = listOf(primary, alias)
        laptop2.rows.addAll(rows)
        val empty = checkNotNull(javaClass.getResource(
            "/screens/opencode/live-2026-11-20-composer/empty.ansi")).readText()
        val notice = checkNotNull(CrossServerNotice.text(listOf("Claude on laptop")))
        assertTrue(notice.contains('\n'))
        rows.forEach { row ->
            laptop2.screen[row.id] = empty
            laptop2.noticeHistory[row.id] = notice
        }
        watch()

        vm.changeAgentMessaging(true)
        tick()
        val ledger = JSONObject(AppPrefs(app).crossServerNoticeLedger)
        rows.forEach { row ->
            val write = laptop2.writes.single { "'${row.id}'" in it }
            assertTrue(write.contains(notice))
            assertEquals(2, laptop2.noticeReads.count { it == row.id })
            assertTrue(ledger.getJSONObject("${laptop2.server.id}|${row.id}").getBoolean("confirmed"))
        }
        tick()
        assertEquals(2, laptop2.writes.size)
    }

    /** Grok's RC review 4: an unnamed server is "server N" in the notice, with no account, host or port. */
    @Test fun anUnnamedServerIsNamedOnlyByItsPlaceInTheNotice() {
        val unnamed = laptop2.server.copy(name = "")
        assertEquals("fixture@127.0.0.1", unnamed.label)
        state(vm, "servers", listOf(laptop.server, unnamed))
        state(fleet, "states", mapOf(unnamed.id to FleetState(unnamed, laptop2.panes(), null, 0)))
        vm.changeAgentMessaging(true)
        tick()
        assertEquals(1, laptop.writes.size)
        // Only the notice itself: the command around it holds the fixture's herdr path.
        val told = laptop.writes[0].substringAfter("'agent' 'prompt' 'p1' ")
        assertTrue(told, told.contains("Agents on other servers: Claude · hermes on server 2, Claude · reviewer on server 2."))
        assertFalse(told, told.contains("fixture") || told.contains("127.0.0.1") || told.contains(":${laptop2.server.port}") || told.contains("@"))
        // The named server is still named.
        assertEquals(2, laptop2.writes.size)
        laptop2.writes.forEach { assertTrue(it, it.contains("Agents on other servers: Claude on laptop.")) }
    }

    @Test fun enablingRunsTheFirstTickAtOnce() {
        vm.noticeLoopAllowed = true
        vm.changeAgentMessaging(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, laptop.writes.size)
        assertEquals(2, laptop2.writes.size)
    }

    @Test fun switchOffSendsNothing() {
        vm.changeCrossServerNotice(false)
        vm.changeAgentMessaging(true)
        tick()
        vm.tellAgentsNow()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(laptop.writes.isEmpty() && laptop2.writes.isEmpty())
        // Cross-server messaging off: nothing either, whatever the switch says.
        vm.changeCrossServerNotice(true)
        vm.changeAgentMessaging(false)
        tick()
        assertTrue(laptop.writes.isEmpty() && laptop2.writes.isEmpty())
    }

    @Test fun aReachableSetChangeIsToldButAStatusFlipIsNot() {
        vm.changeAgentMessaging(true)
        tick()
        now += 2 * 3_600_000
        // Status flips: working and back, for every agent on laptop2.
        laptop2.status["w2:p9"] = "working"; watch(); tick()
        laptop2.status["w2:p9"] = "idle"; watch(); tick()
        assertEquals(1, laptop.writes.size)
        assertEquals(2, laptop2.writes.size)
        // A new agent on laptop2: laptop's Claude hears of it; laptop2's agents' list is unchanged.
        laptop2.rows += Row("w2:p7", "w2:t7", "codex", "claude", "s-new")
        watch(); tick()
        assertEquals(2, laptop.writes.size)
        assertTrue(laptop.writes[1].contains("Claude · codex on laptop2"))
        assertEquals(listOf("w2:p9", "w2:p5", "w2:p7"), laptop2.writes.map { it.substringAfter("'prompt' '").substringBefore("'") })
    }

    @Test fun aChangeWithinTheHourWaitsAndTellAgentsNowBypassesOnlyThat() {
        vm.changeAgentMessaging(true)
        tick()
        laptop2.rows += Row("w2:p7", "w2:t7", "codex", "claude", "s-new")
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
        assertEquals(3, laptop2.writes.size)
    }

    @Test fun heldWhileWorkingOrWithADialogThenSent() {
        laptop2.status["w2:p9"] = "working"
        laptop2.status["w2:p5"] = "blocked"
        watch()
        vm.changeAgentMessaging(true)
        repeat(8) { tick() }
        assertTrue(laptop2.writes.isEmpty())
        laptop2.status["w2:p9"] = "idle"
        laptop2.status["w2:p5"] = "idle"
        watch(); tick()
        assertEquals(2, laptop2.writes.size)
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
        // 2.2.13: a faint free-text suggestion in the box is a draft, so the notice waits; an empty box gets it.
        laptop.screen["p1"] = shellsScreen("idle-3-shells-suggestion.ansi")
        now += 120_001
        tick()
        assertTrue(laptop.writes.toString(), laptop.writes.isEmpty())
        laptop.screen["p1"] = shellsScreen("idle-3-shells.ansi")
        // A refused notice is tried again after the notifier's two-minute gap.
        now += 120_001
        tick()
        assertEquals(1, laptop.writes.size)
        tick()
        assertEquals(1, laptop.writes.size)
    }

    /** The same on a watched server, through the relay: held while the footer says working, then told once. */
    @Test fun aWatchedClaudeWithShellsIsHeldWhileItsFooterSaysWorkingThenToldOnce() {
        state(fleet, "states", mapOf(laptop2.server.id to FleetState(laptop2.server,
            withBusy(laptop2.panes(), mapOf("w2:p9" to 3, "w2:p5" to 0)), null, 0, mapOf("w2:p9" to 3))))
        laptop2.screen["w2:p9"] = shellsScreen("working-3-shells.ansi")
        vm.changeAgentMessaging(true)
        tick()
        assertEquals("only the reviewer is told", 1, laptop2.writes.size)
        assertFalse(laptop2.writes.single().contains("'w2:p9'"))
        laptop2.screen["w2:p9"] = shellsScreen("idle-3-shells.ansi")
        now += 120_001
        tick()
        assertEquals(2, laptop2.writes.size)
        assertTrue(laptop2.writes.last().contains("'w2:p9'"))
        tick()
        assertEquals(2, laptop2.writes.size)
    }

    @Test fun heldForTheOpenChatsDraft() {
        vm.screen = Screen.Agent("p1")
        vm.noteVoiceComposerDraft(laptop.server.id, "p1", true)
        vm.changeAgentMessaging(true)
        tick()
        assertTrue(laptop.writes.isEmpty())
        assertEquals(2, laptop2.writes.size)
        vm.noteVoiceComposerDraft(laptop.server.id, "p1", false)
        tick()
        assertEquals(1, laptop.writes.size)
    }

    @Test fun aDraftAtTheComputerDoesNotProduceAFailedDeliveryWarning() {
        laptop2.screen["w2:p9"] = "❯ half typed"
        vm.changeAgentMessaging(true)
        for (i in 1..vm.notifier.maxTries) { tick(); now += 121_000 }
        assertEquals(listOf("w2:p5"), laptop2.writes.map { it.substringAfter("'prompt' '").substringBefore("'") })
        assertFalse(vm.sendNotices.any { it.serverId == "laptop2" && it.paneId == "w2:p9" })
        laptop2.screen["w2:p9"] = "❯ "
        tick()
        assertEquals(2, laptop2.writes.size)
    }

    @Test fun aProvenMissingTargetGetsOneRetryThenAPaneSpecificWarning() {
        laptop2.promptResult["w2:p9"] = ExecResult(1,
            """{"id":"cli:agent:prompt","error":{"code":"agent_not_found","message":"agent target not found"}}""", "")
        vm.changeAgentMessaging(true)
        tick()
        assertFalse(vm.sendNotices.any { it.paneId == "w2:p9" })
        now += 121_000
        tick()
        val notice = vm.sendNotices.single { it.serverId == "laptop2" && it.paneId == "w2:p9" }
        assertTrue(notice.text.contains("hermes on laptop2"))
        assertTrue(notice.text.contains("did not recognize"))
        now += 121_000
        tick()
        assertEquals(2, laptop2.writes.count { "'w2:p9'" in it })
    }

    @Test fun anUnknownWriteFailureNeverRetriesOrClaimsVerifiedRefusal() {
        laptop2.promptResult["w2:p9"] = ExecResult(1, "", "unexpected disconnect")
        vm.changeAgentMessaging(true)
        tick()
        now += 121_000
        tick()
        assertEquals(1, laptop2.writes.count { "'w2:p9'" in it })
        assertFalse(vm.sendNotices.any { it.paneId == "w2:p9" })
    }

    @Test fun agentsOverTheQuotaLimitWaitAndUnknownUsageIsSent() {
        fun reading(p: Double) = QuotaReading(now, listOf(QuotaItem("week", p, null)))
        state(vm, "serverQuotas", mapOf("laptop2" to mapOf("claude" to reading(95.0))))
        vm.changeAgentMessaging(true)
        tick()
        assertTrue(laptop2.writes.isEmpty())
        // laptop's Claude has no reading: it is not skipped.
        assertEquals(1, laptop.writes.size)
        state(vm, "serverQuotas", mapOf("laptop2" to mapOf("claude" to reading(94.0))))
        tick()
        assertEquals(2, laptop2.writes.size)
    }

    @Test fun theThresholdIsASettingThatPersists() {
        assertEquals(95, vm.crossServerNoticeQuota)
        fun reading(p: Double) = QuotaReading(now, listOf(QuotaItem("week", p, null)))
        state(vm, "serverQuotas", mapOf("laptop2" to mapOf("claude" to reading(85.0))))
        vm.changeCrossServerNoticeQuota(80)
        vm.changeAgentMessaging(true)
        tick()
        assertTrue(laptop2.writes.isEmpty())
        vm.changeCrossServerNoticeQuota(100)
        state(vm, "serverQuotas", mapOf("laptop2" to mapOf("claude" to reading(100.0))))
        tick()
        assertEquals(2, laptop2.writes.size)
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
        assertEquals(3, laptop.writes.size + laptop2.writes.size)
        now += 5 * 3_600_000
        val restarted = AppViewModel(app)
        restarted.noticeLoopAllowed = false
        restarted.noticeTicker = { awaitCancellation() }
        restarted.noticeClock = { now }
        restarted.onForeground()
        field(restarted, "herdr").set(restarted, laptop.client)
        state(restarted, "servers", listOf(laptop.server, laptop2.server))
        state(restarted, "current", laptop.server)
        state(restarted, "panes", laptop.panes())
        field(restarted, "fleet").set(restarted, fleet)
        runBlocking { restarted.noticeTick() }
        assertEquals(3, laptop.writes.size + laptop2.writes.size)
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
        assertEquals(3, laptop.writes.size + laptop2.writes.size)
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

    private data class Row(val id: String, val tab: String, val label: String, val agent: String, val session: String)

    /** A herdr server with claude-style panes: lists, `pane get`, screens, and recorded prompts. */
    private class Endpoint(name: String, initial: List<Row>) : Herdr.Commands {
        val server = Server(id = name, name = name, host = "127.0.0.1", port = if (name == "laptop") 1 else 2, user = "fixture", herdrPath = "/fixture/herdr")
        val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        val client = Herdr(ssh, server.herdrPath, Backend.TUI, null, this)
        override var connection: Any? = Any()
        val rows = initial.toMutableList()
        val status = mutableMapOf<String, String>()
        val screen = mutableMapOf<String, String>()
        val writes = mutableListOf<String>()
        val promptResult = mutableMapOf<String, ExecResult>()
        val noticeHistory = mutableMapOf<String, String>()
        val noticeReads = mutableListOf<String>()

        private fun json(r: Row) = """{"pane_id":"${r.id}","workspace_id":"${r.id.substringBefore(':', "w1")}","tab_id":"${r.tab}","agent":"${r.agent}","agent_session":{"agent":"${r.agent}","kind":"id","source":"herdr:${r.agent}","value":"${r.session}"},"agent_status":"${status[r.id] ?: "idle"}","cwd":"/fixture","terminal_id":"term-${r.id}","scroll":{"offset_from_bottom":0}}"""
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
                "'pane' 'get'" in command && id != null ->
                    ExecResult(0, """{"result":{"pane":${json(rows.single { it.id == id })}}}""", "")
                "'agent' 'prompt'" in command -> { writes += command; id?.let(promptResult::get) ?: ExecResult(0, "", "") }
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
