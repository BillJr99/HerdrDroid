package com.billmongan.herdrdroid.cogload

import android.app.Application
import android.content.Context
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardServer
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.HerdrError
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.shq
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val COGLOAD_PLUGIN_ID = "herdrdroid.cogload"
internal const val COORDINATOR_DEFAULT = "claude"
private val PANE_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,40}$")

internal enum class CogloadCommand(val wire: String) {
    Info("info"), Health("health"), Queue("queue"), Cancel("cancel"), Merge("merge"),
    Needs("needs"), Since("since"), Decisions("decisions"), Quiet("quiet"),
}

internal fun interface CogloadTransport {
    suspend fun request(command: CogloadCommand, body: JSONObject): JSONObject
}

internal class CogloadFailure(val code: String, message: String) : Exception(message)

internal class CogloadEndpoint(private val transport: CogloadTransport) {
    suspend fun request(command: CogloadCommand, body: JSONObject): JSONObject {
        val reply = transport.request(command, body)
        if (reply.opt("ok") == true) return reply
        val error = reply.optJSONObject("error")
        throw CogloadFailure(
            error?.optString("code").orEmpty().ifBlank { "unavailable" },
            error?.optString("message").orEmpty().ifBlank { "The coordinator plugin did not answer." },
        )
    }
}

private val cogloadSessions = java.util.WeakHashMap<AppViewModel, CogloadSession>()

internal val AppViewModel.cogloadSession: CogloadSession
    get() = synchronized(cogloadSessions) {
        cogloadSessions[this] ?: CogloadSession(viewModelScope, { cogloadHerdr() }, getApplication()).also {
            cogloadSessions[this] = it
        }
    }

internal data class CogloadPluginInfo(
    val installed: Boolean,
    val enabled: Boolean,
    val root: String?,
    val version: String?,
    val hasInitializeAction: Boolean = false,
)

internal enum class CogloadPluginStatus {
    CHECKING,
    NOT_CONNECTED,
    UNSUPPORTED_CORE,
    NOT_INSTALLED,
    DISABLED,
    UPDATE_AVAILABLE,
    READY,
}

private val TOML_VERSION = Regex("""^\s*version\s*=\s*"([^"]+)"\s*$""", RegexOption.MULTILINE)

internal fun parseBundledCogloadVersion(toml: String): String? =
    TOML_VERSION.find(toml)?.groupValues?.getOrNull(1)?.trim()?.ifBlank { null }

internal fun classifyCogloadPlugin(
    info: CogloadPluginInfo?,
    bundledVersion: String?,
    connected: Boolean,
    core: Boolean,
): CogloadPluginStatus = when {
    !connected -> CogloadPluginStatus.NOT_CONNECTED
    core -> CogloadPluginStatus.UNSUPPORTED_CORE
    info == null -> CogloadPluginStatus.CHECKING
    !info.installed -> CogloadPluginStatus.NOT_INSTALLED
    !info.enabled || info.root == null -> CogloadPluginStatus.DISABLED
    bundledVersion != null && info.version != null && info.version != bundledVersion ->
        CogloadPluginStatus.UPDATE_AVAILABLE
    else -> CogloadPluginStatus.READY
}

/** Enabled or installed plugin state from `herdr plugin list --json`, or null when the query failed. */
internal suspend fun Herdr.cogloadPluginInfo(connection: Any): CogloadPluginInfo? {
    if (backend == Backend.CORE) return null
    val command = cmd("plugin", "list", "--json")
    val result = commands?.immediate(command, 10, connection) ?: transport.execNow(command, 10, connection)
    if (result.exit != 0) return null
    val reply = runCatching { JSONObject(result.out) }.getOrNull() ?: return null
    return parseCogloadPluginInfo(reply)
}

/** Enabled plugin root from `herdr plugin list --json`, or null. */
internal suspend fun Herdr.cogloadRoot(connection: Any): String? =
    cogloadPluginInfo(connection)?.takeIf { it.installed && it.enabled }?.root

