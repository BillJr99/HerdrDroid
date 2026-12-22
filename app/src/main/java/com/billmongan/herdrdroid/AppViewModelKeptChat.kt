package com.billmongan.herdrdroid

import android.app.Application
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.CachedChat
import com.billmongan.herdrdroid.transcript.ChatStore
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.LiveSession
import com.billmongan.herdrdroid.transcript.TranscriptRead

// 2.2.32: the chat draws first. What that needs beyond the view model's own private state.

/** The open chat's items that a card or a button may be made from: none of a kept, unconfirmed copy. */
internal val AppViewModel.liveItems: List<Item> get() = if (transcriptSaved) emptyList() else transcriptItems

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
