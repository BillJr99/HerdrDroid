package com.billmongan.herdrdroid.hermes

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.HERMES_AGENT
import com.billmongan.herdrdroid.herdr.HermesSent
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.SecretDrop
import com.billmongan.herdrdroid.herdr.SecretOutcome
import com.billmongan.herdrdroid.herdr.SecretSender
import com.billmongan.herdrdroid.herdr.SecretTarget
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.hermesSecretMessage
import com.billmongan.herdrdroid.herdr.hermesSessionLine
import com.billmongan.herdrdroid.herdr.secretNotice
import com.billmongan.herdrdroid.herdr.sha256Hex
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ui.secretPicks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 2.2.13 Send a secret: the Agent and Session drop-downs, and the Hermes route. */
@RunWith(RobolectricTestRunner::class)
class SecretDestination2213Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val secret = "gho_FIXTUREnotRealSecret987"
    private fun pane(id: String, agent: String, tab: String) =
        Pane(id, "tab-$id", "w1", agent, Status.IDLE, "", "/fixture", tabLabel = tab, terminalId = "t-$id")
    private fun target(server: String, serverLabel: String, p: Pane) =
        SecretTarget(server, p.id, serverLabel, com.billmongan.herdrdroid.ui.sessionName(p), p)
    private val claudeMini = target("s1", "Mini", pane("p1", "claude", "claude"))
    private val claudeLab = target("s2", "Lab", pane("p4", "claude", "claude-2"))
    private val codexMini = target("s1", "Mini", pane("p2", "codex", "codex"))
    private val hermesA = SecretTarget("s1", "hermes:a", "Mini", "Weekly plan · Telegram", null, null, hermesId = "a")
    private val hermesB = SecretTarget("s1", "hermes:b", "Mini", "Groceries · Telegram", null, null, hermesId = "b")

    // ---- the drop-downs' contents ----------------------------------------------------------------

    @Test fun agentsAreListedOnceAndSessionsFollowTheAgent() {
        val all = listOf(claudeMini, codexMini, claudeLab, hermesA, hermesB)
        val p = secretPicks(all, null, null)
        assertEquals(listOf("Claude", "Codex", HERMES_AGENT), p.agents)
        assertEquals("Claude", p.agent)
        assertEquals(listOf(claudeMini, claudeLab), p.sessions)
        assertEquals(claudeMini, p.target)
        val h = secretPicks(all, HERMES_AGENT, null)
        assertEquals(listOf(hermesA, hermesB), h.sessions)
        assertEquals(hermesA, h.target)
        assertEquals(hermesB, secretPicks(all, HERMES_AGENT, hermesB.key).target)
    }

    @Test fun theOpenPanesAgentAndSessionAreTheDefault() {
        val all = listOf(claudeMini, codexMini, claudeLab)
        val p = secretPicks(all, claudeLab.agentLabel, claudeLab.key)
        assertEquals("Claude", p.agent)
        assertEquals(claudeLab, p.target)
    }

    @Test fun aChoiceThatVanishedFallsBackAndAnAgentSwitchResetsTheSession() {
        val all = listOf(claudeMini, codexMini)
        assertEquals(claudeMini, secretPicks(all, "Claude", claudeLab.key).target)
        assertEquals("Claude", secretPicks(all, "Grok", null).agent)
        // A session key of another agent is not taken for the new agent.
        assertEquals(codexMini, secretPicks(all, "Codex", claudeMini.key).target)
    }

    @Test fun nothingOpenIsAnEmptyChoice() {
        val p = secretPicks(emptyList(), null, null)
        assertTrue(p.agents.isEmpty() && p.sessions.isEmpty())
        assertNull(p.agent)
        assertNull(p.target)
    }

    @Test fun withoutHermesTargetsHermesIsNotAnAgent() {
        val p = secretPicks(listOf(claudeMini, codexMini), null, null)
        assertFalse(HERMES_AGENT in p.agents)
    }

    @Test fun hermesSessionLinesShowTitleSourceAndTime() {
        assertEquals("Weekly plan · Telegram · 5 min ago", hermesSessionLine("Weekly plan", "", "Telegram", 1000.0, 1300.0))
        assertEquals("hello · Telegram · 2 h ago", hermesSessionLine("", "hello", "Telegram", 0.0 + 1000, 1000.0 + 7300))
        assertEquals("Untitled · Telegram", hermesSessionLine("", "", "Telegram", 0.0, 5.0))
    }

    // ---- what is sent ---------------------------------------------------------------------------

    private class Computer : SecretDrop.Run {
        val writes = mutableListOf<Pair<String, ByteArray>>()
        override suspend fun run(command: String, stdin: ByteArray?): ExecResult {
            if (stdin == null) return ExecResult(0, "", "")
            writes += command to stdin.copyOf()
            val name = Regex("chmod 600 [^ ]*secrets'/'([^']+)'").find(command)!!.groupValues[1]
            return ExecResult(0, "${SecretDrop.MARKER}\n/home/u/.herdrdroid/secrets/$name\n${stdin.size}\n${sha256Hex(stdin)}\n600\n700\n", "")
        }
    }

    private class HermesPort(val listed: Set<String>, val reply: HermesSent = HermesSent(true, "sent")) : SecretSender.Port {
        val computer = Computer()
        val sentTexts = mutableListOf<Pair<String?, String>>()
        override fun present(t: SecretTarget) = false
        override fun bind(serverId: String) = SecretSender.Bound(computer, { null }, {}, {}, null)
        override fun isOpen(t: SecretTarget) = false
        override fun insertLive(t: SecretTarget, path: String) = error("a Hermes conversation has no message box")
        override fun appendDraft(t: SecretTarget, path: String) = error("a Hermes conversation has no draft")
        override fun hermesPresent(t: SecretTarget) = t.hermesId in listed
        override suspend fun sendHermes(t: SecretTarget, text: String): HermesSent { sentTexts += t.hermesId to text; return reply }
    }

    @Test fun theMessageToHermesHoldsOnlyThePath() = runBlocking {
        val port = HermesPort(setOf("a"))
        val bytes = secret.toByteArray()
        val o = SecretSender(port).send(hermesA, "oauth", true, bytes) as SecretOutcome.Delivered
        assertTrue(o.ok)
        assertEquals(1, port.computer.writes.size)
        assertArrayEquals("the secret goes over stdin to the computer", secret.toByteArray(), port.computer.writes[0].second)
        val (to, text) = port.sentTexts.single()
        assertEquals("a", to)
        assertEquals(hermesSecretMessage(o.path), text)
        assertTrue(text.contains(o.path))
        assertFalse("never the secret", text.contains(secret))
        assertFalse(port.computer.writes[0].first.contains(secret))
        assertFalse(secretNotice(o).contains(secret))
        assertTrue(secretNotice(o).startsWith("Saved on Mini as ${o.path} and sent to $HERMES_AGENT: Weekly plan"))
        assertTrue("zeroed after", bytes.all { it == 0.toByte() })
    }

    @Test fun aConversationGoneBeforeTheSaveGetsNothingSaved() = runBlocking {
        val port = HermesPort(setOf("b"))
        val o = SecretSender(port).send(hermesA, null, true, secret.toByteArray())
        assertTrue(o is SecretOutcome.Refused)
        assertTrue(port.computer.writes.isEmpty())
        assertTrue(port.sentTexts.isEmpty())
    }

    @Test fun aRefusedHermesSendSaysSoAndKeepsTheFile() = runBlocking {
        val port = HermesPort(setOf("a"), HermesSent(false, "that Hermes conversation is busy answering"))
        val o = SecretSender(port).send(hermesA, null, true, secret.toByteArray()) as SecretOutcome.Delivered
        assertFalse(o.ok)
        val notice = secretNotice(o)
        assertTrue(notice.contains("was not sent to $HERMES_AGENT") && notice.contains("busy answering"))
        assertFalse(notice.contains(secret))
    }

    // ---- the Hermes route uses only the reply calls ----------------------------------------------

    private fun session(id: String, source: String = "telegram", title: String = "Weekly plan") =
        HermesSession(id, title, "", 100.0, source, false, null)

    @Test fun theGatewayRouteIsResumeSubmitReceiptAndDetachOnly() = runBlocking {
        val gateway = FakeGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            val message = hermesSecretMessage("/home/u/.herdrdroid/secrets/20261130-120000-ab12cd34.txt")
            val r = chat.deliverTo(session("telegram-example"), message, attachWaitMs = 2_000, receiptWaitMs = 2_000)
            assertEquals(HermesDelivery.SENT, r.state)
            val submit = gateway.requests.single { it.first == "prompt.submit" }.second
            assertEquals("telegram-example", submit.getString("session_id"))
            assertEquals(message, submit.getString("text"))
            assertFalse(submit.getString("text").contains(secret))
            val allowed = setOf("session.list", "session.resume", "prompt.submit", "prompt.receipt", "session.detach")
            val used = gateway.requests.map { it.first }.toSet()
            assertTrue("only allowed calls, used $used", used.all { it in allowed || it.startsWith("commands.") || it.startsWith("plugin.herdr-bridge.status") || it.startsWith("session.transcript") || it.startsWith("session.events") })
            assertTrue(used.none { it.endsWith(".respond") || it.endsWith(".mark") || it.endsWith(".unmark") })
            assertEquals("released again, with no end reason", 1, gateway.requests.count { it.first == "session.detach" })
            assertFalse(gateway.requests.single { it.first == "session.detach" }.second.has("end_reason"))
        } finally {
            scope.cancel()
        }
    }

    @Test fun anOfflineGatewayIsUnavailableAndSendsNothing() = runBlocking {
        val gateway = FakeGateway().apply { failConnect = true }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            val r = chat.deliverTo(session("telegram-example"), "x", attachWaitMs = 200, receiptWaitMs = 200)
            assertEquals(HermesDelivery.UNAVAILABLE, r.state)
            assertTrue(gateway.requests.none { it.first == "prompt.submit" })
        } finally {
            scope.cancel()
        }
    }

    @Test fun aConversationThatCannotBeAttachedGetsNoMessage() = runBlocking {
        val gateway = FakeGateway(resumeAs = "someone-else")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            val r = chat.deliverTo(session("telegram-example"), "x", attachWaitMs = 300, receiptWaitMs = 300)
            assertEquals(HermesDelivery.UNAVAILABLE, r.state)
            assertTrue(gateway.requests.none { it.first == "prompt.submit" })
        } finally {
            scope.cancel()
        }
    }

    private class FakeGateway(private val resumeAs: String? = null) : HermesGatewayPort {
        override var open = false
        override var connectionIdentity: Any? = null
        override val frames = MutableSharedFlow<JSONObject>()
        val requests = mutableListOf<Pair<String, JSONObject>>()
        var failConnect = false
        override suspend fun connect() {
            if (failConnect) error("Fixture gateway went offline")
            open = true
            connectionIdentity = Any()
        }
        override fun close() { open = false; connectionIdentity = null }
        override fun respond(id: Any, result: JSONObject) = error("Send a secret must not resolve anything")
        override fun decline(id: Any, method: String) = Unit
        override suspend fun request(method: String, params: JSONObject, timeoutMs: Long): JSONObject {
            requests += method to params
            val id = params.optString("session_id")
            return when (method) {
                "session.resume" -> JSONObject().put("session_id", resumeAs ?: id).put("subscription_id", "sub-${resumeAs ?: id}")
                    .put("replay_epoch", "epoch").put("last_sequence", 10).put("execution_generation", 7).put("prompts", JSONArray())
                "prompt.submit" -> receipt(id, "queued")
                "prompt.receipt" -> receipt(id, "started")
                "session.list" -> JSONObject().put("sessions", JSONArray())
                "session.transcript" -> JSONObject().put("session_id", id).put("rows", JSONArray())
                "plugin.herdr-bridge.status" -> throw HermesError("unknown_method", -32601)
                else -> JSONObject()
            }
        }
        private fun receipt(id: String, status: String) = JSONObject().put("admission_id", "receipt-example")
            .put("ref", JSONObject().put("session_id", id)).put("status", status)
    }
}
