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
import com.billmongan.herdrdroid.herdr.ASK_TWO_OVER
import com.billmongan.herdrdroid.herdr.AskTwoPost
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
import com.billmongan.herdrdroid.herdr.withCompare
import com.billmongan.herdrdroid.herdr.withSide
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
    askTwoEnsureHistory()
    askTwoKeepSync(session)
    viewModelScope.launch { askTwoSendSide(session, session.sides[0], text) }
    viewModelScope.launch { askTwoSendSide(session, session.sides[1], text) }
    return session
}

/** Sends one side once and records how it went, unless its answer already arrived. */
internal suspend fun AppViewModel.askTwoSendSide(session: AskTwoSession, side: AskTwoSide, text: String) {
    val cur = askTwoLive[session.id] ?: return
    val idx = cur.sides.indexOfFirst { it.serverId == side.serverId && it.paneId == side.paneId }.takeIf { it >= 0 } ?: return
    if (cur.sides[idx].answer != null) return
    when (val outcome = askTwoSendText(side.serverId, paneOn(side.serverId, side.paneId), text)) {
        is AskTwoPost.Sent -> askTwoUpdate(session.id) { live ->
            val s = live.sides.getOrNull(idx) ?: return@askTwoUpdate live
            if (s.answer != null) return@askTwoUpdate live
            val pane = paneOn(s.serverId, s.paneId)
            val (state, _) = askTwoSideState(answered = false, error = null, sent = true,
                status = pane?.let { shownStatus(it, s.serverId) })
            live.withSide(idx) { it.copy(sent = true, state = state, note = null) }
        }
        is AskTwoPost.Uncertain -> askTwoUpdate(session.id) { live ->
            val s = live.sides.getOrNull(idx) ?: return@askTwoUpdate live
            if (s.answer != null || s.state in ASK_TWO_OVER) return@askTwoUpdate live
            live.withSide(idx) { it.copy(state = AskTwoSideState.UNCERTAIN, note = outcome.note) }
        }
        is AskTwoPost.Refused -> askTwoUpdate(session.id) { live ->
            val s = live.sides.getOrNull(idx) ?: return@askTwoUpdate live
            if (s.answer != null || s.state in ASK_TWO_OVER) return@askTwoUpdate live
            live.withSide(idx) { it.copy(state = AskTwoSideState.FAILED, note = outcome.note) }
        }
    }
}

/** Asks a failed side again: one new tap, one send, with the same marker so its answer still counts. */
internal fun AppViewModel.askTwoAskAgain(id: String, index: Int) {
    val cur = askTwoLive[id] ?: return
    val s = cur.sides.getOrNull(index) ?: return
    if (s.answer != null || s.state != AskTwoSideState.FAILED) return
    askTwoUpdate(id) { live -> live.withSide(index) { it.copy(sent = false, state = AskTwoSideState.WAITING, note = null) } }
    viewModelScope.launch { askTwoSendSide(cur, s, "${cur.question}\n\n${askTwoMarker(id)}") }
}

/**
 * Sends [text] once to [pane] on [serverId]. The occupant is pinned like every bound send,
 * and nothing retries by itself.
 */
internal suspend fun AppViewModel.askTwoSendText(serverId: String, pane: com.billmongan.herdrdroid.herdr.Pane?, text: String): AskTwoPost {
    val h = clientFor(serverId) ?: return AskTwoPost.Refused("not connected")
    val conn = h.connectionIdentity ?: return AskTwoPost.Refused("not connected")
    val live = pane?.let { paneOn(serverId, it.id) } ?: return AskTwoPost.Refused("that pane is gone")
    if (!live.sameCardOccupant(pane)) return AskTwoPost.Refused("another agent or session is in that pane now")
    if (paneIsPrivate(serverId, live) == true) return AskTwoPost.Refused("that pane is private now")
    val bound = AppViewModel.BoundSend(occupant = live, text = text, restoreDraft = false,
        admitted = { paneOn(serverId, live.id)?.sameCardOccupant(live) == true })
    val clearBashMode = runCatching { h.readStyled(live.id, sendReadLines(live.agent)) }.getOrNull()
        .let { com.billmongan.herdrdroid.herdr.claudeEmptyBashMode(live.agent, it) }
    try {
        if (!sendBound(h, bound, live, text, conn, clearBashMode)) return AskTwoPost.Refused("another agent or session is in that pane now")
    } catch (e: CancellationException) {
        throw e
    } catch (_: com.billmongan.herdrdroid.herdr.DeliveryUncertain) {
        return AskTwoPost.Uncertain("It may have reached the agent. Check its chat.")
    } catch (_: Exception) {
        return AskTwoPost.Refused("could not be sent")
    }
    return AskTwoPost.Sent
}

