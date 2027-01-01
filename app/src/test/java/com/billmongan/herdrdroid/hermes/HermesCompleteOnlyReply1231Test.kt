package com.billmongan.herdrdroid.hermes

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.TextItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * pi-tmp11 hunt, 2026-12-31: the gateway can deliver a whole reply in one `message.complete` with no
 * `message.delta` before it (the Telegram pane's own reader prints exactly that case). The chat must
 * show it. Before the fix, a reply that followed another reply (the last item a TextItem) was dropped.
 */
@RunWith(RobolectricTestRunner::class)
class HermesCompleteOnlyReply1231Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private class Gateway : HermesGatewayPort {
        override var open = false
        override val frames = MutableSharedFlow<JSONObject>(extraBufferCapacity = 32)
        override suspend fun connect() {
            open = true
        }

        override suspend fun request(method: String, params: JSONObject, timeoutMs: Long): JSONObject = when (method) {
            "commands.catalog" -> JSONObject().put("pairs", JSONArray())
            "session.list" -> JSONObject().put("sessions", JSONArray())
            "session.create" -> JSONObject().put("session_id", "gw-new-1")
            else -> JSONObject()
        }

        override fun respond(id: Any, result: JSONObject) = Unit
        override fun decline(id: Any, method: String) = Unit
        override fun close() {
            open = false
        }
    }

    private suspend fun event(gw: Gateway, type: String, text: String?, alreadyStreamed: Boolean? = null, status: String? = null) {
        val payload = JSONObject().put("text", text ?: JSONObject.NULL)
        if (alreadyStreamed != null) payload.put("already_streamed", alreadyStreamed)
        if (status != null) payload.put("status", status)
        gw.frames.emit(
            JSONObject().put("method", "event").put(
                "params",
                JSONObject().put("type", type).put("session_id", "gw-new-1").put("payload", payload),
            ),
        )
        delay(10)
    }

    private fun texts(chat: HermesChat) = chat.items.filterIsInstance<TextItem>().map { it.text }

    @Test fun aReplyWithNoDeltaAfterAnotherReplyIsNotDropped() = runBlocking {
        val gw = Gateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000)
            chat.start()
            delay(20)
            chat.newChat()
            delay(20)
            event(gw, "message.delta", "First.")
            event(gw, "message.complete", "First.")
            delay(20)
            assertEquals(listOf("First."), texts(chat))
            event(gw, "message.complete", "Second.")
            delay(20)
            assertEquals(listOf("First.", "Second."), texts(chat))
        } finally {
            scope.cancel()
        }
    }

    @Test fun aStreamedReplyIsNotRepeatedByItsComplete() = runBlocking {
        val gw = Gateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000)
            chat.start()
            delay(20)
            chat.newChat()
            delay(20)
            event(gw, "message.delta", "Hello")
            event(gw, "message.complete", "Hello")
            delay(20)
            assertEquals(listOf("Hello"), texts(chat))
        } finally {
            scope.cancel()
        }
    }

    @Test fun anInterimTextIsNotRepeatedByItsComplete() = runBlocking {
        val gw = Gateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000)
            chat.start()
            delay(20)
            chat.newChat()
            delay(20)
            event(gw, "message.interim", "Note", alreadyStreamed = false)
            event(gw, "message.complete", "Note")
            delay(20)
            assertEquals(listOf("Note"), texts(chat))
        } finally {
            scope.cancel()
        }
    }

    @Test fun textAfterAnInterimNoteStartsItsOwnReply() = runBlocking {
        val gw = Gateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000)
            chat.start()
            delay(20)
            chat.newChat()
            delay(20)
            event(gw, "message.interim", "Looking.", alreadyStreamed = false)
            event(gw, "message.delta", "Found it.")
            event(gw, "message.complete", "Found it.")
            delay(20)
            assertEquals(listOf("Looking.", "Found it."), texts(chat))
        } finally {
            scope.cancel()
        }
    }

    @Test fun aStreamThatClosedItsTextIsNotRepeatedByItsComplete() = runBlocking {
        val gw = Gateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000)
            chat.start()
            delay(20)
            chat.newChat()
            delay(20)
            event(gw, "message.delta", "Hel")
            event(gw, "message.delta", "lo")
            event(gw, "message.delta", null)
            event(gw, "message.delta", " again")
            event(gw, "message.complete", "Hello again")
            delay(20)
            assertEquals(listOf("Hello", " again"), texts(chat))
        } finally {
            scope.cancel()
        }
    }

    @Test fun theAnswerAfterAToolIsShownWithoutADelta() = runBlocking {
        val gw = Gateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000)
            chat.start()
            delay(20)
            chat.newChat()
            delay(20)
            event(gw, "message.delta", "Let me look.")
            event(gw, "tool.start", "")
            event(gw, "message.complete", "All good.")
            delay(20)
            assertEquals(listOf("Let me look.", "All good."), texts(chat))
        } finally {
            scope.cancel()
        }
    }

    @Test fun anErrorAfterAClosedStreamIsShown() = runBlocking {
        val gw = Gateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000)
            chat.start()
            delay(20)
            chat.newChat()
            delay(20)
            event(gw, "message.delta", "Starting")
            event(gw, "message.delta", null)
            event(gw, "message.complete", "The model stopped.", status = "error")
            delay(20)
            assertEquals(listOf("Starting"), texts(chat))
            assertEquals(listOf("The model stopped."), chat.items.filterIsInstance<NoteItem>().map { it.text })
        } finally {
            scope.cancel()
        }
    }

    @Test fun aWholeReplyAfterANoteIsShown() = runBlocking {
        val gw = Gateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000)
            chat.start()
            delay(20)
            chat.newChat()
            delay(20)
            event(gw, "message.interim", "Looking.", alreadyStreamed = false)
            event(gw, "message.complete", "Found it.")
            delay(20)
            assertEquals(listOf("Looking.", "Found it."), texts(chat))
        } finally {
            scope.cancel()
        }
    }

    @Test fun twoEqualWholeRepliesAreBothShown() = runBlocking {
        val gw = Gateway()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gw, scope, pollDelayMs = 60_000)
            chat.start()
            delay(20)
            chat.newChat()
            delay(20)
            event(gw, "message.complete", "Done.")
            event(gw, "message.complete", "Done.")
            delay(20)
            assertEquals(listOf("Done.", "Done."), texts(chat))
        } finally {
            scope.cancel()
        }
    }
}
