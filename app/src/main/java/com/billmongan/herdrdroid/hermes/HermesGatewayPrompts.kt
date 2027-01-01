package com.billmongan.herdrdroid.hermes

import com.billmongan.herdrdroid.diag.DiagLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/*
 * 2.2.12 (the user, 2026-11-28: a Telegram conversation of Hermes waited on an approval, and neither the
 * Hermes pane's chat view nor its terminal view showed it): Hermes's messaging sessions (Telegram,
 * Discord, ...) ask for approvals and clarify answers through the gateway, not on any herdr pane. The
 * Hermes pane stays idle meanwhile, and the 2.1.5 rule ([AppViewModel.hermesWaitsAreElsewhere]) rightly
 * keeps that idle pane from looking stuck. Before this, nothing read those prompts at all: the gateway's
 * "waiting" row for the messaging session only ever counted as "some other conversation waits".
 *
 * This reads them the way the herdr "Hermes Telegram" pane does (plugins/hermes-telegram,
 * hermes_telegram.py, reviewed for 2.2.10): session.active_list says which conversation waits; a
 * session.resume of exactly that session, without its transcript, gives the pending prompts with their
 * prompt id and execution generation (the snapshot is the only source of prompt state); session.detach
 * hands the attachment back at once. Answering repeats the attach and proves the same prompt is still
 * there unchanged, then takes the herdr-bridge plugin's mark (interface 2, outside answers, mark
 * tokens), answers with approval.respond or clarify.respond, removes the mark if the answer did not
 * land, and detaches. Nothing is ever answered without a tap on the card, and "session" and "always"
 * need their phrase typed first.
 */

/** Sources that are not messaging platforms (hermes_telegram.py LOCAL_SOURCES). */
internal val HERMES_LOCAL_SOURCES = setOf("cli", "tui", "desktop", "acp", "api_server", "cron", "kanban", "webapp",
    "web", "dashboard", "mcp", "subagent", "delegation", "batch", "voice", "local", "")

/** A conversation from a messaging platform (Telegram and the like); null or blank source is local. */
internal fun isHermesMessagingSource(source: String?): Boolean =
    source != null && source.trim().lowercase() !in HERMES_LOCAL_SOURCES

/** A command longer than this is not shown whole, so it may only be denied (hermes_telegram.py). */
internal const val GATEWAY_MAX_COMMAND_SHOWN = 6000
internal const val BRIDGE_STATUS = "plugin.herdr-bridge.status"
internal const val BRIDGE_MARK = "plugin.herdr-bridge.mark"
internal const val BRIDGE_UNMARK = "plugin.herdr-bridge.unmark"
internal const val BRIDGE_SURFACE = "herdrdroid"
/** The phrases typed to confirm a standing approval (the same as the herdr Telegram pane's). */
internal const val CONFIRM_SESSION_PHRASE = "approve for session"
internal const val CONFIRM_ALWAYS_PHRASE = "always approve"

/** One prompt a messaging session of Hermes waits on, as its gateway snapshot gave it. */
internal data class GatewayPrompt(
    val sessionId: String,
    val source: String,
    val promptId: String,
    /** "approval" or "clarify". */
    val kind: String,
    /** The execution generation the answer is bound to; 0 when the snapshot gave none (no answer then). */
    val generation: Int,
    val command: String = "",
    val description: String = "",
    val choices: List<String> = emptyList(),
    val question: String = "",
    val multiSelect: Boolean = false,
    /** The approval offers to edit the command ("edit" in the payload): only once and deny then. */
    val edit: Boolean = false,
    /** Everything shown, so an answer is bound to exactly the prompt the card showed. */
    val digest: String,
    val checking: Boolean = false,
) {
    val isApproval: Boolean get() = kind == "approval"
    /** The whole command fits the card (a longer one is not shown whole and may only be denied). */
    val commandWhole: Boolean get() = command.isNotEmpty() && command.length <= GATEWAY_MAX_COMMAND_SHOWN
    val sourceLabel: String get() = hermesSessionSourceLabel(source)

    /** The approval choices the card offers, in Hermes's order; "deny" only, when the command isn't whole. */
    val allowedChoices: List<String> get() {
        if (!isApproval) return emptyList()
        val offered = choices.filter { it in setOf("once", "session", "always", "deny") }
        return if (!commandWhole) listOf("deny") else offered.ifEmpty { listOf("deny") }
    }

    /** Clarify choices that can be sent as they are: shown verbatim, no Hermes redaction mark in them. */
    fun clarifyChoiceSendable(label: String): Boolean = !isApproval && label in choices && clarifyLabelVerbatim(label)
}

