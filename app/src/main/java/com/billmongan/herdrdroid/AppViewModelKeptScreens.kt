package com.billmongan.herdrdroid

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneScreen
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.sanitizeLivePaneText
import com.billmongan.herdrdroid.notify.WatchService
import com.billmongan.herdrdroid.transcript.CachedChat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/*
 * 2.2.33: every pane's last screen is kept on the phone, sealed as the chats are, so that opening the app or another
 * server shows the last agent at once, marked with its age, while the connection is made. For looking at only: nothing here is a
 * target for a key or an answer, and no agent is said to wait on the word of a kept copy.
 */

/** One pane as it was last seen, for the time it takes to connect. */
internal data class Glance(val server: String, val label: String, val pane: Pane, val rows: String, val chat: CachedChat?,
    val question: Prompt?, val seenAt: Long)

/** The panes and screens of one server as they are saved. */
internal data class KeptPanes(val savedAt: Long, val panes: List<Pane>, val screens: List<PaneScreen>)

internal class KeptScreens {
    var glance by mutableStateOf<Glance?>(null)
    var savedAt = 0L
    /** What the last save held, so nothing is written when nothing changed. */
    var savedMark: Any? = null
    /** The load that may still show or hold something: a newer one, the app's lock and "Clear cache" end the one before. */
    var load = 0
        private set

    fun nextLoad(): Int { glance = null; return ++load }
    fun clear() { nextLoad(); savedMark = null }

    companion object {
        private const val VERSION = 1
        const val SAVE_EVERY_MS = 60_000L
        /** Characters of screens kept for one server. */
        const val MAX_CHARS = 2_000_000

        /** [screens] carry the phone's running clock ([elapsed] now); a file needs the date ([wall] now). */
        fun encode(panes: List<Pane>, screens: List<PaneScreen>, wall: Long, elapsed: Long): String {
            var room = MAX_CHARS
            val kept = screens.filter { room -= it.chars; room >= 0 }
            return JSONObject().put("v", VERSION).put("at", wall)
                .put("panes", JSONArray(panes.filter { it.agent != null }.map { p ->
                    JSONObject().put("id", p.id).put("tab", p.tabId).put("ws", p.workspaceId).put("agent", p.agent).put("title", p.title)
                        .put("cwd", p.cwd).put("label", p.tabLabel).putOpt("terminal", p.terminalId).putOpt("session", p.sessionId)
                }))
                .put("screens", JSONArray(kept.map { s ->
                    JSONObject().put("p", s.pane).put("t", s.terminal).put("a", s.session).put("g", s.agent).put("s", s.status)
                        .put("d", s.digest).put("r", JSONArray(s.wire)).putOpt("v", s.viewport?.let { JSONArray(it) }).put("at", wall - (elapsed - s.at))
                })).toString()
        }

        /** Null for anything that is not such a file. A date in the future (the phone's clock was set back) counts as now; no kept screen passes for a live one ([PaneScreen.kept]). */
        fun decode(json: String, wall: Long, elapsed: Long): KeptPanes? = runCatching {
            fun JSONArray.strings() = List(length()) { getString(it) }
            fun JSONArray.objects() = List(length()) { getJSONObject(it) }
            fun JSONObject.text(k: String) = optString(k).ifEmpty { null }
            val o = JSONObject(json)
            if (o.getInt("v") != VERSION) return null
            KeptPanes(o.getLong("at").coerceAtMost(wall),
                o.getJSONArray("panes").objects().map { p ->
                    Pane(p.getString("id"), p.getString("tab"), p.getString("ws"), p.text("agent"), Status.UNKNOWN, p.getString("title"),
                        p.getString("cwd"), tabLabel = p.getString("label"), terminalId = p.text("terminal"), sessionId = p.text("session"))
                },
                o.getJSONArray("screens").objects().map { s ->
                    val rows = s.getJSONArray("r").strings()
                    PaneScreen(s.getString("p"), s.getString("t"), s.getString("a"), s.getString("s"), s.getString("d"), rows, rows,
                        s.optJSONArray("v")?.strings(), elapsed - (wall - s.getLong("at")).coerceAtLeast(0), s.getString("g"), kept = true)
                })
        }.getOrNull()
    }
}

