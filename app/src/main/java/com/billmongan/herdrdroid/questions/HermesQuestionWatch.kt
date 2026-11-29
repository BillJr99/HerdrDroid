package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.hermes.HermesGatewayPort
import com.billmongan.herdrdroid.hermes.HermesNativePrompt
import com.billmongan.herdrdroid.hermes.HermesNativePromptKind
import com.billmongan.herdrdroid.hermes.HermesSession
import com.billmongan.herdrdroid.hermes.hermesSessionSourceLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/*
 * 2.2.12: Hermes messaging prompts (Telegram approvals and clarify questions) outside the Hermes chat.
 * The Questions view, the alerts and the activity list show them from any screen. Nothing here
 * answers: an answer goes only through the app's Hermes chat attached to that conversation
 * ([com.billmongan.herdrdroid.hermes.HermesChat.nativePromptAnswer]), with its bridge capability
 * check, mark tokens and confirm dialogs.
 */

/** One waiting Hermes prompt on the open server, as the Questions view and the alerts show it. */
internal data class HermesPromptCard(
    val serverId: String,
    val key: GatewayPromptKey,
    val session: HermesSession,
    val approval: Boolean,
    /** When the app first saw this prompt waiting (milliseconds). */
    val since: Long,
    /** The whole prompt, when the app's chat is attached to its conversation; null for a summary. */
    val native: HermesNativePrompt? = null,
) {
    val id: String get() = "$serverId|${key.sessionId}|${key.promptId}|${key.generation}"
    val sourceLabel: String get() = hermesSessionSourceLabel(session.source)
    /** What the card and the alert say, with no chat ids, titles or command text. */
    val summary: String get() = if (approval) "Hermes asks to approve a command in a $sourceLabel conversation."
        else "Hermes has a question in a $sourceLabel conversation."
}

/** An answer sent from this phone, for the activity list. The response text is never kept. */
internal data class HermesPromptActivity(val at: Long, val sourceLabel: String, val approval: Boolean, val action: String) {
    val text: String get() = when {
        !approval -> "Answered a $sourceLabel question"
        action == "deny" -> "Denied a $sourceLabel approval"
        action == "once" -> "Approved a $sourceLabel command once"
        action == "session" -> "Approved a $sourceLabel command for the session"
        action == "always" -> "Approved a $sourceLabel command always"
        else -> "Answered a $sourceLabel approval"
    }
}

/** At most this many answers stay in the activity list. */
internal const val HERMES_PROMPT_ACTIVITY_MAX = 20

/**
 * The cards to show: the attached conversation's whole prompts ([native], read by the chat itself),
 * then the read-only summaries of every other waiting conversation ([feed]). A summary of the
 * attached conversation is dropped, since the chat's own view of it is the current one. A card
 * keeps the time it was first seen ([before]).
 */
internal fun mergeHermesPromptCards(
    serverId: String,
    feed: List<GatewayPrompt>,
    attached: HermesSession?,
    native: List<HermesNativePrompt>,
    before: List<HermesPromptCard>,
    now: Long,
): List<HermesPromptCard> {
    val since = before.associate { it.id to it.since }
    val whole = if (attached == null) emptyList() else native.filter { it.target.sessionId == attached.id }.map { p ->
        HermesPromptCard(serverId, GatewayPromptKey(p.target.sessionId, p.target.promptId, p.target.executionGeneration),
            attached, p.kind == HermesNativePromptKind.APPROVAL, 0L, p)
    }
    val summaries = feed.filter { it.key.sessionId != attached?.id }
        .map { HermesPromptCard(serverId, it.key, it.session, it.approval, 0L) }
    return (whole + summaries).distinctBy { it.id }.map { it.copy(since = since[it.id] ?: now) }
        .sortedWith(compareBy({ it.since }, { it.id }))
}

/** The prompts that need an alert now ([added]) and those whose alert should go ([gone]). */
internal data class HermesPromptAlerts(val added: List<HermesPromptCard>, val gone: List<String>)

internal fun hermesPromptAlerts(alerted: Set<String>, cards: List<HermesPromptCard>): HermesPromptAlerts {
    val ids = cards.mapTo(hashSetOf()) { it.id }
    return HermesPromptAlerts(cards.filter { it.id !in alerted }, alerted.filter { it !in ids })
}

/**
 * The read-only summary feed on a gateway socket of its own, so a failed read that closes its
 * observer never closes the chat's connection. Any request the gateway sends this socket is declined.
 */
internal class HermesQuestionWatch(private val gateway: HermesGatewayPort, private val scope: CoroutineScope) {
    private var listening: Job? = null
    private var listenedTo: Any? = null

    /** Every waiting messaging prompt except those in [skip]; null when the gateway can't be read now. */
    suspend fun read(skip: Set<String>): List<GatewayPrompt>? = try {
        if (!gateway.open) gateway.connect()
        listen()
        listGatewayQuestions(gateway, skip)
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        gateway.close()
        null
    }

    private fun listen() {
        val connection = gateway.connectionIdentity ?: return
        if (listenedTo === connection && listening?.isActive == true) return
        listening?.cancel()
        listenedTo = connection
        listening = scope.launch {
            gateway.frames.collect { f ->
                if (!gateway.acceptsFrame(f)) return@collect
                val method = f.optString("method")
                if (method.isNotBlank() && method != "event" && method != "_closed" && f.has("id")) gateway.decline(f.get("id"), method)
            }
        }
    }

    fun close() {
        listening?.cancel()
        listening = null
        listenedTo = null
        gateway.close()
    }
}