/** One coordinator command over the SSH session. Exit 2 with `ok` false is the plugin's own error. */
internal fun Herdr.cogloadEndpoint(root: String, connection: Any) = CogloadEndpoint { command, body ->
    val script = shq(root.trimEnd('/') + "/cogload.py")
    val shell = "HERDR_BIN_PATH=$herdr $PY -I -B $script ${command.wire}"
    val payload = body.toString().toByteArray(Charsets.UTF_8)
    val result = commands?.input(shell, payload, connection)
        ?: transport.execInputNow(shell, payload, 20, connection)
    val reply = runCatching { JSONObject(result.out) }.getOrNull()
    if (reply == null || (result.exit == 0) != (reply.opt("ok") == true))
        throw HerdrError("The coordinator plugin did not return a valid reply.", result.exit)
    reply
}

/** Plugin inventory row from `herdr plugin list --json`. */
internal fun parseCogloadPluginInfo(response: JSONObject): CogloadPluginInfo {
    val plugins = response.optJSONObject("result")?.optJSONArray("plugins")
        ?: return CogloadPluginInfo(installed = false, enabled = false, root = null, version = null)
    val matches = (0 until plugins.length()).mapNotNull { plugins.optJSONObject(it) }
        .filter { it.opt("plugin_id") == COGLOAD_PLUGIN_ID }
    val entry = matches.singleOrNull()
        ?: return CogloadPluginInfo(installed = matches.isNotEmpty(), enabled = false, root = null, version = null)
    val root = (entry.opt("plugin_root") as? String)?.takeIf { path ->
        path.startsWith("/") && path.length > 1 && path.length < 4096 && path.none(Char::isISOControl)
    }
    val version = (entry.opt("version") as? String)?.trim()?.ifBlank { null }
    val actions = entry.optJSONArray("actions")
    val hasInit = actions != null && (0 until actions.length()).any {
        actions.optJSONObject(it)?.opt("id") == "initialize"
    }
    return CogloadPluginInfo(
        installed = true,
        enabled = entry.opt("enabled") == true,
        root = root,
        version = version,
        hasInitializeAction = hasInit,
    )
}

/** Enabled plugin root from `herdr plugin list --json`, or null. */
internal fun parseCogloadRoot(response: JSONObject): String? =
    parseCogloadPluginInfo(response).takeIf { it.installed && it.enabled }?.root

internal object CogloadPrefs {
    private const val FILE = "cogload"
    private const val NAME = "coordinator"
    private const val QUIET = "quiet"
    private const val QUIET_UNTIL = "quiet_until"
    private const val SERVER_PREFIX = "coordinator_server_"
    private const val MIGRATED = "coordinator_migrated_v1"

    /** Pausing automatic messages lasts this long from the tap, then clears itself. */
    const val PAUSE_MS = 15 * 60_000L

    fun valid(name: String) = (PANE_NAME.matches(name) || name.startsWith("#") && name.length > 1) && !name.equals("copilot", ignoreCase = true)

    fun coordinator(context: Context): String {
        val saved = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(NAME, COORDINATOR_DEFAULT)
        return saved?.takeIf(::valid) ?: COORDINATOR_DEFAULT
    }

    fun coordinator(context: Context, serverId: String?): String {
        if (serverId.isNullOrBlank()) return coordinator(context)
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val perServer = prefs.getString(SERVER_PREFIX + serverId, null)?.takeIf(::valid)
        return perServer ?: coordinator(context)
    }

    fun setCoordinator(context: Context, name: String) {
        if (!valid(name)) return
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(NAME, name).apply()
    }

    fun setCoordinator(context: Context, serverId: String?, name: String) {
        if (!valid(name)) return
        if (serverId.isNullOrBlank()) {
            setCoordinator(context, name)
            return
        }
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(SERVER_PREFIX + serverId, name).apply()
    }

    /** Copies the legacy global coordinator once onto every existing server. */
    fun migratePerServer(context: Context, serverIds: List<String>) {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        if (prefs.getBoolean(MIGRATED, false)) return
        val legacy = prefs.getString(NAME, null)?.takeIf(::valid)
        if (legacy == null) {
            prefs.edit().putBoolean(MIGRATED, true).apply()
            return
        }
        if (serverIds.isEmpty()) return
        prefs.edit().apply {
            serverIds.filter { it.isNotBlank() }.forEach { id ->
                val key = SERVER_PREFIX + id
                if (!prefs.contains(key)) putString(key, legacy)
            }
            putBoolean(MIGRATED, true)
        }.apply()
    }

    /** When the 15-minute pause ends; 0 when no pause is running. */
    fun quietUntil(context: Context): Long =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getLong(QUIET_UNTIL, 0L)

