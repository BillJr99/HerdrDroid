package com.billmongan.herdrdroid.hermes

import com.billmongan.herdrdroid.pollQuestions
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.12 (the user, 2026-11-28): a Telegram conversation of Hermes waited on an approval ("choices: once,
 * deny, session, always") while the Hermes pane sat idle, and the app showed it nowhere. The prompts of
 * Hermes's messaging conversations are read from the gateway as the herdr Telegram pane reads them and
 * answered only through the reviewed path: bridge gate, fresh attach, same prompt, mark, respond, unmark
 * unless resolved, detach. Demo content only.
 */
class HermesGatewayPrompts2212Test {
    private val sid = "demo-telegram-session"
    private val command = "execute_code <<'PY'\nprint('demo')\nPY"

    private fun approval(gen: Int = 7, cmd: String = command, choices: List<String> = listOf("once", "deny", "session", "always")) =
        JSONObject().put("kind", "approval").put("prompt_id", "p-1").put("execution_generation", gen)
            .put("command", cmd).put("description", "execute_code script execution.").put("choices", JSONArray(choices))

    private fun clarify(multi: Boolean = false) = JSONObject().put("kind", "clarify").put("prompt_id", "q-1").put("execution_generation", 7)
        .put("question", "Which list should it go in?").put("choices", JSONArray(listOf("Notifications", "Updates ***")))
        .put("multi_select", multi)

    private fun snapshot(vararg prompts: JSONObject, session: String = sid) = JSONObject().put("session_id", session)
        .put("subscription_id", "sub-1").put("running", true).put("prompts", JSONArray(prompts.toList()))

    private val activeList = JSONObject().put("sessions", JSONArray(listOf(
        JSONObject().put("id", "local-pane").put("session_key", "local-pane").put("status", "idle").put("source", "cli"),
        JSONObject().put("id", sid).put("session_key", sid).put("status", "waiting").put("source", "telegram"),
        JSONObject().put("id", "demo-cron").put("session_key", "demo-cron").put("status", "waiting").put("source", "cron"),
        JSONObject().put("id", "demo-discord").put("session_key", "demo-discord").put("status", "working").put("source", "discord"),
    )))

    private val bridgeOk = JSONObject().put("plugin", "herdr-bridge").put("interface", 2).put("outside_answers", true).put("mark_tokens", true)

    private class Fake(val onRequest: suspend (String, JSONObject) -> JSONObject) : HermesGatewayPort {
        override var open = true
        override val frames = MutableSharedFlow<JSONObject>(extraBufferCapacity = 8)
        val requests = mutableListOf<Pair<String, JSONObject>>()
        val methods get() = requests.map { it.first }
        var connections = 0
        var closes = 0
        var onConnect: suspend () -> Unit = {}
        override suspend fun connect() {
            connections++
            open = true
            frames.tryEmit(JSONObject().put("id", "viewer-request").put("method", "fixture.request"))
            onConnect()
        }
        override suspend fun request(method: String, params: JSONObject, timeoutMs: Long): JSONObject {
            requests += method to params
            return onRequest(method, params)
        }
        override fun respond(id: Any, result: JSONObject) { error("no server-request answers here") }
        override fun decline(id: Any, method: String) { error("no declines here") }
        override fun close() { closes++; open = false }
    }

    private fun gateway(snap: JSONObject = snapshot(approval()), status: JSONObject? = bridgeOk,
        markToken: ((JSONObject) -> String?)? = null, respondStatus: String = "resolved") = Fake { method, params ->
        when (method) {
            "session.active_list" -> activeList
            "session.resume" -> snap
            "session.detach" -> JSONObject()
            BRIDGE_STATUS -> status ?: throw HermesError("unknown method", errorKind = "unknown_method")
            BRIDGE_MARK -> JSONObject().put("marked", true).put("ttl_s", 15).put("token", markToken?.invoke(params) ?: params.getString("token"))
            BRIDGE_UNMARK -> JSONObject().put("unmarked", true)
            "approval.respond", "clarify.respond" -> JSONObject().put("status", respondStatus).put("prompt_id", params.getString("prompt_id"))
            else -> error("unexpected $method")
        }
    }

    private fun shownApproval(): GatewayPrompt = runBlocking {
        readGatewayPrompts(gateway(), HermesLiveState.fromResult(activeList)).single()
    }

    @Test(expected = kotlinx.coroutines.CancellationException::class)
    fun cancelledResumeIsNotAnAnswerFailure() = runBlocking {
        val gw = Fake { method, _ ->
            check(method == "session.resume")
            throw kotlinx.coroutines.CancellationException("resume cancelled")
        }
        answerGatewayPrompt(gw, shownApproval(), "deny")
        Unit
    }

    @Test fun lateReplyIsDetachedOnceAndNeverPolledTwice() = runTest {
        var resumes = 0
        val gw = Fake { method, _ ->
            when (method) {
                "session.active_list" -> activeList
                "session.resume" -> {
                    if (++resumes == 1) delay(25_000)
                    snapshot(approval())
                }
                else -> JSONObject()
            }
        }
        val observer = HermesGatewayPromptObserver(gw)
        observer.read()
        observer.read()
        assertEquals(1, resumes)
        advanceTimeBy(25_001 - testScheduler.currentTime)
        assertEquals(1, gw.methods.count { it == "session.detach" })
        assertEquals(sid, observer.read()!!.prompts.single().sessionId)
        assertEquals(2, resumes)
        observer.close()
    }

    @Test fun failedDetachDoesNotLoseTheSnapshot() = checkDetach(false)

    @Test fun stalledDetachDoesNotDelayTheSnapshot() = checkDetach(true)

    private fun checkDetach(stalled: Boolean) = runTest {
        val gw = Fake { method, _ ->
            when (method) {
                "session.active_list" -> activeList
                "session.resume" -> { delay(55); snapshot(approval()) }
                else -> if (stalled) kotlinx.coroutines.awaitCancellation() else error("detach failed")
            }
        }
        val observer = HermesGatewayPromptObserver(gw)
        val cards = observer.read()!!.prompts
        assertEquals(55L, testScheduler.currentTime)
        assertEquals(sid, cards.single().sessionId)
        if (stalled) {
            observer.read(cards)
            assertEquals(1, gw.methods.count { it == "session.resume" })
            advanceTimeBy(3_001)
        }
        assertFalse(gw.open)
        observer.close()
    }

    @Test fun repeatedFailuresAndPendingReadsLogOnlyTransitions() = runTest {
        var attempt = 0
        val gw = Fake { method, _ ->
            when (method) {
                "session.active_list" -> activeList
                "session.resume" -> {
                    if (++attempt <= 2) error("invented")
                    if (attempt == 3) delay(25_000)
                    snapshot(approval())
                }
                else -> JSONObject()
            }
        }
        val observer = HermesGatewayPromptObserver(gw)
        val log = com.billmongan.herdrdroid.diag.DiagLog
        log.clear()
        observer.read()
        val failure = log.text()
        assertTrue(failure.contains("resume skipped=1"))
        repeat(5) { observer.read() }
        assertEquals(failure, log.text())
        advanceTimeBy(15_001)
        observer.read()
        assertTrue(log.text().contains("resume recovered"))
        observer.close()
    }

    @Test fun aViewerWithoutAReplyExpiresWithItsSocket() = runTest {
        val gw = Fake { method, _ ->
            if (method == "session.active_list") activeList else kotlinx.coroutines.awaitCancellation()
        }
        val observer = HermesGatewayPromptObserver(gw)
        assertTrue(observer.read()!!.prompts.isEmpty())
        assertEquals(10_000L, testScheduler.currentTime)
        assertTrue(gw.open)
        advanceTimeBy(50_001)
        assertFalse(gw.open)
        assertEquals(1, gw.closes)
        observer.close()
    }

    @Test fun unchangedFastPollsAreSilent() = runTest {
        val observer = HermesGatewayPromptObserver(gateway())
        val log = com.billmongan.herdrdroid.diag.DiagLog
        val initial = checkNotNull(observer.read()).prompts
        log.clear()
        val before = log.text()
        repeat(100) { observer.read(initial) }
        assertEquals(before, log.text())
        observer.close()
    }

    @Test fun returningInterruptsAnUnfinishedAttach() = runTest {
        val gw = gateway()
        gw.open = false
        gw.onConnect = { if (gw.connections == 1) delay(45_000) }
        val observer = HermesGatewayPromptObserver(gw)
        val wake = androidx.compose.runtime.mutableStateOf(0L)
        var cards = emptyList<GatewayPrompt>()
        val poll = pollQuestions({ 15_000L }, { throw it }, { wake.value }) {
            observer.read { cards = it }
        }
        try {
            runCurrent()
            observer.pause(this)
            observer.resume()
            wake.value++
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            advanceTimeBy(2_000)
            assertEquals(2, gw.connections)
            assertEquals(sid, cards.single().sessionId)
        } finally {
            poll.cancel()
            observer.close()
        }
    }

    @Test fun threeWaitingSessionsShareOneTimeoutWindow() = runTest {
        val states = (1..3).map { HermesLiveState("demo-$it", "waiting", "demo-$it", "telegram") }
        val gw = Fake { method, params ->
            if (method == "session.detach") JSONObject() else {
                val id = params.getString("session_id")
                delay(if (id == "demo-1") 30_000 else 100)
                snapshot(approval(), session = id)
            }
        }
        val arrivals = mutableMapOf<String, Long>()
        val got = readGatewayPrompts(gw, states) { cards ->
            cards.forEach { arrivals.putIfAbsent(it.sessionId, testScheduler.currentTime) }
        }
        assertEquals(mapOf("demo-2" to 100L, "demo-3" to 100L), arrivals)
        assertEquals(10_000L, testScheduler.currentTime)
        assertEquals(listOf("demo-2", "demo-3"), got.map { it.sessionId })
        assertEquals(2, gw.methods.count { it == "session.detach" })
    }

    @Test fun aTransientListFailureKeepsTheSocketAndLogsOnlyTheClass() = runTest {
        var fail = true
        val gw = Fake { method, _ ->
            when (method) {
                "session.active_list" -> if (fail) error("invented payload") else activeList
                "session.resume" -> snapshot(approval())
                else -> JSONObject()
            }
        }
        val observer = HermesGatewayPromptObserver(gw)
        val log = com.billmongan.herdrdroid.diag.DiagLog
        log.clear()
        var cards = listOf(shownApproval())
        observer.read(cards) { cards = it }
        assertTrue(cards.single().checking)
        assertEquals(GatewayAnswer.REFUSED, answerGatewayPrompt(gw, cards.single(), "once"))
        assertEquals(listOf("session.active_list"), gw.methods)
        assertTrue(gw.open)
        assertTrue(log.text().contains("IllegalStateException"))
        assertFalse(log.text().contains("invented payload"))
        fail = false
        observer.read(cards) { cards = it }
        assertEquals(sid, cards.single().sessionId)
        assertFalse(cards.single().checking)
    }

    @Test fun backgroundAndLockReuseOneSlowAttachAndExpireAfterOneMinute() = runTest {
        var pending = true
        val gw = Fake { method, _ ->
            when (method) {
                "session.active_list" -> activeList
                "session.resume" -> if (pending) snapshot(approval()) else snapshot()
                else -> JSONObject()
            }
        }
        gw.open = false
        gw.onConnect = { delay(4_000) }
        val observer = HermesGatewayPromptObserver(gw)
        var cards = observer.read()!!.prompts
        assertEquals(4_000L, testScheduler.currentTime)
        observer.pause(this)
        cards = cards.map { it.copy(checking = true) }
        advanceTimeBy(5_000)
        observer.pause(this)
        pending = false
        assertNull(observer.read())
        assertTrue(cards.single().checking)
        observer.resume()
        observer.read(cards) { cards = it }
        assertTrue(cards.isEmpty())
        assertEquals(9_000L, testScheduler.currentTime)
        assertEquals(1, gw.connections)
        observer.pause(this)
        advanceTimeBy(59_999)
        assertTrue(gw.open)
        advanceTimeBy(1)
        runCurrent()
        assertFalse(gw.open)
        observer.resume()
        observer.read()
        assertEquals(2, gw.connections)
        assertEquals(73_000L, testScheduler.currentTime)
        observer.close()
    }

    @Test fun onlyTheFailedSessionKeepsItsPreviousCard() = runTest {
        val previous = shownApproval()
        val states = listOf(HermesLiveState(sid, "waiting", sid, "telegram"), HermesLiveState("other", "waiting", "other", "telegram"))
        val gw = Fake { method, params ->
            if (method == "session.detach") JSONObject()
            else if (params.getString("session_id") == sid) error("invented payload")
            else snapshot(approval(), session = "other")
        }
        val cards = readGatewayPrompts(gw, states, previous = listOf(previous))
        assertEquals(listOf(previous.copy(checking = true), previous.copy(sessionId = "other")), cards)
        assertTrue(com.billmongan.herdrdroid.diag.DiagLog.text().contains("resume skipped=1"))
    }

    @Test fun theLiveListSaysWhichMessagingConversationWaits() {
        val states = HermesLiveState.fromResult(activeList)
        assertEquals(listOf(sid, "local-pane", "demo-cron", "demo-discord").sorted(), states.mapNotNull { it.id }.sorted())
        assertEquals(listOf(sid), waitingMessagingSessions(states).map { it.id })
        assertTrue(isHermesMessagingSource("telegram") && isHermesMessagingSource("Discord"))
        assertFalse(isHermesMessagingSource("cli") || isHermesMessagingSource("tui") || isHermesMessagingSource("") || isHermesMessagingSource(null))
    }

    @Test fun aWaitingTelegramApprovalIsReadWithAllFourChoicesAndTheAttachIsHandedBack() = runBlocking {
        val gw = gateway()
        val prompts = readGatewayPrompts(gw, HermesLiveState.fromResult(activeList))
        val p = prompts.single()
        assertEquals("approval", p.kind)
        assertEquals(sid, p.sessionId)
        assertEquals("Telegram", p.sourceLabel)
        assertEquals(command, p.command)
        assertEquals(7, p.generation)
        assertEquals(listOf("once", "deny", "session", "always"), p.allowedChoices)
        assertEquals(listOf("Approve once", "Deny", "Approve for this session", "Always approve"), p.allowedChoices.map(::gatewayChoiceLabel))
        assertEquals(listOf("session.resume", "session.detach"), gw.methods)
        val resume = gw.requests[0].second
        assertEquals(sid, resume.getString("session_id"))
        assertTrue(resume.getBoolean("omit_messages"))
        assertEquals("sub-1", gw.requests[1].second.getString("subscription_id"))
        // Only the waiting messaging conversation is read: nothing for the idle pane, cron or a working chat.
        assertEquals(1, gw.requests.count { it.first == "session.resume" })
    }

    @Test fun aSnapshotOfAnotherSessionGivesNoCardAndIsDetached() = runBlocking {
        val gw = gateway(snapshot(approval(), session = "someone-else"))
        assertTrue(readGatewayPrompts(gw, HermesLiveState.fromResult(activeList)).isEmpty())
        assertEquals("session.detach", gw.methods.last())
        assertNull(gatewayPromptsFromSnapshot(snapshot(approval()).put("subscription_id", ""), sid, "telegram"))
    }

    @Test fun aCommandTooLongToShowWholeMayOnlyBeDenied() {
        val p = checkNotNull(gatewayPromptsFromSnapshot(snapshot(approval(cmd = "x".repeat(GATEWAY_MAX_COMMAND_SHOWN + 1))), sid, "telegram")).single()
        assertEquals(listOf("deny"), p.allowedChoices)
        val narrowed = checkNotNull(gatewayPromptsFromSnapshot(snapshot(approval(choices = listOf("once", "deny"))), sid, "telegram")).single()
        assertEquals(listOf("once", "deny"), narrowed.allowedChoices)
    }

    @Test fun approveOnceMarksThenAnswersExactlyThatPrompt() = runBlocking {
        val shown = shownApproval()
        val gw = gateway()
        assertEquals(GatewayAnswer.RESOLVED, answerGatewayPrompt(gw, shown, "once", token = "demo-token-0001"))
        assertEquals(listOf("session.resume", BRIDGE_STATUS, BRIDGE_MARK, "approval.respond", "session.detach"), gw.methods)
        val mark = gw.requests.first { it.first == BRIDGE_MARK }.second
        assertEquals("herdrdroid", mark.getString("surface"))
        assertEquals("once", mark.getString("choice"))
        assertEquals("demo-token-0001", mark.getString("token"))
        assertEquals("p-1", mark.getString("prompt_id"))
        assertEquals(7, mark.getInt("execution_generation"))
        val respond = gw.requests.first { it.first == "approval.respond" }.second
        assertEquals(setOf("session_id", "execution_generation", "prompt_id", "choice"), respond.keys().asSequence().toSet())
        assertEquals("once", respond.getString("choice"))
        assertEquals(7, respond.getInt("execution_generation"))
    }

    @Test fun sessionAndAlwaysGoOnlyWithTheirPhraseTyped() = runBlocking {
        val shown = shownApproval()
        for ((choice, phrase) in listOf("session" to CONFIRM_SESSION_PHRASE, "always" to CONFIRM_ALWAYS_PHRASE)) {
            for (typed in listOf(null, "", "yes", "approve")) {
                val gw = gateway()
                assertEquals("$choice/$typed", GatewayAnswer.REFUSED, answerGatewayPrompt(gw, shown, choice, confirmed = typed))
                assertTrue("$choice/$typed sends nothing", gw.requests.isEmpty())
            }
            val gw = gateway()
            assertEquals(choice, GatewayAnswer.RESOLVED, answerGatewayPrompt(gw, shown, choice, confirmed = " ${phrase.uppercase()} "))
            assertEquals(choice, gw.requests.first { it.first == "approval.respond" }.second.getString("choice"))
        }
        assertNull(confirmPhraseFor("once"))
        assertNull(confirmPhraseFor("deny"))
    }

    @Test fun withoutTheBridgeNothingIsAnswered() = runBlocking {
        val shown = shownApproval()
        for (status in listOf(null, JSONObject().put("interface", 1).put("outside_answers", true).put("mark_tokens", true),
            JSONObject(bridgeOk.toString()).put("mark_tokens", false))) {
            val gw = gateway(status = status)
            assertEquals(GatewayAnswer.NO_BRIDGE, answerGatewayPrompt(gw, shown, "deny"))
            assertEquals(listOf("session.resume", BRIDGE_STATUS, "session.detach"), gw.methods)
        }
    }

    @Test fun aChangedOrSettledPromptIsNotAnswered() = runBlocking {
        val shown = shownApproval()
        for (snap in listOf(snapshot(approval(cmd = "rm -r demo")), snapshot(approval(gen = 8)),
            snapshot().apply { remove("prompts") }, snapshot().put("prompts", JSONArray().put("invalid")))) {
            val gw = gateway(snap)
            assertEquals(GatewayAnswer.CHANGED, answerGatewayPrompt(gw, shown, "once"))
            assertFalse(BRIDGE_MARK in gw.methods || "approval.respond" in gw.methods)
            assertEquals("session.detach", gw.methods.last())
        }
    }

    /** 2.3.4: a prompt that differs says in plain words what is different. */
    @Test fun aChangedPromptSaysWhatIsDifferent() {
        val shown = shownApproval()
        fun note(vararg now: GatewayPrompt) = gatewayChangedNote(shown, now.toList())
        val again = "Nothing was sent. Read it again."
        assertEquals("The command is different now. $again", note(shown.copy(command = "rm -r demo")))
        assertEquals("The question is different now. $again", note(shown.copy(description = "Other.")))
        assertEquals("The options are different now. $again", note(shown.copy(choices = listOf("once"))))
        for (now in listOf(emptyArray(), arrayOf(shown.copy(generation = 8)), arrayOf(shown.copy(promptId = "p-2", command = "ls"))))
            assertEquals(GatewayAnswer.CHANGED.note, note(*now))
    }

    @Test fun aFirstTapConnectsAnswersAndClosesWithNoOpenChat() = runBlocking {
        val gw = gateway().apply { open = false }
        assertEquals(GatewayAnswer.RESOLVED, answerGatewayPromptFromCard(gw, shownApproval(), "deny", null, null) { true })
        assertEquals(1, gw.connections)
        assertEquals(1, gw.closes)
        assertEquals(listOf("session.resume", BRIDGE_STATUS, BRIDGE_MARK, "approval.respond", "session.detach"), gw.methods)
    }

    @Test fun aReplacedConnectionAfterConnectSendsNoRequests() = runBlocking {
        var current = true
        val gw = gateway().apply { onConnect = { current = false } }
        assertEquals(GatewayAnswer.REFUSED, answerGatewayPromptFromCard(gw, shownApproval(), "deny", null, null) { current })
        assertTrue(gw.requests.isEmpty())
        assertEquals(1, gw.closes)
    }

    @Test fun aReplacedConnectionAfterMarkUnmarksAndDetachesWithoutResponding() = runBlocking {
        var current = true
        val gw = gateway(markToken = {
            current = false
            it.getString("token")
        })
        assertEquals(GatewayAnswer.REFUSED, answerGatewayPromptFromCard(gw, shownApproval(), "deny", null, null) { current })
        assertEquals(listOf("session.resume", BRIDGE_STATUS, BRIDGE_MARK, BRIDGE_UNMARK, "session.detach"), gw.methods)
        assertEquals(1, gw.closes)
    }

    @Test fun aFreshSnapshotWithoutThePromptSaysAlreadyBeforeCheckingTheBridge() = runBlocking {
        val shown = shownApproval()
        for (snap in listOf(snapshot(), snapshot(clarify()))) {
            val gw = gateway(snap, status = null)
            assertEquals(GatewayAnswer.ALREADY, answerGatewayPrompt(gw, shown, "once"))
            assertEquals(listOf("session.resume", "session.detach"), gw.methods)
        }
    }

    @Test fun aMarkThatIsNotOursIsRemovedAndNothingIsAnswered() = runBlocking {
        val gw = gateway(markToken = { "someone-elses-token" })
        assertEquals(GatewayAnswer.REFUSED, answerGatewayPrompt(gw, shownApproval(), "once", token = "demo-token-0002"))
        assertFalse("approval.respond" in gw.methods)
        assertEquals("demo-token-0002", gw.requests.first { it.first == BRIDGE_UNMARK }.second.getString("token"))
    }

    @Test fun anAnswerThatDidNotLandRemovesItsMark() = runBlocking {
        val gw = gateway(respondStatus = "already_resolved")
        assertEquals(GatewayAnswer.ALREADY, answerGatewayPrompt(gw, shownApproval(), "deny", token = "demo-token-0003"))
        assertEquals(listOf("session.resume", BRIDGE_STATUS, BRIDGE_MARK, "approval.respond", BRIDGE_UNMARK, "session.detach"), gw.methods)
    }

    @Test fun aChoiceHermesDidNotOfferOrAPromptWithoutGenerationIsRefused() = runBlocking {
        val narrowed = checkNotNull(gatewayPromptsFromSnapshot(snapshot(approval(choices = listOf("once", "deny"))), sid, "telegram")).single()
        val gw = gateway()
        assertEquals(GatewayAnswer.REFUSED, answerGatewayPrompt(gw, narrowed, "always", confirmed = CONFIRM_ALWAYS_PHRASE))
        val noGen = checkNotNull(gatewayPromptsFromSnapshot(snapshot(approval().apply { remove("execution_generation") }), sid, "telegram")).single()
        assertEquals(0, noGen.generation)
        assertEquals(GatewayAnswer.REFUSED, answerGatewayPrompt(gw, noGen, "deny"))
        assertTrue(gw.requests.isEmpty())
    }

    @Test fun aTelegramQuestionIsReadAndAnsweredWithItsVerbatimChoice() = runBlocking {
        val snap = snapshot(clarify())
        val p = checkNotNull(gatewayPromptsFromSnapshot(snap, sid, "telegram")).single()
        assertEquals("Which list should it go in?", p.question)
        assertTrue(p.clarifyChoiceSendable("Notifications"))
        assertFalse("a redacted label is never sent", p.clarifyChoiceSendable("Updates ***"))
        val gw = gateway(snap)
        assertEquals(GatewayAnswer.RESOLVED, answerGatewayPrompt(gw, p, "answer", answer = "Notifications"))
        val respond = gw.requests.first { it.first == "clarify.respond" }.second
        assertEquals(setOf("session_id", "execution_generation", "prompt_id", "answer"), respond.keys().asSequence().toSet())
        assertEquals("Notifications", respond.getString("answer"))
        assertEquals("answer", gw.requests.first { it.first == BRIDGE_MARK }.second.getString("choice"))
    }

    // The user (2.2.12: "Yes, in 2.2.12"): multi-select questions are answered from the card too. Hermes
    // decodes a multi-select answer as a JSON array of the chosen labels (tools/clarify_tool.py
    // _clean_answer); typed text is one item, wrapped so text that looks like an array stays one answer.
    private fun multiClarify() = JSONObject().put("kind", "clarify").put("prompt_id", "q-2").put("execution_generation", 7)
        .put("question", "Which checks should run?").put("choices", JSONArray(listOf("Unit tests", "Lint \"strict\"", "Docs ***")))
        .put("multi_select", true)

    @Test fun aMultiSelectAnswerIsTheJsonArrayOfTheChosenLabels() {
        val p = checkNotNull(gatewayPromptsFromSnapshot(snapshot(multiClarify()), sid, "telegram")).single()
        assertTrue(p.multiSelect)
        assertTrue(p.clarifyChoiceSendable("Unit tests"))
        assertFalse(p.clarifyChoiceSendable("Docs ***"))
        assertEquals(listOf("Unit tests", "Lint \"strict\""), JSONArray(checkNotNull(gatewayClarifyAnswer(p, listOf("Unit tests", "Lint \"strict\"")))).let { a -> (0 until a.length()).map { a.getString(it) } })
        assertNull("an altered label is never sent", gatewayClarifyAnswer(p, listOf("Unit tests", "Docs ***")))
        assertNull(gatewayClarifyAnswer(p, emptyList()))
        assertNull("a label Hermes didn't offer", gatewayClarifyAnswer(p, listOf("Something else")))
        val typed = checkNotNull(gatewayTypedAnswer(p, " [\"a\", \"b\"] "))
        assertEquals(listOf("[\"a\", \"b\"]"), JSONArray(typed).let { a -> (0 until a.length()).map { a.getString(it) } })
        assertNull(gatewayTypedAnswer(p, "   "))
        // A single-select question takes one label, as it is, and typed text as it is.
        val single = checkNotNull(gatewayPromptsFromSnapshot(snapshot(clarify()), sid, "telegram")).single()
        assertEquals("Notifications", gatewayClarifyAnswer(single, listOf("Notifications")))
        assertNull(gatewayClarifyAnswer(single, listOf("Notifications", "Notifications")))
        assertEquals("my own list", gatewayTypedAnswer(single, " my own list "))
    }

    @Test fun aMultiSelectQuestionIsAnsweredThroughTheSameProofs() = runBlocking {
        val snap = snapshot(multiClarify())
        val p = checkNotNull(gatewayPromptsFromSnapshot(snap, sid, "telegram")).single()
        val answer = checkNotNull(gatewayClarifyAnswer(p, listOf("Unit tests")))
        val gw = gateway(snap)
        assertEquals(GatewayAnswer.RESOLVED, answerGatewayPrompt(gw, p, "answer", answer = answer))
        assertEquals(listOf("session.resume", BRIDGE_STATUS, BRIDGE_MARK, "clarify.respond", "session.detach"), gw.methods)
        assertEquals(answer, gw.requests.first { it.first == "clarify.respond" }.second.getString("answer"))
        // A plain string is no multi-select answer: nothing is sent.
        val plain = gateway(snap)
        assertEquals(GatewayAnswer.REFUSED, answerGatewayPrompt(plain, p, "answer", answer = "Unit tests"))
        assertTrue(plain.requests.isEmpty())
    }

    // 2.3.7 (LongCat sweep, races-ecd4806ef9): a cancelled poll must cancel, not look like an empty list.
    @Test(expected = kotlinx.coroutines.CancellationException::class)
    fun aCancelledPollResumeIsNotAnEmptyList() = runBlocking {
        val gw = Fake { method, _ ->
            check(method == "session.resume")
            throw kotlinx.coroutines.CancellationException("poll cancelled")
        }
        readGatewayPrompts(gw, HermesLiveState.fromResult(activeList))
        Unit
    }

    @Test(expected = kotlinx.coroutines.CancellationException::class)
    fun aCancelledBridgeStatusIsNotARefusal() = runBlocking {
        val p = shownApproval()
        val gw = Fake { method, _ -> when (method) {
            "session.resume" -> snapshot(approval())
            BRIDGE_STATUS -> throw kotlinx.coroutines.CancellationException("status cancelled")
            else -> error("unexpected \$method")
        } }
        answerGatewayPrompt(gw, p, "deny")
        Unit
    }
}
