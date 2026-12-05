package com.billmongan.herdrdroid.cogload

import android.app.Application
import android.content.Context
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardServer
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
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

/** Enabled plugin root from `herdr plugin list --json`, or null. */
internal fun parseCogloadRoot(response: JSONObject): String? =
    response.optJSONObject("result")?.optJSONArray("plugins")?.let { plugins ->
        (0 until plugins.length()).mapNotNull { plugins.optJSONObject(it) }
            .singleOrNull { it.opt("plugin_id") == COGLOAD_PLUGIN_ID && it.opt("enabled") == true }
            ?.opt("plugin_root") as? String
    }?.takeIf { path ->
        path.startsWith("/") && path.length > 1 && path.length < 4096 && path.none(Char::isISOControl)
    }

internal object CogloadPrefs {
    private const val FILE = "cogload"
    private const val NAME = "coordinator"
    private const val QUIET = "quiet"

    fun valid(name: String) = PANE_NAME.matches(name) && !name.equals("copilot", ignoreCase = true)

    fun coordinator(context: Context): String {
        val saved = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(NAME, COORDINATOR_DEFAULT)
        return saved?.takeIf(::valid) ?: COORDINATOR_DEFAULT
    }

    fun setCoordinator(context: Context, name: String) {
        if (!valid(name)) return
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(NAME, name).apply()
    }

    fun quiet(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(QUIET, false)

    fun setQuiet(context: Context, on: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(QUIET, on).apply()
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

internal fun coordinatorTarget(panes: List<Pane>, name: String): Pane? {
    if (!CogloadPrefs.valid(name)) return null
    val open = panes.filter { !it.isProbe && it.tabLabel.isNotBlank() }
    return open.firstOrNull { it.tabLabel == name } ?: open.firstOrNull { it.tabLabel.equals(name, ignoreCase = true) }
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

internal data class CogloadCard(val id: String, val title: String, val status: String, val owner: String, val next: String, val why: String) {
    fun line(): String {
        val bits = mutableListOf(id)
        if (title.isNotBlank()) bits += title
        if (status.isNotBlank()) bits += status
        if (owner.isNotBlank()) bits += owner
        if (why.isNotBlank()) bits += why
        if (next.isNotBlank()) bits += next
        return bits.joinToString(" · ")
    }
}

internal data class DecisionRow(val ts: String, val quote: String, val rule: String, val section: String, val card: String) {
    fun line(): String {
        val bits = listOf(ts, section, quote).filter { it.isNotBlank() }
        return if (bits.isEmpty()) card else bits.joinToString(" · ")
    }
}

internal data class CogloadAction(val id: String, val tab: String, val kind: String, val label: String)

private fun JSONObject.rows(key: String): List<JSONObject> {
    val array = optJSONArray(key) ?: return emptyList()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
}

private fun JSONObject.text(key: String) = opt(key) as? String ?: ""

private fun JSONObject.pct(key: String): Double? {
    if (!has(key) || isNull(key)) return null
    val value = opt(key)
    val number = (value as? Number)?.toDouble() ?: return null
    if (number.isNaN() || number < 0 || number > 100) return null
    return number
}

internal fun parseHealth(reply: JSONObject): List<HealthPane> = reply.rows("panes").mapNotNull { row ->
    val tab = row.text("tab")
    if (!PANE_NAME.matches(tab)) return@mapNotNull null
    val skills = row.optJSONArray("skills")?.let { array ->
        (0 until array.length()).mapNotNull { array.opt(it) as? String }.filter { it.matches(Regex("[a-z][a-z0-9-]{0,23}")) }
    }.orEmpty()
    HealthPane(
        tab, row.text("model"), row.text("reasoning"), row.pct("context_pct"), row.pct("quota_pct"),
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
    CogloadCard(id, row.text("title"), row.text("status"), row.text("owner"), row.text("next"), row.text("why"))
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
 * Plugin calls for the open server. Kept out of AppViewModel so that file stays under its size budget.
 * The phone does not install the plugin.
 */
internal class CogloadSession(
    private val scope: CoroutineScope,
    private val client: () -> Herdr?,
    private val app: Application,
) {
    private var rootCache: Pair<Any?, String?>? = null
    private var holdSent: Boolean? = null
    private var holdAt = 0L

    fun forgetRoot() { rootCache = null }

    fun cogload(command: CogloadCommand, body: JSONObject = JSONObject(), done: (JSONObject?, String?) -> Unit) {
        scope.launch {
            val h = client()
            val conn = h?.connectionIdentity
            if (h == null || conn == null || h.backend == Backend.CORE) {
                done(null, "Connect to a herdr server first.")
                return@launch
            }
            try {
                val cached = rootCache
                val root = if (cached != null && cached.first === conn) cached.second
                    else h.cogloadRoot(conn).also { rootCache = conn to it }
                if (root == null) {
                    done(null, "The coordinator plugin is not enabled on this server.")
                    return@launch
                }
                done(h.cogloadEndpoint(root, conn).request(command, body), null)
            } catch (e: Exception) {
                done(null, e.message ?: "The coordinator plugin did not answer.")
            }
        }
    }

    /** Post the typing hold while it is on, and again every 12 seconds so the server timestamp stays fresh. */
    fun syncTypingHold(now: Long = System.currentTimeMillis()) {
        val h = client() ?: return
        val conn = h.connectionIdentity ?: return
        if (h.backend == Backend.CORE) return
        val cached = rootCache
        if (cached != null && cached.first === conn && cached.second == null) return
        val forced = CogloadPrefs.quiet(app)
        val hold = forced || TypingHold.held(now)
        val refresh = hold && now - holdAt >= 12_000
        if (holdSent == hold && !refresh) return
        holdAt = now
        cogload(CogloadCommand.Quiet, JSONObject().put("typing", hold).put("forced", forced)) { reply, _ ->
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