    fun legacyQuiet(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(QUIET, false)

    /** A pause is on while its 15 minutes have not passed. The old switch stays honored until the next tap. */
    fun quietAt(context: Context, now: Long): Boolean =
        legacyQuiet(context) || quietUntil(context) > now

    fun quiet(context: Context): Boolean = quietAt(context, System.currentTimeMillis())

    fun setQuiet(context: Context, on: Boolean) = setQuietAt(context, on, System.currentTimeMillis())

    fun setQuietAt(context: Context, on: Boolean, now: Long) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putLong(QUIET_UNTIL, if (on) now + PAUSE_MS else 0L)
            .putBoolean(QUIET, false)
            .apply()
    }
}

/** Last moment text changed in the app. A hold lasts [WINDOW_MS] after that, unless Quiet is forced on. */
internal object TypingHold {
    const val WINDOW_MS = 20_000L
    @Volatile var lastPulseMs: Long = 0L
        private set

    fun pulse(now: Long = System.currentTimeMillis()) { lastPulseMs = now }
    fun held(now: Long, windowMs: Long = WINDOW_MS) = lastPulseMs != 0L && now - lastPulseMs in 0..windowMs
    fun reset() { lastPulseMs = 0L }
}

/** Open agent panes on the current server eligible to act as coordinator (shells, probe tabs and copilot excluded). */
internal fun coordinatorCandidates(panes: List<Pane>): List<Pane> =
    panes.filter { !it.isProbe && !it.agent.isNullOrBlank() && !it.agent.equals("copilot", ignoreCase = true) }

internal fun coordinatorOptionLabel(pane: Pane): String =
    if (pane.tabLabel.isNotBlank()) "${pane.agentName} · ${pane.tabLabel}" else pane.agentName

internal fun coordinatorChoiceValue(pane: Pane, candidates: List<Pane>): String {
    val agent = pane.agent.orEmpty()
    val tab = pane.tabLabel
    val sameAgent = candidates.count { it.agent.equals(agent, ignoreCase = true) } > 1
    // Issue 44 round 2: with several panes of one agent, save the pane id, not its
    // label: a rename changes the label, and a sibling may keep the old one.
    if (sameAgent && pane.id.isNotBlank()) return "#" + pane.id
    if (CogloadPrefs.valid(agent)) return agent
    if (tab.isNotBlank() && CogloadPrefs.valid(tab)) return tab
    return agent
}

internal fun coordinatorTarget(panes: List<Pane>, name: String): Pane? {
    // A "#paneId" choice (issue 44 round 2) resolves by id first; it may contain
    // ':' which the legacy name pattern rejects, so it is checked before valid().
    if (name.startsWith("#")) return coordinatorCandidates(panes).firstOrNull { it.id == name.substring(1) }
    if (!CogloadPrefs.valid(name)) return null
    val agents = coordinatorCandidates(panes)
    val byAgent = agents.filter { it.agent.equals(name, ignoreCase = true) }
    if (byAgent.size == 1) return byAgent[0]
    if (byAgent.isNotEmpty()) return null
    return agents.filter { it.tabLabel.equals(name, ignoreCase = true) }.singleOrNull()
}

/** What the quiet command posts. Typing is only a recent keystroke, so a forced hold cannot refresh itself. */
internal data class QuietPost(val typing: Boolean, val forced: Boolean)

internal fun quietPost(switchOn: Boolean, typedRecently: Boolean) = QuietPost(typedRecently, switchOn)

internal enum class CoordinatorDelivery { REFUSED, QUEUED, DELIVERED }

internal data class CoordinatorOutcome(val draft: String, val notice: String, val delivery: CoordinatorDelivery)

/** Draft stays until delivery. A refusal keeps it and shows the send outcome. Neither yet means queued. */
internal fun coordinatorOutcome(draft: String, name: String, refused: String?, delivered: Boolean): CoordinatorOutcome = when {
    refused != null -> CoordinatorOutcome(draft, refused.ifBlank { "Not sent to $name." }, CoordinatorDelivery.REFUSED)
    delivered -> CoordinatorOutcome("", "Sent to $name.", CoordinatorDelivery.DELIVERED)
    else -> CoordinatorOutcome(draft, "Queued for $name.", CoordinatorDelivery.QUEUED)
}

