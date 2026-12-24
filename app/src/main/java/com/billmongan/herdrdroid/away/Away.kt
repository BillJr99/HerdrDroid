package com.billmongan.herdrdroid.away

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.agentErrorNotice
import com.billmongan.herdrdroid.herdr.redactCommandText
import com.billmongan.herdrdroid.lastLine
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.transcript.TranscriptRead
import com.billmongan.herdrdroid.ui.cardLine
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * 2.2.33: keeps the [AwayLog] while the app is away and makes the card for your return. It asks no model: everything
 * comes from the pane lists, the agents' screens and the times in their logs.
 */
internal class Away(private val vm: AppViewModel) {
    /** The phone's clock; tests set their own. */
    internal var now: () -> Long = System::currentTimeMillis
    private val prefs = AppPrefs(vm.getApplication())

    /** Each server's last complete list, also while the app is in front: what leaving starts from. */
    private val latest = HashMap<String, AwayServer>()
    // A log left open is from before Android ended the app: the comparison goes on from there. One that ended between
    // your return and its card counts as still away, so the next start makes the card.
    private var log = AwayLog.read(prefs.awayLog).copy(back = 0)
    private var savedAt = 0L
    private var pending by mutableStateOf(emptySet<String>())
    private var job: Job? = null

    var card by mutableStateOf(readAwaySummary(prefs.awayCard))
        private set

    // ---- 2.3.2: what the Summary page lists as finished, and as stopped on an error ----

    /** Each agent's newest finish, from every pane list, in front or behind. Its words stay in memory, like the card's. */
    var done by mutableStateOf(readDone(prefs.summaryDone))
        private set
    /** When "Mark as read" was last tapped; 0 for never. */
    var readAt by mutableStateOf(prefs.summaryRead)
        private set
    /** When each server's last complete list came. */
    var news by mutableStateOf(readNews(prefs.summaryNews))
        private set
    private var newsSavedAt = 0L

    init { note(card?.events.orEmpty()) }

    private fun keepDone(next: List<AwayEvent>) {
        if (next == done) return
        done = next
        prefs.summaryDone = saveEvents(next).toString()
    }

    private fun note(events: List<AwayEvent>) {
        val working = events.filter { latest[it.serverId]?.panes?.get(it.paneId)?.status == Status.WORKING }.toSet()
        keepDone(done.noting(events - working, readAt, now()))
    }

    /** [prev] is the server's list before this one, or null for its first. */
    private fun summarySeen(serverId: String, label: String, panes: List<Pane>, prev: AwayServer?) {
        val working = panes.filter { it.status == Status.WORKING }.mapTo(HashSet()) { it.id }
        keepDone(done.filterNot { it.serverId == serverId && it.paneId in working })
        if (prev != null) note(AwayLog(left = prev.readAt, servers = mapOf(serverId to prev)).read(serverId, label, panes, now()).events)
        val fresh = serverId !in news
        news = news + (serverId to now())
        if (fresh || now() - newsSavedAt >= SAVE_MS) saveNews()
        saveCounts()
    }

    private fun saveNews() {
        prefs.summaryNews = JSONObject(news).toString()
        newsSavedAt = now()
    }

    /** A removed server leaves no names or labels on the phone. */
    fun forget(serverId: String) {
        latest.remove(serverId)
        keepDone(done.filterNot { it.serverId == serverId })
        news = news - serverId
        saveNews()
    }

    fun markRead() {
        readAt = now()
        prefs.summaryRead = readAt
        keepDone(done.filterNot { it.kind == AwayKind.FINISHED })
        saveCounts()
    }

    /** What the morning notification says: the three counts and when they were true. Nothing while locked, which hides them. */
    fun saveCounts() {
        if (!prefs.morningOn || vm.locked) return
        val at = news.values.maxOrNull() ?: return
        val s = vm.summary(now())
        prefs.morningCounts = SummaryCounts(s.waitingCount, s.stuck.size, s.finished.size, at).save()
    }

    /** 2.3.0: when you left, of the last summary you opened. */
    private var seen by mutableStateOf(prefs.awaySeen)
    val unread get() = card?.let { it.left != seen } == true

    fun opened() {
        val left = card?.left ?: return
        seen = left
        prefs.awaySeen = left
    }

