package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.agentHoldsNow
import com.billmongan.herdrdroid.herdr.sentNote
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.claudeQueueComplete
import com.billmongan.herdrdroid.herdr.claudeQueueIsLive
import com.billmongan.herdrdroid.herdr.claudeQueuedIdentity
import com.billmongan.herdrdroid.herdr.claudeQueuedMessages
import com.billmongan.herdrdroid.herdr.sameOccupant

/** 2.3.2: whether [paneId]'s agent holds [text] in its own queue now, by its latest screen over a link that is up. */
internal fun AppViewModel.agentHolds(paneId: String, text: String): Boolean =
    link == Link.CONNECTED && queueScreen(paneId)?.let { agentHoldsNow(pane(paneId)?.agent, it, text) } == true

/** What stands over the messages sent to [paneId] that its log doesn't show yet: queued only where the agent's screen says so. */
internal fun AppViewModel.sentNoteFor(paneId: String): String? {
    val sent = pendingFor(paneId).ifEmpty { return null }
    return sentNote(pane(paneId)?.agentName ?: "the agent", sent.count { (text, _) -> agentHolds(paneId, text) }, sent.size)
}

/** Keep the order and the identity of the whole styled queue, even when another client typed it. */
internal fun AppViewModel.claudeScreenRows(pane: Pane, screen: String, prior: List<AppViewModel.PendingSend>): List<AppViewModel.PendingSend> {
    val server = current?.id ?: return emptyList()
    if (!claudeQueueIsLive(screen)) return emptyList()
    val identity = claudeQueuedIdentity(screen) ?: return emptyList()
    if (prior.firstOrNull()?.let { it.serverId == server && it.observedIdentity == identity &&
            it.recipient?.let { old -> sameOccupant(old, pane) } == true } == true) return prior
    val start = maxOf(paneTextAt, (prior.lastOrNull()?.at ?: 0L) + 1)
    return claudeQueuedMessages(screen).mapIndexed { index, raw ->
        val text = raw.removePrefix("❯ ").replace("\n  ", "\n")
        AppViewModel.PendingSend(-(start + index), pane.id, text, start + index, 0, serverId = server,
            recipient = pane, observedIdentity = identity)
    }
}

internal fun AppViewModel.PendingSend.matchesObservedQueue(pane: Pane, screen: String): Boolean =
    observedIdentity == null || (recipient?.let { sameOccupant(it, pane) } == true &&
        claudeQueueIsLive(screen) && observedIdentity == claudeQueuedIdentity(screen) &&
        claudeQueueComplete(claudeQueuedMessages(screen)))
