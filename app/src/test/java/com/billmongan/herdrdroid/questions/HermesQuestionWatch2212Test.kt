package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.hermes.HermesGatewayPort
import com.billmongan.herdrdroid.hermes.HermesNativePrompt
import com.billmongan.herdrdroid.hermes.HermesNativePromptKind
import com.billmongan.herdrdroid.hermes.HermesNativePromptTarget
import com.billmongan.herdrdroid.hermes.HermesSession
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HermesQuestionWatch2212Test {
    private val telegram = HermesSession("tg-one", "Telegram conversation", "", 0.0, "telegram", true, null)
    private val other = HermesSession("tg-two", "Telegram conversation", "", 0.0, "telegram", true, null)

    private fun summary(session: HermesSession, prompt: String, generation: Long = 3, approval: Boolean = true) =
        GatewayPrompt(GatewayPromptKey(session.id, prompt, generation), session, approval)

    private fun native(session: HermesSession, prompt: String, kind: HermesNativePromptKind, generation: Long = 3) =
        HermesNativePrompt(HermesNativePromptTarget(session.id, prompt, generation, 0, Any(), Any()), kind,
            "Permission required", "printf ok", null, listOf("once", "deny"), false)

    @Test fun attachedConversationUsesTheChatsWholePromptAndDropsItsSummary() {
        val cards = mergeHermesPromptCards("server", listOf(summary(telegram, "old"), summary(other, "p2", approval = false)),
            telegram, listOf(native(telegram, "p1", HermesNativePromptKind.APPROVAL)), emptyList(), now = 100)
        assertEquals(listOf("server|tg-one|p1|3", "server|tg-two|p2|3"), cards.map { it.id })
        assertTrue(cards[0].approval)
        assertEquals("printf ok", cards[0].native?.command)
        assertNull(cards[1].native)
        assertFalse(cards[1].approval)
    }

    @Test fun nativePromptsOfAnotherConversationAreIgnoredAndNothingShowsWithoutAttachment() {
        val stray = native(other, "p9", HermesNativePromptKind.CLARIFY)
        assertTrue(mergeHermesPromptCards("server", emptyList(), telegram, listOf(stray), emptyList(), 1).isEmpty())
        assertTrue(mergeHermesPromptCards("server", emptyList(), null, listOf(stray), emptyList(), 1).isEmpty())
    }

    @Test fun cardsKeepTheirFirstSeenTimeAndANewGenerationIsANewCard() {
        val first = mergeHermesPromptCards("server", listOf(summary(other, "p")), null, emptyList(), emptyList(), now = 10)
        val again = mergeHermesPromptCards("server", listOf(summary(other, "p")), null, emptyList(), first, now = 50)
        assertEquals(10, again.single().since)
        val next = mergeHermesPromptCards("server", listOf(summary(other, "p", generation = 4)), null, emptyList(), again, now = 90)
        assertEquals(90, next.single().since)
        assertEquals("server|tg-two|p|4", next.single().id)
    }

    @Test fun alertsFireOncePerPromptAndClearWhenItIsGone() {
        val cards = mergeHermesPromptCards("server", listOf(summary(other, "a"), summary(other, "b")), null, emptyList(), emptyList(), 1)
        val first = hermesPromptAlerts(emptySet(), cards)
        assertEquals(cards, first.added)
        assertTrue(first.gone.isEmpty())
        val later = hermesPromptAlerts(cards.map { it.id }.toSet(), cards.drop(1))
        assertTrue(later.added.isEmpty())
        assertEquals(listOf(cards[0].id), later.gone)
    }

    @Test fun summariesAndActivityNameOnlyTheSourceAndTheAction() {
        val card = mergeHermesPromptCards("server", listOf(summary(other, "a")), null, emptyList(), emptyList(), 1).single()
        assertEquals("Hermes asks to approve a command in a Telegram conversation.", card.summary)
        assertFalse(card.summary.contains("tg-two"))
        assertEquals("Approved a Telegram command always", HermesPromptActivity(0, "Telegram", true, "always").text)
        assertEquals("Denied a Telegram approval", HermesPromptActivity(0, "Telegram", true, "deny").text)
        assertEquals("Answered a Telegram question", HermesPromptActivity(0, "Telegram", false, "clarify").text)
    }

    @Test fun suppressedPromptRemainsEligibleWhenAlertsBecomeVisible() {
        val card = mergeHermesPromptCards("server", listOf(summary(other, "p")), null, emptyList(), emptyList(), 1).single()
        assertTrue(hermesPromptAlerts(emptySet(), listOf(card)) { false }.added.isEmpty())
        assertEquals(listOf(card), hermesPromptAlerts(emptySet(), listOf(card)) { true }.added)
        assertTrue(hermesPromptAlerts(setOf(card.id), listOf(card)) { true }.added.isEmpty())
        assertEquals(listOf(card.id), hermesPromptAlerts(setOf(card.id), emptyList()) { false }.gone)
    }

    @Test fun onlyIssuedOpaqueHandlesOpenTheExactServerSessionAndGeneration() {
        var now = 1_000L
        var serial = 0
        val tokens = HermesPromptOpenTokens(mint = { "opaque-${++serial}" }, clock = { now })
        val card = mergeHermesPromptCards("server", listOf(summary(other, "p")), null, emptyList(), emptyList(), 1).single()
        val open = tokens.issue(card)
        assertNull(tokens.take(card.key.sessionId))
        assertNull(tokens.take("fake"))
        // Knowing the handle while locked doesn't consume it. Another server cannot replace its target.
        assertTrue(tokens.recognized(open))
        val another = tokens.issue(card.copy(serverId = "another"))
        assertEquals("another", tokens.take(another)?.serverId)
        assertEquals(HermesPromptOpenTokens.Target("server", card.key, card.session), tokens.take(open))
        assertNull(tokens.take(open))
        val expired = tokens.issue(card)
        now += 24 * 60 * 60 * 1_000L
        assertFalse(tokens.recognized(expired))
        assertNull(tokens.take(expired))
    }

    @Test fun notificationReadRequiresTheExactPendingGenerationAndId() = runBlocking {
        val gateway = Gateway()
        val watch = HermesQuestionWatch(gateway)
        assertTrue(watch.contains(other, GatewayPromptKey(other.id, "p", 2)))
        assertFalse(watch.contains(other, GatewayPromptKey(other.id, "p", 1)))
        assertFalse(watch.contains(other, GatewayPromptKey(other.id, "older", 2)))
        watch.close()
        assertFalse(watch.contains(other, GatewayPromptKey(other.id, "p", 2)))
        assertFalse(gateway.open)
    }

    @Test fun watchSkipsTheAttachedConversationIgnoresServerRequests() = runBlocking {
        val gateway = Gateway()
        val watch = HermesQuestionWatch(gateway)
        val read = checkNotNull(watch.read(setOf("tg-one")))
        assertEquals(listOf("tg-two"), read.map { it.key.sessionId })
        assertTrue(gateway.calls.none { it.second.optString("session_id") == "tg-one" })
        gateway.frames.emit(JSONObject().put("method", "approval.request").put("id", 41))
        yield()
        assertTrue(gateway.declines.isEmpty())
        assertTrue(gateway.calls.none { it.first.endsWith(".respond") || it.first.contains("herdr-bridge") })
        watch.close()
        assertFalse(gateway.open)
    }

    @Test fun aFailedReadClosesOnlyTheWatchSocketAndReportsUnknown() = runBlocking {
        val gateway = Gateway().apply { failList = true }
        assertNull(HermesQuestionWatch(gateway).read(emptySet()))
        assertFalse(gateway.open)
    }

    @Test fun aSlowListDoesNotReconnectTheWatcher() = kotlinx.coroutines.test.runTest {
        val gateway = Gateway().apply { slowList = true }
        val watch = HermesQuestionWatch(gateway)
        watch.read(emptySet())
        assertTrue(gateway.open)
        gateway.slowList = false
        assertEquals(2, checkNotNull(watch.read(emptySet())).size)
        assertEquals(1, gateway.connects)
        watch.close()
    }

    @Test fun aHungMiddleConversationDoesNotDropEitherNeighbour() = kotlinx.coroutines.test.runTest {
        val gateway = Gateway().apply { slowMiddle = true }
        val watch = HermesQuestionWatch(gateway)
        val cards = checkNotNull(watch.read(emptySet()))
        assertEquals(listOf("tg-one", "tg-three"), cards.map { it.key.sessionId })
        assertTrue(gateway.open)
        assertTrue(testScheduler.currentTime <= 10_000L)
        assertEquals(2, gateway.calls.count { it.first == "session.detach" })
        watch.close()
    }

    @Test fun fastWatchLogsOnlyCountChanges() = kotlinx.coroutines.test.runTest {
        val watch = HermesQuestionWatch(Gateway())
        val log = com.billmongan.herdrdroid.diag.DiagLog
        log.clear()
        watch.read(emptySet())
        val before = log.text()
        assertTrue(before.contains("watch prompts=2"))
        repeat(100) { watch.read(emptySet()) }
        assertEquals(before, log.text())
        watch.read(setOf("tg-two"))
        assertTrue(log.text().contains("watch prompts=1"))
        watch.close()
    }

    @Test fun aLateConversationKeepsItsAlertAndDetachesOnce() = kotlinx.coroutines.test.runTest {
        val gateway = Gateway()
        val watch = HermesQuestionWatch(gateway)
        var known = emptySet<String>()
        var sounds = 0
        suspend fun poll() {
            val prompts = checkNotNull(watch.read(emptySet())).filter { it.key.sessionId == "tg-two" }
            val cards = mergeHermesPromptCards("server", prompts, null, emptyList(), emptyList(), 1)
            sounds += hermesPromptAlerts(known, cards).added.size
            known = cards.map { it.id }.toSet()
        }
        poll()
        gateway.slowMiddle = true
        poll()
        poll()
        fun count(method: String) = gateway.calls.count { it.first == method && it.second.optString("session_id") == "tg-two" }
        assertEquals(2, count("session.resume"))
        testScheduler.advanceTimeBy(25_001 - testScheduler.currentTime)
        assertEquals(2, count("session.detach"))
        gateway.slowMiddle = false
        poll()
        assertEquals(1, sounds)
        watch.close()
    }

    @Test fun aFailedDetachDoesNotWithdrawTheNotificationSnapshot() = kotlinx.coroutines.test.runTest {
        val gateway = Gateway().apply { failDetach = true }
        val watch = HermesQuestionWatch(gateway)
        val cards = checkNotNull(watch.read(setOf("tg-two")))
        assertEquals("tg-one", cards.single().key.sessionId)
        assertFalse(gateway.open)
        watch.close()
    }

    @Test fun replacementWatchPreservesAlertsOnItsFirstFailure() = kotlinx.coroutines.test.runTest {
        val first = HermesQuestionWatch(Gateway())
        val previous = checkNotNull(first.read(emptySet()))
        first.close()
        val watch = HermesQuestionWatch(Gateway().apply { slowMiddle = true }, previous)
        val next = checkNotNull(watch.read(emptySet()))
        assertTrue(next.containsAll(previous))
        watch.close()
    }

    @Test fun transientFailureDoesNotWithdrawAnAlert() = kotlinx.coroutines.test.runTest {
        val gateway = Gateway()
        val watch = HermesQuestionWatch(gateway)
        val first = checkNotNull(watch.read(emptySet())).map { it.key }
        gateway.slowMiddle = true
        val next = checkNotNull(watch.read(emptySet())).map { it.key }
        assertTrue(next.containsAll(first))
        watch.close()
    }

    private class Gateway : HermesGatewayPort {
        override var open = false
        override val frames = MutableSharedFlow<JSONObject>()
        val calls = mutableListOf<Pair<String, JSONObject>>()
        val declines = mutableListOf<Pair<Any, String>>()
        var failDetach = false
        var failList = false
        var slowList = false
        var slowMiddle = false
        var connects = 0
        override suspend fun connect() { connects++; open = true }
        override fun close() { open = false }
        override fun respond(id: Any, result: JSONObject) = error("Read-only observer answered the gateway")
        override fun decline(id: Any, method: String) { declines += id to method }

        override suspend fun request(method: String, params: JSONObject, timeoutMs: Long): JSONObject {
            calls += method to params
            if (slowList && method == "session.active_list") kotlinx.coroutines.withTimeout(timeoutMs) { kotlinx.coroutines.delay(6_000) }
            if (slowMiddle && method == "session.resume" && params.optString("session_id") == "tg-two") {
                kotlinx.coroutines.withTimeout(timeoutMs) { kotlinx.coroutines.delay(25_000) }
            }
            return when (method) {
                "session.active_list" -> {
                    if (failList) error("gateway not answering")
                    JSONObject().put("sessions", JSONArray()
                        .put(JSONObject().put("id", "tg-one").put("source", "telegram").put("status", "waiting"))
                        .put(JSONObject().put("id", "tg-two").put("source", "telegram").put("status", "waiting"))
                        .put(JSONObject().put("id", "tg-three").put("source", "telegram").put("status", if (slowMiddle) "waiting" else "idle")))
                }
                "session.resume" -> JSONObject().put("session_id", params.getString("session_id"))
                    .put("subscription_id", "sub").put("execution_generation", 2)
                    .put("prompts", JSONArray().put(JSONObject().put("kind", "approval").put("prompt_id", "p")
                        .put("execution_generation", 2)))
                "session.detach" -> if (failDetach) error("detach failed") else JSONObject()
                else -> error("Unexpected request: $method")
            }
        }
    }
}
