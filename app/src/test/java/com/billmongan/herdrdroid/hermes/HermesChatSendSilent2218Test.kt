package com.billmongan.herdrdroid.hermes

import androidx.compose.runtime.MutableState
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * hd2218-chat-send-silent (the user 2026-12-15: "I couldn't send from chat view just now had to go to
 * terminal no reason given it just didn't do anything"): a chat-view Send never returns without
 * either going out or leaving a reason the composer can show. These tests drive the model layer,
 * where every refusal is decided.
 */
@RunWith(RobolectricTestRunner::class)
class HermesChatSendSilent2218Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    @Test fun aStaleTargetRefusesToSendAndSaysWhy() = runBlocking {
        val gateway = FakeGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = boundChat(gateway, scope)
            val stale = checkNotNull(chat.replyTarget)

            // The connection moved on (reconnect, socket swap) after the target was captured.
            gateway.connectionIdentity = Any()
            assertFalse("stale target must not send", chat.send(stale, "hello"))
            assertEquals("This conversation moved on. Reopen it or use the terminal.", chat.sendBlocked)
            assertTrue("nothing may reach the wire", gateway.submits.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test fun noConversationSelectedRefusesToSendAndSaysWhy() = runBlocking {
        val gateway = FakeGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = newChat(gateway, scope)
            // phase CHAT with no session bound: the composer's Send looks enabled but has no target.
            assertFalse(chat.send("hello"))
            assertEquals("No conversation is attached to this chat. Reopen the conversation or use the terminal.", chat.sendBlocked)
            assertTrue(gateway.submits.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test fun aSubmissionStillInFlightRefusesTheNextSendAndClearsOnceItLands() = runBlocking {
        val gateway = FakeGateway()
        val gate = CompletableDeferred<Unit>()
        gateway.submitGate = gate
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = boundChat(gateway, scope)
            val target = checkNotNull(chat.replyTarget)
            assertTrue(chat.send(target, "first"))
            assertEquals(SubmissionState.SENDING, chat.currentSubmission?.state)
            assertFalse("second send must wait, not vanish", chat.send(target, "second"))
            assertEquals("Waiting for the last message to be confirmed.", chat.sendBlocked)

            gate.complete(Unit)
            withTimeout(2_000) {
                while (chat.currentSubmission?.state == SubmissionState.SENDING) yield()
            }
            assertTrue(gateway.submits.isNotEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test fun aSuccessfulSendClearsAnEarlierReason() = runBlocking {
        val gateway = FakeGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = newChat(gateway, scope)
            assertFalse(chat.send("hello"))
            assertTrue(!chat.sendBlocked.isNullOrBlank())

            bind(chat, gateway)
            assertTrue(chat.send("hello"))
            assertNull(chat.sendBlocked)
        } finally {
            scope.cancel()
        }
    }

    @Test fun aBlankDraftRefusesAndSaysWhy() = runBlocking {
        val gateway = FakeGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = boundChat(gateway, scope)
            assertFalse(chat.send("   "))
            assertEquals("Type a message first.", chat.sendBlocked)
            assertTrue(gateway.submits.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test fun aSteerWithNoSessionRefusesAndSaysWhy() = runBlocking {
        val gateway = FakeGateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = boundChat(gateway, scope)
            // Working, but the CLI session is gone (it ended, or leaveExternal ran): a steer has
            // no session to address, so it must report failure rather than silently do nothing.
            val target = checkNotNull(chat.replyTarget)
            state<Boolean>(chat, "running").value = true
            field(chat, "sessionId").set(chat, null)
            assertFalse("a steer with no session must report failure", chat.steer("steer this"))
            assertFalse(chat.send(target, "steer this"))
            assertEquals("This chat lost its session. Reopen the conversation or use the terminal.", chat.sendBlocked)
        } finally {
            scope.cancel()
        }
    }

    /** A chat in CHAT phase with no session bound, as a conversation whose socket never attached. */
    private fun newChat(gateway: FakeGateway, scope: CoroutineScope): HermesChat {
        val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
        state<HermesPhase>(chat, "phase").value = HermesPhase.CHAT
        return chat
    }

    /** Binds a native CLI session so [HermesChat.replyTarget] is non-null, as a resumed pane does. */
    private fun boundChat(gateway: FakeGateway, scope: CoroutineScope): HermesChat {
        val chat = newChat(gateway, scope)
        bind(chat, gateway)
        return chat
    }

    private fun bind(chat: HermesChat, gateway: FakeGateway) {
        gateway.connectionIdentity = Any()
        field(chat, "sessionId").set(chat, "fixture-session")
        field(chat, "cliConnection").set(chat, gateway.connectionIdentity)
    }

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun <T> state(owner: Any, property: String): MutableState<T> =
        field(owner, "$property\$delegate").get(owner) as MutableState<T>

    private class FakeGateway : HermesGatewayPort {
        override var open = false
        override var connectionIdentity: Any? = null
        override val frames = MutableSharedFlow<JSONObject>()
        val submits = mutableListOf<Pair<String, JSONObject>>()
        var submitGate: CompletableDeferred<Unit>? = null

        override suspend fun connect() {
            open = true
            connectionIdentity = Any()
        }

        override fun close() {
            open = false
            connectionIdentity = null
        }

        override fun respond(id: Any, result: JSONObject) = Unit

        override fun decline(id: Any, method: String) = Unit

        override suspend fun request(method: String, params: JSONObject, timeoutMs: Long): JSONObject {
            if (method == "prompt.submit") {
                submits += method to params
                submitGate?.await()
            }
            return JSONObject()
        }
    }
}
