package com.billmongan.herdrdroid

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.AskTwoCompare
import org.json.JSONArray
import com.billmongan.herdrdroid.herdr.AskTwoPaneState
import com.billmongan.herdrdroid.herdr.AskTwoPick
import com.billmongan.herdrdroid.herdr.AskTwoSession
import com.billmongan.herdrdroid.herdr.AskTwoSide
import com.billmongan.herdrdroid.herdr.AskTwoSideState
import com.billmongan.herdrdroid.herdr.Challenges
import com.billmongan.herdrdroid.herdr.ASK_TWO_READ_MS
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.askTwoCompareMarker
import com.billmongan.herdrdroid.herdr.askTwoCompareMessage
import com.billmongan.herdrdroid.herdr.askTwoFromJson
import com.billmongan.herdrdroid.herdr.askTwoMarker
import com.billmongan.herdrdroid.herdr.askTwoReply
import com.billmongan.herdrdroid.herdr.askTwoToJson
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
    askTwoKeep(session)
    viewModelScope.launch { askTwoSendSide(session, session.sides[0], text) }
    viewModelScope.launch { askTwoSendSide(session, session.sides[1], text) }
    return session
}

internal suspend fun AppViewModel.askTwoSendSide(session: AskTwoSession, side: AskTwoSide, text: String) {
    askTwoSendText(side.serverId, paneOn(side.serverId, side.paneId), text)?.let { why ->
        if (side.answer == null) {
            side.state = AskTwoSideState.FAILED
            side.note = why
        }
    }
}

/**
 * Sends [text] once to [pane] on [serverId]: null when it went, else why not. The occupant is pinned
 * like every bound send, and nothing retries by itself.
 */
internal suspend fun AppViewModel.askTwoSendText(serverId: String, pane: com.billmongan.herdrdroid.herdr.Pane?, text: String): String? {
    val h = clientFor(serverId) ?: return "not connected"
    val conn = h.connectionIdentity ?: return "not connected"
    val live = pane?.let { paneOn(serverId, it.id) } ?: return "that pane is gone"
    if (!live.sameCardOccupant(pane)) return "another agent or session is in that pane now"
    if (paneIsPrivate(serverId, live) == true) return "that pane is private now"
    val bound = AppViewModel.BoundSend(occupant = live, text = text, restoreDraft = false,
        admitted = { paneOn(serverId, live.id)?.sameCardOccupant(live) == true })
    val clearBashMode = runCatching { h.readStyled(live.id, sendReadLines(live.agent)) }.getOrNull()
        .let { com.billmongan.herdrdroid.herdr.claudeEmptyBashMode(live.agent, it) }
    try {
        if (!sendBound(h, bound, live, text, conn, clearBashMode)) return "another agent or session is in that pane now"
    } catch (e: CancellationException) {
        throw e
    } catch (_: com.billmongan.herdrdroid.herdr.DeliveryUncertain) {
        return "It may have reached the agent. Check the agent before sending it again."
    } catch (_: Exception) {
        return "Not sent. The message is still here."
    }
    return null
}

/** Polls each side without an answer yet, and the compare once asked: a failed send may still have reached the agent. */
internal suspend fun AppViewModel.askTwoPoll(session: AskTwoSession, now: Long = System.currentTimeMillis()) {
    askTwoRefresh(session)
    for (side in session.sides) {
        if (side.answer != null) continue
        if (now - side.lastReadAt < ASK_TWO_READ_MS) continue
        side.lastReadAt = now
        askTwoReadAnswer(side.serverId, side.paneId, askTwoMarker(session.id))?.let {
            side.answer = it
            side.state = AskTwoSideState.ANSWERED
            side.note = null
            askTwoKeep(session)
        }
    }
    session.compare?.let { c ->
        if (c.answer != null) return@let
        if (now - c.lastReadAt < ASK_TWO_READ_MS) return@let
        c.lastReadAt = now
        askTwoReadAnswer(c.serverId, c.paneId, askTwoCompareMarker(session.id))?.let {
            c.answer = it
            c.state = AskTwoSideState.ANSWERED
            c.note = null
            askTwoKeep(session)
        }
    }
}

