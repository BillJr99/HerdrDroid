package com.billmongan.herdrdroid

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.CachedChat
import com.billmongan.herdrdroid.transcript.ChatStore
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.LiveSession
import com.billmongan.herdrdroid.transcript.QuestionItem
import com.billmongan.herdrdroid.transcript.TranscriptRead
import com.billmongan.herdrdroid.transcript.thisSession
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

// 2.2.32: the chat draws first. What that needs beyond the view model's own private state.

/** The open chat's items that a card or a button may be made from: none of a kept, unconfirmed copy, nor an earlier session's. */
internal val AppViewModel.liveItems: List<Item> get() = if (transcriptSaved) emptyList() else transcriptItems.thisSession()

/** The user picked the Terminal view for this pane, kept across restarts. */
internal fun AppViewModel.terminalPicked(paneId: String): Boolean = current?.id?.let { "$it|$paneId" in prefs.terminalPanes } == true

internal fun AppViewModel.pickTerminal(paneId: String, terminal: Boolean) {
    val key = "${current?.id ?: return}|$paneId"
    prefs.terminalPanes = if (terminal) prefs.terminalPanes + key else prefs.terminalPanes - key
}

/** Drops the server's picks for panes not in [keep]: closed ones, or all of them with the server. */
internal fun AppViewModel.forgetTerminalPicks(serverId: String, keep: Set<String> = emptySet()) {
    val gone = prefs.terminalPanes.filter { it.startsWith("$serverId|") && it.removePrefix("$serverId|") !in keep }
    if (gone.isNotEmpty()) prefs.terminalPanes -= gone.toSet()
    prefs.paneSessions = SessionChain.keep(prefs.paneSessions, serverId, keep)
}

/** Notes the session herdr names for each of the server's panes, so a chat can go on above a restart. */
internal fun AppViewModel.noteSessions(serverId: String, panes: List<Pane>) {
    val was = prefs.paneSessions
    val now = SessionChain.note(was, serverId, panes)
    if (now != was) prefs.paneSessions = now
}

/** [p] with the sessions it was seen in, the one it is in now last, for reading its chat. */
internal fun AppViewModel.withChain(p: Pane): Pane = p.copy(chain = current?.id?.let {
    SessionChain.of(SessionChain.note(prefs.paneSessions, it, listOf(p)), it, p)
}.orEmpty())

/**
 * The sessions herdr named for each pane, oldest first (2.2.32): {"server|pane": {"t": terminal, "a": agent,
 * "s": [ids]}}. A planned restart starts a new log, and only the pane says which session came before it: several
 * panes can work in one folder. Another terminal or agent in the pane starts over.
 */
internal object SessionChain {
    private const val MAX = 8
    private val AGENTS = setOf("claude", "codex", "pi", "omp")
    private fun parse(s: String) = runCatching { JSONObject(s) }.getOrDefault(JSONObject())

    private fun ids(o: JSONObject?, p: Pane): List<String> = o?.takeIf { it.optString("t") == p.terminalId && it.optString("a") == p.agent?.lowercase() }
        ?.optJSONArray("s")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()

    fun note(stored: String, serverId: String, panes: List<Pane>): String {
        val all = parse(stored)
        var changed = false
        for (p in panes) {
            val agent = p.agent?.lowercase()?.takeIf { it in AGENTS } ?: continue
            val sid = p.namedSession ?: continue
            val terminal = p.terminalId ?: continue
            val had = ids(all.optJSONObject("$serverId|${p.id}"), p)
            if (had.lastOrNull() == sid) continue
            all.put("$serverId|${p.id}", JSONObject().put("t", terminal).put("a", agent).put("s", JSONArray((had - sid + sid).takeLast(MAX))))
            changed = true
        }
        return if (changed) all.toString() else stored
    }

    fun of(stored: String, serverId: String?, p: Pane): List<String> =
        if (p.agent?.lowercase() in AGENTS) ids(parse(stored).optJSONObject("$serverId|${p.id}"), p) else emptyList()

    /** Without the server's panes that are not in [panes]. */
    fun keep(stored: String, serverId: String, panes: Set<String>): String {
        val all = parse(stored)
        val gone = all.keys().asSequence().filter { it.startsWith("$serverId|") && it.removePrefix("$serverId|") !in panes }.toList()
        gone.forEach(all::remove)
        return if (gone.isEmpty()) stored else all.toString()
    }
}

