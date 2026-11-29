package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.hermes.HermesGatewayPort
import com.billmongan.herdrdroid.hermes.HermesSession
import com.billmongan.herdrdroid.hermes.hermesSessionSourceLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import org.json.JSONObject
import java.util.UUID

internal data class GatewayPromptKey(val sessionId: String, val promptId: String, val generation: Long)

internal data class GatewayPrompt(val key: GatewayPromptKey, val session: HermesSession, val approval: Boolean) {
    val sourceLabel get() = hermesSessionSourceLabel(session.source)
}

internal data class GatewayQuestion(
    val token: String,
    val serverId: String,
    val serverLabel: String,
    val prompt: GatewayPrompt,
)

internal class HermesPromptFeed(private val token: () -> String = { UUID.randomUUID().toString() }) {
    private data class Location(val server: String, val key: GatewayPromptKey)
    private var answers = emptyMap<Location, GatewayQuestion>()

    fun find(token: String): GatewayQuestion? = answers.values.singleOrNull { it.token == token }

    fun replace(server: String, label: String, prompts: List<GatewayPrompt>): List<GatewayQuestion> {
        val before = answers
        answers = answers.filterKeys { it.server != server } + prompts.associate { prompt ->
            val key = Location(server, prompt.key)
            key to GatewayQuestion(before[key]?.token ?: token(), server, label, prompt)
        }
        return answers.values.toList()
    }

    fun remove(server: String): List<GatewayQuestion> = replace(server, "", emptyList())
}

/** [skip]: conversations not to read (the one the app's own chat is attached to shows its prompts itself). */
internal suspend fun listGatewayQuestions(gateway: HermesGatewayPort, skip: Set<String> = emptySet()): List<GatewayPrompt> {
    val connection = gateway.connectionIdentity ?: return emptyList()
    val rows = gateway.request("session.active_list", timeoutMs = 5_000).optJSONArray("sessions")
        ?: return emptyList()
    val prompts = mutableListOf<GatewayPrompt>()
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        if (row.optString("status") != "waiting") continue
        val source = (row.opt("source") as? String)?.trim()?.lowercase() ?: continue
        if (source in setOf("", "cli", "tui", "desktop", "local", "api_server", "webhook", "msgraph_webhook")) continue
        val id = (row.opt("id") as? String)?.takeIf(String::isNotBlank) ?: continue
        if (id in skip) continue
        // Keep the source only. The native title and preview may carry gateway routing metadata.
        val session = HermesSession(id, "${hermesSessionSourceLabel(source)} conversation", "", 0.0, source, true, null)
        try {
            prompts += readGatewayQuestions(gateway, session)
        } catch (_: TimeoutCancellationException) {
            // One slow conversation must not discard prompts already read from the others.
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            // The conversation may have closed after active_list.
        }
        if (gateway.connectionIdentity !== connection) return emptyList()
    }
    return prompts
}

/** A fresh, transcript-free snapshot. Detach the observer without ending or resetting the session. */
internal suspend fun readGatewayQuestions(gateway: HermesGatewayPort, session: HermesSession): List<GatewayPrompt> {
    val connection = gateway.connectionIdentity ?: return emptyList()
    val snapshot = try {
        gateway.request("session.resume", JSONObject().put("session_id", session.id)
            .put("omit_messages", true), timeoutMs = 5_000)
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
            GatewayPrompt(GatewayPromptKey(session.id, key, generation), session, approval)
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
