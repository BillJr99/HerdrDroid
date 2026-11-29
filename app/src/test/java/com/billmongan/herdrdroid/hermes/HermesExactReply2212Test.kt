package com.billmongan.herdrdroid.hermes

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.transcript.UserItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.UUID
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@RunWith(RobolectricTestRunner::class)
class HermesExactReply2212Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    @Test fun showingAnOfflineQuestionKeepsItsSummaryAndExplainsTheReconnect() = runBlocking {
        val gateway = FakeGateway().apply { failConnect = true }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            assertEquals(HermesPhase.OFFLINE, chat.phase)
            val selected = session("telegram-example")
            val note = chat.showExternalQuestion(selected)
            assertTrue(checkNotNull(note).contains("offline"))
            assertEquals(selected, chat.externalSession)
            assertNull(chat.externalPromptSnapshotSession)
            assertTrue(gateway.requests.none { it.first == "session.resume" })
        } finally {
            scope.cancel()
        }
    }

    @Test fun coldAttachKeepsSummaryUntilAnAuthoritativeEmptySnapshotArrives() = runBlocking {
        val resumed = CompletableDeferred<JSONObject>()
        val gateway = FakeGateway().apply { resumeResponse = { resumed.await() } }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            val selected = session("telegram-example")
            val pending = com.billmongan.herdrdroid.questions.GatewayPrompt(
                com.billmongan.herdrdroid.questions.GatewayPromptKey(selected.id, "p", 2), selected, true,
            )
            val notices = mutableListOf<HermesSession?>()
            chat.onNativePromptActivity = { notices += chat.externalPromptSnapshotSession }
            fun summaries() = com.billmongan.herdrdroid.questions.mergeHermesPromptCards(
                "server", listOf(pending), chat.externalPromptSnapshotSession, chat.externalPrompts, emptyList(), 1,
            )
            chat.start()
            chat.showExternalQuestion(selected)
            assertNull(chat.externalPromptSnapshotSession)
            assertEquals(pending.key, summaries().single().key)
            resumed.complete(snapshot(selected.id, JSONArray()))
            withTimeout(2_000) { while (chat.externalPromptSnapshotSession == null) yield() }
            assertTrue(summaries().isEmpty())
            assertTrue(selected in notices)
        } finally {
            scope.cancel()
        }
    }

    @Test fun gatewayReplyAttachesAndUsesTheExactSessionAndDurableReceipt() = runBlocking {
        val gateway = FakeGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            val target = checkNotNull(chat.replyTarget)
            assertTrue(target.external)
            assertTrue(chat.send(target, "Example Telegram reply"))
            val attach = gateway.only("session.resume")
            assertEquals("telegram-example", attach.getString("session_id"))
            assertTrue(attach.getBoolean("omit_messages"))
            val submit = gateway.only("prompt.submit")
            assertEquals("telegram-example", submit.getString("session_id"))
            assertEquals("Example Telegram reply", submit.getString("text"))
            UUID.fromString(submit.getString("submission_id"))
            val receipt = gateway.only("prompt.receipt")
            assertEquals("telegram-example", receipt.getString("session_id"))
            assertEquals("receipt-example", receipt.getString("admission_id"))
            assertEquals(SubmissionState.SENT, chat.currentSubmission?.state)
            assertTrue(chat.items.isEmpty())
            chat.returnToPane()
            val detach = gateway.only("session.detach")
            assertEquals("telegram-example", detach.getString("session_id"))
            assertEquals("subscription-telegram-example", detach.getString("subscription_id"))
            assertFalse(detach.has("end_reason"))
            assertEquals(setOf("session.resume", "prompt.submit", "prompt.receipt", "session.detach"),
                gateway.pinnedRequests.filter { it.second === target.connection }.map { it.first }
                    .filter { it in setOf("session.resume", "prompt.submit", "prompt.receipt", "session.detach") }.toSet())
        } finally {
            scope.cancel()
        }
    }

    @Test fun aRedirectedAttachmentCannotSendAndReleasesOnlyItsOwnSubscription() = runBlocking {
        val gateway = FakeGateway(resumeAs = "previous-owner")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("selected-example"))
            assertNull(chat.replyTarget)
            assertNotNull(chat.readOnlyReason)
            chat.send("Never sent")
            assertTrue(gateway.requests.none { it.first == "prompt.submit" })
            val detach = gateway.only("session.detach")
            assertEquals("previous-owner", detach.getString("session_id"))
            assertEquals("subscription-previous-owner", detach.getString("subscription_id"))
            assertFalse(detach.has("end_reason"))
        } finally {
            scope.cancel()
        }
    }

    @Test fun lostReplyIsRetriedOnlyByTapWithTheOriginalSubmissionId() = runBlocking {
        val gateway = FakeGateway().apply { failNextSubmit = true }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            val session = session("telegram-example")
            chat.start()
            chat.open(session)
            val earlierTarget = checkNotNull(chat.replyTarget)
            assertTrue(chat.send(earlierTarget, "A message"))
            val first = checkNotNull(chat.currentSubmission)
            assertEquals(SubmissionState.UNCONFIRMED, first.state)
            chat.returnToPane()
            chat.open(session)
            val shownTarget = checkNotNull(chat.replyTarget)
            assertEquals(1, gateway.submits.size)
            assertFalse(chat.send(earlierTarget, "Stale callback"))
            assertFalse(chat.send(shownTarget, "/new"))
            assertEquals(1, gateway.submits.size)
            chat.retrySubmission(earlierTarget, first.id)
            assertEquals(1, gateway.submits.size)
            chat.retrySubmission(shownTarget, first.id)
            assertEquals(2, gateway.submits.size)
            assertEquals(listOf(first.id, first.id), gateway.submits.map { it.getString("submission_id") })
            assertEquals(listOf("A message", "A message"), gateway.submits.map { it.getString("text") })
            assertEquals(SubmissionState.SENT, chat.currentSubmission?.state)
        } finally {
            scope.cancel()
        }
    }

    @Test fun knownAdmissionRetryReadsReceiptAndCliSubmissionsAlsoHaveAnId() = runBlocking {
        val gateway = FakeGateway().apply { reportUnknown = true }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("cli-example").copy(source = "cli"))
            val target = checkNotNull(chat.replyTarget)
            assertFalse(target.external)
            assertTrue(chat.send(target, "CLI text"))
            val pending = checkNotNull(chat.currentSubmission)
            assertEquals(SubmissionState.UNCONFIRMED, pending.state)
            assertEquals("receipt-example", pending.admissionId)
            UUID.fromString(gateway.only("prompt.submit").getString("submission_id"))
            gateway.reportUnknown = false
            chat.retrySubmission(target, pending.id)
            assertEquals(1, gateway.submits.size)
            assertEquals(2, gateway.requests.count { it.first == "prompt.receipt" })
            assertEquals(SubmissionState.SENT, chat.currentSubmission?.state)
        } finally {
            scope.cancel()
        }
    }

    @Test fun foreignReceiptNeverConfirmsTheSelectedSession() {
        assertNull(receipt("another-session").hermesAdmission("selected-session"))
        assertNull(receipt("selected-session").put("status", "unrecognized").hermesAdmission("selected-session"))
    }

    @Test fun terminalFailureDisplaysAnErrorAndCannotReplayTheAdmission() = runBlocking {
        val gateway = FakeGateway().apply { terminalOutcome = "failed" }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            val target = checkNotNull(chat.replyTarget)
            assertTrue(chat.send(target, "Example reply"))
            val pending = checkNotNull(chat.currentSubmission)
            assertEquals(SubmissionState.FAILED, pending.state)
            assertFalse(chat.canRetrySubmission(target, pending.id))
            chat.retrySubmission(target, pending.id)
            assertEquals(1, gateway.submits.size)
            assertEquals(1, gateway.requests.count { it.first == "prompt.receipt" })
            assertEquals(SubmissionState.FAILED,
                receipt(target.sessionId, "terminal").put("outcome", "future-outcome").hermesAdmission(target.sessionId)?.state)
            assertEquals(SubmissionState.SENT,
                receipt(target.sessionId, "terminal").put("outcome", "completed").hermesAdmission(target.sessionId)?.state)
        } finally {
            scope.cancel()
        }
    }

    @Test fun retryCannotReuseASubmissionIdOnAReplacementSocket() = runBlocking {
        val gateway = FakeGateway().apply { failNextSubmit = true }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            val original = checkNotNull(chat.replyTarget)
            assertTrue(chat.send(original, "Original response"))
            val pending = checkNotNull(chat.currentSubmission)
            assertTrue(chat.canRetrySubmission(original, pending.id))
            chat.reconnect()
            val replacement = checkNotNull(chat.replyTarget)
            assertNotSame(original.connection, replacement.connection)
            assertFalse(chat.canRetrySubmission(replacement, pending.id))
            chat.retrySubmission(replacement, pending.id)
            assertEquals(1, gateway.submits.size)
            assertEquals(SubmissionState.UNCONFIRMED, chat.currentSubmission?.state)
        } finally {
            scope.cancel()
        }
    }

    @Test fun attachedGatewayViewerIgnoresInboundServerRequests() = runBlocking {
        val gateway = FakeGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            assertNotNull(chat.replyTarget)
            for (method in listOf("approval", "clarify", "secret")) {
                gateway.frames.emit(JSONObject().put("method", method).put("id", "request-$method"))
            }
            yield()
            assertTrue(gateway.declines.isEmpty())
            assertTrue(chat.asks.isEmpty())
            assertTrue(gateway.requests.none { it.first in setOf("approval.respond", "clarify.respond") })
        } finally {
            scope.cancel()
        }
    }

    private fun session(id: String) = HermesSession(id, "Telegram conversation", "", 100.0, "telegram", false, null)

    @Test fun pendingNativeApprovalRequiresConfirmedBroadChoiceAndExactPrompt() = runBlocking {
        val gateway = FakeGateway().apply {
            prompts.put(approval("approval-one", "printf 'first line\nsecond line'"))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            val logged = mutableListOf<String>()
            chat.onNativePromptAnswered = { _, action -> logged += action }
            chat.start()
            chat.open(session("telegram-example"))
            val prompt = chat.externalPrompts.single()
            assertEquals("printf 'first line\nsecond line'", prompt.command)
            assertEquals(listOf("once", "session", "always", "deny"), prompt.choices)
            chat.nativePromptAnswer(prompt.target, "always")
            assertTrue(gateway.requests.none { it.first == "approval.respond" })
            chat.nativePromptAnswer(prompt.target, "always", confirmed = true)
            val request = gateway.only("approval.respond")
            assertEquals("telegram-example", request.getString("session_id"))
            assertEquals(7, request.getInt("execution_generation"))
            assertEquals("approval-one", request.getString("prompt_id"))
            assertEquals("always", request.getString("choice"))
            val mark = gateway.only("plugin.herdr-bridge.mark")
            assertEquals(setOf("session_id", "kind", "choice", "surface", "token"), mark.keys().asSequence().toSet())
            assertEquals("telegram-example", mark.getString("session_id"))
            assertEquals("approval", mark.getString("kind"))
            assertEquals("always", mark.getString("choice"))
            assertEquals("herdrdroid", mark.getString("surface"))
            UUID.fromString(mark.getString("token"))
            assertEquals(listOf("plugin.herdr-bridge.mark", "approval.respond"), gateway.answerMethods)
            assertEquals(listOf("always"), logged)
            assertEquals(HermesNativePromptStatus.ANSWERED, chat.nativePromptStatus(prompt.target))
            assertTrue(chat.externalPrompts.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test fun livePromptSettlementAndReplayGapCannotAnswerReplacement() = runBlocking {
        val gateway = FakeGateway().apply { prompts.put(approval("old", "printf 'old'")) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            val old = chat.externalPrompts.single()
            gateway.event("approval.request", approval("foreign", "echo nope"), 11, "other-example")
            gateway.event("approval.settled", approval("old", ""), 11)
            assertEquals(HermesNativePromptStatus.ANSWERED_ELSEWHERE, chat.nativePromptStatus(old.target))
            gateway.event("approval.request", approval("clipped", "printf …"), 12)
            val clipped = chat.externalPrompts.single()
            assertNull(clipped.command)
            assertEquals(listOf("deny"), clipped.choices)
            chat.nativePromptAnswer(clipped.target, "once", confirmed = true)
            chat.nativePromptAnswer(old.target, "deny")
            gateway.event("session.replay_gap", JSONObject(), 14)
            assertTrue(chat.externalPrompts.isEmpty())
            chat.nativePromptAnswer(clipped.target, "deny")
            assertTrue(gateway.requests.none { it.first.endsWith(".respond") })
        } finally {
            scope.cancel()
        }
    }

    @Test fun clarificationUsesCanonicalChoiceArrayAndStaleGenerationIsHandled() = runBlocking {
        val gateway = FakeGateway().apply { answerFailure = HermesError("stale_generation", 4001) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            gateway.event("clarify.request", JSONObject().put("kind", "clarify").put("prompt_id", "question")
                .put("execution_generation", 7).put("question", "Choose colors")
                .put("choices", JSONArray(listOf("Green", "Blue"))).put("multi_select", true), 11)
            val prompt = chat.externalPrompts.single()
            val answer = JSONArray(listOf("Green", "Blue")).toString()
            chat.nativePromptAnswer(prompt.target, answer)
            assertEquals(answer, gateway.only("clarify.respond").getString("answer"))
            assertEquals("answer", gateway.only("plugin.herdr-bridge.mark").getString("choice"))
            val unmark = gateway.only("plugin.herdr-bridge.unmark")
            assertEquals(setOf("session_id", "token"), unmark.keys().asSequence().toSet())
            assertEquals(gateway.only("plugin.herdr-bridge.mark").getString("token"), unmark.getString("token"))
            assertEquals(listOf("plugin.herdr-bridge.mark", "clarify.respond", "plugin.herdr-bridge.unmark"), gateway.answerMethods)
            assertEquals(HermesNativePromptStatus.ANSWERED_ELSEWHERE, chat.latestNativePromptStatus)
            assertTrue(chat.externalPrompts.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test fun multiSelectWireMatchesHermesCleanAnswerForChoicesAndLiteralTypedText() = runBlocking {
        val first = "Green (Recommended)"
        val second = "Blue, teal"
        val typed = """["not","separate choices"]"""
        val cases = listOf(
            listOf(first, second) to listOf("Green", second),
            listOf(typed) to listOf(typed),
            listOf("Plain typed text") to listOf("Plain typed text"),
        )
        for ((answers, decoded) in cases) {
            val gateway = FakeGateway().apply {
                prompts.put(JSONObject().put("kind", "clarify").put("prompt_id", "question")
                    .put("execution_generation", 7).put("question", "Choose or type")
                    .put("choices", JSONArray(listOf(first, second))).put("multi_select", true))
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val chat = HermesChat(gateway, scope)
                chat.start()
                chat.open(session("telegram-example"))
                val prompt = chat.externalPrompts.single()
                val value = encodeHermesClarification(prompt.multiSelect, answers)
                chat.nativePromptAnswer(prompt.target, value)
                val received = gateway.only("clarify.respond").getString("answer")
                val array = JSONArray(received)
                assertEquals(answers, (0 until array.length()).map(array::getString))
                assertEquals(decoded, hermesCleanMultiAnswer(received))
            } finally {
                scope.cancel()
            }
        }
    }

    // Port of tools/clarify_tool.py's _clean_answer for the string payloads sent on the socket.
    private fun hermesCleanMultiAnswer(raw: String): List<String> {
        val array = runCatching { JSONArray(raw) }.getOrNull()
        val values = if (array == null) listOf(raw) else (0 until array.length()).map(array::getString)
        return values.map(String::trim).filter(String::isNotEmpty).map {
            val marker = "(Recommended)"
            if (it.endsWith(marker, ignoreCase = true)) it.dropLast(marker.length).trim() else it
        }
    }

    @Test fun unknownNativeAnswerIsNeverRetriedAndOldSelectionCannotRespond() = runBlocking {
        val gateway = FakeGateway().apply {
            prompts.put(approval("p", "printf 'ok'"))
            answerFailure = HermesError("The connection to Hermes closed.")
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            val previous = chat.externalPrompts.single().target
            chat.open(session("other-example"))
            val target = chat.externalPrompts.single().target
            chat.nativePromptAnswer(previous, "deny")
            chat.nativePromptAnswer(target, "deny")
            chat.nativePromptAnswer(target, "deny")
            assertEquals("other-example", gateway.only("approval.respond").getString("session_id"))
            assertEquals(HermesNativePromptStatus.NOT_CONFIRMED, chat.nativePromptStatus(target))
            assertEquals(listOf("plugin.herdr-bridge.mark", "approval.respond", "plugin.herdr-bridge.unmark"), gateway.answerMethods)
            val mark = gateway.only("plugin.herdr-bridge.mark")
            val unmark = gateway.only("plugin.herdr-bridge.unmark")
            assertEquals(setOf("session_id", "token"), unmark.keys().asSequence().toSet())
            assertEquals("other-example", unmark.getString("session_id"))
            assertEquals(mark.getString("token"), unmark.getString("token"))
            assertSame(target.connection, gateway.pinnedRequests.single { it.first == "plugin.herdr-bridge.unmark" }.second)
        } finally {
            scope.cancel()
        }
    }

    @Test fun anUnconfirmedClarificationCleansItsMarkerAfterTimeoutOrMalformedResult() = runBlocking {
        val failedAnswers: List<suspend () -> JSONObject> = listOf(
            { withTimeout(1) { delay(100); JSONObject() } },
            { JSONObject().put("status", "resolved").put("prompt_id", "wrong-prompt") },
            { throw IllegalStateException("Unexpected gateway failure") },
        )
        for (response in failedAnswers) {
            val gateway = FakeGateway().apply {
                prompts.put(JSONObject().put("kind", "clarify").put("prompt_id", "question")
                    .put("execution_generation", 7).put("question", "Choose or type").put("choices", JSONArray()))
                answerResponse = response
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val chat = HermesChat(gateway, scope)
                chat.start()
                chat.open(session("telegram-example"))
                val target = chat.externalPrompts.single().target
                chat.nativePromptAnswer(target, "One answer")
                withTimeout(3_000) {
                    while (chat.nativePromptStatus(target) == HermesNativePromptStatus.SENDING) delay(10)
                }
                assertEquals(HermesNativePromptStatus.NOT_CONFIRMED, chat.nativePromptStatus(target))
                chat.nativePromptAnswer(target, "Never repeated")
                assertEquals(listOf("plugin.herdr-bridge.mark", "clarify.respond", "plugin.herdr-bridge.unmark"), gateway.answerMethods)
                assertEquals(gateway.only("plugin.herdr-bridge.mark").getString("token"),
                    gateway.only("plugin.herdr-bridge.unmark").getString("token"))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test fun uncertainNativeResponseDoesNotUnmarkThroughAReplacementSocket() = runBlocking {
        val reply = CompletableDeferred<JSONObject>()
        val gateway = FakeGateway().apply {
            prompts.put(approval("pending", "printf sample"))
            answerResponse = { reply.await() }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope)
            chat.start()
            chat.open(session("telegram-example"))
            chat.nativePromptAnswer(chat.externalPrompts.single().target, "deny")
            chat.reconnect()
            reply.complete(JSONObject())
            yield()
            assertEquals(listOf("plugin.herdr-bridge.mark", "approval.respond"), gateway.answerMethods)
        } finally {
            scope.cancel()
        }
    }

    @Test fun replayGapReattachesExactSessionAndRejectsEarlierCardActions() = runBlocking {
        val gateway = FakeGateway().apply { prompts.put(approval("pending", "printf 'ok'")) }
        var resumes = 0
        gateway.resumeResponse = { id ->
            snapshot(id, gateway.prompts).put("subscription_id", "sub-${++resumes}")
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            val old = chat.externalPrompts.single().target
            val priorReply = checkNotNull(chat.replyTarget)
            gateway.event("message.delta", JSONObject().put("text", "A following event"), 12)
            assertTrue(chat.externalPrompts.isEmpty())
            chat.nativePromptAnswer(old, "deny")
            val fresh = withTimeout(3_000) {
                while (chat.externalPrompts.isEmpty()) delay(10)
                chat.externalPrompts.single().target
            }
            assertEquals("sub-1", gateway.only("session.detach").getString("subscription_id"))
            assertNotEquals(old, fresh)
            assertFalse(chat.send(priorReply, "Obsolete reply action"))
            assertEquals(listOf("telegram-example", "telegram-example"), gateway.requests
                .filter { it.first == "session.resume" }.map { it.second.getString("session_id") })
            chat.nativePromptAnswer(old, "deny")
            chat.nativePromptAnswer(fresh, "deny")
            assertEquals("pending", gateway.only("approval.respond").getString("prompt_id"))
        } finally {
            scope.cancel()
        }
    }

    @Test fun nativeReplayGapWithoutTopLevelSequenceInvalidatesOnlyItsOwnSession() = runBlocking {
        val gateway = FakeGateway().apply { prompts.put(approval("pending", "printf sample")) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            val original = chat.externalPrompts.single().target
            val reply = checkNotNull(chat.replyTarget)

            gateway.nativeReplayGap("other-example", latest = 12)
            assertEquals(original, chat.externalPrompts.single().target)
            assertEquals(reply, chat.replyTarget)
            gateway.nativeReplayGap("telegram-example", latest = 12)
            assertTrue(chat.externalPrompts.isEmpty())
            assertNull(chat.replyTarget)
            chat.nativePromptAnswer(original, "deny")
            assertFalse(chat.send(reply, "Old reply action"))
            assertTrue(gateway.answerMethods.isEmpty())
            assertTrue(gateway.submits.isEmpty())

            val refreshed = withTimeout(3_000) {
                while (chat.externalPrompts.isEmpty()) delay(10)
                chat.externalPrompts.single().target
            }
            assertNotEquals(original, refreshed)
            assertEquals(listOf("telegram-example", "telegram-example"), gateway.requests
                .filter { it.first == "session.resume" }.map { it.second.getString("session_id") })
        } finally {
            scope.cancel()
        }
    }

    @Test fun aBufferedReplayGapAtTheSnapshotWatermarkDoesNotReattachAgain() = runBlocking {
        val gateway = FakeGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val resume = CompletableDeferred<JSONObject>()
        gateway.resumeResponse = { resume.await() }
        try {
            val chat = HermesChat(gateway, scope)
            chat.start()
            chat.open(session("telegram-example"))
            gateway.nativeReplayGap("other-example", latest = 100)
            gateway.nativeReplayGap("telegram-example", latest = 10)
            resume.complete(snapshot("telegram-example", JSONArray().put(approval("pending", "printf sample"))))
            withTimeout(3_000) { while (chat.externalPrompts.isEmpty()) yield() }
            assertEquals("pending", chat.externalPrompts.single().target.promptId)
            assertEquals(1, gateway.requests.count { it.first == "session.resume" })
        } finally {
            scope.cancel()
        }
    }

    @Test fun nativeAdmissionConflictIsARefusalAndCannotBeReplayed() = runBlocking {
        val gateway = FakeGateway().apply {
            nextSubmitError = JSONObject().put("code", 4001).put("message", "admission_conflict")
                .put("data", JSONObject().put("reason", "admission_conflict").put("field", "request_id"))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope)
            chat.start()
            chat.open(session("telegram-example"))
            val target = checkNotNull(chat.replyTarget)
            assertTrue(chat.send(target, "One reply"))
            val refused = checkNotNull(chat.currentSubmission)
            assertEquals(SubmissionState.REFUSED, refused.state)
            assertFalse(chat.canRetrySubmission(target, refused.id))
            chat.retrySubmission(target, refused.id)
            chat.open(session("other-example"))
            chat.retrySubmission(checkNotNull(chat.replyTarget), refused.id)
            assertEquals(1, gateway.submits.size)
            assertEquals("telegram-example", gateway.submits.single().getString("session_id"))
            assertTrue(gateway.requests.none { it.first == "prompt.receipt" })
        } finally {
            scope.cancel()
        }
    }

    @Test fun projectedClarificationLabelsCannotBeSelectedButSkipIsAvailable() = runBlocking {
        val gateway = FakeGateway().apply {
            prompts.put(JSONObject().put("kind", "clarify").put("prompt_id", "question")
                .put("execution_generation", 7).put("question", "Choose an option")
                .put("choices", JSONArray(listOf("Text", "«redacted:sample…»", "Hidden \\u200b", "⟨+65 whitespace chars⟩", "prefix...tail",
                    "Uncertain » label", "Uncertain ⟩ label", "Escaped \\r label",
                    "Escaped \\x1B", "Escaped \\u200B", "Escaped \\U0001F600", "Control \u0007",
                    "Gateway \\x1b[31m", "Gateway \\U000e0100", "Gateway \\ud800", "Raw \uD800 lone",
                    "Raw \uDC00 low")))
                .put("multi_select", true))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            val prompt = chat.externalPrompts.single()
            assertEquals(listOf("Text"), prompt.choices)
            assertNotNull(prompt.description)
            chat.nativePromptAnswer(prompt.target, "«redacted:sample…»")
            chat.nativePromptAnswer(prompt.target, "prefix...tail")
            chat.nativePromptAnswer(prompt.target, JSONArray(listOf("Text", "⟨+65 whitespace chars⟩")).toString())
            assertTrue(gateway.requests.none { it.first == "clarify.respond" })
            chat.nativePromptAnswer(prompt.target, "")
            assertEquals("", gateway.only("clarify.respond").getString("answer"))
            assertEquals("skip", gateway.only("plugin.herdr-bridge.mark").getString("choice"))
        } finally {
            scope.cancel()
        }
    }

    @Test fun pathLikeLabelsWithIncompleteEscapePrefixesRemainSelectableAndUnchanged() = runBlocking {
        val labels = listOf("""C:\Users\Sample""", """\xml""", """\u12-only""", """\U0012-short""",
            """C:\Users\alice\notes""", """D:\bin""", """D:\tmp\bin""", """C:\temp""", """\Notes""",
            """\new""", """\var\fonts""", """\a\b\f\v""", "Party \uD83C\uDF89 time", "\uD83D\uDE00")
        val gateway = FakeGateway().apply {
            prompts.put(JSONObject().put("kind", "clarify").put("prompt_id", "question")
                .put("execution_generation", 7).put("question", "Choose paths")
                .put("choices", JSONArray(labels)).put("multi_select", true))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope)
            chat.start()
            chat.open(session("telegram-example"))
            val prompt = chat.externalPrompts.single()
            assertEquals(labels, prompt.choices)
            val wireAnswer = encodeHermesClarification(prompt.multiSelect, prompt.choices)
            chat.nativePromptAnswer(prompt.target, wireAnswer)
            val received = JSONArray(gateway.only("clarify.respond").getString("answer"))
            assertEquals(labels, (0 until received.length()).map(received::getString))
        } finally {
            scope.cancel()
        }
    }

    @Test fun missingBridgeKeepsPromptsReadOnlyAndDoesNotBlockConversationReplies() = runBlocking {
        val gateway = FakeGateway().apply {
            prompts.put(approval("p", "printf ok"))
            bridgePresent = false
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            assertFalse(chat.nativePromptActionsAvailable)
            chat.nativePromptAnswer(chat.externalPrompts.single().target, "deny")
            assertTrue(gateway.requests.none { it.first == "approval.respond" })
            assertTrue(chat.send(checkNotNull(chat.replyTarget), "An ordinary reply"))
            assertEquals("An ordinary reply", gateway.only("prompt.submit").getString("text"))
        } finally {
            scope.cancel()
        }
    }

    @Test fun capabilityIsCachedPerConnectionAndAnOldProbeCannotEnableANewConnection() = runBlocking {
        val gateway = FakeGateway().apply { prompts.put(approval("p", "printf ok")) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val probes = mutableListOf<Continuation<JSONObject>>()
        gateway.bridgeStatus = { suspendCoroutine { probes += it } }
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            chat.open(session("other-example"))
            assertEquals(1, probes.size)
            assertFalse(chat.nativePromptActionsAvailable)
            chat.reconnect()
            assertEquals(2, probes.size)
            probes[0].resume(readyBridge())
            assertFalse(chat.nativePromptActionsAvailable)
            chat.nativePromptAnswer(chat.externalPrompts.single().target, "deny")
            assertTrue(gateway.requests.none { it.first == "approval.respond" })
            probes[1].resume(readyBridge())
            gateway.bridgeStatus = null
            assertTrue(chat.nativePromptActionsAvailable)
            chat.nativePromptAnswer(chat.externalPrompts.single().target, "deny")
            assertEquals("other-example", gateway.only("approval.respond").getString("session_id"))
        } finally {
            scope.cancel()
        }
    }

    @Test fun explicitMarkRefusalNeverSendsNativeAnswer() = runBlocking {
        val gateway = FakeGateway().apply {
            prompts.put(approval("p", "printf ok"))
            bridgeMark = { JSONObject().put("marked", false) }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            val target = chat.externalPrompts.single().target
            chat.nativePromptAnswer(target, "deny")
            assertEquals(HermesNativePromptStatus.REFUSED, chat.nativePromptStatus(target))
            assertEquals(listOf("plugin.herdr-bridge.mark"), gateway.answerMethods)
        } finally {
            scope.cancel()
        }
    }

    @Test fun selectionChangingDuringMarkCleansUpWithoutAnsweringEitherPrompt() = runBlocking {
        val gateway = FakeGateway().apply { prompts.put(approval("p", "printf ok")) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val marks = mutableListOf<Continuation<JSONObject>>()
        gateway.bridgeMark = { suspendCoroutine { marks += it } }
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            chat.nativePromptAnswer(chat.externalPrompts.single().target, "deny")
            chat.open(session("other-example"))
            marks.single().resume(JSONObject().put("marked", true))
            assertEquals(listOf("plugin.herdr-bridge.mark", "plugin.herdr-bridge.unmark"), gateway.answerMethods)
            assertEquals("telegram-example", gateway.only("plugin.herdr-bridge.unmark").getString("session_id"))
            assertEquals("other-example", chat.externalPrompts.single().target.sessionId)
        } finally {
            scope.cancel()
        }
    }

    @Test fun connectionChangingDuringMarkNeverAnswersOrUnmarksOnReplacementSocket() = runBlocking {
        val gateway = FakeGateway().apply { prompts.put(approval("p", "printf ok")) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val marks = mutableListOf<Continuation<JSONObject>>()
        gateway.bridgeMark = { suspendCoroutine { marks += it } }
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            chat.nativePromptAnswer(chat.externalPrompts.single().target, "deny")
            chat.reconnect()
            marks.single().resume(JSONObject().put("marked", true))
            assertEquals(listOf("plugin.herdr-bridge.mark"), gateway.answerMethods)
        } finally {
            scope.cancel()
        }
    }

    @Test fun nativeAnswerAttemptsDoNotInterleaveBridgeMarkers() = runBlocking {
        val gateway = FakeGateway().apply {
            prompts.put(approval("first", "printf first"))
            prompts.put(approval("second", "printf second"))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val marks = mutableListOf<Continuation<JSONObject>>()
        gateway.bridgeMark = { suspendCoroutine { marks += it } }
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            chat.externalPrompts.forEach { chat.nativePromptAnswer(it.target, "deny") }
            assertEquals(1, marks.size)
            marks[0].resume(JSONObject().put("marked", true))
            withTimeout(3_000) { while (marks.size < 2) yield() }
            marks[1].resume(JSONObject().put("marked", true))
            assertEquals(listOf("plugin.herdr-bridge.mark", "approval.respond",
                "plugin.herdr-bridge.mark", "approval.respond"), gateway.answerMethods)
            val tokens = gateway.requests.filter { it.first == "plugin.herdr-bridge.mark" }
                .map { it.second.getString("token") }
            assertEquals(2, tokens.distinct().size)
        } finally {
            scope.cancel()
        }
    }

    @Test fun cancellationDuringMarkUnmarksOnTheSameSocketWithoutDispatchingAnAnswer() = runBlocking {
        val gateway = FakeGateway().apply {
            prompts.put(approval("p", "printf sample"))
            bridgeMark = { CompletableDeferred<JSONObject>().await() }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            chat.open(session("telegram-example"))
            chat.nativePromptAnswer(chat.externalPrompts.single().target, "deny")
            assertEquals(listOf("plugin.herdr-bridge.mark"), gateway.answerMethods)
            scope.cancel()
            withTimeout(3_000) { while (gateway.answerMethods.size < 2) yield() }
            assertEquals(listOf("plugin.herdr-bridge.mark", "plugin.herdr-bridge.unmark"), gateway.answerMethods)
            assertEquals("telegram-example", gateway.only("plugin.herdr-bridge.unmark").getString("session_id"))
        } finally {
            scope.cancel()
        }
    }

    @Test fun pickerMergesLiveAndStoredFeedsByCanonicalIdWithNewestMetadata() = runBlocking {
        val gateway = FakeGateway().apply {
            sessionFeed = { feed ->
                if (feed == "live") JSONArray().put(sessionRow("live-key", "newest-shared", "Old title", 20, running = true))
                else JSONArray()
                    .put("malformed")
                    .put(JSONObject().put("session_id", " "))
                    .put(sessionRow("root-key", "newest-shared", "New title", 30))
                    .put(sessionRow("cold-key", "cold-messaging", "Same title", 10, source = "telegram"))
                    .put(sessionRow("other-key", "other-messaging", "Same title", 9, source = "telegram"))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope)
            chat.start()
            val listReads = gateway.requests.filter { it.first == "session.list" }
            assertEquals(setOf("live", "stored"), listReads.map { it.second.getString("scope") }.toSet())
            assertTrue(listReads.all { it.second.getBoolean("picker") })
            assertEquals(listOf("newest-shared", "cold-messaging", "other-messaging"), chat.sessions.map { it.id })
            assertEquals("New title", chat.sessions.first().title)
            assertTrue(chat.sessions.first().running)
            assertTrue(chat.sessions.drop(1).all { it.source == "telegram" && it.preview.isBlank() })
        } finally {
            scope.cancel()
        }
    }

    @Test fun liveAndStoredResultsRetainOnlyTheFailedScopesLastGoodDataOnTheSameSocket() = runBlocking {
        val gateway = FakeGateway()
        var hideLive = false
        var hideStored = false
        gateway.sessionFeed = { feed ->
            if (feed == "live" && !hideLive) JSONArray().put(sessionRow("live", "live", "Live", 20))
            else if (feed == "stored" && !hideStored) JSONArray().put(sessionRow("stored", "stored", "Stored", 10))
            else JSONArray()
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope)
            chat.start()
            assertEquals(listOf("live", "stored"), chat.sessions.map { it.id })
            hideLive = true
            gateway.malformedSessionScope = "stored"
            chat.refreshSessions()
            assertEquals(listOf("stored"), chat.sessions.map { it.id })
            hideStored = true
            gateway.malformedSessionScope = null
            chat.refreshSessions()
            assertTrue(chat.sessions.isEmpty())
            hideStored = false
            chat.refreshSessions()
            assertEquals(listOf("stored"), chat.sessions.map { it.id })
            gateway.malformedSessionScope = "stored"
            chat.reconnect()
            assertTrue(chat.sessions.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test fun newExternalTurnWakesTranscriptAndRepeatsNeitherOwnAdmissionNorAlreadyShownRows() = runBlocking {
        val gateway = FakeGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            gateway.readTranscript = { id -> transcript(id, userRow(1, "Previous user text")) }
            chat.start()
            chat.open(session("telegram-example"))
            assertEquals(1, gateway.transcriptReads)
            gateway.readTranscript = { id ->
                transcript(id, userRow(1, "Previous user text"), userRow(2, "External user text"),
                    userRow(2, "External user text"), userRow(3, "Hidden user text").put("display_kind", "hidden"))
            }
            gateway.event("message.start", JSONObject(), 11, "other-example", "foreign-admission")
            assertEquals(1, gateway.transcriptReads)
            gateway.event("message.start", JSONObject(), 11, admissionId = "external-admission")
            withTimeout(3_000) { while (chat.items.filterIsInstance<UserItem>().size != 2) delay(10) }
            assertEquals(listOf("Previous user text", "External user text"), chat.items.filterIsInstance<UserItem>().map { it.text })
            assertEquals(2, gateway.transcriptReads)
            gateway.event("message.start", JSONObject(), 11, admissionId = "external-admission")
            assertEquals(2, gateway.transcriptReads)
            assertTrue(chat.send(checkNotNull(chat.replyTarget), "App user text"))
            gateway.event("message.start", JSONObject(), 12, admissionId = "receipt-example")
            assertEquals(2, gateway.transcriptReads)
            assertEquals(2, chat.items.filterIsInstance<UserItem>().size)
        } finally {
            scope.cancel()
        }
    }

    @Test fun inFlightLiveReadCannotPaintAnEarlierSelection() = runBlocking {
        val gateway = FakeGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val reads = mutableListOf<Continuation<JSONObject>>()
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            gateway.readTranscript = { id -> transcript(id, userRow(1, "Previous user text")) }
            chat.start()
            chat.open(session("telegram-example"))
            gateway.readTranscript = { id ->
                if (id == "telegram-example") suspendCoroutine { reads += it }
                else transcript(id, userRow(8, "Other conversation"))
            }
            gateway.event("message.start", JSONObject(), 11, admissionId = "external-admission")
            withTimeout(3_000) { while (reads.isEmpty()) delay(10) }
            chat.open(session("other-example"))
            reads.single().resume(transcript("telegram-example", userRow(2, "Stale old conversation")))
            assertEquals(listOf("Other conversation"), chat.items.filterIsInstance<UserItem>().map { it.text })
        } finally {
            scope.cancel()
        }
    }

    @Test fun startEventBeforePersistenceGetsOneEarlyFollowUpRead() = runBlocking {
        val gateway = FakeGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            gateway.readTranscript = { id ->
                val old = userRow(1, "Previous text")
                if (gateway.transcriptReads <= 2) transcript(id, old)
                else transcript(id, old, userRow(2, "Newly persisted text"))
            }
            chat.start()
            chat.open(session("telegram-example"))
            gateway.event("message.start", JSONObject(), 11, admissionId = "external-admission")
            withTimeout(3_000) { while (chat.items.filterIsInstance<UserItem>().size != 2) delay(10) }
            assertEquals(3, gateway.transcriptReads)
            assertEquals("Newly persisted text", chat.items.filterIsInstance<UserItem>().last().text)
        } finally {
            scope.cancel()
        }
    }

    @Test fun bridgeRevokedAfterInitialPresenceRefusesWithoutMarkingOrAnswering() = runBlocking {
        val gateway = FakeGateway().apply { prompts.put(approval("p", "printf sample")) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope)
            chat.start()
            chat.open(session("telegram-example"))
            val prompt = chat.externalPrompts.single()
            assertTrue(chat.nativePromptActionsAvailable)
            gateway.bridgePresent = false
            chat.nativePromptAnswer(prompt.target, "deny")
            assertEquals(2, gateway.requests.count { it.first == "plugin.herdr-bridge.status" })
            assertFalse(chat.nativePromptActionsAvailable)
            assertTrue(gateway.answerMethods.isEmpty())
            assertEquals(HermesNativePromptStatus.REFUSED, chat.nativePromptStatus(prompt.target))
        } finally {
            scope.cancel()
        }
    }

    @Test fun alreadyLoadedLegacyBridgeWithoutTokenCapabilityCannotMarkOrAnswer() = runBlocking {
        val gateway = FakeGateway().apply {
            prompts.put(approval("p", "printf sample"))
            bridgeStatus = { readyBridge().apply { remove("mark_tokens") } }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope)
            chat.start()
            chat.open(session("telegram-example"))
            val prompt = chat.externalPrompts.single()
            assertFalse(chat.nativePromptActionsAvailable)
            chat.nativePromptAnswer(prompt.target, "deny")
            assertTrue(gateway.answerMethods.isEmpty())
            assertTrue(chat.send(checkNotNull(chat.replyTarget), "Ordinary reply"))
        } finally {
            scope.cancel()
        }
    }

    @Test fun interfaceOneCannotMarkOrAnswerEvenWhenItAdvertisesTokens() = runBlocking {
        val gateway = FakeGateway().apply {
            prompts.put(approval("p", "printf sample"))
            bridgeStatus = { readyBridge().put("interface", 1) }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope)
            chat.start()
            chat.open(session("telegram-example"))
            val prompt = chat.externalPrompts.single()
            assertFalse(chat.nativePromptActionsAvailable)
            chat.nativePromptAnswer(prompt.target, "deny")
            assertTrue(gateway.answerMethods.isEmpty())
            assertTrue(chat.send(checkNotNull(chat.replyTarget), "Ordinary reply"))
            assertEquals("Ordinary reply", gateway.only("prompt.submit").getString("text"))
        } finally {
            scope.cancel()
        }
    }

    @Test fun unexpectedMarkerAcknowledgementRemovesOnlyThisAttemptsToken() = runBlocking {
        val gateway = FakeGateway().apply {
            prompts.put(approval("p", "printf sample"))
            bridgeMark = { JSONObject().put("marked", true).put("token", "someone-elses-token") }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope)
            chat.start()
            chat.open(session("telegram-example"))
            chat.nativePromptAnswer(chat.externalPrompts.single().target, "deny")
            assertEquals(listOf("plugin.herdr-bridge.mark", "plugin.herdr-bridge.unmark"), gateway.answerMethods)
            val mark = gateway.only("plugin.herdr-bridge.mark")
            val cleanup = gateway.only("plugin.herdr-bridge.unmark")
            assertEquals(mark.getString("token"), cleanup.getString("token"))
            assertEquals(setOf("session_id", "token"), cleanup.keys().asSequence().toSet())
        } finally {
            scope.cancel()
        }
    }

    @Test fun aFullSnapshotBufferRecoversAndAcceptsLaterPromptEvents() = runBlocking {
        val gateway = FakeGateway()
        val first = CompletableDeferred<JSONObject>()
        gateway.resumeResponse = { first.await() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope)
            chat.start()
            chat.open(session("telegram-example"))
            repeat(129) { gateway.event("message.delta", JSONObject(), it + 11) }
            gateway.resumeResponse = { id ->
                snapshot(id, JSONArray().put(approval("fresh", "printf fresh"))).put("last_sequence", 139)
            }
            first.complete(snapshot("telegram-example", JSONArray()))
            withTimeout(3_000) { while (chat.externalPrompts.isEmpty()) delay(10) }
            gateway.event("approval.request", approval("later", "printf later"), 140)
            assertEquals(listOf("fresh", "later"), chat.externalPrompts.map { it.target.promptId })
            assertEquals(2, gateway.requests.count { it.first == "session.resume" })
            assertTrue(gateway.requests.none { it.first == "session.detach" })
        } finally {
            scope.cancel()
        }
    }

    @Test fun replacementBufferOverflowRecoversAfterASlowOldSubscriptionDetach() = runBlocking {
        val gateway = FakeGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val replacing = CompletableDeferred<Unit>()
        val replacementSnapshot = CompletableDeferred<Unit>()
        val detach = CompletableDeferred<Unit>()
        var resumes = 0
        gateway.detachWait = detach
        gateway.resumeResponse = { id ->
            val attempt = ++resumes
            if (attempt == 2) {
                replacing.complete(Unit)
                replacementSnapshot.await()
            }
            snapshot(id, JSONArray().put(approval("prompt-$attempt", "printf test")))
                .put("subscription_id", "subscription-$attempt")
        }
        try {
            val chat = HermesChat(gateway, scope)
            chat.start()
            chat.open(session("telegram-example"))
            gateway.nativeReplayGap("telegram-example", 12)
            withTimeout(3_000) { replacing.await() }
            repeat(129) { gateway.event("message.delta", JSONObject(), it + 11) }
            replacementSnapshot.complete(Unit)
            withTimeout(3_000) { while (gateway.requests.none { it.first == "session.detach" }) delay(10) }
            delay(650)
            assertEquals(2, resumes)
            detach.complete(Unit)
            withTimeout(3_000) { while (chat.externalPrompts.isEmpty()) delay(10) }
            assertEquals("prompt-3", chat.externalPrompts.single().target.promptId)
        } finally {
            scope.cancel()
        }
    }

    @Test fun bufferedEventsAreAppliedOnlyInTheSnapshotEpochPastItsWatermark() = runBlocking {
        val gateway = FakeGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val resume = CompletableDeferred<JSONObject>()
        gateway.resumeResponse = { resume.await() }
        try {
            val chat = HermesChat(gateway, scope)
            chat.start()
            chat.open(session("telegram-example"))
            assertNull(chat.replyTarget)
            gateway.event("approval.request", approval("already-included", "printf old"), 9)
            gateway.event("approval.request", approval("new", "printf new"), 11)
            resume.complete(snapshot("telegram-example", JSONArray().put(approval("snapshot", "printf sample"))))
            withTimeout(3_000) { while (chat.externalPrompts.size < 2) yield() }
            assertEquals(listOf("snapshot", "new"), chat.externalPrompts.map { it.target.promptId })
            val old = chat.externalPrompts.first().target
            gateway.event("approval.request", approval("snapshot", "printf replacement"), 12)
            chat.nativePromptAnswer(old, "deny")
            assertTrue(chat.externalPrompts.isEmpty())
            assertTrue(gateway.answerMethods.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test fun anUnorderableBufferedControlFrameDisablesPromptActionsWithoutRepeatedResume() = runBlocking {
        val gateway = FakeGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val resume = CompletableDeferred<JSONObject>()
        gateway.resumeResponse = { resume.await() }
        try {
            val chat = HermesChat(gateway, scope)
            chat.start()
            chat.open(session("telegram-example"))
            gateway.event("approval.request", approval("other-epoch", "printf other"), 99, epoch = "unknown-epoch")
            resume.complete(snapshot("telegram-example", JSONArray().put(approval("uncertain", "printf sample"))))
            withTimeout(3_000) { while (chat.replyTarget == null) yield() }
            assertTrue(chat.externalPrompts.isEmpty())
            gateway.event("approval.request", approval("latest", "printf later"), 11)
            assertTrue(chat.externalPrompts.isEmpty())
            assertTrue(gateway.answerMethods.isEmpty())
            assertEquals(1, gateway.requests.count { it.first == "session.resume" })
        } finally {
            scope.cancel()
        }
    }

    @Test fun oldSocketEventsCannotReplaceTheCurrentPromptOrCloseTheNewView() = runBlocking {
        val gateway = FakeGateway().apply { prompts.put(approval("existing", "printf sample")) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope)
            chat.start()
            chat.open(session("telegram-example"))
            val obsolete = checkNotNull(gateway.connectionIdentity)
            chat.reconnect()
            val current = checkNotNull(gateway.connectionIdentity)
            assertNotSame(obsolete, current)
            gateway.event("approval.request", approval("obsolete", "printf stale"), 11, sourceConnection = obsolete)
            gateway.frames.emit(HermesSocketFrame(obsolete).put("method", "_closed"))
            assertEquals(HermesPhase.CHAT, chat.phase)
            assertEquals(listOf("existing"), chat.externalPrompts.map { it.target.promptId })
            gateway.event("approval.request", approval("current", "printf live"), 11, sourceConnection = current)
            assertEquals(listOf("existing", "current"), chat.externalPrompts.map { it.target.promptId })
        } finally {
            scope.cancel()
        }
    }

    private class FakeGateway(private val resumeAs: String? = null) : HermesGatewayPort {
        override var open = false
        override var connectionIdentity: Any? = null
        override val frames = MutableSharedFlow<JSONObject>()
        val requests = mutableListOf<Pair<String, JSONObject>>()
        val pinnedRequests = mutableListOf<Pair<String, Any>>()
        val declines = mutableListOf<Pair<Any, String>>()
        val submits get() = requests.filter { it.first == "prompt.submit" }.map { it.second }
        val prompts = JSONArray()
        var answerFailure: HermesError? = null
        var answerResponse: (suspend () -> JSONObject)? = null
        var bridgePresent = true
        var bridgeStatus: (suspend () -> JSONObject)? = null
        var bridgeMark: (suspend () -> JSONObject)? = null
        var resumeResponse: (suspend (String) -> JSONObject)? = null
        var detachWait: CompletableDeferred<Unit>? = null
        var sessionFeed: ((String) -> JSONArray)? = null
        var malformedSessionScope: String? = null
        var readTranscript: (suspend (String) -> JSONObject)? = null
        val transcriptReads get() = requests.count { it.first == "session.transcript" }
        val answerMethods get() = requests.map { it.first }.filter {
            it.endsWith(".respond") || it.endsWith(".mark") || it.endsWith(".unmark")
        }

        suspend fun event(
            type: String, payload: JSONObject, sequence: Int, sessionId: String = "telegram-example",
            admissionId: String? = null, epoch: String = "epoch", sourceConnection: Any? = null,
        ) {
            val frame = if (sourceConnection == null) JSONObject() else HermesSocketFrame(sourceConnection)
            frames.emit(frame.put("method", "event").put("params", JSONObject().put("type", type)
                .put("session_id", sessionId).put("replay_epoch", epoch).put("seq", sequence)
                .put("admission_id", admissionId).put("payload", payload)))
            yield()
        }

        /** Hermes gateway/session_events.py's overflow frame has no top-level seq or epoch. */
        suspend fun nativeReplayGap(sessionId: String, latest: Int) {
            val socket = checkNotNull(connectionIdentity)
            frames.emit(HermesSocketFrame(socket).put("jsonrpc", "2.0").put("method", "event")
                .put("params", JSONObject().put("type", "session.replay_gap").put("session_id", sessionId)
                    .put("payload", JSONObject().put("replay_epoch", "epoch").put("latest_seq", latest))))
            yield()
        }

        var nextSubmitError: JSONObject? = null
        var failNextSubmit = false
        var failConnect = false
        var reportUnknown = false
        var terminalOutcome: String? = null

        override suspend fun connect() {
            if (failConnect) error("Fixture gateway went offline")
            open = true
            connectionIdentity = Any()
        }
        override fun close() { open = false; connectionIdentity = null }
        override fun respond(id: Any, result: JSONObject) = error("Reply must not resolve an approval")
        override fun decline(id: Any, method: String) { declines += id to method }

        fun only(method: String) = requests.single { it.first == method }.second

        override suspend fun requestOnConnection(connection: Any, method: String, params: JSONObject, timeoutMs: Long): JSONObject {
            pinnedRequests += method to connection
            return super.requestOnConnection(connection, method, params, timeoutMs)
        }

        override suspend fun request(method: String, params: JSONObject, timeoutMs: Long): JSONObject {
            requests += method to params
            val id = params.optString("session_id")
            return when (method) {
                "session.resume" -> resumeResponse?.invoke(id) ?: snapshot(resumeAs ?: id, prompts)
                "session.detach" -> {
                    detachWait?.await()
                    JSONObject()
                }
                "session.transcript" -> readTranscript?.invoke(id) ?: transcript(id)
                "prompt.submit" -> {
                    nextSubmitError?.let {
                        nextSubmitError = null
                        throw hermesErrorFromJson(it, method)
                    }
                    if (failNextSubmit) {
                        failNextSubmit = false
                        throw HermesError("Connection lost")
                    }
                    receipt(id, if (reportUnknown) "unknown" else "queued")
                }
                "prompt.receipt" -> terminalOutcome?.let { receipt(id, "terminal").put("outcome", it) }
                    ?: receipt(id, if (reportUnknown) "unknown" else "started")
                "plugin.herdr-bridge.status" -> bridgeStatus?.invoke() ?: if (bridgePresent)
                    readyBridge()
                    else throw HermesError("unknown_method", -32601)
                "plugin.herdr-bridge.mark" -> {
                    val response = bridgeMark?.invoke() ?: JSONObject().put("marked", true)
                    if (response.opt("marked") == true && !response.has("token")) response.put("token", params.getString("token"))
                    response
                }
                "plugin.herdr-bridge.unmark" -> JSONObject().put("removed", true)
                "approval.respond", "clarify.respond" -> {
                    answerFailure?.let { throw it }
                    answerResponse?.invoke() ?: JSONObject().put("status", "resolved").put("prompt_id", params.getString("prompt_id"))
                }
                "session.list" -> {
                    val feed = params.getString("scope")
                    JSONObject().put("sessions", if (feed == malformedSessionScope) "malformed"
                        else sessionFeed?.invoke(feed) ?: JSONArray())
                }
                else -> JSONObject()
            }
        }
    }

    private companion object {
        fun readyBridge() = JSONObject().put("plugin", "herdr-bridge").put("interface", 2).put("outside_answers", true)
            .put("mark_tokens", true)

        fun snapshot(id: String, prompts: JSONArray) = JSONObject().put("session_id", id)
            .put("subscription_id", "subscription-$id").put("replay_epoch", "epoch")
            .put("last_sequence", 10).put("execution_generation", 7).put("prompts", prompts)

        fun sessionRow(
            id: String, sid: String, title: String, lastActive: Int, running: Boolean = false, source: String = "cli",
        ) = JSONObject().put("id", id).put("session_id", sid).put("title", title)
            .put("last_active_at", lastActive).put("running", running).put("source", source)

        fun transcript(id: String, vararg rows: JSONObject) =
            JSONObject().put("session_id", id).put("rows", JSONArray(rows.toList()))

        fun userRow(id: Int, text: String) =
            JSONObject().put("role", "user").put("row_id", id).put("content", text)

        fun approval(id: String, command: String) = JSONObject().put("kind", "approval").put("prompt_id", id)
            .put("execution_generation", 7).put("command", command)
            .put("choices", JSONArray(listOf("once", "deny", "session", "always")))

        fun receipt(id: String, status: String = "started") = JSONObject().put("admission_id", "receipt-example")
            .put("ref", JSONObject().put("session_id", id)).put("status", status)
    }
}