/** Saves the open server's screens, at most once a minute ([now]: at once) and only when one changed. Off the main thread, sealed. */
internal fun AppViewModel.keepScreens(now: Boolean = false) {
    val sid = current?.id ?: return
    val k = paneReader.kept
    val elapsed = SystemClock.elapsedRealtime()
    if (locked || !now && elapsed - k.savedAt < KeptScreens.SAVE_EVERY_MS) return
    val screens = paneReader.screens.toKeep(sid)
    val mark = sid to screens.map { it.pane to it.digest }
    if (screens.isEmpty() || mark == k.savedMark) return
    k.savedAt = elapsed
    k.savedMark = mark
    val panes = rawWorkPanes
    val wall = System.currentTimeMillis()
    viewModelScope.launch(chatSaveDispatcher) {
        if (sid !in deletedServers) chatStore?.saveScreens(sid, KeptScreens.encode(panes, screens, wall, elapsed))
    }
}

/**
 * [serverId] is being opened: what the phone kept of it is read off the main thread, and the pane that will open
 * ([paneId]; none is guessed when the app has yet to choose) is shown from it until the server answers. The other panes' chats and screens are taken
 * into memory on the way, so each shows at once when it is opened. Never while the app is locked, and nothing is read when
 * the open server is joined again with its screens still in memory.
 */
internal fun AppViewModel.showKept(serverId: String, label: String, paneId: String?) {
    val k = paneReader.kept
    val load = k.nextLoad()
    val held = paneReader.screens.known(serverId).isNotEmpty()
    if (locked || serverId in deletedServers || held && current?.id == serverId) return
    // Show in-memory kept state synchronously (0 ms, 0 RTT) even if disk storage is unavailable.
    val memPanes = (serverPanes[serverId] ?: fleetStates[serverId]?.panes).orEmpty().filter { it.agent != null }
    val memPane = memPanes.firstOrNull { it.id == paneId }
    if (memPane != null && current == null) {
        val memScreen = paneReader.screens.get(serverId, memPane)
        val memChat = transcriptCache["$serverId|${memPane.id}"]
            ?.takeUnless { it.agent != null && memPane.agent != null && it.agent != memPane.agent.lowercase() }
            ?.takeUnless { otherChat(it, memPane, null, null) }
            ?.takeIf { it.items.isNotEmpty() }
        if (memScreen != null || memChat != null) {
            val seen = memScreen?.let { System.currentTimeMillis() - (SystemClock.elapsedRealtime() - it.at) } ?: 0L
            k.glance = Glance(serverId, label, memPane, memScreen?.rows?.joinToString("\n").orEmpty(), memChat, null, seen)
        }
    }
    viewModelScope.launch {
        val store = chatStore
        val elapsed = SystemClock.elapsedRealtime()
        val file = if (held || store == null) null else withContext(Dispatchers.IO) { store.loadScreens(serverId)?.let { KeptScreens.decode(it, System.currentTimeMillis(), elapsed) } }
        fun gone() = load != k.load || locked || serverId in deletedServers
        if (gone()) return@launch
        file?.screens?.forEach { paneReader.screens.putBack(serverId, it) }
        val panes = (serverPanes[serverId] ?: fleetStates[serverId]?.panes).orEmpty().filter { it.agent != null }.ifEmpty { file?.panes.orEmpty() }
        val pane = panes.firstOrNull { it.id == paneId }
        for (p in listOfNotNull(pane) + (panes - setOfNotNull(pane)).take(MAX_CHATS)) {
            val key = "$serverId|${p.id}"
            val chat = transcriptCache[key] ?: store?.let { s ->
                withContext(Dispatchers.IO) { s.load(serverId, p.id) }?.takeUnless {
                    gone() || it.agent != null && p.agent != null && it.agent != p.agent.lowercase()
                }?.also { transcriptCache.putIfAbsent(key, it) }
            }
            if (gone()) return@launch
            if (p == pane && current == null) glanceOf(serverId, label, p, chat, file?.savedAt).let { if (!gone()) k.glance = it }
        }
    }
}