/**
 * The answer to send for the clarify [p] with [labels] picked, or null when it can't be sent. A
 * single-select question takes one label as it is. 2.2.12 (the user: multi-select "Yes, in 2.2.12"): a
 * multi-select one takes the JSON array of the picked labels, which Hermes decodes as its selections
 * (tools/clarify_tool.py _clean_answer; hermes_telegram.py sends json.dumps(labels)). Every label must
 * be one Hermes offered, shown verbatim.
 */
internal fun gatewayClarifyAnswer(p: GatewayPrompt, labels: List<String>): String? {
    if (p.isApproval || labels.isEmpty() || labels.any { !p.clarifyChoiceSendable(it) }) return null
    if (!p.multiSelect) return labels.singleOrNull()
    return JSONArray(labels.distinct()).toString()
}

/**
 * Typed text as the answer to the clarify [p], or null when blank. On a multi-select question it is
 * wrapped as a one-item JSON array, so text that looks like an array never turns into several selections.
 */
internal fun gatewayTypedAnswer(p: GatewayPrompt, text: String): String? {
    val t = text.trim()
    if (p.isApproval || t.isEmpty()) return null
    return if (p.multiSelect) JSONArray(listOf(t)).toString() else t
}

/** A multi-select answer as Hermes takes it: a JSON array of strings, at least one. */
private fun multiAnswerValid(answer: String): Boolean = runCatching {
    val a = JSONArray(answer)
    a.length() > 0 && (0 until a.length()).all { a.get(it) is String }
}.getOrDefault(false)

/** What a tap on [choice] costs: the phrase to type first, or null for none (once, deny). */
internal fun confirmPhraseFor(choice: String): String? = when (choice) {
    "session" -> CONFIRM_SESSION_PHRASE
    "always" -> CONFIRM_ALWAYS_PHRASE
    else -> null
}

/** The button label of an approval choice. */
internal fun gatewayChoiceLabel(choice: String): String = when (choice) {
    "once" -> "Approve once"
    "session" -> "Approve for this session"
    "always" -> "Always approve"
    "deny" -> "Deny"
    else -> choice
}

/** What the confirmation explains before the phrase is typed. */
internal fun gatewayChoiceWarning(choice: String, source: String): String? = when (choice) {
    "session" -> "This approves this kind of command for the rest of this ${hermesSessionSourceLabel(source)} conversation, without asking again."
    "always" -> "This adds this kind of command to Hermes's permanent allowlist: it will run without asking in every session, from now on."
    else -> null
}

// Hermes's display substitutions (agent/redact.py) and this app's own cleanup can change a label; one
// with any of their marks can't be proved verbatim, so it is never sent as the answer (hermes_telegram.py).
private val ALTERED_LABEL = Regex("""\*{3}|«|»|\[REDACTED|\[redacted|\.\.\.|…|⟨|⟩|\\[xuUN]""")

internal fun clarifyLabelVerbatim(label: String): Boolean =
    label.isNotBlank() && '\n' !in label && label.none { it.isISOControl() } && !ALTERED_LABEL.containsMatchIn(label)

private fun JSONObject.str(key: String): String = (opt(key) as? String).orEmpty()

private fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.opt(it) as? String }

private fun promptDigest(p: JSONObject): String = listOf(
    p.str("kind"), p.str("command"), p.str("description"), strings(p.optJSONArray("choices")).joinToString("\u0001"),
    p.str("question"), p.optBoolean("multi_select").toString(), p.opt("edit")?.toString().orEmpty(),
).joinToString("\u0000")

private fun positiveInt(v: Any?): Int? = when (v) {
    is Int -> v.takeIf { it > 0 }
    is Long -> v.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()
    else -> null
}

/**
 * The pending prompts of a session.resume snapshot, or null when the snapshot isn't for exactly
 * [sessionId] with a subscription (the herdr pane's _checked_snapshot rule).
 */
