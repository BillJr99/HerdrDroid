package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.AskTwoPaneState
import com.billmongan.herdrdroid.herdr.AskTwoPick
import com.billmongan.herdrdroid.herdr.askTwoPicks

/**
 * hd232-ask-two step 1: the panes the two pickers offer. Every pane with an agent on a connected
 * server: the open server's, plus each other server the watcher holds a live connection to.
 */
internal fun AppViewModel.askTwoPanes(): List<AskTwoPick> {
    val cur = current
    val here = if (cur != null && link == Link.CONNECTED) panes.map {
        AskTwoPaneState(cur.id, cur.label, it, shownStatus(it), paneIsPrivate(cur.id, it))
    } else emptyList()
    val others = servers.filter { it.id != cur?.id }.flatMap { s ->
        val st = fleetStates[s.id]?.takeIf { it.error == null && it.server == s } ?: return@flatMap emptyList()
        if (fleet?.herdr(s.id)?.connectionIdentity == null) return@flatMap emptyList()
        st.panes.map { AskTwoPaneState(s.id, s.label, it, it.status, paneIsPrivate(s.id, it)) }
    }
    return askTwoPicks(here + others)
}