private suspend fun AppViewModel.glanceOf(serverId: String, label: String, p: Pane, chat: CachedChat?, savedAt: Long?): Glance? {
    val screen = paneReader.screens.get(serverId, p)
    val visible = screen?.viewport?.joinToString("\n").orEmpty()
    // What the pane asked then, said as such: whether it still does is not known yet.
    val question = if (screen?.listedStatus != Status.NEEDS_YOU) null else withContext(Dispatchers.Default) {
        runCatching { detectPrompt(sanitizeLivePaneText(visible), true, p.agent, null) }.getOrNull()?.takeIf { it.choices.isNotEmpty() }
    }
    val same = chat?.takeUnless { otherChat(it, p, null, null) }?.takeIf { it.items.isNotEmpty() }
    if (screen == null && same == null) return null
    val seen = screen?.let { System.currentTimeMillis() - (SystemClock.elapsedRealtime() - it.at) } ?: savedAt ?: 0L
    return Glance(serverId, label, p, screen?.rows?.joinToString("\n").orEmpty(), same, question, seen)
}

/** The kept pane to draw while its server is being opened; null once the server is open, or when nothing is kept. */
internal val AppViewModel.glance: Glance?
    get() = paneReader.kept.glance?.takeIf { !locked && current == null && (starting || connecting) && screen != Screen.Home }

private const val MAX_CHATS = 40

/** Behind, with its link kept and the app not locked: the panes' screens may be kept current over it. */
internal val AppViewModel.warmsBehind: Boolean
    get() = !foreground && !locked && keepsCurrent && WatchService.running && link == Link.CONNECTED

/**
 * The app went behind, or the phone's screen off, with its link kept: the stream goes on at a slow pace
 * ([PACE_BEHIND]), so every pane is current when the app is opened again. No wake lock: in Android's deep sleep it stands
 * still, and herdr's word that a status turned goes through as soon as the phone is awake. It ends when the app's own lock engages.
 */
internal fun AppViewModel.warmBehind() {
    if (!keepsCurrent) return
    paneReader.behindJob?.cancel()
    paneReader.behindJob = viewModelScope.launch {
        while (!foreground) {
            if (!refreshAppLock()) { delay(1_000); continue }
            if (locked) return@launch
            if (warmsBehind) {
                ensurePaneReader(herdr?.connectionIdentity)
                keepScreens()
            }
            delay(KeepConnected.LOOK_MS)
        }
    }
}

/** 2.3.1: the panes of the copy kept for [serverId], for "Search chats". No screen and no row of one leaves here. */
internal fun AppViewModel.keptPaneList(serverId: String): List<Pane>? =
    chatStore?.loadScreens(serverId)?.let { KeptScreens.decode(it, System.currentTimeMillis(), SystemClock.elapsedRealtime())?.panes }

/** How much the phone keeps for showing panes at once, in bytes. */
internal suspend fun AppViewModel.keptBytes(): Long = withContext(Dispatchers.IO) { chatStore?.cacheBytes() ?: 0L }

/** "Clear cache" in Settings: the kept chats and screens of every server go, from memory and from the phone. Question histories stay. */
internal suspend fun AppViewModel.clearKept() {
    paneReader.screens.clear()
    paneReader.kept.clear()
    // The running stream believes the phone still holds them.
    paneReader.stop()
    cardCache.clear()
    waiting.preview.clear()
    transcriptCache.clear()
    keptReads.clear()
    switchCache.clearAll()
    com.billmongan.herdrdroid.herdr.PromptMemo.clear()
    withContext(chatSaveDispatcher) { chatStore?.clearCache() }
}
