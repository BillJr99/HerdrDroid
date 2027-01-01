package com.billmongan.herdrdroid.hermes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.transcript.DiffData
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ThinkItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.ui.SlashCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.UUID

/** One stored Hermes conversation, as the session picker lists it. */
data class HermesSession(
    val id: String,
    val title: String,
    val preview: String,
    val lastActive: Double,
    val source: String,
    val running: Boolean,
    val model: String?,
)

internal fun hermesSessionSourceLabel(source: String): String = when (source.trim().lowercase()) {
    "telegram" -> "Telegram"
    "discord" -> "Discord"
    "slack" -> "Slack"
    "signal" -> "Signal"
    "whatsapp" -> "WhatsApp"
    "matrix" -> "Matrix"
    "mattermost" -> "Mattermost"
    "", "cli" -> "Hermes CLI"
    "tui", "local", "desktop" -> "Hermes app"
    "api_server" -> "API"
    else -> "Other source"
}

internal fun HermesSession.readOnly(): Boolean {
    val s = source.trim().lowercase()
    return s.isNotEmpty() && s !in setOf("cli", "tui", "local", "desktop")
}

internal fun hermesExternalTitle(source: String, lastActive: Double): String {
    val base = "${hermesSessionSourceLabel(source)} conversation"
    if (!lastActive.isFinite() || lastActive <= 0.0) return base
    val ms = if (lastActive > 1e12) lastActive.toLong() else (lastActive * 1000.0).toLong()
    val stamp = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM).format(Date(ms))
    return "$base · $stamp"
}

internal fun hermesSessionFromRow(row: JSONObject): HermesSession? {
    fun value(name: String) = (row.opt(name) as? String)?.takeIf(String::isNotBlank)
    // The live and stored feeds both expose the gateway's actual openable session id.
    val id = value("session_id") ?: value("id") ?: return null
    val source = value("source").orEmpty()
    val lastActive = listOf("last_active_at", "started_at").firstNotNullOfOrNull { name ->
        row.optDouble(name).takeIf { it.isFinite() && it > 0.0 }
    } ?: 0.0
    val session = HermesSession(
        id, value("title") ?: value("preview")?.take(60) ?: "Untitled",
        value("last_reply") ?: value("preview").orEmpty(),
        lastActive, source, row.opt("running") == true, value("model"),
    )
    return if (session.readOnly()) session.copy(
        title = hermesExternalTitle(source, session.lastActive), preview = "", model = null,
    ) else session
}

internal fun parseHermesSessionFeed(result: JSONObject): List<HermesSession>? {
    val rows = result.optJSONArray("sessions") ?: return null
    return (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(::hermesSessionFromRow) }
}

private fun mergeHermesSessionFeeds(live: List<HermesSession>, stored: List<HermesSession>): List<HermesSession> {
    fun activity(session: HermesSession) =
        if (session.lastActive >= 1e12) session.lastActive / 1000 else session.lastActive
    val running = live.filter(HermesSession::running).mapTo(hashSetOf(), HermesSession::id)
    return (live + stored).sortedByDescending(::activity).distinctBy(HermesSession::id)
        .map { it.copy(running = it.id in running) }
}

private val HERMES_NOT_FOUND_KINDS = setOf(
    "not_found", "session_not_found", "unknown_session", "no_such_session", "session_deleted", "session_removed",
)
private val JSON_RPC_PROTOCOL_CODES = setOf(-32700, -32600, -32601, -32602, -32603)
private val HERMES_SESSION_NOT_FOUND_TEXT = Regex(
    """\b(?:session|conversation)\s+(?:not found|does not exist|was deleted|deleted|removed|unknown|missing)\b|\b(?:no such|unknown)\s+(?:session|conversation)\b""",
    RegexOption.IGNORE_CASE,
)

internal fun isHermesNotFoundError(error: Throwable): Boolean {
    if (error is HermesError) {
        error.errorKind?.let { return it in HERMES_NOT_FOUND_KINDS }
        error.code?.let { code ->
            if (code == 404) return true
            if (code in JSON_RPC_PROTOCOL_CODES) return false
        }
    }
    val msg = error.message?.trim().orEmpty()
    if (msg.isBlank()) return false
    val lower = msg.lowercase()
    if ("closed" in lower || "disconnect" in lower || "timed out" in lower) return false
    return HERMES_SESSION_NOT_FOUND_TEXT.containsMatchIn(msg)
}

/** Read the recent stored messages without attaching an agent or changing the source conversation. */
internal suspend fun hermesReadExternalSession(
    id: String, request: suspend (String, JSONObject) -> JSONObject,
): JSONArray {
    val result = request("session.transcript", JSONObject().put("session_id", id).put("order", "latest").put("limit", 100))
    require(result.optString("session_id") == id) { "Hermes returned a different conversation." }
    val rows = result.optJSONArray("rows") ?: error("Hermes did not return conversation rows.")
    data class RowEntry(val index: Int, val rowId: Long?, val timestamp: Double?, val safe: JSONObject)
    val kept = mutableListOf<RowEntry>()
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        val role = row.optString("role")
        if (row.optString("display_kind") != "hidden" && role in setOf("user", "assistant")) {
            val safe = JSONObject().put("role", role).put("text", hermesMessageText(row))
            val ts = (row.opt("timestamp") as? Number)?.toDouble()?.takeIf { it.isFinite() }
            if (row.has("timestamp")) safe.put("timestamp", row.opt("timestamp"))
            val rowId = (row.opt("row_id") as? Number)?.toLong()
            if (rowId != null) safe.put("row_id", row.opt("row_id"))
            kept += RowEntry(kept.size, rowId, ts, safe)
        }
    }
    val sorted = when {
        kept.any { it.rowId != null } -> kept.sortedWith(
            compareBy<RowEntry> { it.rowId == null }
                .thenBy { it.rowId }
                .thenBy { it.timestamp == null }
                .thenBy { it.timestamp }
                .thenBy { it.index },
        )
        kept.any { it.timestamp != null } -> kept.sortedWith(
            compareBy<RowEntry> { it.timestamp == null }
                .thenBy { it.timestamp }
                .thenBy { it.index },
        )
        else -> kept
    }
    return JSONArray().apply {
        val seen = hashSetOf<Long>()
        sorted.forEach { if (it.rowId == null || seen.add(it.rowId)) put(it.safe) }
    }
}

/**
 * Aggregate pane status from the gateway's live session states.
 *
 * 'starting' is an admission queued for a session and not yet claimed (gateway
 * session_active_list._status): only the open chat's own non-null session id makes this pane
 * WORKING, so another session's abandoned queue never wedges every Hermes pane.
 */
internal fun hermesLiveRollupStatus(
    states: List<HermesLiveState>,
    openSessionId: String?,
): com.billmongan.herdrdroid.herdr.Status? = when {
    states.any { it.status == "waiting" } -> com.billmongan.herdrdroid.herdr.Status.NEEDS_YOU
    states.any {
        it.status == "working" || it.status == "streaming" ||
            (it.status == "starting" && it.id != null && it.id == openSessionId)
    } -> com.billmongan.herdrdroid.herdr.Status.WORKING
    else -> null
}

internal data class HermesLiveState(
    val sessionKey: String?,
    val status: String,
    /** 2.2.12: the gateway's session id for the row ("id"), what session.resume takes. */
    val id: String? = null,
    /** 2.2.12: where the conversation came from ("telegram", "cli", "tui", ...), when the gateway says. */
    val source: String? = null,
) {
    companion object {
        fun fromResult(result: JSONObject): List<HermesLiveState> {
            val rows = result.optJSONArray("sessions") ?: return emptyList()
            return (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                // Herdr reports the stored session ID, not the gateway runtime ID.
                val key = (row.opt("session_key") as? String)?.takeIf { it.isNotBlank() }
                HermesLiveState(key, row.optString("status"),
                    id = (row.opt("id") as? String)?.takeIf { it.isNotBlank() },
                    source = (row.opt("source") as? String))
            }
        }
    }
}

