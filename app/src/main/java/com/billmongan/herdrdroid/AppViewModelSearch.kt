package com.billmongan.herdrdroid

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.ChatSearch
import com.billmongan.herdrdroid.herdr.FoundChats
import com.billmongan.herdrdroid.herdr.FoundMessage
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PastSession
import com.billmongan.herdrdroid.herdr.PastSearched
import com.billmongan.herdrdroid.herdr.findChats
import com.billmongan.herdrdroid.herdr.redactSecrets
import com.billmongan.herdrdroid.store.KeyWorker
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.sessionName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 2.3.1, "Search chats": one result, with the server and agent it is from. */
internal data class SearchRow(val serverId: String, val server: String, val paneId: String, val agent: String, val hit: FoundMessage,
    val fromPhone: Boolean, val past: Boolean = false)

/**
 * One server's part of a search. [problem]: why the server itself was not searched; the rows are then from this phone's
 * copy of its chats ([fromPhone]). [older] and [unread] name agents. [pastRunning]: the second, earlier-sessions pass is
 * on its way; [past]: what it found or where it stopped.
 */
internal data class SearchedServer(
    val label: String,
    val done: Boolean = false,
    val problem: String? = null,
    val fromPhone: Boolean = false,
    val rows: List<SearchRow> = emptyList(),
    val older: List<String> = emptyList(),
    val unread: List<String> = emptyList(),
    val capped: Boolean = false,
    val pastRunning: Boolean = false,
    val past: PastSearched? = null,
)

/**
 * The message a result was tapped for, until the chat has shown it. It goes when the chat is left, when something else
 * is opened, and after [TARGET_LIFE_MS], so a chat opened later opens as usual. [session] is set for an earlier session,
 * opened read-only in Screen.History.
 */
internal data class ChatTarget(val serverId: String, val paneId: String, val key: String, val query: String,
    val madeAt: Long = SystemClock.elapsedRealtime(), val session: PastSession? = null)

internal const val TARGET_LIFE_MS = 120_000L

/** The search's words, kept sealed so they outlive the app's process, and what it found, which does not. */
internal class ChatSearchState(app: Application) {
    private val prefs = app.getSharedPreferences("chat-search", Context.MODE_PRIVATE)
    private var typed by mutableStateOf("")
    private var edited = false
    init {
        KeyWorker.fetch({ prefs.getString("q", null)?.let { String(DraftSeal.open(Base64.decode(it, Base64.NO_WRAP))) } }) { kept ->
            if (!edited) kept.getOrNull()?.let { typed = it }
        }
    }
    var query: String
        get() = typed
        set(v) {
            typed = v
            edited = true
            KeyWorker.save {
                runCatching {
                    prefs.edit().apply { if (v.isBlank()) remove("q") else putString("q", Base64.encodeToString(DraftSeal.seal(v.toByteArray()), Base64.NO_WRAP)) }.apply()
                }.onFailure { DiagLog.log("search", "the words could not be saved: ${it.javaClass.simpleName}") }
            }
        }
    var asked by mutableStateOf<String?>(null)
    var found by mutableStateOf<Map<String, SearchedServer>>(emptyMap())
    var target by mutableStateOf<ChatTarget?>(null)
    var openPane: Pair<String, String>? = null
    var local by mutableStateOf<List<SearchRow>>(emptyList())
    var job: Job? = null

    var searchedAt = 0L

    fun beginVisit(pane: Pair<String, String>?, now: Long = SystemClock.elapsedRealtime()): Boolean {
        job?.cancel()
        openPane = pane
        if (asked == query.trim() && now - searchedAt in 0L until 600_000L) return true
        asked = null
        local = emptyList()
        found = emptyMap()
        return false
    }
}

/** How long one server has to answer. */
internal const val SEARCH_WAIT_MS = 45_000L
/** How long the second, earlier-sessions pass has to answer. */
internal const val PAST_WAIT_MS = 20_000L

