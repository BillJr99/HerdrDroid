package com.billmongan.herdrdroid.hermes

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

private const val BRIDGE_STATUS = "plugin.herdr-bridge.status"
private const val BRIDGE_MARK = "plugin.herdr-bridge.mark"
private const val BRIDGE_UNMARK = "plugin.herdr-bridge.unmark"
private const val BRIDGE_TIMEOUT_MS = 5_000L

internal suspend fun HermesGatewayPort.hasHermesBridge(connection: Any): Boolean {
    val status = requestOnConnection(connection, BRIDGE_STATUS, JSONObject(), BRIDGE_TIMEOUT_MS)
    return status.opt("plugin") == "herdr-bridge" &&
        status.nativeNonnegativeLong("interface") == 2L && status.opt("outside_answers") == true &&
        status.opt("mark_tokens") == true
}

internal suspend fun HermesGatewayPort.answerHermesNativePrompt(
    prompt: HermesNativePrompt,
    value: String,
    current: () -> Boolean,
): HermesNativePromptStatus {
    val target = prompt.target
    val approval = prompt.kind == HermesNativePromptKind.APPROVAL
    val token = UUID.randomUUID().toString()
    val cleanup = JSONObject().put("session_id", target.sessionId).put("token", token)
    val mark = JSONObject().put("session_id", target.sessionId)
        .put("kind", if (approval) "approval" else "clarify")
        .put("choice", if (approval) value else if (value.isBlank()) "skip" else "answer")
        .put("surface", "herdrdroid").put("token", token)
    val marked = try {
        val reply = requestOnConnection(target.connection, BRIDGE_MARK, mark, BRIDGE_TIMEOUT_MS)
        when {
            reply.opt("marked") == true && reply.opt("token") == token -> true
            reply.opt("marked") == false -> false
            else -> null
        }
    } catch (_: TimeoutCancellationException) {
        null
    } catch (c: CancellationException) {
        removeUnsentMark(target.connection, cleanup)
        throw c
    } catch (e: HermesError) {
        if (e.code != null || e.errorKind != null) false else null
    } catch (_: Exception) {
        null
    }
    if (marked != true) {
        if (marked != false) unmarkHermesNativePrompt(target.connection, cleanup)
        return HermesNativePromptStatus.REFUSED
    }
    try {
        currentCoroutineContext().ensureActive()
    } catch (c: CancellationException) {
        removeUnsentMark(target.connection, cleanup)
        throw c
    }
    if (!current()) {
        removeUnsentMark(target.connection, cleanup)
        return HermesNativePromptStatus.ANSWERED_ELSEWHERE
    }
    val params = JSONObject().put("session_id", target.sessionId)
        .put("execution_generation", target.executionGeneration).put("prompt_id", target.promptId)
        .put(if (approval) "choice" else "answer", value)
    val result = try {
        val reply = requestOnConnection(target.connection, if (approval) "approval.respond" else "clarify.respond", params)
        if (reply.opt("prompt_id") != target.promptId) HermesNativePromptStatus.NOT_CONFIRMED
        else when (reply.opt("status")) {
            "resolved" -> HermesNativePromptStatus.ANSWERED
            "already_resolved" -> HermesNativePromptStatus.ANSWERED_ELSEWHERE
            else -> HermesNativePromptStatus.NOT_CONFIRMED
        }
    } catch (_: TimeoutCancellationException) {
        HermesNativePromptStatus.NOT_CONFIRMED
    } catch (c: CancellationException) {
        throw c
    } catch (e: HermesError) {
        val reason = e.errorKind ?: e.message
        when {
            reason in setOf("already_resolved", "stale_generation") -> HermesNativePromptStatus.ANSWERED_ELSEWHERE
            reason in setOf("permission_denied", "invalid_params", "not_found", "unknown_method") ||
                e.code in setOf(-32600, -32601, -32602) -> HermesNativePromptStatus.REFUSED
            else -> HermesNativePromptStatus.NOT_CONFIRMED
        }
    } catch (_: Exception) {
        HermesNativePromptStatus.NOT_CONFIRMED
    }
    if (result != HermesNativePromptStatus.ANSWERED) {
        // A missing receipt cannot prove the answer landed. Clear only this attempt's marker.
        unmarkHermesNativePrompt(target.connection, cleanup)
    }
    return result
}

private suspend fun HermesGatewayPort.removeUnsentMark(connection: Any, params: JSONObject) =
    withContext(NonCancellable) { unmarkHermesNativePrompt(connection, params) }

private suspend fun HermesGatewayPort.unmarkHermesNativePrompt(connection: Any, params: JSONObject) {
    try {
        requestOnConnection(connection, BRIDGE_UNMARK, params, BRIDGE_TIMEOUT_MS)
    } catch (_: TimeoutCancellationException) {
        // An unused marker expires at the gateway.
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        // Cleanup is best effort and must never reconnect.
    }
}