/** A plugin reply is shown only for the section and server that asked, and only while that ask is the latest. */
internal fun cogloadAccepts(
    ticket: Int,
    generation: Int,
    serverThen: String?,
    serverNow: String?,
    sectionThen: String,
    sectionNow: String,
) = ticket == generation && serverThen == serverNow && sectionThen == sectionNow

/** The client captured when the ask started. A later server, or a core backend, does not receive it. */
internal fun cogloadStill(asked: Any?, askedConn: Any?, now: Any?, nowConn: Any?, core: Boolean) =
    !core && asked != null && askedConn != null && asked === now && askedConn === nowConn

/** The message from a failed plugin reply. Success and a missing reply leave the notice alone. */
internal fun cogloadFailure(reply: JSONObject?, error: String?): String? {
    if (error != null) return error
    if (reply == null || reply.opt("ok") == true) return null
    return reply.optJSONObject("error")?.optString("message")?.ifBlank { null } ?: "That did not work."
}

/** The pane and trimmed text for a coordinator send, or null when the draft is blank or no pane matches. */
internal fun coordinatorSend(panes: List<Pane>, name: String, draft: String): Pair<Pane, String>? {
    val text = draft.trim()
    if (text.isEmpty()) return null
    val pane = coordinatorTarget(panes, name) ?: return null
    return pane to text
}

internal data class HealthPane(
    val tab: String, val model: String, val reasoning: String,
    val contextPct: Double?, val quotaPct: Double?, val quotaAge: String,
    val skills: List<String>, val queued: Int, val quotaHold: Boolean, val stale: Boolean,
) {
    fun line(): String {
        val bits = mutableListOf(tab)
        if (model.isNotBlank()) bits += model
        if (reasoning.isNotBlank()) bits += reasoning
        contextPct?.let { bits += "context $it%" }
        quotaPct?.let { bits += "quota $it%" }
        if (quotaAge.isNotBlank()) bits += quotaAge
        if (skills.isNotEmpty()) bits += skills.joinToString(",")
        if (queued > 0) bits += "queued $queued"
        if (quotaHold) bits += "quota hold"
        if (stale) bits += "stale"
        return bits.joinToString(" · ")
    }
}

internal data class QueueEntry(val id: String, val tab: String, val state: String, val age: String, val caller: String) {
    fun line() = listOf(tab, id, state, age, caller).filter { it.isNotBlank() }.joinToString(" · ")
}

internal data class CogloadCard(
    val id: String, val title: String, val status: String, val owner: String, val next: String, val why: String,
    val reasons: List<String> = emptyList(), val marker: String = "",
) {
    fun line(): String {
        val bits = mutableListOf(id)
        if (title.isNotBlank()) bits += title
        if (status.isNotBlank()) bits += status
        if (owner.isNotBlank()) bits += owner
        if (why.isNotBlank()) bits += why
        if (reasons.isNotEmpty()) bits += reasons.joinToString(",")
        if (marker.isNotBlank()) bits += marker
        if (next.isNotBlank()) bits += next
        return bits.joinToString(" · ")
    }
}

internal data class DecisionRow(val ts: String, val quote: String, val rule: String, val section: String, val card: String) {
    fun line(): String = listOf(ts, section, quote, rule, card).filter { it.isNotBlank() }.joinToString(" · ")
}

internal data class CogloadAction(val id: String, val tab: String, val kind: String, val label: String)

private fun JSONObject.rows(key: String): List<JSONObject> {
    val array = optJSONArray(key) ?: return emptyList()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
}

private fun JSONObject.text(key: String) = opt(key) as? String ?: ""

private fun JSONObject.pct(key: String, max: Double = 100.0): Double? {
    if (!has(key) || isNull(key)) return null
    val value = opt(key)
    val number = (value as? Number)?.toDouble() ?: return null
    if (number.isNaN() || number < 0 || number > max) return null
    return number
}

internal fun parseHealth(reply: JSONObject): List<HealthPane> = reply.rows("panes").mapNotNull { row ->
    val tab = row.text("tab")
    if (!PANE_NAME.matches(tab)) return@mapNotNull null
    val skills = row.optJSONArray("skills")?.let { array ->
        (0 until array.length()).mapNotNull { array.opt(it) as? String }.filter { it.matches(Regex("[a-z][a-z0-9-]{0,23}")) }
    }.orEmpty()
    HealthPane(
        tab, row.text("model"), row.text("reasoning"), row.pct("context_pct", 1000.0), row.pct("quota_pct"),
        row.text("quota_age"), skills, row.optInt("queued"), row.optBoolean("quota_hold"), row.optBoolean("stale"),
    )
}

