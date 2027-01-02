package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.agentHoldsNow
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.forPhone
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

internal fun AppViewModel.mergePendingSends(paneId: String, observedQueue: List<AppViewModel.PendingSend>): List<AppViewModel.PendingSend> {
    val now = System.currentTimeMillis()
    val hasLog = transcriptPane == paneId && transcriptState == TranscriptMode.ON
    val local = pendingSends.filter { it.isFor(current?.id, paneId) && !it.removable &&
        now - it.at < (if (hasLog) 15 * 60_000L else 20_000L) }.toMutableList()
    val target = pane(paneId) ?: return local
    val live = observedQueue.filter { it.isFor(current?.id, paneId) && it.recipient?.let { who ->
        com.billmongan.herdrdroid.herdr.sameOccupant(who, target) } == true }
    if (live.isEmpty()) return local
    return live.map { row ->
        val match = local.indexOfFirst { com.billmongan.herdrdroid.herdr.claudeQueuedIs(row.text, it.text) }
        if (match < 0) row else local.removeAt(match).copy(observedIdentity = row.observedIdentity, recipient = target)
    } + local
}

/**
 * 2.2.14 ("HerdrDroid still says 'updated' and refuses input even though no question is active"):
 * herdr's blocked status can outlast the question. A screen read just now that shows no dialog the
 * app knows, no menu row, and the agent's own input line drawn and empty is the agent at its composer,
 * not a question, so the stale status alone no longer holds a message. Anything unsure still holds.
 */
internal fun AppViewModel.staleNeedsYouScreen(agent: String?, screen: String, paneId: String? = null): Boolean {
    // Hermes keeps its own checked route (its gateway and usage reads); agent prompt refuses its blocked pane.
    if (agent == null || agent == "hermes" || screen.isBlank()) return false
    val phone = forPhone(screen)
    if (detectPrompt(phone, false, agent, paneId?.let(::versionOf)) != null) return false
    if (com.billmongan.herdrdroid.herdr.detectUnnumberedMenu(phone) != null) return false
    if (com.billmongan.herdrdroid.herdr.composerDraftOf(screen, agent) != null) return false
    return com.billmongan.herdrdroid.herdr.inputLineOf(screen, agent) == ""
}