/** The session [r]'s items came from: the terminal's own while herdr is behind it, else the one asked for, or found. */
internal fun readSession(r: TranscriptRead, asked: String?): String? = r.live?.takeIf { it.herdrStale }?.sid ?: asked ?: r.live?.sid

/**
 * herdr names a session for [p] and the kept chat stamped [kept] is not known to be its: another one, or
 * unnamed (kept before 2.2.32). While herdr is behind the terminal ([live]), the terminal's own also counts,
 * but only while herdr names the session, in the
 * terminal, that the report was made about.
 */
internal fun otherSession(kept: String?, p: Pane, live: LiveSession?): Boolean =
    p.sessionId != null && kept != p.sessionId && (kept == null || live?.takeIf { it.herdrStale && it.herdrSid == p.sessionId && it.terminal == p.terminalId }?.sid != kept)

/** A digest of the computer a server entry reaches, so an edited entry does not show the old one's chats. */
internal fun hostDigest(s: Server): String = java.security.MessageDigest.getInstance("SHA-256")
    .digest("${s.host}\n${s.port}\n${s.user}\n${s.wsUrl.orEmpty()}".toByteArray()).take(8).joinToString("") { "%02x".format(it) }

/**
 * The kept chat [c] is not [p]'s: another session's, another computer's, or, with no session to name it, not
 * known to be from the terminal now in the pane.
 */
internal fun otherChat(c: CachedChat, p: Pane, server: Server?, live: LiveSession?): Boolean =
    otherSession(c.session, p, live) || c.host != null && server != null && c.host != hostDigest(server) ||
        p.sessionId == null && p.terminalId != null && c.terminal != p.terminalId

/** Where the shown chat's items were read from. */
internal data class ItemsFrom(val session: String? = null, val terminal: String? = null, val host: String? = null)

internal val CachedChat.from get() = ItemsFrom(session, terminal, host)

internal fun itemsFrom(r: TranscriptRead, asked: String?, terminal: String?, server: Server?) =
    ItemsFrom(readSession(r, asked), terminal, server?.let(::hostDigest))

/** This chat, stamped with where [r] was read, unless the read changed none of its items. */
internal fun CachedChat.readFrom(r: TranscriptRead, asked: String?, p: Pane, server: Server?): CachedChat =
    if (!r.reset && r.items.isEmpty()) this
    else itemsFrom(r, asked, p.terminalId, server).let { copy(session = it.session, terminal = it.terminal, host = it.host) }

/**
 * The occupant of the pane on screen as last known, so another one taking it over drops the shown chat. A
 * pane list that is missing a field keeps the value known before.
 */
internal class ShownSeat {
    private var key: String? = null
    private var terminal: String? = null
    private var agent: String? = null
    private var session: String? = null

    /**
     * [pane], if the fresh list shows another terminal or agent in it, or herdr names a different session
     * that the shown chat (read from [items]) is not. Naming the first session, catching up with the one
     * the chat was read from, or being behind a terminal whose own report ([live]) confirms it, is no
     * replacement.
     */
    fun replaced(server: String, pane: String?, before: Map<String, Pane>, fresh: List<Pane>, items: String?,
        live: Map<String, LiveSession>): String? {
        if (key != "$server|$pane") { key = "$server|$pane"; terminal = null; agent = null; session = null }
        before[pane]?.let(::note)
        val p = fresh.firstOrNull { it.id == pane } ?: return null
        fun other(was: String?, now: String?) = was != null && now != null && was != now
        val replaced = other(terminal, p.terminalId) || other(agent, p.agent?.lowercase()) ||
            p.sessionId != session && (session != null || items != null) &&
            otherSession(items, p.copy(terminalId = p.terminalId ?: terminal), live["$server|$pane"])
        if (replaced) { terminal = null; agent = null; session = null }
        note(p)
        return pane.takeIf { replaced }
    }

    private fun note(p: Pane) {
        terminal = p.terminalId ?: terminal
        agent = p.agent?.lowercase() ?: agent
        session = p.sessionId ?: session
    }
}

/** The chats kept in the app's private storage, sealed with a Keystore key; null if that can't be set up. */
internal fun sealedChatStore(app: Application): ChatStore? = runCatching {
    ChatStore(java.io.File(app.noBackupFilesDir, "chats"),
        { b, ad -> com.billmongan.herdrdroid.store.ChatVault.seal(b, ad) }, { b, ad -> com.billmongan.herdrdroid.store.ChatVault.open(b, ad) },
        { com.billmongan.herdrdroid.store.ChatVault.isBound(it) })
}.getOrNull()

