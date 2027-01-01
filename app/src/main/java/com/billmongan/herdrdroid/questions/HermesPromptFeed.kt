package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.hermes.HermesGatewayPort
import com.billmongan.herdrdroid.hermes.HermesSession
import com.billmongan.herdrdroid.hermes.hermesSessionSourceLabel
import com.billmongan.herdrdroid.hermes.hermesClarifyLabelIsUnchanged
import com.billmongan.herdrdroid.hermes.isHermesMessagingSource
import com.billmongan.herdrdroid.hermes.visibleHermesCommand
import com.billmongan.herdrdroid.hermes.gatewayStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.TimeoutCancellationException
import org.json.JSONObject

internal data class GatewayPromptKey(val sessionId: String, val promptId: String, val generation: Long)

/** Display only. Never retain an attachment, transcript or answer token on the observer. */
internal data class HermesPreview(val text: String) {
    override fun toString() = "HermesPreview"
}

private fun telegramPreview(row: JSONObject, approval: Boolean): HermesPreview? {
    if (approval) return visibleHermesCommand(row)?.let(::HermesPreview)
    val title = (row.opt("question") as? String)?.takeIf(String::isNotBlank) ?: return null
    val choices = row.optJSONArray("choices")
    return HermesPreview(buildString {
        append(title)
        if (choices != null) for (i in 0 until choices.length()) {
            val choice = choices.opt(i) as? String ?: continue
            if (choice.isNotBlank() && hermesClarifyLabelIsUnchanged(choice)) append("\n• ").append(choice)
        }
    })
}

internal data class GatewayPrompt(val key: GatewayPromptKey, val session: HermesSession, val approval: Boolean, val preview: HermesPreview? = null) {
    val sourceLabel get() = hermesSessionSourceLabel(session.source)
}

internal suspend fun listGatewayQuestions(
    gateway: HermesGatewayPort,
    skip: Set<String> = emptySet(),
    active: JSONObject? = null,
): List<GatewayPrompt> {
    val connection = gateway.connectionIdentity ?: return emptyList()
    val rows = (active ?: gateway.request("session.active_list", timeoutMs = 15_000)).optJSONArray("sessions")
        ?: return emptyList()
    val sessions = mutableListOf<HermesSession>()
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        if (row.optString("status") != "waiting") continue
        val source = (row.opt("source") as? String)?.trim()?.lowercase() ?: continue
        if (!isHermesMessagingSource(source) || source == "webhook" || source == "msgraph_webhook") continue
        val id = (row.opt("id") as? String)?.takeIf(String::isNotBlank) ?: continue
        if (id in skip) continue
        // Keep the source only. The native title and preview may carry gateway routing metadata.
        sessions += HermesSession(id, "${hermesSessionSourceLabel(source)} conversation", "", 0.0, source, true, null)
    }
    val prompts = coroutineScope {
        sessions.distinctBy { it.id }.map { session ->
            async {
                try {
                    gatewayStep("watch resume") { readGatewayQuestions(gateway, session) }
                } catch (_: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    emptyList()
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    emptyList()
                }
            }
        }.awaitAll().flatten()
    }
    return if (gateway.connectionIdentity === connection) prompts else emptyList()
}

/** A fresh, transcript-free snapshot. Detach the observer without ending or resetting the session. */
internal suspend fun readGatewayQuestions(gateway: HermesGatewayPort, session: HermesSession): List<GatewayPrompt> {
    val connection = gateway.connectionIdentity ?: return emptyList()
    val snapshot = try {
        gateway.request("session.resume", JSONObject().put("session_id", session.id)
            .put("omit_messages", true), timeoutMs = 10_000)
    } catch (t: TimeoutCancellationException) {
        // A late reply belongs to this request id. Other sessions still use this socket.
        throw t
    } catch (c: CancellationException) {
        // If resume reached Hermes, closing frees a viewer whose subscription never arrived.
        if (gateway.connectionIdentity === connection) gateway.close()
        throw c
    }
    val id = snapshot.opt("session_id") as? String
    val subscription = snapshot.opt("subscription_id") as? String
    if (id.isNullOrBlank() || subscription.isNullOrBlank()) {
        // Without a handle, closing this read-only observer is the only way to release it.
        if (gateway.connectionIdentity === connection) gateway.close()
        return emptyList()
    }
    try {
        if (id != session.id || gateway.connectionIdentity !== connection) return emptyList()
        val generation = generationOf(snapshot) ?: return emptyList()
        val native = snapshot.optJSONArray("prompts") ?: return emptyList()
        return (0 until native.length()).mapNotNull { i ->
            val row = native.optJSONObject(i) ?: return@mapNotNull null
            val key = (row.opt("prompt_id") as? String)?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val pendingGeneration = generationOf(row)
            if (pendingGeneration != generation) return@mapNotNull null
            val approval = when (row.optString("kind")) {
                "approval" -> true
                "clarify" -> false
                else -> return@mapNotNull null
            }
            val preview = if (session.source == "telegram" && generation > 0) telegramPreview(row, approval) else null
            GatewayPrompt(GatewayPromptKey(session.id, key, generation), session, approval, preview)
        }.groupBy { it.key }.values.mapNotNull { it.distinct().singleOrNull() }
    } finally {
        if (gateway.connectionIdentity === connection) {
            try {
                gateway.request("session.detach", JSONObject().put("session_id", id)
                    .put("subscription_id", subscription), timeoutMs = 3_000)
            } catch (_: TimeoutCancellationException) {
                gateway.close()
            } catch (c: CancellationException) {
                gateway.close()
                throw c
            } catch (_: Exception) {
                gateway.close()
            }
        }
    }
}

private fun generationOf(row: JSONObject): Long? = when (val raw = row.opt("execution_generation")) {
    is Int -> raw.toLong()
    is Long -> raw
    else -> null
}?.takeIf { it >= 0 }
