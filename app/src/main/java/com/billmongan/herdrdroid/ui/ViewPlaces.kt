package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import com.billmongan.herdrdroid.herdr.Pane

/** Where one pane's chat and terminal were left, and whether each follows the bottom. */
internal class ViewPlace {
    val chat = LazyListState()
    val chatFollow = ChatFollow()
    val terminal = ScrollState(0)
    val terminalFollow = TerminalFollow()
    private var frozenRows: String? = null
    private var readingDialog: String? = null

    /**
     * The terminal text to draw: [live] at the bottom; scrolled up, the text as it was then, so new output never moves
     * the rows being read. A dialog that came or went ([dialog]) always shows: keys go to the live screen.
     */
    fun terminalText(live: String, dialog: String?): String {
        if (terminalFollow.following || live.isBlank()) frozenRows = null
        else if (frozenRows == null || readingDialog != dialog) { frozenRows = live; readingDialog = dialog }
        return frozenRows ?: live
    }
}

/** 2.2.20: each pane's [ViewPlace], so coming back to a pane shows it where it was left. Memory only; a new session or agent starts afresh. */
internal class ViewPlaces {
    private class Held(var terminal: String?, var session: String?, var agent: String?, val place: ViewPlace)
    private val held = LinkedHashMap<String, Held>()

    fun of(server: String?, paneId: String, pane: Pane?): ViewPlace {
        val key = "$server|$paneId"
        // A session or an agent change is a different conversation, so that starts afresh. A terminal id changing is
        // not: it is one reconnect of the same pane (hd232-place item 16), and throwing the place away jumps the chat
        // or terminal you had scrolled up to the bottom.
        fun other(a: String?, b: String?) = a != null && b != null && a != b
        val h = held.remove(key)?.takeUnless { other(it.session, pane?.sessionId) || other(it.agent, pane?.agent) }
            ?: Held(null, null, null, ViewPlace())
        // An id not known yet (a reconnect, a session just starting) is filled in, and is no change.
        h.terminal = pane?.terminalId ?: h.terminal
        h.session = pane?.sessionId ?: h.session
        h.agent = pane?.agent ?: h.agent
        held[key] = h
        if (held.size > MAX) held.remove(held.keys.first())
        return h.place
    }

    fun dropServer(server: String) { held.keys.removeAll { it.startsWith("$server|") } }
    fun clear() = held.clear()

    private companion object { const val MAX = 40 }
}