/** How many asked pairs this phone keeps. */
internal const val ASK_TWO_KEPT = 5

internal class AskTwoStore(
    private val read: (String) -> String?,
    private val write: (String, String?) -> Unit,
) {
    fun get(): List<AskTwoSession> = runCatching {
        val raw = read(KEY) ?: return emptyList()
        val all = JSONArray(raw)
        (0 until all.length()).mapNotNull { askTwoFromJson(all.getString(it)) }
    }.getOrDefault(emptyList())

    fun put(sessions: List<AskTwoSession>) {
        val kept = sessions.sortedByDescending { it.at }.take(ASK_TWO_KEPT)
        write(KEY, JSONArray(kept.map { askTwoToJson(it) }).toString())
    }

    companion object {
        private const val KEY = "all"
    }
}

internal fun openAskTwo(app: Application) = sealedPrefs(app, "ask-two").let { (read, write) -> AskTwoStore(read, write) }

/** The kept pairs, newest first. What is on screen now wins over its kept copy. */
internal fun AppViewModel.askTwoKept(): List<AskTwoSession> {
    val live = askTwoLive.values.associateBy { it.id }
    val kept = askTwoStore?.get().orEmpty()
    return (kept.map { live[it.id] ?: it } + live.values.filter { v -> kept.none { it.id == v.id } })
        .distinctBy { it.id }.sortedByDescending { it.at }.take(ASK_TWO_KEPT)
}

/** Opens a kept pair on screen now. */
internal fun AppViewModel.askTwoOpen(id: String): AskTwoSession? {
    askTwoLive[id]?.let { return it }
    val kept = askTwoKept().firstOrNull { it.id == id } ?: return null
    askTwoLive[id] = kept
    return kept
}

/** Closes a pair: off the screen and out of the kept five. */
internal fun AppViewModel.askTwoClose(id: String) {
    askTwoLive.remove(id)
    askTwoStore?.let { store -> store.put(store.get().filter { it.id != id }) }
}

private fun AppViewModel.askTwoKeep(session: AskTwoSession) {
    askTwoStore?.let { store -> store.put(store.get().filter { it.id != session.id } + session) }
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

/** Reads what was said after the marked message on [paneId]: null when there is nothing yet. */
internal suspend fun AppViewModel.askTwoReadAnswer(serverId: String, paneId: String, marker: String): String? {
    val h = clientFor(serverId) ?: return null
    val pane = paneOn(serverId, paneId) ?: return null
    if (paneIsPrivate(serverId, pane) == true) return null
    if (com.billmongan.herdrdroid.herdr.ruleAgent(pane.agent) !in readers) return null
    val read = try {
        h.transcript(paneForLogRead(pane), "", transcriptScript)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    if (read?.ok != true) return null
    val over = shownStatus(pane, serverId).let { it == Status.IDLE || it == Status.DONE }
    return askTwoReply(com.billmongan.herdrdroid.transcript.Transcript.merge(emptyList(), read.items, true), marker, over)
}

/**
 * hd232-ask-two step 4: sends both answers to [pick], one of the two sides or a third idle agent,
 * and asks for the differences and which is better supported.
 */
internal fun AppViewModel.askTwoCompare(session: AskTwoSession, pick: AskTwoPick): AskTwoCompare? {
    val a = session.sides.getOrNull(0)
    val b = session.sides.getOrNull(1)
    if (a?.answer == null || b?.answer == null) return null
    if (pick.note != null) return null
    if (session.compare != null) return session.compare
    val c = AskTwoCompare(pick.serverId, pick.serverLabel, pick.pane.id, pick.pane.agentName)
    session.compare = c
    askTwoKeep(session)
    viewModelScope.launch {
        val text = askTwoCompareMessage(session.id, session.question, a.agentName, a.answer!!, b.agentName, b.answer!!)
        askTwoSendText(pick.serverId, paneOn(pick.serverId, pick.pane.id), text)?.let { why ->
            if (c.answer == null) {
                c.state = AskTwoSideState.FAILED
                c.note = why
            }
        }
    }
    return c
}