/**
 * One guarded change to the session on screen: the two sides write through here, so neither
 * overwrites the other, and every change lands in the kept five. Runs on the caller: quick copies only.
 */
internal fun AppViewModel.askTwoUpdate(id: String, change: (AskTwoSession) -> AskTwoSession) {
    val lock = askTwoLocks.getOrPut(id) { Any() }
    synchronized(lock) {
        val cur = askTwoLive[id] ?: return
        val next = change(cur)
        if (next != cur) {
            askTwoLive[id] = next
            askTwoKeepSync(next)
        }
    }
}

/** Same as [askTwoUpdate]: the name the page and the tests use. */
internal fun AppViewModel.askTwoChange(id: String, change: (AskTwoSession) -> AskTwoSession) = askTwoUpdate(id, change)

/** A side held back, so its line offers its chat: a question on its screen, or a draft in its box. */
internal fun AppViewModel.askTwoHeldFor(side: AskTwoSide): Boolean = false

/** Polls each side without an answer yet, and the compare once asked. */
internal suspend fun AppViewModel.askTwoPoll(session: AskTwoSession, now: Long = System.currentTimeMillis()) {
    askTwoRefresh(session)
    val cur = askTwoLive[session.id] ?: return
    cur.sides.forEachIndexed { i, side ->
        if (side.answer != null) return@forEachIndexed
        val key = "${session.id}/$i"
        if (now - (askTwoReadAt[key] ?: 0) < askTwoReadMs) return@forEachIndexed
        askTwoReadAt[key] = now
        val answer = askTwoReadAnswer(side.serverId, side.paneId, askTwoMarker(session.id)) ?: return@forEachIndexed
        askTwoUpdate(session.id) { live ->
            val s = live.sides.getOrNull(i) ?: return@askTwoUpdate live
            if (s.answer != null) return@askTwoUpdate live
            live.withSide(i) { it.copy(answer = answer, state = AskTwoSideState.ANSWERED, note = null) }
        }
    }
    val cmp = askTwoLive[session.id]?.compare ?: return
    if (cmp.answer != null) return
    val key = "${session.id}/compare"
    if (now - (askTwoReadAt[key] ?: 0) < askTwoReadMs) return
    askTwoReadAt[key] = now
    val answer = askTwoReadAnswer(cmp.serverId, cmp.paneId, askTwoCompareMarker(session.id)) ?: return
    askTwoUpdate(session.id) { live ->
        val c = live.compare ?: return@askTwoUpdate live
        if (c.answer != null) return@askTwoUpdate live
        live.withCompare { it?.copy(answer = answer, state = AskTwoSideState.ANSWERED, note = null) }
    }
}

/** How many asked pairs this phone keeps. */
internal const val ASK_TWO_KEPT = 5

/**
 * The kept pairs, each under its own sealed place, with one place listing the ids newest first.
 * New sessions land before the list points at them; dropped ones are cleaned after; so a stop
 * halfway leaves the old list whole.
 */
