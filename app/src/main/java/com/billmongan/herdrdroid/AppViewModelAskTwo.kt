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
import kotlinx.coroutines.sync.withLock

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
 * hd232-ask-two step 2: queues [question] once on each side. The session starts with both sides
 * waiting; each side's row waits in the message queue for its pane to be idle with no question,
 * draft or unconfirmed send, and only then goes. Nothing is typed by this page itself.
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
    askTwoEnqueueSide(id, 0, text)
    askTwoEnqueueSide(id, 1, text)
    return session
}

/** Queues one side's question on its own server. False only when the queue would not take it. */
private fun AppViewModel.askTwoEnqueueSide(id: String, index: Int, text: String) {
    val s = askTwoLive[id]?.sides?.getOrNull(index) ?: return
    val started = paneOn(s.serverId, s.paneId)?.takeIf { it.agent != null }
    val ok = if (s.serverId == current?.id) enqueue(s.paneId, text)
    else enqueue(s.paneId, text, onServer = s.serverId, startedPane = started)
    if (!ok) askTwoUpdate(id) { live ->
        val t = live.sides.getOrNull(index) ?: return@askTwoUpdate live
        if (t.answer != null || t.state in ASK_TWO_OVER) return@askTwoUpdate live
        live.withSide(index) { it.copy(state = AskTwoSideState.FAILED, note = "could not be queued") }
    }
}

/**
 * Asks a failed side again, when it never went: one new tap queues one send, with the same marker
 * so its answer still counts.
 */
