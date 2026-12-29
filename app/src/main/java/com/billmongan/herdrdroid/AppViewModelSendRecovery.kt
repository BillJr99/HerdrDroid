package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel.BoundSend
import com.billmongan.herdrdroid.AppViewModel.PendingSend
import com.billmongan.herdrdroid.AppViewModel.QueuedPrompt
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.CardCheckFailed
import com.billmongan.herdrdroid.herdr.CardGuard
import com.billmongan.herdrdroid.herdr.CardInput
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.LocalPromptSend
import com.billmongan.herdrdroid.herdr.Occupant
import com.billmongan.herdrdroid.herdr.OccupantChanged
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.WriteRevoked
import com.billmongan.herdrdroid.questions.confirmFromLog
import com.billmongan.herdrdroid.ssh.ConnectionChanged
import com.billmongan.herdrdroid.ssh.LinkDown
import com.billmongan.herdrdroid.ssh.SendTrace
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun Throwable.linkInterrupted() = this is ConnectionChanged || this is LinkDown

/**
 * 2.2.8 (Codex's re-review 2): a bound message's write. Its pane's occupant is read on the pinned
 * connection (the app's list can be behind), compared with [bound]'s, and the write goes behind
 * the occupant check on the computer ([com.billmongan.herdrdroid.herdr.Herdr.occupantCheckCommand]).
 * False when another occupant is there (read here, or found by the computer): nothing was typed.
 */
internal suspend fun AppViewModel.sendBound(h: Herdr, bound: BoundSend, pane: Pane, text: String, connection: Any?, clearBashMode: Boolean): Boolean {
    val conn = connection ?: h.connectionIdentity ?: throw LinkDown(IllegalStateException("not connected"))
    val (fresh, digest) = h.boundOccupant(pane.id, conn) ?: return false
    if (!bound.occupant.sameCardOccupant(fresh) || !bound.admit()) return false
    return try {
        withContext(com.billmongan.herdrdroid.ssh.ChannelNow.MARK) {
            h.sendMessage(pane, text, expectedConnection = conn, occupant = digest,
                shellOnly = current?.id?.let { it in noPython3 } == true, clearBashMode = clearBashMode, admission = bound.admission)
        }
        true
    } catch (_: OccupantChanged) {
        false
    } catch (_: WriteRevoked) {
        false
    }
}

internal fun AppViewModel.steerQueuedCodex(item: QueuedPrompt, target: Pane) {
    val h = herdr ?: return
    val connection = h.connectionIdentity ?: return
    val server = current?.id ?: return
    if (occupantChanged(item, target)) return
    fun refused(why: String) = updateQueued(item.id) { it.waitsAgain(why) }
    if (h.backend != Backend.TUI || !com.billmongan.herdrdroid.herdr.codexSteeringText(item.text)) {
        refused("Codex takes a long message once it is idle")
        return
    }
    val token = System.nanoTime()
    markSending(item.id)
    updateQueued(item.id) {
        it.copy(sending = true, leaving = true, sendToken = token, sendingSince = System.currentTimeMillis(), sentAt = seenNow(), needsTap = true, note = null)
    }
    fun ownsRow() = queuedById(item.id)?.sendToken == token
    fun allowed() = ownsRow() && crashDelivery.permits(item, target, explicit = true) && !locked && foreground && current?.id == server && herdr === h &&
        h.connectionIdentity === connection && link == Link.CONNECTED && (item.steerWhenReady || screen == Screen.Agent(target.id))
    viewModelScope.launch {
        var verifiedViewport: String? = null
        var occupant: String? = null
        val port = object : LocalPromptSend.Port {
            override suspend fun pane(id: String): Pane? {
                val read = h.cardPaneGuarded(id, connection) ?: return null
                if (occupant != null && occupant != read.second) return null
                occupant = read.second
                return read.first
            }
            override suspend fun viewport(id: String) = quietScreen(id, h.readStyledViewport(id, connection)) { h.readStyledViewport(id, connection) }
            override fun blocked(fresh: Pane, viewport: String): Boolean {
                if (fresh.status != Status.WORKING || blocksNormalSend(fresh, viewport) ||
                    holdReasonForPaneRead(fresh.id, viewport.trimEnd()) != null ||
                    !com.billmongan.herdrdroid.herdr.codexSteeringReady(viewport)) return true
                verifiedViewport = viewport
                return false
            }
            override suspend fun send(fresh: Pane, text: String, permit: WritePermit) {
                if (fresh.status != Status.WORKING || !allowed()) throw CardCheckFailed()
                val guard = CardGuard(
                    checkNotNull(occupant), com.billmongan.herdrdroid.herdr.codexSteeringGuard(checkNotNull(verifiedViewport))
                        ?: throw CardCheckFailed(),
                )
                h.sendCardInput(fresh.id, CardInput.Submit(text), guard,
                    connection, permit, shellOnly = server in noPython3)
            }
        }
        val checkpoint = undoHere.before(h, server, target, item.text)
        val trace = SendTrace()
        val result = withContext(trace) {
            localPromptSend.send(server, Occupant.of(target), item.text, ::allowed, port, allowWorking = true)
        }
        if (result.outcome == LocalPromptSend.Outcome.SENT) undoHere.sent(checkpoint)
        if (!ownsRow()) return@launch
        val failure = result.failure
        if (failure?.linkInterrupted() == true) {
            sendInterrupted(failure, h, connection)
            val uncertain = trace.started || result.outcome == LocalPromptSend.Outcome.UNCERTAIN
            DiagLog.log("recover", "${target.id}: steer interrupted, write started=$uncertain", server)
            if (!uncertain) {
                updateQueued(item.id) { it.waitsAgain(LINK_HOLD).copy(occupant = target, steerWhenReady = true) }
                delay(1_000)
                if (ownsRow() && current?.id == server && !linkDown) queuePass(target.id)
                return@launch
            }
        }
        when (result.outcome) {
            LocalPromptSend.Outcome.SENT -> leaveQueue(item.id, delivered = true)
            LocalPromptSend.Outcome.UNCERTAIN -> {
                updateQueued(item.id) {
                    it.copy(sending = false, leaving = false, steerWhenReady = false, mayHaveSent = true, note = "Delivery unconfirmed. Check Codex before sending again.")
                }
                if (failure?.linkInterrupted() == true) confirmFromLog(item.id, target)
            }
            else -> refused("Codex has a draft or a question open, or its screen couldn't be read")
        }
    }
}

