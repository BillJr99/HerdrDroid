package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import com.billmongan.herdrdroid.herdr.Pane

/** Where one pane's chat and terminal were left, and whether each follows the bottom. */
internal class ViewPlace {
    val chat = LazyListState()
    val chatFollow = ChatFollow()
    val terminal = ScrollState(0)
    val terminalFollow = TerminalFollow()
    private var reading: String? = null
    private var readingDialog: String? = null

    /**
     * The terminal text to draw: [live] at the bottom; scrolled up, the text as it was then, so new output never moves
     * the rows being read. A dialog that came or went ([dialog]) always shows: keys go to the live screen.
     */
    fun terminalText(live: String, dialog: String?): String {
        if (terminalFollow.following || live.isBlank()) reading = null
        else if (reading == null || readingDialog != dialog) { reading = live; readingDialog = dialog }
        return live // red
    }
}

/** 2.2.20: each pane's [ViewPlace], so coming back to a pane shows it where it was left. Memory only; a new session starts afresh. */
internal class ViewPlaces {
    private class Held(var terminal: String?, var session: String?, val place: ViewPlace)
    private val held = LinkedHashMap<String, Held>()

    fun of(server: String?, paneId: String, pane: Pane?): ViewPlace {
        val key = "$server|$paneId"
        fun other(a: String?, b: String?) = a != null && b != null && a != b
        val h = held.remove(key)?.takeUnless { other(it.terminal, pane?.terminalId) || other(it.session, pane?.sessionId) }
            ?: Held(null, null, ViewPlace())
        // An id not known yet (a reconnect, a session just starting) is filled in, and is no change.
        h.terminal = pane?.terminalId ?: h.terminal
        h.session = pane?.sessionId ?: h.session
        held[key] = h
        if (held.size > MAX) held.remove(held.keys.first())
        return h.place
    }

    fun dropServer(server: String) { held.keys.removeAll { it.startsWith("$server|") } }
    fun clear() = held.clear()

    private companion object { const val MAX = 1 /* red: only the open pane */ }
}
