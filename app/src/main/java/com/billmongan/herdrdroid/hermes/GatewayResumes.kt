package com.billmongan.herdrdroid.hermes

import com.billmongan.herdrdroid.diag.DiagLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/** One outstanding viewer per conversation. A poll may stop waiting before the viewer arrives. */
internal class GatewayResumes(private val gateway: HermesGatewayPort) {
    private val lifetime = SupervisorJob()
    private val pending = mutableSetOf<String>()
    private val failing = mutableSetOf<String>()

    fun retainSessions(ids: Set<String>) = synchronized(failing) { failing.retainAll(ids) }

    fun close() = lifetime.cancel()

    suspend fun snapshot(id: String): JSONObject {
        val connection = checkNotNull(gateway.connectionIdentity)
        val scope = CoroutineScope(currentCoroutineContext() + lifetime)
        val reply = CompletableDeferred<JSONObject>()
        check(synchronized(pending) { pending.add(id) }) { "Resume already pending" }
        val start = System.nanoTime()
        scope.async { resumeAndDetach(connection, id, reply) }.invokeOnCompletion { cause ->
            synchronized(pending) { pending.remove(id) }
            if (cause != null) reply.completeExceptionally(cause)
        }
        fun elapsed() = (System.nanoTime() - start) / 1_000_000
        return try {
            val snapshot = withTimeout(10_000) { reply.await() }
            if (synchronized(failing) { failing.remove(id) }) {
                DiagLog.log("hermes", "resume recovered ${elapsed()} ms")
            } else if (elapsed() > 1_000) DiagLog.log("hermes", "resume ${elapsed()} ms")
            snapshot
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            currentCoroutineContext().ensureActive()
            synchronized(failing) {
                if (failing.add(id)) DiagLog.log("hermes", "resume skipped=${failing.size} ${elapsed()} ms ${e.javaClass.simpleName}")
            }
            throw e
        }
    }

    private suspend fun resumeAndDetach(connection: Any, id: String, reply: CompletableDeferred<JSONObject>) {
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
        try {
            check(session == id && gateway.connectionIdentity === connection)
            reply.complete(snapshot)
        } finally {
            // The snapshot is usable now. Keep the slot until the viewer is released.
            withContext(NonCancellable) {
                try {
                    withTimeout(3_000) {
                        gateway.requestOnConnection(connection, "session.detach",
                            JSONObject().put("session_id", session).put("subscription_id", sub), timeoutMs = 3_000)
                    }
                } catch (e: Exception) {
                    if (gateway.connectionIdentity === connection) gateway.close()
                }
            }
        }
    }
}
