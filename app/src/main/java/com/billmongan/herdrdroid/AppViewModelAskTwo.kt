package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.AskTwoPaneState
import com.billmongan.herdrdroid.herdr.AskTwoPick
import com.billmongan.herdrdroid.herdr.AskTwoSession
import com.billmongan.herdrdroid.herdr.AskTwoSide
import com.billmongan.herdrdroid.herdr.AskTwoSideState
import com.billmongan.herdrdroid.herdr.Challenges
import com.billmongan.herdrdroid.herdr.askTwoMarker
import com.billmongan.herdrdroid.herdr.askTwoPicks
import com.billmongan.herdrdroid.herdr.askTwoSideState
import com.billmongan.herdrdroid.herdr.askTwoValid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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

/**
 * hd232-ask-two step 2: asks [question] once on each side. The session starts with both sides
 * waiting; each side sends once on its own server's connection and never retries by itself.
 */
internal fun AppViewModel.askTwoSend(question: String, a: AskTwoPick, b: AskTwoPick): AskTwoSession? {
    if (question.isBlank() || !askTwoValid(a, b)) return null
    val id = Challenges.newId()
    val text = "${question.trim()}\n\n${askTwoMarker(id)}"
    fun side(p: AskTwoPick) = AskTwoSide(p.serverId, p.serverLabel, p.pane.id, p.pane.agentName)
    val session = AskTwoSession(id, question.trim(), System.currentTimeMillis(), listOf(side(a), side(b)))
    askTwoLive[id] = session
    viewModelScope.launch { askTwoSendSide(session, session.sides[0], text) }
    viewModelScope.launch { askTwoSendSide(session, session.sides[1], text) }
    return session
}

internal suspend fun AppViewModel.askTwoSendSide(session: AskTwoSession, side: AskTwoSide, text: String) {
    fun fail(why: String) {
        if (side.answer == null) {
            side.state = AskTwoSideState.FAILED
            side.note = why
        }
    }
    val h = clientFor(side.serverId) ?: return fail("not connected")
    val conn = h.connectionIdentity ?: return fail("not connected")
    val pane = paneOn(side.serverId, side.paneId) ?: return fail("that pane is gone")
    if (paneIsPrivate(side.serverId, pane) == true) return fail("that pane is private now")
    val bound = AppViewModel.BoundSend(occupant = pane, text = text, restoreDraft = false,
        admitted = { paneOn(side.serverId, side.paneId)?.sameCardOccupant(pane) == true })
    val clearBashMode = runCatching { h.readStyled(pane.id, sendReadLines(pane.agent)) }.getOrNull()
        .let { com.billmongan.herdrdroid.herdr.claudeEmptyBashMode(pane.agent, it) }
    try {
        if (!sendBound(h, bound, pane, text, conn, clearBashMode)) fail("another agent or session is in that pane now")
    } catch (e: CancellationException) {
        throw e
    } catch (_: com.billmongan.herdrdroid.herdr.DeliveryUncertain) {
        fail("It may have reached the agent. Check the agent before sending it again.")
    } catch (_: Exception) {
        fail("Not sent. The message is still here.")
    }
}

/** Polls each side without an answer yet: a failed send may still have reached the agent. */
internal suspend fun AppViewModel.askTwoPoll(session: AskTwoSession, now: Long = System.currentTimeMillis()) {
    askTwoRefresh(session)
    for (side in session.sides) {
        if (side.answer != null) continue
        if (now - side.lastReadAt < ASK_TWO_READ_MS) continue
        side.lastReadAt = now
        if (askTwoReadSide(session, side)) {
            side.state = AskTwoSideState.ANSWERED
            side.note = null
        }
    }
}

/** Re-reads each side's line from the panes now listed: an answer wins, then a send failure, then what the pane does. */
internal fun AppViewModel.askTwoRefresh(session: AskTwoSession) {
    for (side in session.sides) {
        if (side.answer != null) {
            side.state = AskTwoSideState.ANSWERED
            side.note = null
            continue
        }
        if (side.state == AskTwoSideState.FAILED) continue
        val pane = paneOn(side.serverId, side.paneId)
        if (pane == null) {
            side.state = AskTwoSideState.FAILED
            side.note = "that pane is gone"
            continue
        }
        val (state, _) = askTwoSideState(answered = false, error = null, shownStatus(pane, side.serverId))
        side.state = state
    }
}

/** Opens one side's chat, switching servers when it is elsewhere. */
internal fun AppViewModel.openAskTwoSide(side: AskTwoSide) {
    switchTo(side.serverId, side.paneId)
}

/** Reads one side's answer since the question was sent. True when an answer is now kept. */
internal suspend fun AppViewModel.askTwoReadSide(session: AskTwoSession, side: AskTwoSide): Boolean {
    val h = clientFor(side.serverId) ?: return false
    val pane = paneOn(side.serverId, side.paneId) ?: return false
    if (paneIsPrivate(side.serverId, pane) == true) return false
    if (com.billmongan.herdrdroid.herdr.ruleAgent(pane.agent) !in readers) return false
    val read = try {
        h.transcript(paneForLogRead(pane), "", transcriptScript)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    if (read?.ok != true) return false
    val over = shownStatus(pane, side.serverId).let { it == Status.IDLE || it == Status.DONE }
    askTwoReply(com.billmongan.herdrdroid.transcript.Transcript.merge(emptyList(), read.items, true), askTwoMarker(session.id), over)?.let {
        side.answer = it
        return true
    }
    return false
}