internal fun gatewayPromptsFromSnapshot(snap: JSONObject, sessionId: String, source: String): List<GatewayPrompt>? {
    if (snap.str("session_id") != sessionId || snap.str("subscription_id").isEmpty()) return null
    val rows = snap.optJSONArray("prompts") ?: return emptyList()
    return (0 until rows.length()).mapNotNull { i ->
        val p = rows.optJSONObject(i) ?: return@mapNotNull null
        val id = p.str("prompt_id").ifEmpty { return@mapNotNull null }
        val kind = p.str("kind").takeIf { it == "approval" || it == "clarify" } ?: return@mapNotNull null
        GatewayPrompt(
            sessionId = sessionId, source = source, promptId = id, kind = kind,
            // The prompt's own stamp, never the session's latest; a prompt without one is not answered here.
            generation = positiveInt(p.opt("execution_generation")) ?: 0,
            command = p.str("command"), description = p.str("description"),
            choices = strings(p.optJSONArray("choices")), question = p.str("question"),
            multiSelect = p.optBoolean("multi_select"), edit = p.has("edit"), digest = promptDigest(p),
        )
    }
}

/** herdr-bridge's status allows outside answers with mark tokens (interface 2 or later). */
internal fun bridgeAllowsAnswers(status: JSONObject?): Boolean {
    if (status == null) return false
    val iface = positiveInt(status.opt("interface")) ?: return false
    return iface >= 2 && status.opt("outside_answers") == true && status.opt("mark_tokens") == true
}

/** The waiting messaging conversations in [states], other than the pane's own [ownKey]. */
internal fun waitingMessagingSessions(states: List<HermesLiveState>, ownKey: String? = null): List<HermesLiveState> =
    states.filter { it.status == "waiting" && it.id != null && isHermesMessagingSource(it.source) &&
        (ownKey == null || it.sessionKey != ownKey) }

private suspend fun detach(gw: HermesGatewayPort, sessionId: String, snap: JSONObject?) {
    val sub = snap?.str("subscription_id").orEmpty()
    val got = snap?.str("session_id").orEmpty().ifEmpty { sessionId }
    if (sub.isEmpty()) return
    runCatching { gw.request("session.detach", JSONObject().put("session_id", got).put("subscription_id", sub), timeoutMs = 15_000) }
}

/** Only step names, elapsed time and exception classes belong in diagnostics. */
internal suspend fun <T> gatewayStep(step: String, action: suspend () -> T): T {
    val start = System.nanoTime()
    var failure = ""
    try {
        return action()
    } catch (e: Exception) {
        failure = " ${e.javaClass.simpleName}"
        throw e
    } finally {
        DiagLog.log("hermes", "$step ${(System.nanoTime() - start) / 1_000_000} ms$failure")
    }
}

/** A successful empty read clears that session. A failed read cannot settle a prompt. */
internal suspend fun readGatewayPrompts(
    gw: HermesGatewayPort, states: List<HermesLiveState>, ownKey: String? = null,
    previous: List<GatewayPrompt> = emptyList(), publish: (List<GatewayPrompt>) -> Unit = {},
): List<GatewayPrompt> = coroutineScope {
    val sessions = waitingMessagingSessions(states, ownKey).distinctBy { it.id }
    val bySession = sessions.associate { it.id to previous.filter { p -> p.sessionId == it.id } }.toMutableMap()
    val updates = Mutex()
    var skipped = 0
    publish(bySession.values.flatten())
    sessions.map { session ->
        async {
            val sid = checkNotNull(session.id)
            var snap: JSONObject? = null
            try {
                val fresh = try {
                    gatewayStep("resume") {
                        val reply = withTimeout(10_000) {
                            gw.request("session.resume", JSONObject().put("session_id", sid).put("omit_messages", true), timeoutMs = 10_000)
                        }
                        snap = reply
                        checkNotNull(gatewayPromptsFromSnapshot(reply, sid, session.source.orEmpty()))
                    }
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    currentCoroutineContext().ensureActive()
                    null
                }
                updates.withLock {
                    if (fresh == null) {
                        skipped++
                        DiagLog.log("hermes", "resume skipped=$skipped")
                    }
                    bySession[sid] = fresh ?: bySession.getValue(sid).map { it.copy(checking = true) }
                    publish(bySession.values.flatten())
                }
            } finally {
                if (snap != null) withContext(NonCancellable) { detach(gw, sid, snap) }
            }
        }
    }.awaitAll()
    bySession.values.flatten()
}

/** The poll owns a separate read-only socket and does not subscribe to inbound request frames. */
internal class HermesGatewayPromptObserver(private val gateway: HermesGatewayPort) {
    data class Snapshot(val states: List<HermesLiveState>, val prompts: List<GatewayPrompt>)