internal fun AppViewModel.askTwoAskAgain(id: String, index: Int) {
    val cur = askTwoLive[id] ?: return
    val s = cur.sides.getOrNull(index) ?: return
    if (s.answer != null || s.state != AskTwoSideState.FAILED || s.sent) return
    askTwoUpdate(id) { live -> live.withSide(index) { it.copy(sent = false, state = AskTwoSideState.WAITING, note = null) } }
    askTwoEnqueueSide(id, index, "${cur.question}\n\n${askTwoMarker(id)}")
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

/** A side held back, so its line offers its chat: a question on its screen, or a draft in its box. */
internal fun AppViewModel.askTwoHeldFor(side: AskTwoSide): Boolean {
    val pane = paneOn(side.serverId, side.paneId) ?: return false
    if (pane.status == Status.NEEDS_YOU) return true
    if (side.serverId == current?.id) return pane.id in paneDrafts
    return serverPaneDrafts[side.serverId]?.contains(pane.id) == true
}

/** The queued row carrying [marker] to [serverId]/[paneId], if it is still waiting. */
private fun AppViewModel.askTwoRow(id: String, serverId: String, paneId: String, marker: String) =
    queued.firstOrNull { it.serverId == serverId && it.paneId == paneId && marker in it.text }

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

/**
 * One sealed store op, after the one before it. Everything sealed goes through here, in order:
 * reads and writes never overlap, so a keep during the load cannot wipe a stored pair.
 */
internal fun AppViewModel.askTwoStoreOp(op: suspend (AskTwoStore) -> Unit): kotlinx.coroutines.Job {
    val prev = askTwoStoreTail
    val next = viewModelScope.launch(askTwoStoreIo) {
        prev?.join()
        askTwoStoreMutex.withLock { op(askTwoStore) }
    }
    askTwoStoreTail = next
    return next
}

/** Loads the kept pairs, once. The screen reads [askTwoHistory], never sealed storage. */
internal fun AppViewModel.askTwoEnsureHistory() {
    if (askTwoHistoryLoaded) return
    askTwoHistoryLoaded = true
    askTwoHistoryLoad = askTwoStoreOp { store ->
        askTwoHistory.value = (askTwoHistory.value + store.get().filter { k -> askTwoHistory.value.none { it.id == k.id } })
            .sortedByDescending { it.at }.take(ASK_TWO_KEPT)
    }
}

/** The kept pairs, newest first. What is on screen now wins over its kept copy. */
internal suspend fun AppViewModel.askTwoKept(): List<AskTwoSession> {
    val live = askTwoLive.values.associateBy { it.id }
    val prev = askTwoStoreTail
    return kotlinx.coroutines.withContext(askTwoStoreIo) {
        prev?.join()
        askTwoStoreMutex.withLock {
            val base = askTwoStore.get()
            (base.map { live[it.id] ?: it } + live.values.filter { v -> base.none { it.id == v.id } })
                .distinctBy { it.id }.sortedByDescending { it.at }.take(ASK_TWO_KEPT)
        }
    }
}

/** Opens a kept pair on screen now. */
internal suspend fun AppViewModel.askTwoOpen(id: String): AskTwoSession? {
    askTwoLive[id]?.let { return it }
    val kept = askTwoKept().firstOrNull { it.id == id } ?: return null
    askTwoLive[id] = kept
    return kept
}

/** Puts a kept pair on screen now. The row is already in hand, so no sealed read. */
internal fun AppViewModel.askTwoOpenSession(s: AskTwoSession) {
    askTwoLive[s.id] = s
}

/** Closes a pair: off the screen and out of the kept five. */
internal fun AppViewModel.askTwoClose(id: String) {
    askTwoLive.remove(id)
    askTwoLocks.remove(id)
    askTwoReadAt.keys.removeIf { it == id || it.startsWith("$id/") }
    askTwoAway.keys.removeIf { it == id || it.startsWith("$id/") }
    val rest = askTwoHistory.value.filter { it.id != id }
    askTwoHistory.value = rest
    askTwoStoreOp { store -> store.put(rest) }
}

private fun AppViewModel.askTwoKeepSync(session: AskTwoSession) {
    askTwoHistory.value = (listOf(session) + askTwoHistory.value.filter { it.id != session.id }).take(ASK_TWO_KEPT)
    askTwoStoreOp { store ->
        val merged = (listOf(session) + store.get().filter { it.id != session.id }).take(ASK_TWO_KEPT)
        store.put(merged)
        askTwoHistory.value = merged
    }
}

/**
 * Re-reads each side's line: an answer wins, then a kept failure, then the queued row, then
 * what the pane does now. A server that is not connected keeps its state with a "Not connected"
 * line. A missing pane fails only after a second miss on the same link; a pane that closed
 * after the question went keeps SENT with what happened.
 */
internal fun AppViewModel.askTwoRefresh(session: AskTwoSession) {
    if (askTwoLive[session.id] == null) return
    askTwoUpdate(session.id) { live ->
        var next = live
        val marker = askTwoMarker(live.id)
        val compareMarker = askTwoCompareMarker(live.id)
        live.sides.forEachIndexed { i, s ->
            if (s.answer != null) {
                next = next.withSide(i) { it.copy(state = AskTwoSideState.ANSWERED, note = null) }
                return@forEachIndexed
            }
            if (s.state == AskTwoSideState.FAILED || s.state == AskTwoSideState.UNCERTAIN) return@forEachIndexed
            val h = clientFor(s.serverId)
            if (h == null || h.connectionIdentity == null) {
                next = next.withSide(i) { it.copy(note = "Not connected") }
                return@forEachIndexed
            }
            val row = askTwoRow(live.id, s.serverId, s.paneId, marker)
            row?.let { r ->
                if (r.mayHaveSent) {
                    next = next.withSide(i) { it.copy(state = AskTwoSideState.UNCERTAIN, note = r.note ?: "It may have reached the agent. Check its chat.") }
                    return@forEachIndexed
                }
                if (r.needsTap) {
                    next = next.withSide(i) { it.copy(state = AskTwoSideState.FAILED, note = r.note ?: "Not sent.") }
                    return@forEachIndexed
                }
                if (r.sentAt != 0L && !s.sent) {
                    val atPane = paneOn(s.serverId, s.paneId)
                    val (state, _) = askTwoSideState(answered = false, error = null, sent = true,
                        status = atPane?.let { shownStatus(it, s.serverId) })
                    next = next.withSide(i) { it.copy(sent = true, state = state, note = null) }
                    return@forEachIndexed
                }
                next = next.withSide(i) { it.copy(note = null) }
                next = askTwoNoteGonePane(next, live.id, i, h.connectionIdentity)
                return@forEachIndexed
            }
            if (s.sent) {
                next = askTwoNoteGonePane(next, live.id, i, h.connectionIdentity)
                return@forEachIndexed
            }
            next = next.withSide(i) { it.copy(state = AskTwoSideState.FAILED, note = "Not sent.") }
            next = askTwoNoteGonePane(next, live.id, i, h.connectionIdentity)
        }
        live.compare?.let { c ->
            if (c.answer == null && c.state != AskTwoSideState.FAILED && c.state != AskTwoSideState.UNCERTAIN) {
                val h = clientFor(c.serverId)
                if (h == null || h.connectionIdentity == null) {
                    next = next.withCompare { it?.copy(note = "Not connected") }
                } else {
                    val row = askTwoRow(live.id, c.serverId, c.paneId, compareMarker)
                    if (row?.mayHaveSent == true) {
                        next = next.withCompare { it?.copy(state = AskTwoSideState.UNCERTAIN, note = row.note ?: "It may have reached the agent. Check its chat.") }
                    } else if (row != null && row.needsTap) {
                        next = next.withCompare { it?.copy(state = AskTwoSideState.FAILED, note = row.note ?: "Not sent.") }
                    } else if (row != null && row.sentAt != 0L && !c.sent) {
                        val atPane = paneOn(c.serverId, c.paneId)
                        val (state, _) = askTwoSideState(answered = false, error = null, sent = true,
                            status = atPane?.let { shownStatus(it, c.serverId) })
                        next = next.withCompare { it?.copy(sent = true, state = state, note = null) }
                    } else if (row != null) {
                        next = next.withCompare { it?.copy(note = null) }
                    } else if (!c.sent) {
                        next = next.withCompare { it?.copy(state = AskTwoSideState.FAILED, note = "Not sent.") }
                    }
                }
            }
        }
        next
    }
}

/**
 * A missing pane, after the row checks: a pane that closed after the question went keeps its
 * note; any other pane fails only after a second miss on the same link, so a reconnect that
 * briefly empties the list does not call it gone.
 */
private fun AppViewModel.askTwoNoteGonePane(next: AskTwoSession, id: String, index: Int, conn: Any?): AskTwoSession {
    val s = next.sides.getOrNull(index) ?: return next
    if (paneOn(s.serverId, s.paneId) != null) {
        askTwoAway.remove("$id/$index")
        return next
    }
    if (s.sent) return next.withSide(index) { it.copy(note = "The pane closed before it answered.") }
    val key = "$id/$index"
    if (conn !== askTwoConn[s.serverId] || !askTwoAway.containsKey(key)) {
        askTwoConn[s.serverId] = conn
        askTwoAway[key] = true
        return next
    }
    askTwoAway.remove(key)
    if (s.answer != null || s.state == AskTwoSideState.FAILED || s.state == AskTwoSideState.UNCERTAIN) return next
    return next.withSide(index) { it.copy(state = AskTwoSideState.FAILED, note = "that pane is gone") }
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
    val text = askTwoCompareMessage(cur.id, cur.question, a.agentName, a.answer!!, b.agentName, b.answer!!)
    val started = paneOn(c.serverId, c.paneId)?.takeIf { it.agent != null }
    val ok = if (c.serverId == current?.id) enqueue(c.paneId, text)
    else enqueue(c.paneId, text, onServer = c.serverId, startedPane = started)
    if (!ok) askTwoUpdate(cur.id) { live ->
        val t = live.compare ?: return@askTwoUpdate live
        if (t.answer != null || t.state == AskTwoSideState.FAILED || t.state == AskTwoSideState.UNCERTAIN) return@askTwoUpdate live
        live.withCompare { it?.copy(state = AskTwoSideState.FAILED, note = "could not be queued") }
    }
    return askTwoLive[cur.id]?.compare
}