/** Searches every saved server at once; each one's results show as they arrive. */
internal fun AppViewModel.searchAllChats(refresh: Boolean = false) {
    val q = chatSearch.query.trim()
    if (q.length < ChatSearch.MIN || locked) return
    chatSearch.job?.cancel()
    chatSearch.asked = q
    val list = servers
    if (!refresh) chatSearch.searchedAt = SystemClock.elapsedRealtime()
    val previous = if (refresh) chatSearch.found else emptyMap()
    chatSearch.found = list.associate { s ->
        s.id to SearchedServer(s.label, rows = previous[s.id]?.rows.orEmpty())
    }
    if (!refresh) chatSearch.local = emptyList()
    val server = current
    val pane = chatSearch.openPane?.takeIf { it.first == server?.id && it.second == transcriptPaneId }?.let { pane(it.second) }
    if (pane == null || chatSearch.local.firstOrNull()?.paneId != pane.id ||
        chatSearch.local.firstOrNull()?.serverId != server?.id) chatSearch.local = emptyList()
    chatSearch.job = viewModelScope.launch {
        if (server != null && pane != null) {
            val chat = openChatNow(pane.id)
            launch {
                val hits = withContext(Dispatchers.Default) { ChatSearch.inKept(q, pane.id, chat).first }
                chatSearch.local = hits.map { SearchRow(server.id, server.label, pane.id, sessionName(pane), it, false) }
            }
        }
        for (s in list) launch { searchServer(s, q) }
    }
}

private suspend fun AppViewModel.searchServer(s: Server, q: String) {
    val open = s.id == current?.id
    val client = clientFor(s.id)
    var problem = when {
        client == null || open && link != Link.CONNECTED ->
            if (!open && !canSignInSilently(s)) "not connected; open it once to sign in" else "not connected"
        !open && fleetStates[s.id]?.error != null -> "can't be reached: " + redactSecrets(fleetStates[s.id]?.error.orEmpty())
        else -> null
    }
    if (problem == null && client != null) {
        try {
            var listed: List<Pane> = emptyList()
            println("HD238 first s=${s.id} open=$open client=${client != null}")
            val today = withTimeoutOrNull(SEARCH_WAIT_MS) {
                listed = (if (open) panes else fleetStates[s.id]?.panes?.takeIf { it.isNotEmpty() } ?: client.panes())
                    .filter { it.agent != null && !it.isProbe }
                if (listed.isEmpty()) FoundChats(emptyList()) else client.findChats(q, listed, transcriptScript)
            }
            println("HD238 today s=${s.id} today=${today != null} listed=${listed.size} hits=${today?.hits?.size}")
            if (today != null) {
                // Today's results show at once; only then does the phone ask for earlier sessions by itself.
                chatSearch.found = chatSearch.found + (s.id to foundFrom(s, listed, today, pastRunning = true))
                val past = withTimeoutOrNull(PAST_WAIT_MS) {
                    if (listed.isEmpty()) FoundChats(emptyList()) else client.findChats(q, listed, transcriptScript, past = true)
                }
                println("HD238 past s=${s.id} past=${past != null} hits=${past?.hits?.size} meta=${past?.past}")
                val first = foundFrom(s, listed, today)
                // An old server script ignores "past" and answers without the new fields: keep today's results only.
                val more = past?.takeIf { it.past != null }?.let { foundFrom(s, listed, it, fromPast = true) }
                chatSearch.found = chatSearch.found + (s.id to if (more == null) first else first.copy(
                    rows = first.rows + more.rows,
                    older = first.older + more.older,
                    unread = first.unread + more.unread,
                    past = more.past))
                println("HD238 final s=${s.id} rows=${chatSearch.found[s.id]?.rows?.size} done=${chatSearch.found[s.id]?.done} past=${chatSearch.found[s.id]?.past}")
                return
            }
            problem = "didn't answer in ${SEARCH_WAIT_MS / 1000} seconds"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            println("HD238 error s=${s.id} ${e.javaClass.simpleName}: ${e.message}")
            problem = redactSecrets(e.message ?: e.javaClass.simpleName)
        }
    }
    println("HD238 kept s=${s.id} problem=$problem")
    chatSearch.found = chatSearch.found + (s.id to searchKept(s, q, problem ?: "not connected"))
}