internal class AskTwoStore(
    private val read: (String) -> String?,
    private val write: (String, String?) -> Unit,
) {
    fun get(): List<AskTwoSession> = runCatching {
        val ids = runCatching { JSONArray(read(INDEX) ?: "[]") }.getOrDefault(JSONArray())
        val found = (0 until ids.length()).mapNotNull { i -> read(ONE + ids.getString(i))?.let { askTwoFromJson(it) } }
        if (found.isEmpty()) {
            val raw = read(LEGACY) ?: return emptyList()
            val all = JSONArray(raw)
            (0 until all.length()).mapNotNull { askTwoFromJson(all.getString(it)) }
        } else found
    }.getOrDefault(emptyList())

    fun put(sessions: List<AskTwoSession>) {
        val kept = sessions.sortedByDescending { it.at }.take(ASK_TWO_KEPT)
        val ids = kept.map { it.id }
        val old = runCatching { JSONArray(read(INDEX) ?: "[]") }.getOrDefault(JSONArray())
            .let { a -> (0 until a.length()).map { a.getString(it) } }
        kept.forEach { write(ONE + it.id, askTwoToJson(it)) }
        write(INDEX, JSONArray(ids).toString())
        write(LEGACY, null)
        (old.toSet() - ids.toSet()).forEach { write(ONE + it, null) }
    }

    companion object {
        private const val INDEX = "ids"
        private const val ONE = "s/"
        private const val LEGACY = "all"
    }
}

internal fun openAskTwo(app: Application) = sealedPrefs(app, "ask-two").let { (read, write) -> AskTwoStore(read, write) }

/** Loads the kept pairs off the main thread, once. The screen reads [askTwoHistory], never sealed storage. */
internal fun AppViewModel.askTwoEnsureHistory() {
    if (askTwoHistoryLoaded) return
    askTwoHistoryLoaded = true
    viewModelScope.launch(askTwoStoreIo) {
        val kept = askTwoStore.get()
        val merged = (askTwoHistory.value + kept.filter { k -> askTwoHistory.value.none { it.id == k.id } })
            .sortedByDescending { it.at }.take(ASK_TWO_KEPT)
        askTwoHistory.value = merged
    }
}

/** The kept pairs, newest first. What is on screen now wins over its kept copy. */
internal fun AppViewModel.askTwoKept(): List<AskTwoSession> {
    val live = askTwoLive.values.associateBy { it.id }
    val base = if (askTwoHistoryLoaded) askTwoHistory.value else askTwoStore.get()
    return (base.map { live[it.id] ?: it } + live.values.filter { v -> base.none { it.id == v.id } })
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
    askTwoLocks.remove(id)
    askTwoReadAt.keys.removeIf { it == id || it.startsWith("$id/") }
    val rest = (if (askTwoHistoryLoaded) askTwoHistory.value else askTwoStore.get()).filter { it.id != id }
    askTwoHistoryLoaded = true
    askTwoHistory.value = rest
    askTwoStore.put(rest)
}

private fun AppViewModel.askTwoKeepSync(session: AskTwoSession) {
    val rest = (if (askTwoHistoryLoaded) askTwoHistory.value else askTwoStore.get()).filter { it.id != session.id }
    askTwoHistoryLoaded = true
    val kept = (listOf(session) + rest).sortedByDescending { it.at }.take(ASK_TWO_KEPT)
    askTwoHistory.value = kept
    askTwoStore.put(kept)
}

/**
 * Re-reads each side's line from the panes now listed: an answer wins, then a kept failure,
 * then what the pane does now. A server that is not connected keeps its state with a
 * "Not connected" line; only a fresh list from a connected server calls a missing pane gone.
 */
