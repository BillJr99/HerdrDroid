package com.billmongan.herdrdroid

import android.app.Application
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.transcript.CachedChat
import com.billmongan.herdrdroid.transcript.ChatStore
import com.billmongan.herdrdroid.transcript.Item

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

/** herdr named a session when [c] was kept, and names a different one now. */
internal fun otherSession(c: CachedChat, p: Pane) = c.session != null && p.sessionId != null && c.session != p.sessionId

/** The chats kept in the app's private storage, sealed with a Keystore key; null if that can't be set up. */
internal fun sealedChatStore(app: Application): ChatStore? = runCatching {
    ChatStore(java.io.File(app.noBackupFilesDir, "chats"),
        { b, ad -> com.billmongan.herdrdroid.store.ChatVault.seal(b, ad) }, { b, ad -> com.billmongan.herdrdroid.store.ChatVault.open(b, ad) },
        { com.billmongan.herdrdroid.store.ChatVault.isBound(it) })
}.getOrNull()