/** Something Hermes is waiting on you for. */
sealed interface Ask {
    val id: Any

    data class Approval(
        override val id: Any,
        val command: String,
        val description: String,
        val choices: List<String>,
    ) : Ask

    data class Question(val qid: String, val text: String, val choices: List<String>)
    data class Clarify(override val id: Any, val questions: List<Question>) : Ask
}

enum class HermesPhase { CONNECTING, PICKER, CHAT, OFFLINE }

/**
 * A native chat with Hermes over its gateway: real streaming, tool progress, approvals and
 * clarifying questions as buttons, Stop and Steer. State is Compose state, read by the screen.
 */
class HermesChat internal constructor(
    private var gw: HermesGatewayPort,
    private val scope: CoroutineScope,
    private val pollDelayMs: Long = 5_000L,
    private val gatewayFactory: ((Boolean) -> HermesGatewayPort)? = null,
    private var passive: Boolean = false,
    /** 2.2.15: the waits before each automatic reconnect ([AutoReconnect]); none in tests unless given. */
    private val reconnectDelays: List<Long> = emptyList(),
) {
    constructor(ssh: HerdrSsh, scope: CoroutineScope, externalFirst: Boolean = false) : this(
        if (externalFirst) HermesGateway.observer(ssh) else HermesGateway(ssh), scope,
        gatewayFactory = { external -> if (external) HermesGateway.observer(ssh) else HermesGateway(ssh) },
        passive = externalFirst,
        reconnectDelays = com.billmongan.herdrdroid.herdr.AutoReconnect.PRODUCTION,
    )

    // ---- 2.2.15: automatic reconnect ----------------------------------------------------------
    // The user, 2026-12-04: recover "automatically preferably by auto detecting and responding automatically".
    // A dropped gateway is tried again by itself, with growing waits; the Reconnect button stays for
    // when every automatic try has failed. A reconnect only signs in, lists and resumes: it never
    // submits a message or answers a prompt.
    private var closed = false
    private var autoJob: Job? = null
    private var autoTries = 0
    private var offlineWhy: String? = null

    /** Automatic tries made since the last good connection (for tests and the status line). */
    internal val automaticReconnectTries: Int get() = autoTries

    private fun scheduleAutoReconnect() {
        if (closed || reconnectDelays.isEmpty() || autoJob?.isActive == true) return
        autoJob = scope.launch {
            while (autoTries < reconnectDelays.size) {
                if (closed || phase != HermesPhase.OFFLINE) return@launch
                val wait = reconnectDelays[autoTries]
                autoTries++
                problem = listOfNotNull(offlineWhy, com.billmongan.herdrdroid.herdr.AutoReconnect.trying(autoTries, reconnectDelays.size))
                    .joinToString(" ")
                delay(wait)
                // The user tapped Reconnect meanwhile, or the chat closed: that one stands.
                if (closed || phase != HermesPhase.OFFLINE || connectJob?.isActive == true) return@launch
                val client = gw
                val job = scope.launch { connectAndList(client) }
                connectJob = job
                job.join()
            }
            if (!closed && phase == HermesPhase.OFFLINE)
                problem = com.billmongan.herdrdroid.herdr.AutoReconnect.gaveUp(autoTries, offlineWhy)
        }
    }

    private var connectJob: Job? = null
    private var pendingCreate = false

    private fun selectGateway(external: Boolean): Boolean {
        if (passive == external) return false
        passive = external
        val replacement = gatewayFactory?.invoke(external) ?: return false
        connectJob?.cancel()
        listen?.cancel()
        stopSessionListRefresh()
        clearNativePromptCapability()
        gw.close()
        gw = replacement
        return true
    }

    var phase by mutableStateOf(HermesPhase.CONNECTING)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    var sessions by mutableStateOf<List<HermesSession>>(emptyList())
        private set
    var loadingSessions by mutableStateOf(false)
        private set
    var items by mutableStateOf<List<Item>>(emptyList())
        private set
    var itemTimes by mutableStateOf<Map<String, Long>>(emptyMap())
        private set
    var running by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var title by mutableStateOf("Hermes")
        private set
    var asks by mutableStateOf<List<Ask>>(emptyList())
        private set
    var commands by mutableStateOf<List<SlashCommand>>(emptyList())
        private set
    var externalStale by mutableStateOf(false)
        private set

    private var external by mutableStateOf<HermesSession?>(null)
    private var externalRead: Job? = null
    private var externalReadWake: Channel<Unit>? = null
    private var sessionListJob: Job? = null
    private var sessionListConnection: Any? = null
    private var liveSessionFeed = emptyList<HermesSession>()
    private var storedSessionFeed = emptyList<HermesSession>()
    private val ownExternalAdmissions = linkedSetOf<Pair<String, String>>()
    private var externalStopped = false
    private var pendingPicker = false
    private var selection = 0
    private data class ExternalAttachment(
        val sessionId: String, val subscriptionId: String, val connection: Any, val proof: Any = Any(),
    )
    internal data class ReplyTarget(
        val sessionId: String, val selection: Int, val connection: Any, val external: Boolean,
        val attachmentProof: Any? = null,
    )
    private var externalAttachment by mutableStateOf<ExternalAttachment?>(null)
    private var externalAttachmentNeedsRefresh by mutableStateOf(false)
    private var attachAttempt: Job? = null
    private var pendingNativeFrames: MutableList<JSONObject>? = null
    private var nativePromptRefresh: Job? = null
    private val nativeAnswerLane = Mutex()
    private var probedPromptConnection: Any? = null
    private var enabledPromptConnection by mutableStateOf<Any?>(null)
    private var nativePromptCapabilityJob: Job? = null
    internal val nativePromptActionsAvailable: Boolean get() =
        enabledPromptConnection?.let { it === gw.connectionIdentity } == true
    private var nativePromptEpoch: String? = null
    private var lastNativePromptEpoch: String? = null
    private val retiredNativePromptEpochs = linkedSetOf<String>()
    private var nativePromptSequence = -1L
    private var nativePromptGeneration = -1L
    internal var externalPrompts by mutableStateOf<List<HermesNativePrompt>>(emptyList())
        private set
    internal var latestNativePromptStatus by mutableStateOf<HermesNativePromptStatus?>(null)
        private set
    private val nativePromptStatuses = mutableStateMapOf<HermesNativePromptTarget, HermesNativePromptStatus>()
    internal var onNativePromptAnswered: ((HermesNativePrompt, String) -> Unit)? = null
    internal var onNativePromptActivity: ((List<HermesNativePrompt>) -> Unit)? = null

    internal fun nativePromptStatus(target: HermesNativePromptTarget): HermesNativePromptStatus? =
        nativePromptStatuses[target]

    private fun showNativePrompts(prompts: List<HermesNativePrompt>, notifyEvenIfUnchanged: Boolean = false) {
        if (externalPrompts == prompts && !notifyEvenIfUnchanged) return
        externalPrompts = prompts
        onNativePromptActivity?.invoke(prompts)
    }
    private var cliConnection: Any? = null
    private val attachmentLane = Mutex()
    private val submissions = mutableStateMapOf<String, HermesSubmission>()
    val externalSourceLabel: String? get() = external?.let { hermesSessionSourceLabel(it.source) }
    /** 2.2.13 Send a secret: the gateway the chat talks to now. A delivery binds to it and never changes the chat's own state. */
    internal val gatewayPort: HermesGatewayPort get() = gw
    internal val gatewayConnection: Any? get() = gw.connectionIdentity
    /** 2.2.12: the messaging conversation this chat shows now; its prompts are [externalPrompts]. */
    internal val externalSession: HermesSession? get() = external
    /** Only an authoritative snapshot, including an empty one, may replace a feed summary. */
    internal val externalPromptSnapshotSession: HermesSession?
        get() = external?.takeIf { nativePromptEpoch != null && replyTarget?.external == true }

    internal fun showExternalQuestion(session: HermesSession): String? {
        val connecting = phase == HermesPhase.CONNECTING
        if (external?.id != session.id) open(session)
        if (connecting) {
            if (!gw.open) phase = HermesPhase.CONNECTING
            return "Connecting to Hermes. The question remains listed while it loads."
        }
        if (!gw.open) {
            reconnect()
            return "Hermes is offline. The question remains listed."
        }
        return null
    }
    val readOnlyReason: String? get() = external?.takeIf { replyTarget == null }?.let {
        val source = hermesSessionSourceLabel(it.source)
        if (source == "Other source" || source == "API") "Read-only. Reply in the original service to continue this conversation."
        else "Read-only. Reply in $source to continue this conversation."
    }

    private var sessionId: String? = null
    private var storedId: String? = null
    private var listen: Job? = null
    private var liveText: String? = null
    /** Reply text was streamed since the last tool or note, so the closing message must not repeat it. */
    private var textShown = false
    /** The last whole text shown before the reply: a note, or the end of a loaded chat still running. */
    private var noteText: String? = null
    private var liveThink: String? = null
    private var seq = 0

    internal val replyTarget: ReplyTarget? get() {
        if (phase != HermesPhase.CHAT) return null
        val connection = gw.connectionIdentity ?: return null
        val selected = external
        if (selected != null) return externalAttachment?.takeIf {
            it.sessionId == selected.id && it.connection === connection && !externalStopped && !externalAttachmentNeedsRefresh
        }?.let { ReplyTarget(it.sessionId, selection, connection, external = true, attachmentProof = it.proof) }
        val id = sessionId?.takeIf { cliConnection === connection } ?: return null
        return ReplyTarget(id, selection, connection, external = false)
    }

    internal val currentSubmission: HermesSubmission? get() =
        (external?.id ?: sessionId)?.let(submissions::get)

    fun start() = reconnect()

    private suspend fun connectAndList(client: HermesGatewayPort) {
        phase = HermesPhase.CONNECTING
        problem = null
        try {
            client.connect()
            if (client !== gw) return
            autoTries = 0
            offlineWhy = null
            ownExternalAdmissions.clear()
            if (sessionListConnection !== gw.connectionIdentity) {
                stopSessionListRefresh()
                sessions = emptyList()
            }
            listenToFrames()
            probeNativePromptCapability()
            if (!passive) loadCommands(client)
            if (client !== gw) return
            val stillExternal = external
            when {
                pendingPicker -> {
                    pendingPicker = false
                    storedId = null
                    sessionId = null
                    cliConnection = null
                    external = null
                    phase = HermesPhase.PICKER
                    refreshSessions()
                }
                stillExternal != null -> openExternal(stillExternal)
                pendingCreate && !passive -> newChat()
                storedId != null && !passive -> resume(storedId!!, title)
                else -> {
                    phase = HermesPhase.PICKER
                    refreshSessions()
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            if (client !== gw) return
            phase = HermesPhase.OFFLINE
            problem = e.message ?: e.javaClass.simpleName
            offlineWhy = problem
            sessions = emptyList()
            scheduleAutoReconnect()
        }
    }

    fun reconnect() {
        sendBlocked = null
        if (connectJob?.isActive == true) return
        // A tap (or a start) begins a fresh run of automatic tries if this one fails too.
        closed = false
        autoJob?.cancel()
        autoTries = 0
        val client = gw
        connectJob = scope.launch { connectAndList(client) }
    }

    private fun probeNativePromptCapability() {
        val connection = gw.connectionIdentity ?: return
        if (probedPromptConnection === connection) return
        clearNativePromptCapability()
        probedPromptConnection = connection
        nativePromptCapabilityJob = scope.launch {
            val available = checkNativePromptCapability(connection)
            if (available && gw.connectionIdentity === connection && probedPromptConnection === connection) {
                enabledPromptConnection = connection
            }
        }
    }

    private suspend fun checkNativePromptCapability(connection: Any): Boolean = try {
        gw.hasHermesBridge(connection)
    } catch (_: TimeoutCancellationException) {
        false
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        false
    }

    private fun clearNativePromptCapability() {
        probedPromptConnection = null
        enabledPromptConnection = null
        nativePromptCapabilityJob?.cancel()
        nativePromptCapabilityJob = null
    }

    private fun listenToFrames() {
        listen?.cancel()
        val client = gw
        listen = scope.launch {
            client.frames.collect { frame ->
                if (client === gw && client.acceptsFrame(frame)) runCatching { onFrame(frame) }
            }
        }
    }

    private suspend fun loadCommands(client: HermesGatewayPort) {
        runCatching {
            val r = client.request("commands.catalog")
            if (client !== gw) return
            val pairs = r.optJSONArray("pairs") ?: JSONArray()
            commands = (0 until pairs.length()).mapNotNull { i ->
                pairs.optJSONArray(i)?.let { p -> SlashCommand(p.optString(0), p.optString(1)) }
            }.filter { it.name.startsWith("/") }.distinctBy { it.name }
        }
    }

    fun refreshSessions() {
        val connection = gw.connectionIdentity ?: return
        if (sessionListConnection === connection && loadingSessions) return
        if (sessionListConnection !== connection) stopSessionListRefresh()
        sessionListConnection = connection
        loadingSessions = true
        sessionListJob = scope.launch {
            try {
                val (live, stored) = coroutineScope {
                    val live = async { readSessionFeed(connection, "live") }
                    val stored = async { readSessionFeed(connection, "stored") }
                    live.await() to stored.await()
                }
                if (gw.connectionIdentity !== connection || sessionListConnection !== connection) return@launch
                if (live == null && stored == null) {
                    if (phase == HermesPhase.PICKER) problem = "Couldn't read the Hermes session list."
                    return@launch
                }
                if (live != null) liveSessionFeed = live
                if (stored != null) storedSessionFeed = stored
                sessions = mergeHermesSessionFeeds(liveSessionFeed, storedSessionFeed)
                if (phase == HermesPhase.PICKER || problem == "Couldn't read the Hermes session list.") problem = null
            } finally {
                if (sessionListConnection === connection) loadingSessions = false
            }
        }
    }

    private suspend fun readSessionFeed(connection: Any, feed: String): List<HermesSession>? = try {
        parseHermesSessionFeed(gw.requestOnConnection(connection, "session.list",
            JSONObject().put("scope", feed).put("picker", true).put("limit", 200), timeoutMs = 10_000))
    } catch (_: TimeoutCancellationException) {
        null
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        null
    }

    private fun stopSessionListRefresh() {
        sessionListConnection = null
        liveSessionFeed = emptyList()
        storedSessionFeed = emptyList()
        sessionListJob?.cancel()
        sessionListJob = null
        loadingSessions = false
    }

    /** The stored id of the conversation open in live chat, if any. */
    val openId: String? get() = if (phase == HermesPhase.CHAT) storedId ?: sessionId else null

    /**
     * Every live Hermes conversation's state ("working", "waiting", "idle", ...), from the gateway's
     * session.active_list. Null when the gateway can't be asked.
     */
    fun showPicker() {
        pendingCreate = false
        leaveExternal()
        if (phase == HermesPhase.CONNECTING || phase == HermesPhase.OFFLINE) {
            pendingPicker = true
            return
        }
        pendingPicker = false
        phase = HermesPhase.PICKER
        refreshSessions()
    }

    fun open(s: HermesSession) {
        sendBlocked = null
        pendingPicker = false
        pendingCreate = false
        if (s.readOnly()) openExternal(s)
        else {
            leaveExternal()
            if (selectGateway(false) || !gw.open) {
                storedId = s.id
                title = s.title
                reconnect()
            } else scope.launch { resume(s.id, s.title) }
        }
    }

    private fun openExternal(session: HermesSession) {
        leaveExternal()
        val switched = selectGateway(true)
        external = session
        sessionId = null
        cliConnection = null
        storedId = session.id
        title = session.title
        items = emptyList()
        itemTimes = emptyMap()
        running = false
        liveText = null
        textShown = false
        noteText = null
        liveThink = null
        asks = emptyList()
        problem = null
        externalStale = false
        externalStopped = false
        if (!gw.open) {
            phase = HermesPhase.OFFLINE
            problem = "Reconnect to read this conversation."
            offlineWhy = problem
            if (switched) reconnect() else scheduleAutoReconnect()
            return
        }
        phase = HermesPhase.CHAT
        startExternalPoll(session)
        attachExternal(session)
    }

    private fun attachExternal(session: HermesSession, replacing: ExternalAttachment? = null) {
        if (session.source.trim().lowercase() in setOf("api_server", "webhook", "msgraph_webhook")) return
        val connection = gw.connectionIdentity ?: return
        if (externalAttachment !== replacing || attachAttempt?.isActive == true) return
        val selected = selection
        val attempt = scope.launch(start = CoroutineStart.LAZY) {
            attachmentLane.withLock {
                if (selection != selected || external !== session || gw.connectionIdentity !== connection ||
                    externalAttachment !== replacing
                ) return@withLock
                val frames = mutableListOf<JSONObject>()
                pendingNativeFrames = frames
                val snapshot = try {
                    gw.requestOnConnection(connection, "session.resume",
                        JSONObject().put("session_id", session.id).put("omit_messages", true))
                } catch (_: TimeoutCancellationException) {
                    return@withLock
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    return@withLock
                } finally {
                    if (pendingNativeFrames === frames) pendingNativeFrames = null
                }
                val returned = (snapshot.opt("session_id") as? String)?.takeIf(String::isNotBlank) ?: return@withLock
                val subscription = (snapshot.opt("subscription_id") as? String)?.takeIf(String::isNotBlank) ?: return@withLock
                val attached = ExternalAttachment(returned, subscription, connection)
                if (selection != selected || external !== session || gw.connectionIdentity !== connection || returned != session.id) {
                    detachExternal(attached)
                    return@withLock
                }
                externalAttachment = attached
                externalAttachmentNeedsRefresh = false
                val epoch = (snapshot.opt("replay_epoch") as? String)?.takeIf(String::isNotBlank)
                if (epoch != null) {
                    lastNativePromptEpoch?.takeUnless { it == epoch }?.let { retiredNativePromptEpochs.add(it) }
                    if (retiredNativePromptEpochs.size > 8) retiredNativePromptEpochs.remove(retiredNativePromptEpochs.first())
                    lastNativePromptEpoch = epoch
                }
                nativePromptEpoch = epoch
                nativePromptSequence = snapshot.nativeNonnegativeLong("last_sequence") ?: -1
                nativePromptGeneration = snapshot.nativeNonnegativeLong("execution_generation") ?: -1
                val buffered = frames.map { it to bufferedPromptFrameOrder(it, epoch, nativePromptSequence) }
                val prompts = snapshot.optJSONArray("prompts")
                if (epoch != null && nativePromptSequence >= 0 && nativePromptGeneration >= 0 &&
                    prompts != null && frames.size < MAX_PENDING_NATIVE_FRAMES &&
                    buffered.none { it.second == BufferedPromptFrame.UNCERTAIN }
                ) {
                    val parsedPrompts = (0 until prompts.length()).mapNotNull { i ->
                        val data = prompts.optJSONObject(i) ?: return@mapNotNull null
                        val kind = data.optString("kind").nativePromptKind() ?: return@mapNotNull null
                        nativePrompt(attached, data, kind)?.takeIf {
                            it.target.executionGeneration == nativePromptGeneration
                        }
                    }
                    val counts = parsedPrompts.groupingBy { it.target.promptId }.eachCount()
                    val freshPrompts = parsedPrompts.filter { counts[it.target.promptId] == 1 }
                    if (replacing != null) {
                        for (prompt in freshPrompts) {
                            when (nativePromptStatus(prompt.target.copy(attachmentProof = replacing.proof))) {
                                HermesNativePromptStatus.SENDING, HermesNativePromptStatus.NOT_CONFIRMED ->
                                    recordNativePromptStatus(prompt.target, HermesNativePromptStatus.NOT_CONFIRMED)
                                else -> Unit
                            }
                        }
                    }
                    showNativePrompts(freshPrompts, notifyEvenIfUnchanged = true)
                    buffered.filter { it.second == BufferedPromptFrame.LATER }.forEach { onNativePromptFrame(it.first) }
                } else if (frames.size >= MAX_PENDING_NATIVE_FRAMES && epoch != null &&
                    nativePromptSequence >= 0 && nativePromptGeneration >= 0
                ) {
                    recoverNativePrompts(attached)
                } else {
                    invalidateNativePrompts()
                }
                if (replacing != null && replacing.subscriptionId != attached.subscriptionId) {
                    detachExternal(replacing)
                }
            }
        }
        attachAttempt = attempt
        attempt.start()
    }

    private enum class BufferedPromptFrame { OLD, LATER, UNCERTAIN }

    private fun bufferedPromptFrameOrder(
        frame: JSONObject, epoch: String?, watermark: Long,
    ): BufferedPromptFrame {
        val type = frame.optString("type")
        val gap = type == "session.replay_gap"
        val stamp = if (gap) frame.optJSONObject("payload") else frame
        val frameEpoch = stamp?.opt("replay_epoch") as? String
        val sequence = stamp?.nativeNonnegativeLong(if (gap) "latest_seq" else "seq")
        return when {
            frameEpoch != null && frameEpoch in retiredNativePromptEpochs && frameEpoch != epoch -> BufferedPromptFrame.OLD
            frameEpoch != null && frameEpoch == epoch && sequence != null ->
                if (sequence > watermark) BufferedPromptFrame.LATER else BufferedPromptFrame.OLD
            gap || type in setOf("approval.request", "approval.settled", "clarify.request", "clarify.settled") ->
                BufferedPromptFrame.UNCERTAIN
            else -> BufferedPromptFrame.OLD
        }
    }

    private fun invalidateNativePrompts() {
        val hadSnapshot = nativePromptEpoch != null
        nativePromptEpoch = null
        nativePromptSequence = -1
        nativePromptGeneration = -1
        showNativePrompts(emptyList(), notifyEvenIfUnchanged = hadSnapshot)
    }

    private fun nativePrompt(
        attachment: ExternalAttachment,
        data: JSONObject,
        kind: HermesNativePromptKind,
    ): HermesNativePrompt? {
        val id = (data.opt("prompt_id") as? String)?.takeIf(String::isNotBlank) ?: return null
        val generation = data.nativeNonnegativeLong("execution_generation")?.takeIf { it > 0 } ?: return null
        return parseHermesNativePrompt(
            data, kind, HermesNativePromptTarget(attachment.sessionId, id, generation, selection, attachment.connection, attachment.proof),
        )
    }

    private fun onNativePromptFrame(frame: JSONObject) {
        if (frame.opt("session_id") != external?.id || external == null) return
        val type = frame.optString("type")
        val kind = type.substringBefore('.').nativePromptKind()
        val control = kind != null && type.substringAfter('.') in setOf("request", "settled")
        val gap = type == "session.replay_gap"
        val sequence = frame.nativeNonnegativeLong("seq")
        val frameEpoch = frame.opt("replay_epoch") as? String
        pendingNativeFrames?.let { frames ->
            if ((control || gap || (sequence != null && frameEpoch != null)) && frames.size < MAX_PENDING_NATIVE_FRAMES) {
                frames.add(frame)
            }
            return
        }
        val attachment = externalAttachment ?: return
        if (gw.connectionIdentity !== attachment.connection || attachment.sessionId != frame.opt("session_id")) return
        val epoch = nativePromptEpoch
        if (frameEpoch != null && frameEpoch in retiredNativePromptEpochs && frameEpoch != epoch) return
        if (gap || (epoch != null && frameEpoch != null && frameEpoch != epoch)) {
            recoverNativePrompts(attachment)
            return
        }
        if (epoch == null) return
        if (control && (sequence == null || frameEpoch == null)) {
            recoverNativePrompts(attachment)
            return
        }
        if (sequence == null || sequence <= nativePromptSequence || frameEpoch != epoch) return
        if (sequence != nativePromptSequence + 1) {
            recoverNativePrompts(attachment)
            return
        }
        nativePromptSequence = sequence
        if (type == "message.start") {
            val admission = frame.opt("admission_id") as? String
            if (admission == null || (attachment.sessionId to admission) !in ownExternalAdmissions) {
                externalReadWake?.trySend(Unit)
            }
        }
        val payload = frame.optJSONObject("payload")
        val generation = if (control) {
            payload?.nativeNonnegativeLong("execution_generation") ?: return
        } else {
            frame.nativeNonnegativeLong("execution_generation") ?: return
        }
        if (generation < nativePromptGeneration) return
        if (generation > nativePromptGeneration) {
            nativePromptGeneration = generation
            showNativePrompts(emptyList())
        }
        if (!control || kind == null || payload == null) return
        if (type.endsWith(".request")) {
            val prompt = nativePrompt(attachment, payload, kind) ?: return
            val prior = externalPrompts.firstOrNull { it.target == prompt.target }
            if (prior == null) showNativePrompts(externalPrompts + prompt)
            else if (prior != prompt) recoverNativePrompts(attachment)
        } else {
            val prompt = externalPrompts.firstOrNull { it.kind == kind &&
                it.target.promptId == payload.opt("prompt_id") && it.target.executionGeneration == generation } ?: return
            showNativePrompts(externalPrompts.filterNot { it.target == prompt.target })
            if (nativePromptStatus(prompt.target) != HermesNativePromptStatus.SENDING) {
                recordNativePromptStatus(prompt.target, HermesNativePromptStatus.ANSWERED_ELSEWHERE)
            }
        }
    }

    private fun recoverNativePrompts(attachment: ExternalAttachment) {
        externalAttachmentNeedsRefresh = true
        invalidateNativePrompts()
        val selected = external ?: return
        if (nativePromptRefresh?.isActive == true) return
        val pendingAttach = attachAttempt
        nativePromptRefresh = scope.launch {
            // Let the failed subscription operation unwind before asking for a fresh watermark.
            // Coalesce repeated gap notifications from the same attachment.
            delay(500)
            pendingAttach?.join()
            if (external === selected && externalAttachment === attachment && gw.connectionIdentity === attachment.connection) {
                nativePromptRefresh = null
                attachExternal(selected, replacing = attachment)
            }
        }
    }

    private fun recordNativePromptStatus(target: HermesNativePromptTarget, status: HermesNativePromptStatus) {
        if (nativePromptStatuses.size >= MAX_PENDING_NATIVE_FRAMES && target !in nativePromptStatuses) {
            nativePromptStatuses.keys.firstOrNull { it != target && externalPrompts.none { prompt -> prompt.target == it } }
                ?.let(nativePromptStatuses::remove)
        }
        nativePromptStatuses[target] = status
        latestNativePromptStatus = status
    }

    internal fun nativePromptAnswer(target: HermesNativePromptTarget, value: String, confirmed: Boolean = false) {
        val prompt = externalPrompts.firstOrNull { it.target == target } ?: return
        if (!nativePromptTargetCurrent(target) ||
            nativePromptStatus(target)?.let { it != HermesNativePromptStatus.REFUSED } == true
        ) return
        val approval = prompt.kind == HermesNativePromptKind.APPROVAL
        if (approval && (value !in prompt.choices || (value in HERMES_BROAD_APPROVAL_CHOICES && !confirmed))) return
        if (value.length > 16_384 || (!approval && !prompt.canSendClarification(value))) return
        recordNativePromptStatus(target, HermesNativePromptStatus.SENDING)
        scope.launch {
            val result = nativeAnswerLane.withLock {
                if (!nativePromptTargetCurrent(target)) return@launch
                if (!checkNativePromptCapability(target.connection)) {
                    if (enabledPromptConnection === target.connection) enabledPromptConnection = null
                    return@withLock HermesNativePromptStatus.REFUSED
                }
                if (!nativePromptTargetCurrent(target) || prompt !in externalPrompts) HermesNativePromptStatus.ANSWERED_ELSEWHERE
                else gw.answerHermesNativePrompt(prompt, value) {
                    nativePromptTargetCurrent(target) && prompt in externalPrompts
                }
            }
            if (result == HermesNativePromptStatus.ANSWERED) {
                onNativePromptAnswered?.invoke(prompt, if (approval) value else "clarify")
            }
            if (!nativePromptTargetCurrent(target, requireCapability = false)) return@launch
            recordNativePromptStatus(target, result)
            if (result in setOf(HermesNativePromptStatus.ANSWERED, HermesNativePromptStatus.ANSWERED_ELSEWHERE)) {
                showNativePrompts(externalPrompts.filterNot { it.target == target })
            }
        }
    }

    private fun nativePromptTargetCurrent(target: HermesNativePromptTarget, requireCapability: Boolean = true): Boolean =
        (!requireCapability || nativePromptActionsAvailable) && phase == HermesPhase.CHAT && replyTarget?.let { it.external &&
            it.selection == target.selection && it.connection === target.connection &&
            it.sessionId == target.sessionId } == true && nativePromptEpoch != null &&
            externalAttachment?.proof === target.attachmentProof &&
            nativePromptGeneration == target.executionGeneration

    private suspend fun detachExternal(attachment: ExternalAttachment) {
        if (gw.connectionIdentity !== attachment.connection) return
        try {
            gw.requestOnConnection(attachment.connection, "session.detach", JSONObject().put("session_id", attachment.sessionId)
                .put("subscription_id", attachment.subscriptionId), timeoutMs = 5_000)
        } catch (_: TimeoutCancellationException) {
            // A dropped connection detaches the viewer too; never end the conversation.
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            // The gateway may already have detached this subscription.
        }
    }

    private fun releaseExternalAttachment() {
        val attachment = externalAttachment
        externalAttachment = null
        externalAttachmentNeedsRefresh = false
        pendingNativeFrames = null
        nativePromptRefresh?.cancel()
        nativePromptRefresh = null
        lastNativePromptEpoch = null
        retiredNativePromptEpochs.clear()
        invalidateNativePrompts()
        nativePromptStatuses.clear()
        latestNativePromptStatus = null
        // A pending attach must be allowed to return its subscription ID so it can detach itself.
        attachAttempt = null
        if (attachment != null) scope.launch { attachmentLane.withLock { detachExternal(attachment) } }
    }

    private fun startExternalPoll(session: HermesSession) {
        stopExternalPoll()
        val connection = gw.connectionIdentity ?: return
        val selected = selection
        val wake = Channel<Unit>(Channel.CONFLATED)
        externalReadWake = wake
        fun current() = external === session && selection == selected && gw.connectionIdentity === connection
        externalRead = scope.launch {
            var notFoundCount = 0
            var failures = 0
            var wakeRead = false
            while (isActive && current() && !externalStopped) {
                try {
                    val lastUser = items.lastOrNull { it is UserItem }?.key
                    val messages = hermesReadExternalSession(session.id) { method, params ->
                        gw.requestOnConnection(connection, method, params)
                    }
                    if (!current() || !isActive) break
                    val (history, times) = fromTranscript(messages)
                    items = history
                    itemTimes = times
                    notFoundCount = 0
                    failures = 0
                    externalStale = false
                    problem = null
                    if (wakeRead && history.lastOrNull { it is UserItem }?.key == lastUser) {
                        // A start event can arrive before its user row is persisted. Try the same
                        // projected transcript once more, then return to the normal poll cadence.
                        wakeRead = false
                        delay(300)
                    } else {
                        wakeRead = withTimeoutOrNull(pollDelayMs) { wake.receive(); true } == true
                    }
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    if (!current() || !isActive) break
                    if (!gw.open || phase == HermesPhase.OFFLINE || e.message?.contains("closed", ignoreCase = true) == true) {
                        externalStale = items.isNotEmpty()
                        if (problem == null) problem = "The connection to Hermes closed."
                        break
                    }
                    if (isHermesNotFoundError(e)) {
                        notFoundCount++
                        failures = 0
                        externalStale = items.isNotEmpty()
                        sessions = sessions.filterNot { it.id == session.id }
                        liveSessionFeed = liveSessionFeed.filterNot { it.id == session.id }
                        storedSessionFeed = storedSessionFeed.filterNot { it.id == session.id }
                        problem = if (items.isNotEmpty()) {
                            "This conversation is no longer available. Showing the last seen messages."
                        } else {
                            "This conversation is no longer available."
                        }
                        if (notFoundCount >= 2) {
                            externalStopped = true
                            releaseExternalAttachment()
                            break
                        }
                        delay(pollDelayMs)
                    } else {
                        notFoundCount = 0
                        failures++
                        externalStale = items.isNotEmpty()
                        problem = if (items.isNotEmpty()) {
                            "Couldn't refresh this conversation. Showing the last seen messages."
                        } else {
                            "Couldn't refresh this conversation."
                        }
                        delay(pollDelayMs * minOf(failures, 4))
                    }
                }
            }
        }
    }

    private fun stopExternalPoll() {
        externalRead?.cancel()
        externalRead = null
        externalReadWake?.cancel()
        externalReadWake = null
    }

    fun pauseExternalPolling() {
        stopExternalPoll()
        if (external != null) {
            selection++
            releaseExternalAttachment()
        }
    }

    fun resumeExternalPolling() {
        val current = external ?: return
        if (phase == HermesPhase.CHAT && externalRead?.isActive != true && gw.open && !externalStopped) {
            startExternalPoll(current)
            attachExternal(current)
        }
    }

    fun returnToPane() {
        pendingPicker = false
        if (external != null) {
            leaveExternal()
            if (phase == HermesPhase.CHAT) phase = HermesPhase.PICKER
        }
    }

    private fun leaveExternal() {
        selection++
        releaseExternalAttachment()
        stopExternalPoll()
        externalStale = false
        externalStopped = false
        if (external != null) {
            external = null
            storedId = null
            sessionId = null
            problem = null
        }
    }

    private suspend fun resume(id: String, name: String) {
        val selected = ++selection
        val connection = gw.connectionIdentity ?: return
        problem = null
        sendBlocked = null
        try {
            val r = gw.request("session.resume", JSONObject().put("session_id", id).put("cols", 72), timeoutMs = 60_000)
            if (selected != selection || gw.connectionIdentity !== connection) return
            sessionId = r.optString("session_id").ifBlank { id }
            cliConnection = connection
            storedId = r.optString("stored_session_id").ifBlank { id }
            title = name.ifBlank { "Hermes" }
            val (history, times) = fromTranscript(r.optJSONArray("messages") ?: JSONArray())
            items = history
            itemTimes = times
            running = r.optBoolean("running")
            liveText = null
            textShown = false
            noteText = if (running) (items.lastOrNull() as? TextItem)?.text else null
            liveThink = null
            asks = emptyList()
            phase = HermesPhase.CHAT
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            if (selected == selection) problem = "Couldn't open that conversation. It may have been removed."
        }
    }

    fun newChat() {
        sendBlocked = null
        pendingPicker = false
        leaveExternal()
        pendingCreate = false
        if (selectGateway(false) || !gw.open) {
            pendingCreate = true
            storedId = null
            reconnect()
            return
        }
        val selected = selection
        val connection = gw.connectionIdentity ?: return
        scope.launch {
            problem = null
            try {
                val r = gw.request("session.create", JSONObject().put("cols", 72), timeoutMs = 60_000)
                if (selected != selection || gw.connectionIdentity !== connection) return@launch
                sessionId = r.optString("session_id")
                cliConnection = connection
                storedId = r.optString("stored_session_id").ifBlank { null }
                title = "New chat"
                items = emptyList()
                itemTimes = emptyMap()
                running = false
                asks = emptyList()
                phase = HermesPhase.CHAT
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                if (selected == selection) problem = "Couldn't start a new chat."
            }
        }
    }

    /**
     * hd2218-chat-send-silent: why the last chat-view Send did not go out, or null when nothing is
     * blocked. The composer shows this instead of leaving the tap with no effect.
     */
    var sendBlocked by mutableStateOf<String?>(null)
        private set

    /** Drops a shown refusal once the draft changes, so the banner cannot outlive its cause. */
    internal fun clearSendBlocked() {
        sendBlocked = null
    }

    fun send(text: String): Boolean {
        val target = replyTarget ?: run {
            sendBlocked = "No conversation is attached to this chat. Reopen the conversation or use the terminal."
            return false
        }
        return send(target, text)
    }

    internal fun send(target: ReplyTarget, text: String): Boolean {
        if (!sameReplyTarget(target)) {
            if (running && !target.external && sessionId == null &&
                cliConnection === target.connection && target.connection === gw.connectionIdentity) {
                sendBlocked = "This chat lost its session. Reopen the conversation or use the terminal."
                return false
            }
            sendBlocked = "This conversation moved on. Reopen it or use the terminal."
            return false
        }
        if (text.isBlank()) {
            sendBlocked = "Type a message first."
            return false
        }
        if (target.external && text.trimStart().startsWith('/')) {
            problem = "Enter a message here. Send Hermes slash commands from the original conversation."
            sendBlocked = problem
            return false
        }
        val last = submissions[target.sessionId]
        if (last?.state in setOf(SubmissionState.SENDING, SubmissionState.UNCONFIRMED)) {
            sendBlocked = "Waiting for the last message to be confirmed."
            return false
        }
        sendBlocked = null
        if (running && !target.external) {
            // A live target means a bound session, so steer has one to address.
            return steer(text)
        }
        dispatchSubmission(target, HermesSubmission(UUID.randomUUID().toString(), text, target.connection))
        return true
    }

    internal fun canRetrySubmission(target: ReplyTarget, submissionId: String): Boolean =
        sameReplyTarget(target) && submissions[target.sessionId]?.let {
            it.id == submissionId && it.state == SubmissionState.UNCONFIRMED && it.connection === target.connection
        } == true

    internal fun retrySubmission(target: ReplyTarget, submissionId: String) {
        if (!canRetrySubmission(target, submissionId)) return
        val submission = submissions[target.sessionId] ?: return
        dispatchSubmission(target, submission.copy(state = SubmissionState.SENDING))
    }

    internal fun dismissSubmission(target: ReplyTarget, submissionId: String) {
        if (!sameReplyTarget(target)) return
        if (submissions[target.sessionId]?.let { it.id == submissionId && it.state != SubmissionState.SENDING } == true)
            submissions.remove(target.sessionId)
    }

    private fun sameReplyTarget(target: ReplyTarget): Boolean =
        replyTarget?.let { it == target && it.connection === target.connection } == true

    private fun dispatchSubmission(target: ReplyTarget, submission: HermesSubmission) {
        submissions[target.sessionId] = submission
        val transcriptPosition = items.size
        scope.launch {
            if (!sameReplyTarget(target)) {
                submissions[target.sessionId] = submission.copy(state = SubmissionState.UNCONFIRMED)
                return@launch
            }
            val response = try {
                if (submission.admissionId != null) readSubmissionReceipt(target, submission.admissionId)
                else gw.requestOnConnection(target.connection, "prompt.submit", JSONObject().put("session_id", target.sessionId)
                    .put("text", submission.text).put("submission_id", submission.id), timeoutMs = 60_000)
            } catch (_: TimeoutCancellationException) {
                JSONObject()
            } catch (c: CancellationException) {
                throw c
            } catch (e: HermesError) {
                if (submission.admissionId == null && e.errorKind in setOf("permission_denied", "invalid_params", "not_found", "admission_conflict")) {
                    submissions[target.sessionId] = submission.copy(state = SubmissionState.REFUSED)
                    return@launch
                }
                JSONObject()
            } catch (_: Exception) {
                JSONObject()
            }
            if (!target.external && response.opt("voice_stopped") == true) {
                submissions[target.sessionId] = submission.copy(state = SubmissionState.STOPPED)
                return@launch
            }
            val admitted = response.hermesAdmission(target.sessionId)?.takeIf {
                submission.admissionId == null || submission.admissionId == it.id
            }
            if (target.external && admitted != null && gw.connectionIdentity === target.connection) {
                ownExternalAdmissions.add(target.sessionId to admitted.id)
                if (ownExternalAdmissions.size > 256) ownExternalAdmissions.remove(ownExternalAdmissions.first())
            }
            val latest = admitted?.takeIf { submission.admissionId == null && gw.connectionIdentity === target.connection }
                ?.let { receipt ->
                    try {
                        readSubmissionReceipt(target, receipt.id).hermesAdmission(target.sessionId)
                            ?.takeIf { it.id == receipt.id }
                    } catch (_: TimeoutCancellationException) {
                        null
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                        null
                    }
                } ?: admitted
            submissions[target.sessionId] = submission.copy(admissionId = latest?.id ?: submission.admissionId,
                state = latest?.state ?: SubmissionState.UNCONFIRMED)
            if (!target.external && latest?.state in setOf(SubmissionState.QUEUED, SubmissionState.SENT) &&
                sameReplyTarget(target)) {
                val user = UserItem("u${seq++}", submission.text)
                val position = transcriptPosition.coerceAtMost(items.size)
                items = items.take(position) + user + items.drop(position)
            }
        }
    }

    private suspend fun readSubmissionReceipt(target: ReplyTarget, admissionId: String): JSONObject =
        gw.requestOnConnection(target.connection, "prompt.receipt", JSONObject().put("session_id", target.sessionId).put("admission_id", admissionId),
            timeoutMs = 5_000)

    /** Guidance the agent sees at its next tool boundary, without stopping the turn. False when there is no session to steer. */
    fun steer(text: String): Boolean {
        val sid = sessionId ?: return false
        scope.launch {
            try {
                gw.request("session.steer", JSONObject().put("session_id", sid).put("text", text))
                appendLive(NoteItem("n${seq++}", "Steered: $text"))
            } catch (e: Exception) {
                appendLive(NoteItem("n${seq++}", "Couldn't steer: ${e.message}"))
            }
        }
        return true
    }

    fun interrupt() {
        val sid = sessionId ?: return
        scope.launch { runCatching { gw.request("session.interrupt", JSONObject().put("session_id", sid)) } }
    }

    // 2.2.20: a question that was answered or withdrawn meanwhile gets no second answer.
    fun approve(a: Ask.Approval, choice: String) {
        if (external != null || a !in asks) return
        gw.respond(a.id, JSONObject().put("choice", choice))
        asks = asks - a
    }

    fun answer(c: Ask.Clarify, answers: Map<String, String?>) {
        if (external != null || c !in asks) return
        val o = JSONObject()
        answers.forEach { (k, v) -> o.put(k, v ?: JSONObject.NULL) }
        gw.respond(c.id, JSONObject().put("answers", o).put("outcome", "submitted"))
        asks = asks - c
    }

    fun cancelAsk(a: Ask) {
        if (external != null || a !in asks) return
        when (a) {
            is Ask.Approval -> gw.respond(a.id, JSONObject().put("choice", "deny"))
            is Ask.Clarify -> gw.respond(a.id, JSONObject().put("outcome", "cancelled"))
        }
        asks = asks - a
    }

    fun close() {
        closed = true
        autoJob?.cancel()
        connectJob?.cancel()
        pendingCreate = false
        stopSessionListRefresh()
        clearNativePromptCapability()
        pendingPicker = false
        leaveExternal()
        listen?.cancel()
        gw.close()
    }

    // ---- Frames --------------------------------------------------------------------------------

    private fun onFrame(f: JSONObject) {
        val method = f.optString("method")
        if (method == "_closed") {
            clearNativePromptCapability()
            releaseExternalAttachment()
            cliConnection = null
            stopExternalPoll()
            stopSessionListRefresh()
            sessions = emptyList()
            if (external != null && items.isNotEmpty()) externalStale = true
            if (phase != HermesPhase.CONNECTING) {
                phase = HermesPhase.OFFLINE
                problem = "The connection to Hermes closed."
                offlineWhy = problem
                running = false
                scheduleAutoReconnect()
            }
            return
        }
        if (external != null) {
            if (method == "event") f.optJSONObject("params")?.let(::onNativePromptFrame)
            return
        }
        if (passive) return
        if (method != "event" && f.has("id")) {
            onQuestion(f.get("id"), method, f.optJSONObject("params") ?: JSONObject())
            return
        }
        if (method != "event") return
        val p = f.optJSONObject("params") ?: return
        val sid = p.optString("session_id")
        if (sessionId == null || (sid.isNotEmpty() && sid != sessionId)) return
        val payload = p.optJSONObject("payload") ?: JSONObject()
        when (p.optString("type")) {
            "message.delta" -> {
                if (payload.isNull("text")) {
                    liveText = null
                    return
                }
                running = true
                appendText(payload.optString("text"))
            }
            "message.interim" -> {
                if (!payload.optBoolean("already_streamed")) appendText(payload.optString("text"))
                liveText = null
                textShown = false
                noteText = (items.lastOrNull() as? TextItem)?.text
            }
            "reasoning.delta", "thinking.delta" -> appendThink(payload.optString("text"))
            "tool.start" -> {
                liveText = null
                textShown = false
                noteText = null
                liveThink = null
                val id = payload.optString("tool_id")
                val name = payload.optString("name")
                val args = payload.optJSONObject("args")
                val sent = if (Regex("send|message|notify|reply|deliver").containsMatchIn(name.lowercase())) mediaIn(args) else emptyList()
                appendLive(ToolItem(
                    key = "t$id", id = id, name = name,
                    title = if (sent.isNotEmpty()) "Sent " + sent.joinToString(", ") { it.substringAfterLast('/') } else toolTitle(name, payload.optString("context"), args),
                    kind = toolKind(name), input = args?.toString(1)?.take(4000),
                    diff = diffOf(args), patch = null, out = null, state = ToolState.RUNNING,
                    attach = sent,
                ))
            }
            "tool.complete" -> {
                val id = payload.optString("tool_id")
                val out = payload.optString("result_text").ifBlank { null }
                    ?: payload.opt("result")?.let { r -> if (r is String) r else r.toString() }?.take(6000)
                    ?: payload.optString("summary").ifBlank { null }
                val inline = payload.optString("inline_diff").ifBlank { null }
                // A local image the call produced or looked at: shown in the chat, and downloadable.
                val image = payload.optString("image_path").ifBlank { null }
                items = items.map {
                    if (it is ToolItem && it.id == id) {
                        it.copy(out = out, patch = inline ?: it.patch, state = ToolState.OK, path = image ?: it.path, image = image ?: it.image)
                    } else it
                }
            }
            "status.update" -> status = payload.optString("text").ifBlank { payload.optString("message") }
            "message.complete" -> {
                val text = payload.optString("text")
                val reused = payload.optBoolean("response_reused")
                if (!textShown && text.isNotBlank() && !reused && noteText?.trim() != text.trim()) {
                    appendLive(TextItem("a${seq++}", text))
                }
                if (payload.optString("status") == "error" && text.isNotBlank() && textShown) {
                    appendLive(NoteItem("n${seq++}", text))
                }
                payload.optString("warning").takeIf { it.isNotBlank() }?.let { appendLive(NoteItem("n${seq++}", it)) }
                liveText = null
                textShown = false
                noteText = null
                liveThink = null
                running = false
                status = ""
                items = items.map { if (it is ToolItem && it.state == ToolState.RUNNING) it.copy(state = ToolState.OK) else it }
            }
            "request.cancel" -> {
                val id = payload.opt("id") ?: p.opt("id")
                asks = asks.filterNot { it.id.toString() == id?.toString() }
            }
        }
    }

    private fun appendLive(item: Item) {
        if (item.key !in itemTimes) itemTimes = itemTimes + (item.key to System.currentTimeMillis())
        items = items + item
    }

    private fun appendText(delta: String) {
        if (delta.isEmpty()) return
        liveThink = null
        textShown = true
        val key = liveText
        if (key == null) {
            val k = "a${seq++}"
            liveText = k
            appendLive(TextItem(k, delta))
        } else {
            items = items.map { if (it is TextItem && it.key == key) it.copy(text = it.text + delta) else it }
        }
    }

    private fun appendThink(delta: String) {
        if (delta.isEmpty()) return
        val key = liveThink
        if (key == null) {
            val k = "r${seq++}"
            liveThink = k
            appendLive(ThinkItem(k, delta, null))
        } else {
            items = items.map { if (it is ThinkItem && it.key == key) it.copy(text = it.text + delta) else it }
        }
    }

    private fun onQuestion(id: Any, method: String, params: JSONObject) {
        if (external != null || passive) return
        when (method) {
            "approval" -> {
                val ch = params.optJSONArray("choices")
                val choices = if (ch != null && ch.length() > 0) (0 until ch.length()).map { ch.getString(it) } else listOf("once", "session", "always", "deny")
                asks = asks + Ask.Approval(id, params.optString("command"), params.optString("description"), choices)
            }
            "clarify" -> {
                val qs = params.optJSONArray("questions") ?: JSONArray()
                asks = asks + Ask.Clarify(id, (0 until qs.length()).map { i ->
                    val q = qs.getJSONObject(i)
                    val c = q.optJSONArray("choices")
                    Ask.Question(q.optString("qid"), q.optString("question"), if (c == null) emptyList() else (0 until c.length()).map { c.getString(it) })
                })
            }
            // Passwords, secrets and the desktop bridges are not answered from a phone.
            else -> gw.decline(id, method)
        }
    }

    // ---- Stored history -------------------------------------------------------------------------

    private fun fromTranscript(arr: JSONArray): Pair<List<Item>, Map<String, Long>> {
        val out = mutableListOf<Item>()
        val times = mutableMapOf<String, Long>()
        val seenCounts = mutableMapOf<String, Int>()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            if (m.optString("display_kind") == "hidden") continue
            // The words are in "text" on some paths and in "content" on others (a string, or a list
            // of parts): a stored conversation such as the Telegram one has only "content".
            val words = hermesMessageText(m)
            val key = (m.opt("row_id") as? Number)?.let { "h${it.toLong()}" } ?: run {
                val base = "ht${hermesMessageTime(m) ?: 0L}_${m.optString("role")}_${words.hashCode()}"
                val n = seenCounts.getOrDefault(base, 0)
                seenCounts[base] = n + 1
                if (n == 0) base else "$base#$n"
            }
            val start = out.size
            when (m.optString("role")) {
                "user" -> words.takeIf { it.isNotBlank() }?.let { out += UserItem(key, it) }
                "assistant" -> {
                    m.optString("reasoning").takeIf { it.isNotBlank() }?.let { out += ThinkItem(key + "r", it, null) }
                    words.takeIf { it.isNotBlank() }?.let { out += TextItem(key, it) }
                }
                "tool" -> {
                    val name = m.optString("name").ifBlank { "tool" }
                    val args = m.optJSONObject("args")
                    val content = m.opt("content")?.let { c -> if (c is String) c else c.toString() }
                    out += ToolItem(
                        key, m.optString("tool_call_id"), name, toolTitle(name, m.optString("context"), args), toolKind(name),
                        args?.toString(1)?.take(4000), diffOf(args), null, content?.take(6000), ToolState.OK,
                    )
                }
                else -> words.takeIf { it.isNotBlank() }?.let { out += NoteItem(key, it.lines().first().take(160)) }
            }
            // Gateway history timestamps are Unix seconds, with a fractional part when available.
            hermesMessageTime(m)?.let { at ->
                for (n in start until out.size) times[out[n].key] = at
            }
        }
        return out to times
    }

    private fun toolKind(name: String): String {
        val n = name.lowercase()
        return when {
            "terminal" in n || "shell" in n || "exec" in n || n == "bash" || "process" in n -> "shell"
            "read" in n || n == "view" -> "read"
            "write" in n || "patch" in n || "edit" in n || "replace" in n -> "edit"
            "search" in n && "web" in n -> "web"
            "grep" in n || "search" in n || "find" in n || "glob" in n -> "search"
            "web" in n || "fetch" in n || "browser" in n || "url" in n -> "web"
            "delegate" in n || "agent" in n || "subagent" in n -> "agent"
            "todo" in n || "plan" in n -> "plan"
            else -> "other"
        }
    }

    private fun toolTitle(name: String, context: String?, args: JSONObject?): String {
        val ctx = context?.takeIf { it.isNotBlank() }
            ?: args?.let { a -> listOf("command", "path", "file_path", "query", "pattern", "url", "goal", "task").firstNotNullOfOrNull { k -> a.optString(k).ifBlank { null } } }
        val first = ctx?.lines()?.firstOrNull()?.take(90)
        return when (toolKind(name)) {
            "shell" -> "$ " + (first ?: name)
            else -> if (first != null) "$name · $first" else name
        }
    }

    /** MEDIA:/path tags in a tool's arguments (send_message): files Hermes is handing over. */
    private fun mediaIn(args: JSONObject?): List<String> {
        args ?: return emptyList()
        val out = mutableListOf<String>()
        for (k in args.keys()) {
            val v = args.opt(k) as? String ?: continue
            Regex("""MEDIA:((?:~/|/)[^\s"'`<>]+)""").findAll(v).forEach { out += it.groupValues[1].trimEnd('.', ',', ';', ':', ')', ']') }
        }
        return out.distinct()
    }

    private fun diffOf(args: JSONObject?): DiffData? {
        args ?: return null
        val old = args.optString("old_string").ifBlank { args.optString("old_text") }
        val new = args.optString("new_string").ifBlank { args.optString("new_text") }
        if (old.isBlank() && new.isBlank()) return null
        return DiffData(args.optString("path").ifBlank { args.optString("file_path") }.ifBlank { null }, old.take(4000), new.take(4000))
    }
}

internal fun hermesMessageTime(message: JSONObject): Long? = message.optDouble("timestamp")
    .takeIf { it.isFinite() && it > 0 && it < Long.MAX_VALUE / 1000.0 }
    ?.let { (it * 1000).toLong().takeIf { ms -> ms > 0 } }

/** A transcript row's words: "text", else "content" as a string or as a list of text parts. */
fun hermesMessageText(m: JSONObject): String {
    m.optString("text").takeIf { m.has("text") && !m.isNull("text") && it.isNotBlank() }?.let { return it }
    return when (val c = m.opt("content")) {
        is String -> c
        is JSONArray -> (0 until c.length()).mapNotNull { k ->
            when (val part = c.opt(k)) {
                is String -> part
                is JSONObject -> part.optString("text").ifBlank { null }
                else -> null
            }
        }.joinToString("\n")
        else -> ""
    }
}
