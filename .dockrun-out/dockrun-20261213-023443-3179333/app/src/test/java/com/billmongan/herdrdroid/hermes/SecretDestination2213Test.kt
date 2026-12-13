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
import com.billmongan.herdrdroid.herdr.hermesSessionLine
import com.billmongan.herdrdroid.herdr.secretNotice
import com.billmongan.herdrdroid.herdr.sha256Hex
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ui.secretPicks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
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
        assertEquals(hermesB, secretPicks(all, HERMES_AGENT, hermesB).target)
    }

    @Test fun theOpenPanesAgentAndSessionAreTheDefault() {
        val all = listOf(claudeMini, codexMini, claudeLab)
        val p = secretPicks(all, claudeLab.agentLabel, claudeLab)
        assertEquals("Claude", p.agent)
        assertEquals(claudeLab, p.target)
    }

    @Test fun aChosenSessionThatVanishedIsLostAndNeverReplacedByAnotherOne() {
        // codex REVIEW2213SD BLOCK 1: the 1.5 s refresh must not retarget a pending secret.
        val chosen = claudeLab
        val removed = secretPicks(listOf(claudeMini, codexMini), "Claude", chosen)
        assertNull("no fallback to another session", removed.target)
        assertTrue(removed.lost)
        assertEquals("Claude", removed.agent)
        // An agent that has no session left is still shown as the chosen one, with nothing to save to.
        val gone = secretPicks(listOf(codexMini), "Claude", chosen)
        assertNull(gone.target)
        assertTrue(gone.lost && "Claude" in gone.agents)
    }

    @Test fun aReconnectOrAReusedPaneIdIsNotTheSessionTheUserChose() {
        val chosen = SecretTarget("s1", "p1", "Mini", "Claude", pane("p1", "claude", "claude"), connection = "conn-1")
        // The same list entry, same connection and occupant: kept (the very object the user chose).
        val same = SecretTarget("s1", "p1", "Mini", "Claude", pane("p1", "claude", "claude"), connection = "conn-1")
        assertSame(chosen, secretPicks(listOf(same), "Claude", chosen).target)
        // The server reconnected: a new connection under the same key.
        val reconnected = SecretTarget("s1", "p1", "Mini", "Claude", pane("p1", "claude", "claude"), connection = "conn-2")
        assertNull(secretPicks(listOf(reconnected), "Claude", chosen).target)
        assertTrue(secretPicks(listOf(reconnected), "Claude", chosen).lost)
        // The pane id now holds another process (another terminal id): not the same occupant.
        val reused = SecretTarget("s1", "p1", "Mini", "Claude", pane("p1", "claude", "claude").copy(terminalId = "t-other"), connection = "conn-1")
        assertNull(secretPicks(listOf(reused), "Claude", chosen).target)
        // A Hermes conversation on a reconnected gateway.
        val h1 = SecretTarget("s1", "hermes:a", "Mini", "Weekly plan", null, "c", hermesId = "a", hermesGateway = "g1")
        val h2 = SecretTarget("s1", "hermes:a", "Mini", "Weekly plan", null, "c", hermesId = "a", hermesGateway = "g2")
        assertSame(h1, secretPicks(listOf(h1.copy()), HERMES_AGENT, h1).target)
        assertNull(secretPicks(listOf(h2), HERMES_AGENT, h1).target)
    }

    @Test fun anExplicitChoiceStaysWhenTheListReordersAndAnAgentSwitchStartsAFreshChoice() {
        val all = listOf(codexMini, claudeLab, claudeMini)
        assertSame(claudeLab, secretPicks(all, "Claude", claudeLab).target)
        // Nothing chosen yet: the agent's first session (the dialog pins it at once).
        assertEquals("Codex", secretPicks(all, "Codex", null).agent)
        assertEquals("Claude", secretPicks(listOf(claudeMini, codexMini), "Grok", null).agent)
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
        assertEquals("the whole message is the saved file's path and nothing else", o.path, text)
        assertEquals("/home/u/.herdrdroid/secrets/" + o.path.substringAfterLast('/'), text)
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

    // ---- the Hermes route: its own attachment, only the reply calls, only the path ----------------

    private val path = "/home/u/.herdrdroid/secrets/20261130-120000-ab12cd34.txt"
    private val allowed = setOf("session.list", "session.resume", "prompt.submit", "prompt.receipt", "session.detach", "prompt.cancel")

    private fun <T> withChat(gateway: FakeGateway, body: suspend (HermesChat) -> T): T {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            return runBlocking { body(chat) }
        } finally {
            scope.cancel()
        }
    }

    @Test fun theGatewayRouteIsListResumeSubmitReceiptAndDetachWithOnlyThePath() {
        val gateway = FakeGateway()
        withChat(gateway) { chat ->
            val gw = chat.gatewayConnection!!
            val r = chat.deliverTo("telegram-example", gw, path, attachWaitMs = 2_000, receiptWaitMs = 2_000)
            assertEquals(HermesDelivery.SENT, r.state)
            val submit = gateway.requests.single { it.first == "prompt.submit" }.second
            assertEquals("telegram-example", submit.getString("session_id"))
            assertEquals("the submission is exactly the path, with no wrapper or instructions", path, submit.getString("text"))
            assertFalse(submit.getString("text").contains(secret))
            val used = gateway.requests.map { it.first }.toSet()
            assertTrue("only allowed calls, used $used", used.all { it in allowed || it.startsWith("commands.") || it.startsWith("plugin.herdr-bridge.status") })
            assertTrue(used.none { it.endsWith(".respond") || it.endsWith(".mark") || it.endsWith(".unmark") })
            val detach = gateway.requests.single { it.first == "session.detach" }.second
            assertEquals("released exactly its own subscription", "sub-telegram-example", detach.getString("subscription_id"))
            assertFalse("no end reason", detach.has("end_reason"))
        }
    }

    @Test fun deliveryLeavesTheAppsOwnChatAsItWas() {
        // codex REVIEW2213SD BLOCK 4: no shared-chat open, no returnToPane, no running reset.
        val gateway = FakeGateway()
        withChat(gateway) { chat ->
            val phase = chat.phase
            val sessionBefore = chat.externalSession
            val submissionBefore = chat.currentSubmission
            val running = chat.running
            chat.deliverTo("telegram-example", chat.gatewayConnection!!, path, attachWaitMs = 2_000, receiptWaitMs = 2_000)
            assertEquals(phase, chat.phase)
            assertEquals(sessionBefore, chat.externalSession)
            assertNull(chat.externalSession)
            assertEquals(submissionBefore, chat.currentSubmission)
            assertEquals(running, chat.running)
        }
    }

    @Test fun anotherConversationOpenInTheAppIsNotDetachedOrChanged() {
        val gateway = FakeGateway()
        withChat(gateway) { chat ->
            chat.open(session("other-conversation"))
            val open = chat.externalSession
            assertEquals("other-conversation", open?.id)
            val r = chat.deliverTo("telegram-example", chat.gatewayConnection!!, path, attachWaitMs = 2_000, receiptWaitMs = 2_000)
            assertEquals(HermesDelivery.SENT, r.state)
            assertEquals("the user's open conversation is kept", "other-conversation", chat.externalSession?.id)
            assertEquals("only the delivery's own subscription was released", listOf("sub-telegram-example"),
                gateway.requests.filter { it.first == "session.detach" }.map { it.second.getString("subscription_id") })
        }
    }

    @Test fun cancellationDuringTheReceiptStillReleasesTheDeliverysAttachment() {
        val gateway = FakeGateway().apply { hangOnSubmit = true }
        withChat(gateway) { chat ->
            val job = CoroutineScope(Dispatchers.Default).launch {
                chat.deliverTo("telegram-example", chat.gatewayConnection!!, path, attachWaitMs = 2_000, receiptWaitMs = 2_000)
            }
            withTimeout(5_000) { while (gateway.requests.none { it.first == "prompt.submit" }) delay(10) }
            job.cancelAndJoin()
            assertEquals(1, gateway.requests.count { it.first == "session.detach" })
        }
    }

    @Test fun aBusyConversationGetsNothingWhetherTheListOrTheAttachSaysSo() {
        // codex REVIEW2213SD BLOCK 3: running is read from the gateway for this exact conversation, not the shared flag.
        for (variant in listOf("list-before", "resume", "list-after")) {
            val gateway = FakeGateway().apply {
                when (variant) {
                    "list-before" -> running = mutableSetOf("telegram-example")
                    "resume" -> resumeRunning = true
                    else -> runningAfterAttach = true   // idle at the first check, running by the second (a change between check and admission)
                }
            }
            withChat(gateway) { chat ->
                val r = chat.deliverTo("telegram-example", chat.gatewayConnection!!, path, attachWaitMs = 500, receiptWaitMs = 500)
                assertEquals(variant, HermesDelivery.UNAVAILABLE, r.state)
                assertTrue(variant, r.why.orEmpty().contains("busy"))
                assertTrue(variant, gateway.requests.none { it.first == "prompt.submit" })
                if (variant != "list-before") assertEquals(variant, 1, gateway.requests.count { it.first == "session.detach" })
            }
        }
    }

    @Test fun aPathThatHermesQueuedBehindARunningTurnIsNotCountedAsDelivered() {
        val gateway = FakeGateway().apply { receiptStatus = "queued" }
        withChat(gateway) { chat ->
            val r = chat.deliverTo("telegram-example", chat.gatewayConnection!!, path, attachWaitMs = 2_000, receiptWaitMs = 2_000)
            assertEquals(HermesDelivery.QUEUED, r.state)
            assertFalse(r.delivered)
            assertTrue(r.why.orEmpty().contains("queued"))
        }
    }

    @Test fun aConversationNotPositivelyReportedIdleAndAttachedGetsNothing() {
        // codex REREVIEW2213SD 6fa5c432 BLOCK 1: a missing session, a missing or malformed running state, or a feed without sessions.
        val variants = listOf<Pair<String, FakeGateway.() -> Unit>>(
            "session absent after attach" to { omitTargetAfterAttach = true },
            "running field missing in the feed" to { omitRunningFlag = true },
            "feed malformed" to { malformedFeed = true },
            "attach reply has no running state" to { resumeOmitsRunning = true },
        )
        for ((name, setup) in variants) {
            val gateway = FakeGateway().apply(setup)
            withChat(gateway) { chat ->
                val r = chat.deliverTo("telegram-example", chat.gatewayConnection!!, path, attachWaitMs = 500, receiptWaitMs = 500)
                assertEquals(name, HermesDelivery.UNAVAILABLE, r.state)
                assertTrue(name, gateway.requests.none { it.first == "prompt.submit" })
                assertEquals(name, 1, gateway.requests.count { it.first == "session.detach" })
            }
        }
    }

    @Test fun aCancelReceiptThatDoesNotProveWithdrawalNeverClaimsIt() {
        for (outcome in listOf("completed", "interrupted", "steered", null)) {
            val gateway = FakeGateway().apply { receiptStatus = "queued"; cancelOutcome = outcome }
            withChat(gateway) { chat ->
                val r = chat.deliverTo("telegram-example", chat.gatewayConnection!!, path, attachWaitMs = 2_000, receiptWaitMs = 2_000)
                assertEquals(outcome, HermesDelivery.QUEUED, r.state)
                assertFalse(outcome, r.why.orEmpty().contains("withdrawn"))
                assertTrue(outcome, r.why.orEmpty().contains("may have received the path"))
            }
        }
    }

    @Test fun aPathAdmittedBehindATurnThatJustStartedIsWithdrawnNotLeftQueued() {
        val gateway = FakeGateway().apply { receiptStatus = "queued" }
        withChat(gateway) { chat ->
            val r = chat.deliverTo("telegram-example", chat.gatewayConnection!!, path, attachWaitMs = 2_000, receiptWaitMs = 2_000)
            assertEquals(HermesDelivery.QUEUED, r.state)
            assertTrue(r.why.orEmpty().contains("withdrawn"))
            val cancel = gateway.requests.single { it.first == "prompt.cancel" }.second
            assertEquals("telegram-example", cancel.getString("session_id"))
            assertEquals("receipt-example", cancel.getString("admission_id"))
            // A started turn is never cancelled (that would interrupt it).
        }
        val ok = FakeGateway()
        withChat(ok) { chat ->
            chat.deliverTo("telegram-example", chat.gatewayConnection!!, path, attachWaitMs = 2_000, receiptWaitMs = 2_000)
            assertTrue(ok.requests.none { it.first == "prompt.cancel" })
        }
    }

    @Test fun aMismatchedAttachmentIsDetachedWithTheSessionAndSubscriptionActuallyAttached() {
        val gateway = FakeGateway(resumeAs = "someone-else")
        withChat(gateway) { chat ->
            chat.deliverTo("telegram-example", chat.gatewayConnection!!, path, attachWaitMs = 300, receiptWaitMs = 300)
            val detach = gateway.requests.single { it.first == "session.detach" }.second
            assertEquals("someone-else", detach.getString("session_id"))
            assertEquals("sub-someone-else", detach.getString("subscription_id"))
        }
    }

    @Test fun onlyAPathTheGatewayReadsAsPlainTextIsSent() {
        // gateway/platforms/event.py get_command: a first word holding a second "/" is a file path, never a command.
        assertTrue(hermesLiteralPath(path))
        assertTrue(hermesLiteralPath("/home/u/My Folder/a b.txt"))
        for (bad in listOf("/tmp", "/clear", "/new now", " /home/u/x", "relative/x", "./x", "//", "")) assertFalse(bad, hermesLiteralPath(bad))
        val gateway = FakeGateway()
        withChat(gateway) { chat ->
            val r = chat.deliverTo("telegram-example", chat.gatewayConnection!!, "/tmp", attachWaitMs = 300, receiptWaitMs = 300)
            assertEquals(HermesDelivery.UNAVAILABLE, r.state)
            assertTrue("nothing reaches the gateway", gateway.requests.none { it.first == "prompt.submit" || it.first == "session.resume" })
        }
    }

    @Test fun aGatewayThatReconnectedIsNotTheOneTheConversationWasChosenOn() {
        val gateway = FakeGateway()
        withChat(gateway) { chat ->
            val r = chat.deliverTo("telegram-example", Any(), path, attachWaitMs = 200, receiptWaitMs = 200)
            assertEquals(HermesDelivery.UNAVAILABLE, r.state)
            assertTrue(gateway.requests.none { it.first == "prompt.submit" || it.first == "session.resume" })
        }
    }

    @Test fun aConversationGoneAfterTheUploadIsNotSentTheMovedPath() = runBlocking {
        // codex REVIEW2213SD BLOCK 2: the id and gateway are bound before the upload and checked again after it.
        val port = object : SecretSender.Port {
            val computer = Computer()
            var calls = 0
            val sent = mutableListOf<String>()
            override fun present(t: SecretTarget) = false
            override fun bind(serverId: String) = SecretSender.Bound(computer, { null }, {}, {}, null)
            override fun isOpen(t: SecretTarget) = false
            override fun insertLive(t: SecretTarget, path: String) = error("no message box")
            override fun appendDraft(t: SecretTarget, path: String) = error("no draft")
            override fun hermesPresent(t: SecretTarget) = ++calls <= 2   // before, then inside the bound section; gone after the upload
            override suspend fun sendHermes(t: SecretTarget, text: String): HermesSent { sent += text; return HermesSent(true, "sent") }
        }
        val o = SecretSender(port).send(hermesA, null, true, secret.toByteArray()) as SecretOutcome.Delivered
        assertFalse(o.ok)
        assertTrue(o.detail.contains("changed"))
        assertTrue("the file was saved", port.computer.writes.size == 1)
        assertTrue("nothing was sent to the changed conversation", port.sent.isEmpty())
    }

    @Test fun anOfflineGatewayIsUnavailableAndSendsNothing() {
        val gateway = FakeGateway().apply { failConnect = true }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            val r = runBlocking { chat.deliverTo("telegram-example", Any(), path, attachWaitMs = 200, receiptWaitMs = 200) }
            assertEquals(HermesDelivery.UNAVAILABLE, r.state)
            assertTrue(gateway.requests.none { it.first == "prompt.submit" })
        } finally {
            scope.cancel()
        }
    }

    @Test fun aConversationThatCannotBeAttachedGetsNoMessage() {
        val gateway = FakeGateway(resumeAs = "someone-else")
        withChat(gateway) { chat ->
            val r = chat.deliverTo("telegram-example", chat.gatewayConnection!!, path, attachWaitMs = 300, receiptWaitMs = 300)
            assertEquals(HermesDelivery.UNAVAILABLE, r.state)
            assertTrue(gateway.requests.none { it.first == "prompt.submit" })
            assertEquals("the unexpected subscription is still released", 1, gateway.requests.count { it.first == "session.detach" })
        }
    }

    private fun session(id: String, source: String = "telegram", title: String = "Weekly plan") =
        HermesSession(id, title, "", 100.0, source, false, null)

    private class FakeGateway(private val resumeAs: String? = null) : HermesGatewayPort {
        override var open = false
        override var connectionIdentity: Any? = null
        override val frames = MutableSharedFlow<JSONObject>()
        private val recordedRequests = mutableListOf<Pair<String, JSONObject>>()
        val requests: List<Pair<String, JSONObject>>
            get() = synchronized(recordedRequests) { recordedRequests.toList() }
        var failConnect = false
        var running = mutableSetOf<String>()
        var resumeRunning = false
        var runningAfterAttach = false
        var hangOnSubmit = false
        var receiptStatus = "started"
        var cancelOutcome: String? = "cancelled"
        var omitTargetAfterAttach = false
        var omitRunningFlag = false
        var malformedFeed = false
        var resumeOmitsRunning = false
        var submitStatus = "queued"
        private var attached = false
        override suspend fun connect() {
            if (failConnect) error("Fixture gateway went offline")
            open = true
            connectionIdentity = Any()
        }
        override fun close() { open = false; connectionIdentity = null }
        override fun respond(id: Any, result: JSONObject) = error("Send a secret must not resolve anything")
        override fun decline(id: Any, method: String) = Unit
        override suspend fun request(method: String, params: JSONObject, timeoutMs: Long): JSONObject {
            synchronized(recordedRequests) { recordedRequests += method to params }
            val id = params.optString("session_id")
            return when (method) {
                "session.resume" -> {
                    attached = true
                    JSONObject().put("session_id", resumeAs ?: id).put("subscription_id", "sub-${resumeAs ?: id}")
                        .put("replay_epoch", "epoch").put("last_sequence", 10).put("execution_generation", 7).put("prompts", JSONArray())
                        .also { if (!resumeOmitsRunning) it.put("running", resumeRunning) }
                }
                "prompt.submit" -> { if (hangOnSubmit) kotlinx.coroutines.awaitCancellation(); receipt(id, submitStatus) }
                "prompt.cancel" -> receipt(id, "terminal").also { if (cancelOutcome != null) it.put("outcome", cancelOutcome) }
                "prompt.receipt" -> receipt(id, receiptStatus)
                "session.list" -> {
                    val rows = JSONArray()
                    val busy = running + (if (runningAfterAttach && attached) setOf("telegram-example") else emptySet())
                    busy.forEach { rows.put(JSONObject().put("session_id", it).put("source", "telegram").put("running", true)) }
                    if ("telegram-example" !in busy && !(omitTargetAfterAttach && attached)) {
                        rows.put(JSONObject().put("session_id", "telegram-example").put("source", "telegram")
                            .also { if (!omitRunningFlag) it.put("running", false) })
                    }
                    if (malformedFeed && attached) JSONObject().put("oops", true) else JSONObject().put("sessions", rows)
                }
                "session.transcript" -> JSONObject().put("session_id", id).put("rows", JSONArray())
                "plugin.herdr-bridge.status" -> throw HermesError("unknown_method", -32601)
                else -> JSONObject()
            }
        }
        private fun receipt(id: String, status: String) = JSONObject().put("admission_id", "receipt-example")
            .put("ref", JSONObject().put("session_id", id)).put("status", status)
    }
}