    private val lane = Mutex()
    @Volatile private var closed = false
    private var expiry: Job? = null
    private var epoch = 0L

    fun pause(scope: CoroutineScope) {
        if (expiry != null || closed) return
        epoch++
        expiry = scope.launch {
            delay(60_000)
            gateway.close()
        }
    }

    fun resume() {
        expiry?.cancel()
        expiry = null
    }

    suspend fun read(previous: List<GatewayPrompt> = emptyList(), publish: (List<GatewayPrompt>) -> Unit = {}): Snapshot? = lane.withLock {
        if (closed || expiry != null) return@withLock null
        val started = epoch
        fun current() = !closed && started == epoch
        try {
            if (!gateway.open) gateway.connect()
            if (closed || expiry?.isCompleted == true) gateway.close()
            if (!current()) return@withLock null
            val states = gatewayStep("list") {
                val response = gateway.request("session.active_list", timeoutMs = 15_000)
                checkNotNull(response.optJSONArray("sessions"))
                HermesLiveState.fromResult(response)
            }
            if (!current()) return@withLock null
            val prompts = readGatewayPrompts(gateway, states, previous = previous) { if (current()) publish(it) }
            if (current()) Snapshot(states, prompts) else null
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            currentCoroutineContext().ensureActive()
            if (current()) publish(previous.map { it.copy(checking = true) })
            null
        }
    }

    fun close() {
        closed = true
        expiry?.cancel()
        gateway.close()
    }
}

/** How an answer from the card ended. */
internal enum class GatewayAnswer(val note: String) {
    RESOLVED("Answered."),
    ALREADY("Already answered elsewhere. Nothing was sent."),
    CHANGED("The question changed or was answered since the card showed it. Nothing was sent."),
    NO_BRIDGE("The herdr-bridge Hermes plugin isn't answering on this gateway, so the app can only show this question. Answer it in the chat it came from."),
    REFUSED("Not sent."),
    UNCONFIRMED("Hermes did not confirm this answer. Check the chat before answering again."),
    FAILED("Not answered."),
}

/** [GatewayAnswer.CHANGED] in plain words: what is different between [shown] and the same prompt in [now]. */
internal fun gatewayChangedNote(shown: GatewayPrompt, now: List<GatewayPrompt>): String {
    val live = now.singleOrNull { it.sessionId == shown.sessionId && it.promptId == shown.promptId } ?: return GatewayAnswer.CHANGED.note
    val what = when {
        live.command != shown.command -> "The command is"
        live.question != shown.question || live.description != shown.description -> "The question is"
        live.choices != shown.choices || live.multiSelect != shown.multiSelect || live.edit != shown.edit -> "The options are"
        else -> return GatewayAnswer.CHANGED.note
    }
    return "$what different now. Nothing was sent. Read it again."
}

/** A card owns a short-lived client-only connection. The interactive chat is never opened. */
internal suspend fun answerGatewayPromptFromCard(
    gateway: HermesGatewayPort, shown: GatewayPrompt, choice: String, answer: String?, confirmed: String?,
    stillCurrent: () -> Boolean,
): GatewayAnswer = try {
    if (!stillCurrent()) GatewayAnswer.REFUSED
    else {
        gateway.connect()
        if (!gateway.open || !stillCurrent()) GatewayAnswer.REFUSED
        else answerGatewayPrompt(gateway, shown, choice, answer, confirmed, stillCurrent = stillCurrent)
    }
} catch (_: TimeoutCancellationException) {
    GatewayAnswer.FAILED
} catch (c: CancellationException) {
    throw c
} catch (_: Exception) {
    GatewayAnswer.FAILED
} finally {
    gateway.close()
}

/**
 * Answers [shown] with [choice] ("once", "session", "always", "deny"; for a question "answer" with
 * [answer]). Re-proves the bridge and the prompt (same id, generation and text) on a fresh attach,
 * marks, answers, unmarks unless resolved, and always detaches. [confirmed] is the phrase typed for
 * "session" or "always"; without the exact phrase nothing is sent.
 */