/**
 * What the main thread reads of the kept files. The phone's key store can take long over one file, or never answer (seen on
 * Android 11), and a save that waits for it holds the store. Then the whole app stood still at the next chat that was opened
 * (2.3.5). The main thread waits [MOST_MS] for the first such read, and for no other until that one has come. What comes late
 * is held here until it is asked for again: a read that nobody took gives the store no right to write over the file.
 */
internal class KeptReads {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val lane = Dispatchers.IO.limitedParallelism(1).asExecutor()
    // Both: main thread only.
    /** Reads that took too long, and whether they are still wanted. */
    private val overdue = HashMap<String, Boolean>()
    private val came = HashMap<String, Any>()

    fun isLate(key: String) = key in overdue

    /**
     * What [read] gives, or null: there is nothing, or it takes too long. In the second case [late] is called on the main
     * thread once it came, and the next call returns it, after [adopt]. [read] is given a function to call with what it
     * has: true means that this call returns it.
     */
    fun <T : Any> read(key: String, late: () -> Unit = {}, adopt: () -> Unit = {}, read: (taken: () -> Boolean) -> T?): T? {
        if (Looper.myLooper() !== Looper.getMainLooper()) return read { true }
        @Suppress("UNCHECKED_CAST")
        (came.remove(key) as T?)?.let { adopt(); return it }
        if (key in overdue) return null
        val waits = overdue.isEmpty()
        // Whoever is first decides: the read has it in time, or the main thread went on without.
        val settled = AtomicBoolean(!waits)
        val task = FutureTask { read { settled.compareAndSet(false, true) } }
        lane.execute(task)
        if (waits) try { return task.get(MOST_MS, TimeUnit.MILLISECONDS) } catch (e: ExecutionException) { return null } catch (e: TimeoutException) {
            if (!settled.compareAndSet(false, true)) return runCatching { task.get() }.getOrNull()
            DiagLog.log("chat", "a kept file is not read after $MOST_MS ms; the app goes on without it")
        }
        overdue[key] = true
        lane.execute {
            val got = runCatching { task.get() }.getOrNull()
            Handler(Looper.getMainLooper()).post { if (overdue.remove(key) == true && got != null) { came[key] = got; late() } }
        }
        return null
    }

    /** What is kept for [key] is being removed: a read of it that is still to come is not wanted. */
    fun drop(key: String) { came.remove(key); if (key in overdue) overdue[key] = false }
    fun clear() { came.clear(); overdue.keys.toList().forEach { overdue[it] = false } }

    private companion object {
        const val MOST_MS = 1_000L
    }
}

/** The chat kept on the phone for [paneId]; null when there is none or it can't be read now. */
internal fun AppViewModel.keptChat(serverId: String, paneId: String): CachedChat? =
    keptReads.read("chat|$serverId|$paneId", adopt = { viewModelScope.launch(chatSaveDispatcher) { chatStore?.adopted(serverId, paneId) } }) { taken ->
        chatStore?.load(serverId, paneId, taken)
    }

/** The chat kept for [paneId] is being read, and takes long. */
internal fun AppViewModel.keptLate(serverId: String, paneId: String) = keptReads.isLate("chat|$serverId|$paneId")

/**
 * The pane's question history as it is on the phone: loaded (and kept in memory) when it opens,
 * an empty one when there is none yet, and null when a history exists but can't be opened now
 * (locked, a Keystore or disk error, or it takes too long). Null is never cached, so an empty list is
 * never saved over a real history (1.3.2, from a code review: a stale lock check let that happen).
 */
internal fun AppViewModel.loadedQuestions(serverId: String, paneId: String): List<QuestionItem>? {
    val k = "$serverId|$paneId"
    questionLogs[k]?.let { return it }
    val store = chatStore ?: return null
    return keptReads.read(k, late = { if (serverId !in deletedServers) loadedQuestions(serverId, paneId) }) {
        store.loadQuestions(serverId, paneId) ?: emptyList<QuestionItem>().takeUnless { store.hasQuestions(serverId, paneId) }
    }?.also { questionLogs[k] = it }
}
