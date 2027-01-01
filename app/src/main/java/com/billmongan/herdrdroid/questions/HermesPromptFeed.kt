package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.hermes.GatewayResumes
import com.billmongan.herdrdroid.hermes.HermesGatewayPort
import com.billmongan.herdrdroid.hermes.HermesSession
import com.billmongan.herdrdroid.hermes.hermesSessionSourceLabel
import com.billmongan.herdrdroid.hermes.hermesClarifyLabelIsUnchanged
import com.billmongan.herdrdroid.hermes.isHermesMessagingSource
import com.billmongan.herdrdroid.hermes.visibleHermesCommand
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
    previous: List<GatewayPrompt> = emptyList(),
    resumes: GatewayResumes = GatewayResumes(gateway),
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
    resumes.retainSessions(sessions.map { it.id }.toSet())
    val prompts = coroutineScope {
        sessions.distinctBy { it.id }.map { session ->
            async {
                try {
                    readGatewayQuestions(gateway, session, resumes)
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    currentCoroutineContext().ensureActive()
                    previous.filter { it.key.sessionId == session.id }
                }
            }
        }.awaitAll().flatten()
    }
    return if (gateway.connectionIdentity == null || gateway.connectionIdentity === connection) prompts else previous.filter { old -> sessions.any { it.id == old.key.sessionId } }
}

/** A fresh, transcript-free snapshot. Detach the observer without ending or resetting the session. */
internal suspend fun readGatewayQuestions(
    gateway: HermesGatewayPort, session: HermesSession, resumes: GatewayResumes = GatewayResumes(gateway),
): List<GatewayPrompt> {
    val snapshot = resumes.snapshot(session.id)
    val id = session.id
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
}

private fun generationOf(row: JSONObject): Long? = when (val raw = row.opt("execution_generation")) {
    is Int -> raw.toLong()
    is Long -> raw
    else -> null
}?.takeIf { it >= 0 }
