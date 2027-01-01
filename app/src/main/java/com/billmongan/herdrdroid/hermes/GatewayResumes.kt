package com.billmongan.herdrdroid.hermes

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/** One outstanding viewer per conversation. A poll may stop waiting before the viewer arrives. */
internal class GatewayResumes(private val gateway: HermesGatewayPort) {
    private val lifetime = SupervisorJob()
    private val pending = mutableMapOf<String, Deferred<JSONObject>>()

    fun close() = lifetime.cancel()

    suspend fun snapshot(id: String): JSONObject {
        val connection = checkNotNull(gateway.connectionIdentity)
        val scope = CoroutineScope(currentCoroutineContext() + lifetime)
        val request = synchronized(pending) {
            check(id !in pending) { "Resume already pending" }
            scope.async { resumeAndDetach(connection, id) }.also { task ->
                pending[id] = task
                task.invokeOnCompletion { synchronized(pending) { pending.remove(id, task) } }
            }
        }
        return withTimeout(10_000) { request.await() }
    }

    private suspend fun resumeAndDetach(connection: Any, id: String): JSONObject {
        val snapshot = try {
            withTimeout(60_000) {
                gateway.requestOnConnection(connection, "session.resume",
                    JSONObject().put("session_id", id).put("omit_messages", true), timeoutMs = 60_000)
            }
        } catch (e: TimeoutCancellationException) {
            // No subscription handle arrived before the hard deadline. Release the viewer with its socket.
            if (gateway.connectionIdentity === connection) gateway.close()
            throw e
        }
        val session = snapshot.opt("session_id") as? String
        val sub = snapshot.opt("subscription_id") as? String
        if (session.isNullOrBlank() || sub.isNullOrBlank()) {
            if (gateway.connectionIdentity === connection) gateway.close()
            error("Missing viewer handle")
        }
        withContext(NonCancellable) {
            try {
                gateway.requestOnConnection(connection, "session.detach",
                    JSONObject().put("session_id", session).put("subscription_id", sub), timeoutMs = 3_000)
            } catch (e: Exception) {
                if (gateway.connectionIdentity === connection) gateway.close()
                throw e
            }
        }
        check(session == id && gateway.connectionIdentity === connection)
        return snapshot
    }
}