internal fun AppViewModel.askTwoRefresh(session: AskTwoSession) {
    if (askTwoLive[session.id] == null) return
    askTwoUpdate(session.id) { live ->
        var next = live
        live.sides.forEachIndexed { i, s ->
            if (s.answer != null) {
                next = next.withSide(i) { it.copy(state = AskTwoSideState.ANSWERED, note = null) }
                return@forEachIndexed
            }
            if (s.state in ASK_TWO_OVER) return@forEachIndexed
            val h = clientFor(s.serverId)
            if (h == null || h.connectionIdentity == null) {
                next = next.withSide(i) { it.copy(note = "Not connected") }
                return@forEachIndexed
            }
            val pane = paneOn(s.serverId, s.paneId)
            if (pane == null) {
                next = next.withSide(i) { it.copy(state = AskTwoSideState.FAILED, note = "that pane is gone") }
                return@forEachIndexed
            }
            val (state, _) = askTwoSideState(answered = false, error = null, sent = s.sent, status = shownStatus(pane, s.serverId))
            next = next.withSide(i) { it.copy(state = state, note = null) }
        }
        live.compare?.let { c ->
            if (c.answer == null && c.state !in ASK_TWO_OVER) {
                val h = clientFor(c.serverId)
                if (h == null || h.connectionIdentity == null) {
                    next = next.withCompare { it?.copy(note = "Not connected") }
                } else {
                    val pane = paneOn(c.serverId, c.paneId)
                    if (pane == null) {
                        next = next.withCompare { it?.copy(state = AskTwoSideState.FAILED, note = "that pane is gone") }
                    } else {
                        val (state, _) = askTwoSideState(answered = false, error = null, sent = c.sent, status = shownStatus(pane, c.serverId))
                        next = next.withCompare { it?.copy(state = state, note = null) }
                    }
                }
            }
        }
        next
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
 * and asks for the differences and which is better supported. A failed compare can be picked again.
 */
internal fun AppViewModel.askTwoCompare(session: AskTwoSession, pick: AskTwoPick): AskTwoCompare? {
    val cur = askTwoLive[session.id] ?: return null
    val a = cur.sides.getOrNull(0)
    val b = cur.sides.getOrNull(1)
    if (a?.answer == null || b?.answer == null) return null
    if (pick.note != null) return null
    cur.compare?.let { if (it.state != AskTwoSideState.FAILED) return it }
    val c = AskTwoCompare(pick.serverId, pick.serverLabel, pick.pane.id, pick.pane.agentName)
    askTwoUpdate(cur.id) { live -> live.withCompare { c } }
    viewModelScope.launch {
        val live = askTwoLive[cur.id] ?: return@launch
        val x = live.sides.getOrNull(0)
        val y = live.sides.getOrNull(1)
        if (x?.answer == null || y?.answer == null) return@launch
        val text = askTwoCompareMessage(cur.id, live.question, x.agentName, x.answer!!, y.agentName, y.answer!!)
        when (val outcome = askTwoSendText(pick.serverId, paneOn(pick.serverId, pick.pane.id), text)) {
            is AskTwoPost.Sent -> askTwoUpdate(cur.id) { l2 ->
                val t = l2.compare ?: return@askTwoUpdate l2
                if (t.answer != null) return@askTwoUpdate l2
                val pane = paneOn(t.serverId, t.paneId)
                val (state, _) = askTwoSideState(answered = false, error = null, sent = true,
                    status = pane?.let { shownStatus(it, t.serverId) })
                l2.withCompare { it?.copy(sent = true, state = state, note = null) }
            }
            is AskTwoPost.Uncertain -> askTwoUpdate(cur.id) { l2 ->
                val t = l2.compare ?: return@askTwoUpdate l2
                if (t.answer != null || t.state in ASK_TWO_OVER) return@askTwoUpdate l2
                l2.withCompare { it?.copy(state = AskTwoSideState.UNCERTAIN, note = outcome.note) }
            }
            is AskTwoPost.Refused -> askTwoUpdate(cur.id) { l2 ->
                val t = l2.compare ?: return@askTwoUpdate l2
                if (t.answer != null || t.state in ASK_TWO_OVER) return@askTwoUpdate l2
                l2.withCompare { it?.copy(state = AskTwoSideState.FAILED, note = outcome.note) }
            }
        }
    }
    return askTwoLive[cur.id]?.compare
}