/** A failure on the old socket must never tear down the one that replaced it. */
internal fun AppViewModel.sendInterrupted(e: Throwable, client: Herdr, connection: Any?) {
    if (e is LinkDown && herdr === client && (client.connectionIdentity == null || client.connectionIdentity === connection))
        linkLostForPaneRead(e)
}

/** No pane write has happened yet. On reconnect the upload still needs its own size and checksum receipt. */
internal suspend fun AppViewModel.uploadForSend(
    first: Herdr, server: String?, name: String, bytes: ByteArray, admitted: (() -> Boolean)? = null,
): com.billmongan.herdrdroid.herdr.UploadReceipt {
    var client = first
    val until = android.os.SystemClock.elapsedRealtime() + typingWaitMs
    while (true) {
        val connection = client.connectionIdentity
        try {
            return client.uploadVerified(name, bytes, connection, admitted)
        } catch (e: Exception) {
            if (!e.linkInterrupted() || server == null) throw e
            sendInterrupted(e, client, connection)
            DiagLog.log("recover", "file upload interrupted before delivery", server)
            do {
                delay(1_000)
                if (current?.id != server || android.os.SystemClock.elapsedRealtime() >= until) throw e
            } while (linkDown || locked || keptQuiet)
            client = herdr ?: throw e
        }
    }
}

/** Only a send that never began can enter the ordinary held queue without first checking the pane. */
internal fun AppViewModel.recoverSend(
    row: PendingSend, started: Boolean, failed: ((String, Boolean) -> Unit)?,
) {
    val target = row.recipient ?: return
    val server = row.serverId ?: return
    val binding = row.bound ?: BoundSend(target, row.text)
    DiagLog.log("recover", "${row.paneId}: link interrupted, write started=$started", server)
    if (failed != null) {
        pendingSends = pendingSends.filterNot { it.id == row.id }
        failed(if (started) MAY_HAVE_SENT else LINK_HOLD, started)
        return
    }
    if (!started) {
        waitOn(row, LINK_HOLD, binding)
        return
    }
    // Never turn an interrupted submission into a second submission on the strength of an empty composer.
    pendingSends = pendingSends.map {
        if (it.id == row.id) it.copy(waiting = false, awaitingLink = false, undelivered = true, held = MAY_HAVE_SENT) else it
    }
    viewModelScope.launch {
        fun live() = pendingSends.any { it.id == row.id && it.held == MAY_HAVE_SENT && it.canResend }
        val until = android.os.SystemClock.elapsedRealtime() + typingWaitMs
        while (linkDown || locked || keptQuiet || herdr?.connectionIdentity == null) {
            if (!live() || current?.id != server || android.os.SystemClock.elapsedRealtime() >= until) return@launch
            delay(1_000)
        }
        val h = herdr ?: return@launch
        val connection = h.connectionIdentity ?: return@launch
        if (readOrNull { h.cardPane(target.id, connection) }?.sameCardOccupant(target) != true) return@launch
        if (current?.id != server || herdr !== h || !live()) return@launch
        readTranscript(target.id)
        if (!live() || current?.id != server || herdr !== h || h.connectionIdentity !== connection) return@launch
        watchLostEnter(server, target, row.id, row.text, h)
        readPane(target.id)
    }
}
