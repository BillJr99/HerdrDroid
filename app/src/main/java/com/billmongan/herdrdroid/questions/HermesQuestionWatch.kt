package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.hermes.HermesGatewayPort
import com.billmongan.herdrdroid.hermes.HermesLiveState
import com.billmongan.herdrdroid.hermes.HermesNativePrompt
import com.billmongan.herdrdroid.hermes.HermesNativePromptKind
import com.billmongan.herdrdroid.hermes.HermesSession
import com.billmongan.herdrdroid.hermes.hermesSessionSourceLabel
import com.billmongan.herdrdroid.hermes.gatewayStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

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
    val preview: HermesPreview? = null,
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
        .map { HermesPromptCard(serverId, it.key, it.session, it.approval, 0L, preview = it.preview) }
    return (whole + summaries).distinctBy { it.id }.map { it.copy(since = since[it.id] ?: now) }
        .sortedWith(compareBy({ it.since }, { it.id }))
}

/** The prompts that need an alert now ([added]) and those whose alert should go ([gone]). */
internal data class HermesPromptAlerts(val added: List<HermesPromptCard>, val gone: List<String>)

internal fun hermesPromptAlerts(
    alerted: Set<String>, cards: List<HermesPromptCard>, eligible: (HermesPromptCard) -> Boolean = { true },
): HermesPromptAlerts {
    val ids = cards.mapTo(hashSetOf()) { it.id }
    return HermesPromptAlerts(cards.filter { it.id !in alerted && eligible(it) }, alerted.filter { it !in ids })
}

/** Only the opaque key crosses Android's notification intent boundary. */
internal class HermesPromptOpenTokens(
    private val mint: () -> String = { UUID.randomUUID().toString() },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    internal data class Target(val serverId: String, val key: GatewayPromptKey, val session: HermesSession)
    private data class Issued(val target: Target, val at: Long)
    private val issued = linkedMapOf<String, Issued>()

    fun issue(card: HermesPromptCard): String {
        val now = clock()
        issued.values.removeAll { now - it.at >= MAX_AGE_MS }
        if (issued.size >= MAX_OPEN_TOKENS) issued.remove(issued.keys.first())
        return mint().also { issued[it] = Issued(Target(card.serverId, card.key, card.session), now) }
    }

    fun forget(key: String) { issued.remove(key) }

    fun recognized(key: String): Boolean = issued[key]?.let(::current) == true

    /** The live target without consuming it; null when unknown or expired. */
    fun peek(key: String): Target? = issued[key]?.takeIf(::current)?.target

    fun take(key: String): Target? = issued.remove(key)?.takeIf(::current)?.target

    private fun current(open: Issued): Boolean = (clock() - open.at) in 0L until MAX_AGE_MS

    private companion object {
        const val MAX_AGE_MS = 24 * 60 * 60 * 1_000L
        const val MAX_OPEN_TOKENS = 256
    }
}

/**
 * The snapshot observer owns a socket with viewer requests disabled. It deliberately has no
 * frame consumer: it cannot mistake an incoming approval, clarification or secret request for
 * an operator's decision.
 */
internal class HermesQuestionWatch(
    private val gateway: HermesGatewayPort,
    private var previous: List<GatewayPrompt> = emptyList(),
) {
    private val lane = Mutex()
    private val resumes = com.billmongan.herdrdroid.hermes.GatewayResumes(gateway)
    @Volatile private var closed = false

    data class Snapshot(val states: List<HermesLiveState>, val prompts: List<GatewayPrompt>)

    suspend fun read(skip: Set<String>): List<GatewayPrompt>? = readState(skip)?.prompts

    suspend fun readState(skip: Set<String>): Snapshot? = observe {
        val active = gatewayStep("watch list") { gateway.request("session.active_list", timeoutMs = 15_000) }
        checkNotNull(active.optJSONArray("sessions"))
        val prompts = listGatewayQuestions(gateway, skip, active, previous, resumes)
        if (prompts.size != previous.size) com.billmongan.herdrdroid.diag.DiagLog.log("hermes", "watch prompts=${prompts.size}")
        previous = prompts
        Snapshot(HermesLiveState.fromResult(active), prompts)
    }

    suspend fun contains(session: HermesSession, key: GatewayPromptKey): Boolean =
        observe { readGatewayQuestions(gateway, session, resumes).any { it.key == key } } == true

    private suspend fun <T> observe(read: suspend () -> T): T? = lane.withLock {
        if (closed) return@withLock null
        try {
            if (!gateway.open) try {
                gateway.connect()
            } catch (e: CancellationException) {
                gateway.close()
                throw e
            }
            if (closed) {
                gateway.close()
                return@withLock null
            }
            read()
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            gateway.close()
            null
        }
    }

    fun close() {
        closed = true
        resumes.close()
        gateway.close()
    }
}
