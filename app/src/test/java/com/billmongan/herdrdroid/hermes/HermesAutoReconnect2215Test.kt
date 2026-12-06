package com.billmongan.herdrdroid.hermes

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.AutoReconnect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 2.2.15 (card hd2215-auto-recover): Hermes's chat reconnects by itself after its gateway drops, with
 * growing waits, instead of waiting on the Reconnect button; the button is the way only after every
 * automatic try failed. A reconnect only signs in and lists: nothing is submitted or answered.
 */
@RunWith(RobolectricTestRunner::class)
class HermesAutoReconnect2215Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private suspend fun until(done: () -> Boolean) = withTimeout(5_000) { while (!done()) delay(5) }

    @Test fun aFailedConnectIsTriedAgainByItselfUntilItWorks() = runBlocking {
        val gateway = Gateway(failures = 2)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000, reconnectDelays = listOf(20L, 20L, 20L, 20L))
            chat.start()
            assertEquals(HermesPhase.OFFLINE, chat.phase)
            assertTrue(checkNotNull(chat.problem).contains("Reconnecting to Hermes automatically"))
            until { chat.phase == HermesPhase.PICKER }
            assertEquals(3, gateway.connects)
            assertNull(chat.problem)
            assertTrue("nothing submitted or answered: ${gateway.methods}",
                gateway.methods.none { it == "prompt.submit" || it.endsWith(".respond") })
        } finally {
            scope.cancel()
        }
    }

    @Test fun aDroppedConnectionReconnectsByItself() = runBlocking {
        val gateway = Gateway(failures = 0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000, reconnectDelays = listOf(20L, 20L))
            chat.start()
            until { chat.phase == HermesPhase.PICKER }
            gateway.close()
            gateway.frames.emit(JSONObject().put("method", "_closed"))
            until { gateway.connects == 2 && chat.phase == HermesPhase.PICKER }
        } finally {
            scope.cancel()
        }
    }

    @Test fun afterEveryAutomaticTryFailsTheReconnectButtonIsTheWay() = runBlocking {
        val gateway = Gateway(failures = 100)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000, reconnectDelays = listOf(10L, 10L, 10L))
            chat.start()
            until { chat.problem?.contains("Tap Reconnect") == true }
            assertEquals("the first connect and three automatic tries, no more", 4, gateway.connects)
            assertEquals(AutoReconnect.gaveUp(3, "Fixture gateway went offline"), chat.problem)
            delay(100)
            assertEquals(4, gateway.connects)
            // A tap starts again, and works once the gateway is back.
            gateway.failures = 0
            chat.reconnect()
            until { chat.phase == HermesPhase.PICKER }
        } finally {
            scope.cancel()
        }
    }

    @Test fun aClosedChatNeverReconnects() = runBlocking {
        val gateway = Gateway(failures = 100)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000, reconnectDelays = listOf(30L, 30L))
            chat.start()
            assertEquals(1, gateway.connects)
            chat.close()
            delay(150)
            assertEquals(1, gateway.connects)
        } finally {
            scope.cancel()
        }
    }

    @Test fun withoutASchedulePhaseStaysOfflineAsBefore() = runBlocking {
        val gateway = Gateway(failures = 100)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val chat = HermesChat(gateway, scope, pollDelayMs = 60_000)
            chat.start()
            delay(100)
            assertEquals(HermesPhase.OFFLINE, chat.phase)
            assertEquals(1, gateway.connects)
        } finally {
            scope.cancel()
        }
    }

    private class Gateway(var failures: Int) : HermesGatewayPort {
        override var open = false
        override var connectionIdentity: Any? = null
        override val frames = MutableSharedFlow<JSONObject>()
        var connects = 0
        val methods = mutableListOf<String>()
        override suspend fun connect() {
            connects++
            if (failures > 0) { failures--; error("Fixture gateway went offline") }
            open = true
            connectionIdentity = Any()
        }
        override suspend fun request(method: String, params: JSONObject, timeoutMs: Long): JSONObject {
            methods += method
            return when (method) {
                "session.list" -> JSONObject().put("sessions", JSONArray())
                else -> JSONObject()
            }
        }
        override fun respond(id: Any, result: JSONObject) = error("never answered by a reconnect")
        override fun decline(id: Any, method: String) = error("never declined by a reconnect")
        override fun close() { open = false; connectionIdentity = null }
    }
}
