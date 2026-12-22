package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.ClaudeOffer
import com.billmongan.herdrdroid.herdr.ClaudeTaskKey
import com.billmongan.herdrdroid.herdr.Occupant
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.claudeKeySentText
import com.billmongan.herdrdroid.herdr.claudeQueuedIdentity
import com.billmongan.herdrdroid.herdr.claudeQueuedMessages
import com.billmongan.herdrdroid.herdr.steerableText
import com.billmongan.herdrdroid.herdr.steersWhileWorking
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 2.2.32: a tap on Chat's blue button sends [text] into [pane]'s running turn; otherwise it sends or queues as before. */
internal fun AppViewModel.steersNow(pane: Pane, text: String): Boolean {
    val p = pane(pane.id) ?: pane
    return !linkDown && steersWhileWorking(p.agent) && steerableText(p.agent, text) && queueStatus(p) == Status.WORKING &&
        !menuActionWaiting(p.id) && paneControlBusy["${current?.id}|${p.id}"] == null
}

/**
 * 2.2.32: Queue in the send menu: the message waits until the agent is ready. A Codex row is bound to its session, which
 * also keeps the queue's own passes from steering it ([canSteer]).
 */
internal fun AppViewModel.queueFromMenu(pane: Pane, text: String, server: String?): Boolean {
    if (pane.agent != "codex" || !Occupant.of(pane).stable) return queueComposerWhenIdle(pane, text, null, preview = false, displayedServer = server)
    if (!enqueue(pane.id, text.trim(), behindQuestion = true, displayedPane = pane, displayedServer = server)) return false
    clearComposerDraft(pane.id)
    return true
}

/** How many reads look for the message in Claude's queue, and how many wait for an earlier message's key to finish. */
private const val QUEUE_READS = 6
private const val KEY_WAITS = 30

private const val IN_CLAUDES_QUEUE = "The message is in Claude's own queue. Claude reads it after its current step."

/**
 * 2.2.32: [text] was just typed into a working Claude, which keeps it in its own queue. Once a fresh read shows it there,
 * Claude's send-now key goes once, through every check of a confirmed Send now ([AppViewModel.claudeTaskKey]). The key
 * takes the whole queue. No key goes while Claude still holds a message an earlier key was pressed for: that key may
 * still land. Without the key nothing is lost: Claude reads its queue after the current step, and the message says so.
 */
internal fun AppViewModel.steerClaude(target: Pane, text: String) {
    if (!target.agent.equals("claude", true)) return
    val client = herdr ?: return
    val connection = client.connectionIdentity ?: return
    val server = current?.id ?: return
    val lane = "$server|${target.id}"
    fun same() = current?.id == server && herdr === client && client.connectionIdentity === connection && !locked && foreground
    fun kept(why: String) {
        com.billmongan.herdrdroid.diag.DiagLog.log("send", "to ${target.id}: steer left in Claude's queue: $why")
        pendingSends.lastOrNull { it.isFor(server, target.id) && !it.removable && it.text == text }?.let { sayOnRow(it.id, IN_CLAUDES_QUEUE) }
    }
    viewModelScope.launch {
        var waits = 0
        var reads = 0
        while (reads < QUEUE_READS) {
            delay(backgroundCheckMs)
            if (!same()) return@launch
            if (target.id in backgroundingPanes) { if (++waits > KEY_WAITS) return@launch kept("an earlier key is still being checked"); continue }
            reads++
            val screen = quietly { h -> if (h === client) h.readStyledViewport(target.id, connection) else null }?.takeIf { it.isNotBlank() } ?: continue
            val p = pane(target.id)?.takeIf { it.sameCardOccupant(target) } ?: return@launch
            if (!same() || target.id in backgroundingPanes) continue
            val queue = claudeQueuedMessages(screen)
            // Not drawn yet, or Claude took it already.
            if (queue.none { sameMessage(it, text) }) continue
            val earlier = steeredClaude[lane]
            if (earlier != null && queue.any { sameMessage(it, earlier) }) return@launch kept("an earlier message is still held")
            val offer = claudeSendNowOfferOn(p, screen, fresh = true)
            val identity = claudeQueuedIdentity(screen)
            if (offer !is ClaudeOffer.QueuedOnly || identity == null)
                return@launch kept((offer as? ClaudeOffer.Refused)?.why ?: "its queue could not be read whole")
            steeredClaude[lane] = text
            claudeTaskKey(target.id, ClaudeTaskKey.CTRL_ENTER, ::same, queuedOnly = true, expect = p,
                ask = AppViewModel.ClaudeSendNowAsk(target.id, server, connection, p, identity, offer.sendKey, offer.queued.size)) { said ->
                when {
                    said == claudeKeySentText(offer.sendKey) -> Unit
                    "Claude no longer" in said -> steeredClaude.remove(lane)
                    else -> {
                        // Nothing was typed, so a later message may use the key.
                        if (said.startsWith("Not sent")) steeredClaude.remove(lane)
                        kept(said)
                    }
                }
            }
            return@launch
        }
    }
}

/** Claude wraps and indents a queued message, so only its letters and digits are compared. */
private fun sameMessage(shown: String, text: String): Boolean {
    fun key(t: String) = t.filter { it.isLetterOrDigit() }.ifEmpty { t.filterNot { it.isWhitespace() || it == '❯' } }
    return key(shown) == key(text)
}
