package com.billmongan.herdrdroid.cogload

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardServer
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class Cogload2215Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun pane(label: String) = Pane(
        id = "p-$label", tabId = "t", workspaceId = "w", agent = label, status = Status.IDLE,
        title = label, cwd = "/work", tabLabel = label,
    )

    private fun card(id: String, status: String, title: String = id, waiting: List<String> = emptyList()) =
        BoardCard(JSONObject().put("id", id).put("title", title).put("status", status).put("waiting_on", JSONArray(waiting)))

    @Test fun coordinatorDefaultsToClaudeAndRefusesCopilot() {
        val app = RuntimeEnvironment.getApplication()
        assertEquals(COORDINATOR_DEFAULT, "claude")
        assertEquals("claude", CogloadPrefs.coordinator(app))
        assertFalse(CogloadPrefs.valid("copilot"))
        assertFalse(CogloadPrefs.valid("Copilot"))
        assertFalse(CogloadPrefs.valid(""))
        assertFalse(CogloadPrefs.valid("../x"))
        CogloadPrefs.setCoordinator(app, "copilot")
        assertEquals("claude", CogloadPrefs.coordinator(app))
        CogloadPrefs.setCoordinator(app, "pi")
        assertEquals("pi", CogloadPrefs.coordinator(app))
        CogloadPrefs.setQuiet(app, true)
        assertTrue(CogloadPrefs.quiet(app))
    }

    @Test fun blankSendIsRefusedAndAProbeIsSkipped() {
        val panes = listOf(pane("probe-1"), pane("Claude"))
        assertNull(coordinatorSend(panes, "claude", "  "))
        assertNull(coordinatorSend(panes, "copilot", "hello"))
        assertNull(coordinatorSend(emptyList(), "claude", "hello"))
        val ready = coordinatorSend(panes, "claude", " hello ")
        assertEquals("Claude", ready?.first?.tabLabel)
        assertEquals("hello", ready?.second)
    }

    @Test fun coordinatorPicksTheAgentNotAShellSibling() {
        val agent = pane("claude")
        val shell = Pane(
            id = "shell", tabId = "t", workspaceId = "w", agent = null, status = Status.IDLE,
            title = "bash", cwd = "/work", tabLabel = "claude",
        )
        val picked = coordinatorTarget(listOf(shell, agent), "claude")
        assertEquals("p-claude", picked?.id)
        assertEquals("claude", picked?.agent)
        assertNull(coordinatorTarget(listOf(shell), "claude"))
        assertNull(coordinatorTarget(listOf(agent, agent.copy(id = "p-claude-2")), "claude"))
        val queued = coordinatorOutcome("hello", "Claude", null, false)
        assertEquals("hello", queued.draft)
        assertEquals(CoordinatorDelivery.QUEUED, queued.delivery)
        val refused = coordinatorOutcome("hello", "Claude", "a question is open in it", false)
        assertEquals("hello", refused.draft)
        assertEquals("a question is open in it", refused.notice)
        val sent = coordinatorOutcome("hello", "Claude", null, true)
        assertEquals("", sent.draft)
        assertEquals("Sent to Claude.", sent.notice)
        assertEquals(QuietPost(false, true), quietPost(switchOn = true, typedRecently = false))
        assertEquals(QuietPost(true, false), quietPost(switchOn = false, typedRecently = true))
        assertTrue(cogloadAccepts(1, 1, "server", "server", "Queue", "Queue"))
        assertFalse(cogloadAccepts(1, 2, "server", "server", "Queue", "Queue"))
        assertFalse(cogloadAccepts(1, 1, "server", "other", "Queue", "Queue"))
        assertFalse(cogloadAccepts(1, 1, "server", "server", "Queue", "Decisions"))
        val client = Any()
        val conn = Any()
        assertTrue(cogloadStill(client, conn, client, conn, false))
        assertFalse(cogloadStill(client, conn, Any(), conn, false))
        assertFalse(cogloadStill(client, conn, client, Any(), false))
        assertFalse(cogloadStill(client, conn, client, conn, true))
        val failed = JSONObject("""{"ok":false,"error":{"message":"Cancel is not available on this server yet."}}""")
        assertEquals("Cancel is not available on this server yet.", cogloadFailure(failed, null))
        assertEquals("offline", cogloadFailure(failed, "offline"))
        assertNull(cogloadFailure(JSONObject("""{"ok":true,"id":"q1"}"""), null))
    }

    @Test fun typingHoldLastsTwentySeconds() {
        TypingHold.reset()
        assertFalse(TypingHold.held(1_000))
        TypingHold.pulse(1_000)
        assertTrue(TypingHold.held(1_000))
        assertTrue(TypingHold.held(1_000 + TypingHold.WINDOW_MS))
        assertFalse(TypingHold.held(1_000 + TypingHold.WINDOW_MS + 1))
        TypingHold.reset()
        assertFalse(TypingHold.held(2_000))
    }

    @Test fun healthQueueAndDecisionsKeepKnownFields() {
        val health = parseHealth(JSONObject("""
            {"panes":[
              {"tab":"claude","model":"opus","reasoning":"low","context_pct":41,"quota_pct":140,
               "skills":["caveman","Ponytail"],"queued":2,"quota_hold":false,"stale":true,"screen":"drop"},
              {"tab":"../x","model":"no"}
            ]}
        """.trimIndent()))
        assertEquals(1, health.size)
        assertEquals("claude", health[0].tab)
        assertNull(health[0].quotaPct)
        assertEquals(listOf("caveman"), health[0].skills)
        assertTrue(health[0].line().contains("context 41"))

        val queue = parseQueue(JSONObject("""
            {"worker":true,"entries":[
              {"id":"q1","tab":"pi","state":"pending","age":"4s","caller":"claude","text":"hidden"},
              {"id":"../x","tab":"pi","state":"pending","age":"1s","caller":"claude"}
            ]}
        """.trimIndent()))
        assertTrue(queue.first)
        assertEquals(1, queue.second.size)
        assertEquals("q1", queue.second[0].id)
        val actions = queueActions(queue.second)
        assertEquals(listOf("cancel", "merge"), actions.map { it.kind })

        val decisions = parseDecisions(JSONObject("""{"decisions":[{"ts":"t","quote":"do it","rule":"","section":"","card":""}]}"""))
        assertEquals("t · do it", decisions[0].line())
        val ruleOnly = parseDecisions(JSONObject("""{"decisions":[{"rule":"lean"}]}"""))
        assertEquals(listOf("lean"), ruleOnly.map { it.line() })
        val over = parseHealth(JSONObject("""{"panes":[{"tab":"claude","context_pct":116.8}]}"""))
        assertEquals(116.8, over[0].contextPct!!, 0.001)
        val cards = parseCards(JSONObject("""{"cards":[{"id":"c1","title":"Ask","reasons":["menu-pending"],"marker":"seen"}]}"""))
        assertTrue(cards[0].line().contains("menu-pending"))
        assertTrue(cards[0].line().contains("seen"))
    }

    @Test fun statusSummaryCountsTheBoardWithoutAModel() {
        assertEquals(
            "No board is loaded. Open Board, then open Coordinator again.",
            summarizeBoard(emptyList()),
        )
        val cards = listOf(
            card("n1", "waiting-on-user", "Ask"),
            card("g1", "doing", "Build"),
            card("d1", "done", "Ship"),
            card("w1", "waiting", "Wait", listOf("d1")),
            card("w2", "waiting", "Job", listOf("job")),
            card("w3", "waiting", "Empty"),
        )
        val summary = summarizeBoard(cards)
        assertTrue(summary.startsWith("Needs you: 1. Doing: 1. Blocked: 0. Waiting: 3 (1 ready). Review: 0. Done: 1."))
        assertTrue(summary.contains("Needs you: Ask."))
        val picked = cardsForSummary(mapOf("s" to BoardServer("store", cards = cards.associateBy { it.id })), "s")
        assertEquals(cards.size, picked.size)
    }

    @Test fun pluginRootAndAFailedReply() = runBlocking {
        val listed = JSONObject("""
            {"result":{"plugins":[
              {"plugin_id":"herdrdroid.cogload","enabled":true,"plugin_root":"/opt/cogload"},
              {"plugin_id":"herdrdroid.board","enabled":true,"plugin_root":"/opt/board"}
            ]}}
        """.trimIndent())
        assertEquals("/opt/cogload", parseCogloadRoot(listed))
        val off = JSONObject("""{"result":{"plugins":[{"plugin_id":"herdrdroid.cogload","enabled":false,"plugin_root":"/opt/cogload"}]}}""")
        assertNull(parseCogloadRoot(off))
        val relative = JSONObject("""{"result":{"plugins":[{"plugin_id":"herdrdroid.cogload","enabled":true,"plugin_root":"cogload"}]}}""")
        assertNull(parseCogloadRoot(relative))
        val endpoint = CogloadEndpoint { _, _ -> JSONObject().put("ok", false).put("error", JSONObject().put("code", "unavailable").put("message", "not yet")) }
        try {
            endpoint.request(CogloadCommand.Health, JSONObject())
            throw AssertionError("expected a failure")
        } catch (e: CogloadFailure) {
            assertEquals("unavailable", e.code)
            assertEquals("not yet", e.message)
        }
    }
}
