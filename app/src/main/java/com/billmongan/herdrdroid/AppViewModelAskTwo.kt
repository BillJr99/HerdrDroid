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
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.tmpProbe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/**
 * hd232-ask-two step 1: the panes the two pickers offer. Every pane with an agent on a connected
 * server: the open server's, plus each other server the watcher holds a live connection to.
 */
internal fun AppViewModel.askTwoPanes(): List<AskTwoPick> = askTwoPicks(askTwoStates())

/** Whether an agent is left out only because its server has not said what it keeps private. */
internal fun AppViewModel.askTwoUnsure(): Boolean = askTwoStates().any { it.private == null && !it.pane.agent.isNullOrBlank() }

/** Null when the app cannot tell. A server without a pane setup file has declared nothing private. */
private fun AppViewModel.askTwoPrivate(serverId: String, pane: Pane?): Boolean? {
    val said = askTwoPrivacy[serverId]
    return paneIsPrivateForReport(serverId, pane, said ?: tmpProbeFor(serverId)) ?: false.takeIf { pane != null && said is TmpProbeResult.Unsupported }
}

/** Asks every connected server what it keeps private. A server that gives no clear answer offers no agent. */
internal suspend fun AppViewModel.askTwoReadPrivacy() = coroutineScope {
    servers.forEach { s ->
        val client = clientFor(s.id) ?: return@forEach
        val connection = client.connectionIdentity ?: return@forEach
        launch {
            val said = try {
                client.tmpProbe(connection, tmpScriptBytes(), privacyOnly = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                TmpProbeResult.Unknown
            }
            askTwoPrivacy[s.id] = if (clientFor(s.id)?.connectionIdentity === connection) said else TmpProbeResult.Unknown
        }
    }
}

private fun AppViewModel.askTwoStates(): List<AskTwoPaneState> {
    val cur = current
    val here = if (cur != null && link == Link.CONNECTED) panes.map {
        AskTwoPaneState(cur.id, cur.label, it, shownStatus(it), askTwoPrivate(cur.id, it))
    } else emptyList()
    val others = servers.filter { it.id != cur?.id }.flatMap { s ->
        val st = fleetStates[s.id]?.takeIf { it.error == null && it.server == s } ?: return@flatMap emptyList()
        if (fleet?.herdr(s.id)?.connectionIdentity == null) return@flatMap emptyList()
        st.panes.map { AskTwoPaneState(s.id, s.label, it, it.status, askTwoPrivate(s.id, it)) }
    }
    return here + others
}

/**
 * hd232-ask-two step 2: queues [question] once on each side. The session starts with both sides
 * waiting; each side's row waits in the message queue for its pane to be idle with no question,
 * draft or unconfirmed send, and only then goes. Nothing is typed by this page itself.
 */
internal fun AppViewModel.askTwoSend(question: String, a: AskTwoPick, b: AskTwoPick): AskTwoSession? {
    if (question.isBlank() || !askTwoValid(a, b)) return null
    if (listOf(a, b).any { askTwoPrivate(it.serverId, it.pane) != false }) return null
    val id = Challenges.newId()
    val text = "${question.trim()}\n\n${askTwoMarker(id)}"
    fun side(p: AskTwoPick) = AskTwoSide(p.serverId, p.serverLabel, p.pane.id, p.pane.tabName)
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
    if (askTwoRow(s.serverId, s.paneId, askTwoMarker(id)) != null) return askTwoRefresh(cur)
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

/** A side held back, so its line offers its chat: its server is not open, its row wants a tap, or the pane has a question or a draft. */
internal fun AppViewModel.askTwoHeldFor(side: AskTwoSide): Boolean {
    if (side.note != null) return true
    val pane = paneOn(side.serverId, side.paneId) ?: return false
    if (pane.status == Status.NEEDS_YOU) return true
    return side.serverId != current?.id || pane.id in paneDrafts
}

/** The queued row carrying [marker] to [serverId]/[paneId], if it is still waiting. */
private fun AppViewModel.askTwoRow(serverId: String, paneId: String, marker: String) =
    queued.firstOrNull { it.serverId == serverId && it.paneId == paneId && it.text.trimEnd().endsWith(marker) }

/** Polls each side without an answer yet, and the compare once asked. */
internal suspend fun AppViewModel.askTwoPoll(session: AskTwoSession, now: Long = System.currentTimeMillis()) {
    askTwoRefresh(session)
    val cur = askTwoLive[session.id] ?: return
    cur.sides.forEachIndexed { i, side ->
        if (side.answer != null) return@forEachIndexed
        val key = "${session.id}/$i"
        if (now - (askTwoReadAt[key] ?: 0) < askTwoReadMs) return@forEachIndexed
        askTwoReadAt[key] = now
        val answer = askTwoSettled(key, askTwoReadAnswer(side.serverId, side.paneId, askTwoMarker(session.id))) ?: return@forEachIndexed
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
    val answer = askTwoSettled(key, askTwoReadAnswer(cmp.serverId, cmp.paneId, askTwoCompareMarker(session.id))) ?: return
    askTwoUpdate(session.id) { live ->
        val c = live.compare ?: return@askTwoUpdate live
        if (c.answer != null) return@askTwoUpdate live
        live.withCompare { it?.copy(answer = answer, state = AskTwoSideState.ANSWERED, note = null) }
    }
}

/**
 * [read] once two reads in a row gave the same words. The pane's status is a few seconds old, so right after the
 * agent's first sentence it can still say idle, and that sentence is not the answer.
 */
private fun AppViewModel.askTwoSettled(key: String, read: String?): String? {
    val before = if (read == null) askTwoRead.remove(key) else askTwoRead.put(key, read)
    return read?.takeIf { it == before }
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
    /** Throws when they can't be read now, so that nothing shorter is written over them. */
    fun get(): List<AskTwoSession> {
        val found = list(read(INDEX)).mapNotNull { id -> read(ONE + id)?.let(::one) }
        return found.ifEmpty { list(read(LEGACY)).mapNotNull(::one) }
    }

    private fun one(json: String): AskTwoSession? = runCatching { askTwoFromJson(json) }.getOrNull()
    private fun list(json: String?): List<String> =
        runCatching { JSONArray(json ?: "[]").let { a -> (0 until a.length()).map(a::getString) } }.getOrDefault(emptyList())

    fun put(sessions: List<AskTwoSession>) {
        val kept = sessions.sortedByDescending { it.at }.take(ASK_TWO_KEPT)
        val ids = kept.map { it.id }
        val old = list(read(INDEX))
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
        askTwoStoreMutex.withLock {
            // The phone's key store is locked or silent: what is kept stays as it is, and the next op tries again.
            try { op(askTwoStore) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                com.billmongan.herdrdroid.diag.DiagLog.log("asktwo", "the kept pairs can't be read or saved now (${e.javaClass.simpleName})")
            }
        }
    }
    askTwoStoreTail = next
    return next
}

/** Loads the kept pairs, once. The screen reads [askTwoHistory], never sealed storage. */
internal fun AppViewModel.askTwoEnsureHistory() {
    if (askTwoHistoryLoaded) return
    askTwoHistoryLoaded = true
    askTwoHistoryLoad = askTwoStoreOp { store ->
        val kept = try { store.get() } catch (e: Exception) { askTwoHistoryLoaded = false; throw e }
        askTwoHistory.value = (askTwoHistory.value + kept.filter { k -> askTwoHistory.value.none { it.id == k.id } })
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
            val base = runCatching { askTwoStore.get() }.getOrDefault(emptyList())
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

/** Deletes a pair: off the screen, out of the kept five, and what has not gone yet is not sent. */
internal fun AppViewModel.askTwoClose(id: String) {
    askTwoLive.remove(id)
    askTwoLocks.remove(id)
    askTwoReadAt.keys.removeIf { it == id || it.startsWith("$id/") }
    askTwoRead.keys.removeIf { it.startsWith("$id/") }
    // A question that is still waiting is not asked any more; one on its way can't be called back.
    queued.filter { !it.leaving && ASK_TWO_MARKED.find(it.text)?.groupValues?.get(1) == id }.forEach { leaveQueue(it.id) }
    askTwoHistory.value = askTwoHistory.value.filter { it.id != id }
    askTwoStoreOp { store ->
        store.put(store.get().filter { it.id != id })
        askTwoHistory.value = askTwoHistory.value.filter { it.id != id }
    }
}

/** A deleted server takes its pairs along. */
internal fun AppViewModel.askTwoForget(serverId: String) {
    fun on(s: AskTwoSession) = s.compare?.serverId == serverId || s.sides.any { it.serverId == serverId }
    askTwoPrivacy.remove(serverId)
    (askTwoLive.values + askTwoHistory.value).filter(::on).map { it.id }.distinct().forEach(::askTwoClose)
    // Those kept from an earlier run may not be loaded.
    askTwoStoreOp { store ->
        val all = store.get()
        if (all.any(::on)) store.put(all.filterNot(::on))
    }
}

private fun AppViewModel.askTwoKeepSync(session: AskTwoSession) {
    askTwoHistory.value = (listOf(session) + askTwoHistory.value.filter { it.id != session.id }).take(ASK_TWO_KEPT)
    askTwoStoreOp { store ->
        val merged = (listOf(session) + store.get().filter { it.id != session.id }).take(ASK_TWO_KEPT)
        store.put(merged)
        askTwoHistory.value = merged
    }
}

/** What one line shows. */
private data class AskTwoLine(val state: AskTwoSideState, val note: String?)

/**
 * The line of a question that has no answer yet, from its queued row, whether it went ([askTwoRowLeft]) and what the
 * pane does now. It says "Not sent" only when the row is gone and never went, so Ask again can't ask twice.
 */
private fun AppViewModel.askTwoLine(serverId: String, serverLabel: String, paneId: String, marker: String, state: AskTwoSideState, note: String?, sent: Boolean): AskTwoLine {
    val row = askTwoRow(serverId, paneId, marker)
    if (row != null) return when {
        row.mayHaveSent -> AskTwoLine(AskTwoSideState.UNCERTAIN, row.note ?: "It may have reached the agent. Check its chat.")
        serverId != current?.id -> AskTwoLine(AskTwoSideState.WAITING, "It goes when you open $serverLabel.")
        else -> AskTwoLine(AskTwoSideState.WAITING, row.note)
    }
    if (sent) {
        if (clientFor(serverId)?.connectionIdentity == null) return AskTwoLine(state, "Not connected.")
        val pane = paneOn(serverId, paneId) ?: return AskTwoLine(AskTwoSideState.SENT, "The pane closed before it answered.")
        return AskTwoLine(askTwoSideState(answered = false, error = null, sent = true, status = shownStatus(pane, serverId)).first, null)
    }
    if (state == AskTwoSideState.FAILED || state == AskTwoSideState.UNCERTAIN) return AskTwoLine(state, note)
    return AskTwoLine(AskTwoSideState.FAILED, null)
}

/** Re-reads the line of each side and of the compare; an answer stays. */
internal fun AppViewModel.askTwoRefresh(session: AskTwoSession) = askTwoUpdate(session.id) { live ->
    var next = live
    live.sides.forEachIndexed { i, s ->
        if (s.answer == null) {
            val line = askTwoLine(s.serverId, s.serverLabel, s.paneId, askTwoMarker(live.id), s.state, s.note, s.sent)
            next = next.withSide(i) { it.copy(state = line.state, note = line.note) }
        }
    }
    live.compare?.takeIf { it.answer == null }?.let { c ->
        val line = askTwoLine(c.serverId, c.serverLabel, c.paneId, askTwoCompareMarker(live.id), c.state, c.note, c.sent)
        next = next.withCompare { it?.copy(state = line.state, note = line.note) }
    }
    next
}

private val ASK_TWO_MARKED = Regex("""ASK TWO (\S+)( COMPARE)?\s*$""")

/**
 * The message queue let [row] go. When it was on its way it was delivered, and its line says so from here on: the page
 * looks only every few seconds and may be closed. One that may have gone stays uncertain. Any other was not sent.
 */
internal fun AppViewModel.askTwoRowLeft(row: AppViewModel.QueuedPrompt) {
    if (!row.leaving && !row.mayHaveSent) return
    val (id, compare) = ASK_TWO_MARKED.find(row.text)?.destructured ?: return
    val state = if (row.leaving) AskTwoSideState.SENT else AskTwoSideState.UNCERTAIN
    fun went(s: AskTwoSession): AskTwoSession = if (compare.isNotEmpty()) s.withCompare { c ->
        if (c == null || c.answer != null || c.sent || c.paneId != row.paneId || c.serverId != row.serverId) c
        else c.copy(sent = row.leaving, state = state, note = null)
    } else s.copy(sides = s.sides.map {
        if (it.answer != null || it.sent || it.paneId != row.paneId || it.serverId != row.serverId) it
        else it.copy(sent = row.leaving, state = state, note = null)
    })
    if (askTwoLive.containsKey(id)) return askTwoUpdate(id, ::went)
    // Kept from before the app was restarted.
    askTwoStoreOp { store ->
        val all = store.get().map { if (it.id == id) went(it) else it }
        store.put(all)
        askTwoHistory.value = all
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
    if (askTwoPrivate(serverId, pane) != false) return null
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
    if (pick.note != null || askTwoPrivate(pick.serverId, pick.pane) != false) return null
    cur.compare?.let { if (it.state != AskTwoSideState.FAILED) return it }
    val c = AskTwoCompare(pick.serverId, pick.serverLabel, pick.pane.id, pick.pane.tabName)
    askTwoUpdate(cur.id) { live -> live.withCompare { c } }
    val text = askTwoCompareMessage(cur.id, cur.question, a.agentName, a.answer!!, b.agentName, b.answer!!)
    val started = paneOn(c.serverId, c.paneId)?.takeIf { it.agent != null }
    val ok = if (c.serverId == current?.id) enqueue(c.paneId, text)
    else enqueue(c.paneId, text, onServer = c.serverId, startedPane = started)
    if (!ok) askTwoUpdate(cur.id) { live ->
        val t = live.compare ?: return@askTwoUpdate live
        if (t.answer != null) return@askTwoUpdate live
        live.withCompare { it?.copy(state = AskTwoSideState.FAILED, note = "could not be queued") }
    }
    return askTwoLive[cur.id]?.compare
}