    private fun keep(next: AwayLog) {
        val changed = next.events != log.events || next.left != log.left || next.back != log.back
        log = next
        // The time of a list that brought nothing new is written only now and then; an older one claims less, not more.
        if (changed || now() - savedAt >= SAVE_MS) { prefs.awayLog = next.save(); savedAt = now() }
    }

    /** Ends the card being made and every look for it. */
    private fun stop() {
        job?.cancel()
        looks.values.forEach { it.cancel() }
        looks.clear()
    }

    fun left() {
        stop()
        saveNews()
        saveCounts()
        // Left again before every server was read: the first leave still counts for them.
        val unread = log.servers.filterKeys { it in pending }
        keep(if (unread.isEmpty()) AwayLog(left = now(), servers = latest.toMap()) else AwayLog(log.left, 0, latest + unread, log.events))
        pending = emptySet()
    }

    fun returned() {
        if (!log.away) return
        if (now() - log.left < MIN_AWAY_MS) return keep(AwayLog())
        keep(log.copy(back = now()))
        put(null)
        pending = log.servers.keys.filterTo(HashSet()) { id -> vm.servers.any { it.id == id } }
        job = vm.viewModelScope.launch {
            snapshotFlow { vm.locked }.first { !it }
            withTimeoutOrNull(WAIT_MS) { snapshotFlow { pending }.first { it.isEmpty() } }
            show()
        }
    }

    /** Every pane list of every server comes through here. A partial one proves nothing about the panes it left out. */
    fun seen(serverId: String, label: String, panes: List<Pane>, complete: Boolean, client: () -> Herdr?) {
        // A turn that ends after the first list since your return is not part of the time away.
        if (log.away || serverId in pending && serverId !in looks) within[serverId] = log.left else within -= serverId
        for (p in panes) if (p.status == Status.WORKING || p.status == Status.NEEDS_YOU) turns.merge(serverId to p.id, 1, Int::plus)
        if (!complete) return
        val prev = latest[serverId] ?: log.servers[serverId]
        latest[serverId] = AwayLog.snapshot(label, panes, now())
        summarySeen(serverId, label, panes, prev)
        val was = log.servers[serverId]
        if (log.away) keep(log.read(serverId, label, panes, now()))
        else if (log.back > 0 && serverId in pending && was != null && serverId !in looks) {
            keep(log.read(serverId, label, panes, now()))
            val gap = log.servers.getValue(serverId).readAt - was.readAt > AwayLog.GAP_MS
            val look = vm.viewModelScope.launch(start = CoroutineStart.LAZY) {
                if (gap) withTimeoutOrNull(LOOK_MS) { look(serverId, label, panes, was, client) }
                looks -= serverId
                pending = pending - serverId
                // It came after the card did.
                if (job?.isActive != true) show()
            }
            looks[serverId] = look
            look.start()
        }
    }

    /** Grows with every list that has the pane at work, so one that worked and ended again during a read is noticed. */
    private val turns = HashMap<Pair<String, String>, Int>()

    /** The looks under way, by server. */
    private val looks = HashMap<String, Job>()

    /** The servers whose newest list belongs to a time away, and when that began. */
    private val within = HashMap<String, Long>()

    /**
     * After a gap the lists show only the two ends. The log gives the time of the last output, so a turn that began and
     * ended in the gap is found too, and the screen says whether it ended on an error.
     */
    private suspend fun look(serverId: String, label: String, panes: List<Pane>, was: AwayServer, client: () -> Herdr?) {
        val h = client() ?: return
        fun told(p: Pane) = log.told(serverId, p.id, p.who)
        val connection = h.connectionIdentity
        val before = turns.toMap()
        val over = panes.filter { it.counts && it.status.over }.sortedBy { told(it)?.kind != AwayKind.FINISHED }.take(LOOK_AT)
        for (p in over) {
            // What was read is about this agent's last turn only while it is still there, on the same connection, and
            // has not started another.
            fun same() = latest[serverId]?.panes?.get(p.id)?.let { it.who == p.who && it.status.over } == true &&
                turns[serverId to p.id] == before[serverId to p.id] && h === client() && (connection == null || h.connectionIdentity === connection)
            if (!same()) continue
            val read = runCatching { h.transcript(p, "", vm.transcriptScript) }.getOrNull()
            currentCoroutineContext().ensureActive()
            val at = read?.let { endOf(it, now()) }?.takeIf { it > was.readAt && it <= log.back }
            val event = told(p)
            if (at == null && event?.kind != AwayKind.FINISHED) continue
            val screen = runCatching { h.read(p.id, 80, preserveGlyphs = true, expectedConnection = connection) }.getOrNull().orEmpty()
            currentCoroutineContext().ensureActive()
            if (!same()) continue
            val error = agentErrorNotice(screen, p.agent, p.agentName)
            keep(log.add(AwayEvent(
                if (error != null) AwayKind.FAILED else AwayKind.FINISHED, serverId, label, p.id, p.agentName,
                at ?: was.readAt, if (at != null) AwayWhen.EXACT else AwayWhen.AFTER,
                error?.summary ?: read?.let(::saidFirst) ?: lastLine(screen, p.agent), who = p.who,
            )))
        }
    }