internal suspend fun answerGatewayPrompt(
    gw: HermesGatewayPort, shown: GatewayPrompt, choice: String, answer: String? = null, confirmed: String? = null,
    token: String = UUID.randomUUID().toString().replace("-", ""),
    stillCurrent: () -> Boolean = { true },
): GatewayAnswer {
    if (shown.checking || !stillCurrent() || shown.generation <= 0) return GatewayAnswer.REFUSED
    if (shown.isApproval) {
        if (choice !in shown.allowedChoices) return GatewayAnswer.REFUSED
        confirmPhraseFor(choice)?.let { phrase -> if (confirmed?.trim()?.lowercase() != phrase) return GatewayAnswer.REFUSED }
    } else {
        if (choice != "answer" || answer == null || answer.isBlank()) return GatewayAnswer.REFUSED
        // A multi-select answer is a JSON array of labels in Hermes ([gatewayClarifyAnswer], [gatewayTypedAnswer]).
        if (shown.multiSelect && !multiAnswerValid(answer)) return GatewayAnswer.REFUSED
    }
    val snap = runCatching {
        gw.request("session.resume", JSONObject().put("session_id", shown.sessionId).put("omit_messages", true), timeoutMs = 60_000)
    }.getOrElse { if (it is CancellationException) throw it; return GatewayAnswer.FAILED }
    var markAttempted = false
    var resolved = false
    try {
        if (!stillCurrent()) return GatewayAnswer.REFUSED
        val now = gatewayPromptsFromSnapshot(snap, shown.sessionId, shown.source) ?: return GatewayAnswer.CHANGED
        val rows = snap.optJSONArray("prompts") ?: return GatewayAnswer.CHANGED
        val ids = (0 until rows.length()).map { i ->
            (rows.optJSONObject(i)?.opt("prompt_id") as? String)?.takeIf(String::isNotBlank)
                ?: return GatewayAnswer.CHANGED
        }
        if (shown.promptId !in ids) return GatewayAnswer.ALREADY
        val same = now.singleOrNull { it.promptId == shown.promptId } ?: return GatewayAnswer.CHANGED
        if (ids.count { it == shown.promptId } != 1 || same.generation != shown.generation ||
            same.digest != shown.digest) return GatewayAnswer.CHANGED
        val status = runCatching { gw.request(BRIDGE_STATUS, JSONObject(), timeoutMs = 15_000) }
            .getOrElse { if (it is CancellationException) throw it; null }
        if (!stillCurrent()) return GatewayAnswer.REFUSED
        if (!bridgeAllowsAnswers(status)) return GatewayAnswer.NO_BRIDGE
        val markChoice = if (shown.isApproval) choice else "answer"
        val mark = JSONObject().put("session_id", shown.sessionId).put("kind", shown.kind).put("choice", markChoice)
            .put("surface", BRIDGE_SURFACE).put("token", token).put("prompt_id", shown.promptId)
            .put("execution_generation", shown.generation)
        currentCoroutineContext().ensureActive()
        markAttempted = true
        val marked = runCatching { gw.request(BRIDGE_MARK, mark, timeoutMs = 15_000) }
            .getOrElse { if (it is CancellationException) throw it; null }
        if (marked?.opt("marked") != true || marked?.opt("token") != token || !stillCurrent()) {
            return GatewayAnswer.REFUSED
        }
        val params = JSONObject().put("session_id", shown.sessionId).put("execution_generation", shown.generation)
            .put("prompt_id", shown.promptId)
        val method = if (shown.isApproval) "approval.respond" else "clarify.respond"
        if (shown.isApproval) params.put("choice", choice) else params.put("answer", answer)
        currentCoroutineContext().ensureActive()
        val result = runCatching { gw.request(method, params, timeoutMs = 30_000) }
        val outcome = result.fold(
            onSuccess = { r ->
                if (r.str("prompt_id") == shown.promptId) when (r.str("status")) {
                    "resolved" -> GatewayAnswer.RESOLVED
                    "already_resolved" -> GatewayAnswer.ALREADY
                    else -> GatewayAnswer.UNCONFIRMED
                } else GatewayAnswer.UNCONFIRMED
            },
            onFailure = { e ->
                if (e is CancellationException) throw e
                if ((e as? HermesError)?.errorKind == "stale_generation") GatewayAnswer.ALREADY else GatewayAnswer.UNCONFIRMED
            },
        )
        resolved = outcome == GatewayAnswer.RESOLVED
        return outcome
    } finally {
        withContext(NonCancellable) {
            if (markAttempted && !resolved) unmark(gw, shown.sessionId, token)
            detach(gw, shown.sessionId, snap)
        }
    }
}

private suspend fun unmark(gw: HermesGatewayPort, sessionId: String, token: String) {
    runCatching { gw.request(BRIDGE_UNMARK, JSONObject().put("session_id", sessionId).put("token", token), timeoutMs = 15_000) }
}