private fun AppViewModel.foundFrom(s: Server, listed: List<Pane>, r: FoundChats, fromPast: Boolean = false,
                                   pastRunning: Boolean = false): SearchedServer {
    val names = listed.associate { it.id to sessionName(it) }
    return SearchedServer(s.label, done = !pastRunning,
        rows = r.hits.mapNotNull { h -> names[h.paneId]?.let { SearchRow(s.id, s.label, h.paneId, it, h, false, fromPast) } },
        older = r.older.mapNotNull(names::get),
        unread = r.unread.map { (id, why) -> "${names[id] ?: id}: $why" },
        capped = r.capped,
        pastRunning = pastRunning,
        past = r.past)
}

/** The phone's copy of each chat on [s], for a server that could not be searched. */
private suspend fun AppViewModel.searchKept(s: Server, q: String, problem: String): SearchedServer {
    val known: List<Pane>? = (if (s.id == current?.id) panes else fleetStates[s.id]?.panes)?.takeIf { it.isNotEmpty() } ?: serverPanes[s.id]
    return withContext(Dispatchers.IO) {
        val store = chatStore
        val listed = (known ?: keptPaneList(s.id)).orEmpty().filter { it.agent != null && !it.isProbe }
        val rows = ArrayList<SearchRow>()
        val older = ArrayList<String>()
        val unread = ArrayList<String>()
        for (p in listed) {
            val name = sessionName(p)
            val chat = store?.load(s.id, p.id)?.takeIf { it.agent == null || it.agent == p.agent?.lowercase() }
            if (chat == null) { unread += "$name: no copy of its chat on this phone"; continue }
            val (hits, more) = ChatSearch.inKept(q, p.id, chat)
            rows += hits.map { SearchRow(s.id, s.label, p.id, name, it, true) }
            if (more || chat.more) older += name
        }
        rows.sortByDescending { it.hit.at ?: 0L }
        SearchedServer(s.label, done = true, problem = problem, fromPhone = listed.size > unread.size, rows = rows.take(ChatSearch.MOST),
            older = older, unread = unread, capped = rows.size > ChatSearch.MOST)
    }
}

/** Opens a result's chat, on its server; the chat then goes to the message ([ChatTarget]). */
internal fun AppViewModel.openFound(row: SearchRow) {
    val q = chatSearch.asked ?: return
    val session = row.hit.session
    if (session != null) {
        val target = ChatTarget(row.serverId, row.paneId, row.hit.key, q, session = session)
        if (row.serverId == current?.id && herdr != null) {
            if (pane(row.paneId) == null) { flashNote("That agent is gone."); return }
            chatSearch.target = target
            screen = Screen.History(row.paneId, session)
        } else {
            val reachable = servers.firstOrNull { it.id == row.serverId }?.let(::canSignInSilently) == true
            switchTo(row.serverId, row.paneId)
            if (reachable) chatSearch.target = target
        }
        return
    }
    // Set after the opening is asked for: every other opening or connection drops it.
    val target = ChatTarget(row.serverId, row.paneId, row.hit.key, q)
    if (row.serverId == current?.id && row.paneId == transcriptPaneId && row in chatSearch.local && pane(row.paneId) != null) {
        screen = Screen.Agent(row.paneId)
        chatSearch.target = target
    } else if (row.serverId == current?.id && herdr != null) {
        if (pane(row.paneId) == null) { flashNote("That agent is gone."); return }
        openPane(row.paneId, "search")
        chatSearch.target = target
    } else {
        val reachable = servers.firstOrNull { it.id == row.serverId }?.let(::canSignInSilently) == true
        switchTo(row.serverId, row.paneId)
        if (reachable) chatSearch.target = target
    }
}

/** Something is being opened: a search result's message is kept only for the opening that result itself asked for. */
internal fun AppViewModel.dropFoundFor(paneId: String?) {
    val t = chatSearch.target ?: return
    if (paneId != t.paneId || current?.id != t.serverId) chatSearch.target = null
}