    /**
     * For a turn that ended in the list [seen] just took: what to call with its error or its last line once its screen
     * was read. By then the card may be up, so the finish is looked for there too.
     */
    fun ending(serverId: String, p: Pane): (error: String?, line: String) -> Unit {
        val left = within[serverId]
        return { error, line ->
            fun List<AwayEvent>.told() = map { e ->
                if (e.kind != AwayKind.FINISHED || e.serverId != serverId || e.paneId != p.id || e.who != p.who) e
                else if (error != null) e.copy(kind = AwayKind.FAILED, text = error) else e.copy(text = line)
            }
            keepDone(done.told())
            if (log.left == left) keep(log.copy(events = log.events.told()))
            card?.takeIf { it.left == left }?.let { put(it.copy(events = it.events.told().ordered())) }
        }
    }

    fun sendFailed(serverId: String, label: String, paneId: String, text: String) {
        if (!log.away) return
        val pane = log.servers[serverId]?.panes?.get(paneId)
        val name = pane?.name ?: vm.sessions().firstOrNull { it.server.id == serverId && it.pane.id == paneId }?.pane?.agentName
        keep(log.add(AwayEvent(AwayKind.SEND_FAILED, serverId, label, paneId, name ?: "an agent", now(), AwayWhen.EXACT, text, who = pane?.who.orEmpty())))
    }

    private fun show() {
        if (log.back == 0L) return
        val known = vm.servers.mapTo(HashSet()) { it.id }
        val next = log.copy(events = log.events.filter { it.serverId in known }).summary(pending.filterTo(HashSet()) { it in known })
        // Null: the last missing server was read after all, and nothing happened there.
        put(next)
        if (pending.isEmpty()) keep(AwayLog())
    }

    private fun put(next: AwaySummary?) {
        card = next
        prefs.awayCard = next?.save().orEmpty()
        note(next?.events.orEmpty())
    }

    /** Opens the line's pane, unless another agent has it since the line was drawn. */
    fun open(e: AwayEvent): Boolean {
        val now = vm.sessions(includeShells = true).firstOrNull { it.server.id == e.serverId && it.pane.id == e.paneId }?.pane
        if (now != null && !e.isBy(now.who)) return false
        vm.switchTo(e.serverId, e.paneId)
        return true
    }

    companion object {
        const val MIN_AWAY_MS = 30 * 60_000L
        /** How long the card waits for every server before it says which one is missing. */
        const val WAIT_MS = 45_000L
        private const val LOOK_MS = 25_000L
        private const val LOOK_AT = 12
        private const val SAVE_MS = 5 * 60_000L

        /** The first line of the agent's last message in its log, with secrets masked; null when the log has none. */
        fun saidFirst(r: TranscriptRead): String? = r.items.lastOrNull { it.optString("t") == "text" }
            ?.optString("text")?.lineSequence()?.firstNotNullOfOrNull { cardLine(it).ifBlank { null } }?.let(::redactCommandText)

        /** When the agent last wrote something, on the phone's clock; null without a time, or when the last word was yours. */
        fun endOf(r: TranscriptRead, now: Long): Long? {
            val last = r.items.lastOrNull { it.optString("t") != "note" }?.takeIf { r.ok && it.optString("t") != "user" } ?: return null
            val at = last.optLong("ts").takeIf { it > 0 } ?: last.optLong("at").takeIf { it > 0 } ?: return null
            return if (r.hostNow > 0) minOf(now, at + now - r.hostNow) else at
        }
    }
}