internal fun parseQueue(reply: JSONObject) = reply.optBoolean("worker") to reply.rows("entries").mapNotNull { row ->
    val id = row.text("id")
    val tab = row.text("tab")
    if (!PANE_NAME.matches(id) || !PANE_NAME.matches(tab)) return@mapNotNull null
    QueueEntry(id, tab, row.text("state"), row.text("age"), row.text("caller"))
}

internal fun parseCards(reply: JSONObject) = reply.rows("cards").mapNotNull { row ->
    val id = row.text("id")
    if (!PANE_NAME.matches(id)) return@mapNotNull null
    val reasons = row.optJSONArray("reasons")?.let { array ->
        (0 until array.length()).mapNotNull { array.opt(it) as? String }.filter { it.isNotBlank() }
    }.orEmpty()
    CogloadCard(id, row.text("title"), row.text("status"), row.text("owner"), row.text("next"), row.text("why"), reasons, row.text("marker"))
}

internal fun parseDecisions(reply: JSONObject) = reply.rows("decisions").map { row ->
    DecisionRow(row.text("ts"), row.text("quote"), row.text("rule"), row.text("section"), row.text("card"))
}.filter { it.line().isNotBlank() }

internal fun queueActions(entries: List<QueueEntry>): List<CogloadAction> {
    val pending = entries.filter { it.state == "pending" }
    val cancel = pending.map { CogloadAction(it.id, it.tab, "cancel", "Cancel ${it.id}") }
    val merge = pending.map { it.tab }.distinct().map { CogloadAction("", it, "merge", "Merge $it") }
    return cancel + merge
}

internal fun cardsForSummary(state: Map<String, BoardServer>, serverId: String?): List<BoardCard> {
    val here = serverId?.let { state[it]?.cards?.values }
    val cards = if (!here.isNullOrEmpty()) here.toList() else state.values.flatMap { it.cards.values }
    return cards.distinctBy { it.id }
}

/**
 * Plugin calls and setup for the open server. Kept out of AppViewModel so that file stays under its size budget.
 */
