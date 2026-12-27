package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.agentHoldsNow
import com.billmongan.herdrdroid.herdr.sentNote

/** 2.3.2: whether [paneId]'s agent holds [text] in its own queue now, by its latest screen over a link that is up. */
internal fun AppViewModel.agentHolds(paneId: String, text: String): Boolean =
    link == Link.CONNECTED && queueScreen(paneId)?.let { agentHoldsNow(pane(paneId)?.agent, it, text) } == true

/** What stands over the messages sent to [paneId] that its log doesn't show yet: queued only where the agent's screen says so. */
internal fun AppViewModel.sentNoteFor(paneId: String): String? {
    val sent = pendingFor(paneId).ifEmpty { return null }
    return sentNote(pane(paneId)?.agentName ?: "the agent", sent.count { (text, _) -> agentHolds(paneId, text) }, sent.size)
}