internal class CogloadSession(
    private val scope: CoroutineScope,
    private val client: () -> Herdr?,
    private val app: Application,
) {
    private var infoCache: Pair<Any?, CogloadPluginInfo?>? = null
    private var holdSent: Boolean? = null
    private var holdAt = 0L

    fun forgetRoot() { infoCache = null }

    fun inspectPlugin(done: (CogloadPluginInfo?, String?) -> Unit) {
        val asked = client()
        val askedConn = asked?.connectionIdentity
        scope.launch {
            fun still(now: Herdr?) = cogloadStill(
                asked, askedConn, now, now?.connectionIdentity, asked == null || asked.backend == Backend.CORE,
            )
            val first = client()
            if (!still(first)) {
                done(null, if (first?.backend == Backend.CORE) "herdr-core cannot run Herdr plugins." else "Connect to a herdr server first.")
                return@launch
            }
            try {
                val cached = infoCache
                val info = if (cached != null && cached.first === askedConn && cached.second != null) cached.second
                    else asked!!.cogloadPluginInfo(askedConn!!).also { infoCache = askedConn to it }
                if (!still(client())) {
                    done(null, "Connect to a herdr server first.")
                    return@launch
                }
                if (info == null) done(null, "Could not read herdr plugin list --json.")
                else done(info, null)
            } catch (e: Exception) {
                done(null, e.message ?: "Could not check the coordinator plugin.")
            }
        }
    }

    fun installPlugin(onProgress: (String) -> Unit, done: (CogloadInstallResult) -> Unit) {
        val asked = client()
        val askedConn = asked?.connectionIdentity
        scope.launch {
            fun still(now: Herdr?) = cogloadStill(
                asked, askedConn, now, now?.connectionIdentity, asked == null || asked.backend == Backend.CORE,
            )
            if (!still(client())) {
                done(CogloadInstallResult.Failure("Connection", "Connect to a herdr server first."))
                return@launch
            }
            val files = try {
                withContext(Dispatchers.IO) {
                    loadBundledCogloadFiles { name -> app.assets.open("cogload-plugin/$name").use { it.readBytes() } }
                }
            } catch (e: Exception) {
                done(CogloadInstallResult.Failure("Reading bundled plugin", e.message ?: "Missing bundled plugin files."))
                return@launch
            }
            val bundledVersion = files["herdr-plugin.toml"]?.toString(Charsets.UTF_8)?.let(::parseBundledCogloadVersion)
            val result = installCogloadPlugin(
                herdr = asked!!,
                connection = askedConn!!,
                files = files,
                bundledVersion = bundledVersion,
                stillCurrent = { still(client()) },
                onProgress = onProgress,
            )
            if (result is CogloadInstallResult.Success && still(client())) {
                infoCache = askedConn to result.info
            } else if (still(client())) {
                infoCache = null
            }
            done(result)
        }
    }

    fun cogload(command: CogloadCommand, body: JSONObject = JSONObject(), done: (JSONObject?, String?) -> Unit) {
        val asked = client()
        val askedConn = asked?.connectionIdentity
        scope.launch {
            fun current() = client()
            fun still(now: Herdr?) = cogloadStill(
                asked, askedConn, now, now?.connectionIdentity, asked == null || asked.backend == Backend.CORE,
            )
            val first = current()
            if (!still(first)) {
                done(null, "Connect to a herdr server first.")
                return@launch
            }
            try {
                val cached = infoCache
                val info = if (cached != null && cached.first === askedConn) cached.second
                    else asked!!.cogloadPluginInfo(askedConn!!).also { infoCache = askedConn to it }
                if (!still(current())) {
                    done(null, "Connect to a herdr server first.")
                    return@launch
                }
                val root = info?.takeIf { it.installed && it.enabled }?.root
                if (root == null) {
                    val msg = when {
                        info != null && !info.installed -> "The coordinator plugin is not installed on this server."
                        info != null && !info.enabled -> "The coordinator plugin is disabled on this server."
                        else -> "The coordinator plugin is not enabled on this server."
                    }
                    done(null, msg)
                    return@launch
                }
                done(asked!!.cogloadEndpoint(root, askedConn!!).request(command, body), null)
            } catch (e: Exception) {
                done(null, e.message ?: "The coordinator plugin did not answer.")
            }
        }
    }

    /** Post quiet state. A forced hold keeps the start time the plugin stored. A typing pulse is only a keystroke. */
    fun syncTypingHold(now: Long = System.currentTimeMillis()) {
        val h = client() ?: return
        val conn = h.connectionIdentity ?: return
        if (h.backend == Backend.CORE) return
        val cached = infoCache
        val knownInfo = if (cached != null && cached.first === conn) cached.second else null
        if (cached != null && cached.first === conn && (knownInfo == null || !knownInfo.enabled || knownInfo.root == null)) return
        val post = quietPost(CogloadPrefs.quiet(app), TypingHold.held(now))
        val hold = post.forced || post.typing
        val refresh = hold && now - holdAt >= 12_000
        if (holdSent == hold && !refresh) return
        holdAt = now
        cogload(CogloadCommand.Quiet, JSONObject().put("typing", post.typing).put("forced", post.forced)) { reply, _ ->
            if (reply?.opt("ok") == true) holdSent = reply.opt("hold") == true
        }
    }
}

/** Counts from the board the app already has. No model call. */
internal fun summarizeBoard(cards: List<BoardCard>): String {
    if (cards.isEmpty()) return "No board is loaded. Open Board, then open Coordinator again."
    fun n(status: String) = cards.count { it.status == status }
    val waiting = cards.filter { it.status == "waiting" }
    val ready = waiting.count { card ->
        if (card.waitingOn.isEmpty() || card.waitingOn.any { it == "job" }) false
        else card.waitingOn.all { id -> cards.firstOrNull { it.id == id }?.status == "done" }
    }
    val needs = cards.filter { it.status == "waiting-on-user" }
    val head = "Needs you: ${n("waiting-on-user")}. Doing: ${n("doing")}. Blocked: ${n("blocked")}. " +
        "Waiting: ${waiting.size} ($ready ready). Review: ${n("review")}. Done: ${n("done")}."
    if (needs.isEmpty()) return head
    val names = needs.take(5).joinToString(", ") { it.title.ifBlank { it.id } }
    return head + "\nNeeds you: $names."
}
