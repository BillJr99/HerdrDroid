package com.billmongan.herdrdroid.away

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.agentErrorNotice
import com.billmongan.herdrdroid.lastLine
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.transcript.TranscriptRead
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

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
    // A log left open is from before Android ended the app: the comparison goes on from there.
    private var log = AwayLog.read(prefs.awayLog).takeIf { it.away } ?: AwayLog()
    private var savedAt = 0L
    private var pending by mutableStateOf(emptySet<String>())
    private var job: Job? = null

    var card by mutableStateOf(readAwaySummary(prefs.awayCard))
        private set

    private fun keep(next: AwayLog) {
        val changed = next.events != log.events || next.left != log.left || next.back != log.back
        log = next
        // The time of a list that brought nothing new is written only now and then; an older one claims less, not more.
        if (changed || now() - savedAt >= SAVE_MS) { prefs.awayLog = next.save(); savedAt = now() }
    }

    fun left() {
        job?.cancel()
        // Left again before every server was read: the first leave still counts for them.
        val unread = log.servers.filterKeys { it in pending }
        keep(if (unread.isEmpty()) AwayLog(left = now(), servers = latest.toMap()) else AwayLog(log.left, 0, latest + unread, log.events))
        pending = emptySet()
    }

    fun returned() {
        if (!log.away) return
        if (now() - log.left < MIN_AWAY_MS) return keep(AwayLog())
        keep(log.copy(back = now()))
        card = null
        prefs.awayCard = ""
        pending = log.servers.keys.filterTo(HashSet()) { id -> vm.servers.any { it.id == id } }
        job = vm.viewModelScope.launch {
            snapshotFlow { vm.locked }.first { !it }
            withTimeoutOrNull(WAIT_MS) { snapshotFlow { pending }.first { it.isEmpty() } }
            show()
        }
    }

    /** Every pane list of every server comes through here. A partial one proves nothing about the panes it left out. */
    fun seen(serverId: String, label: String, panes: List<Pane>, complete: Boolean, client: () -> Herdr?) {
        if (!complete) return
        val was = log.servers[serverId]
        if (log.away) keep(log.read(serverId, label, panes, now()))
        else if (log.back > 0 && serverId in pending && was != null && looking.add(serverId)) {
            keep(log.read(serverId, label, panes, now()))
            vm.viewModelScope.launch {
                try {
                    if (log.servers.getValue(serverId).readAt - was.readAt > AwayLog.GAP_MS)
                        withTimeoutOrNull(LOOK_MS) { look(serverId, label, panes, was, client() ?: return@withTimeoutOrNull) }
                } finally {
                    looking -= serverId
                }
                pending = pending - serverId
                // It came after the card did.
                if (job?.isActive != true) show()
            }
        }
        latest[serverId] = AwayLog.snapshot(label, panes, now())
    }

    private val looking = HashSet<String>()

    /**
     * After a gap the lists show only the two ends. The log gives the time of the last output, so a turn that began and
     * ended in the gap is found too, and the screen says whether it ended on an error.
     */
    private suspend fun look(serverId: String, label: String, panes: List<Pane>, was: AwayServer, h: Herdr) {
        fun told(p: Pane) = log.events.firstOrNull { it.serverId == serverId && it.paneId == p.id }
        val over = panes.filter { it.counts && it.status.over && told(it)?.kind != AwayKind.SEND_FAILED }
            .sortedBy { told(it)?.kind != AwayKind.FINISHED }.take(LOOK_AT)
        for (p in over) {
            if (log.away) return
            val read = runCatching { h.transcript(p, "", vm.transcriptScript) }.getOrNull()
            val at = read?.let { endOf(it, now()) }?.takeIf { it > was.readAt }
            val event = told(p)
            if (at == null && event?.kind != AwayKind.FINISHED) continue
            val screen = runCatching { h.read(p.id, 80, preserveGlyphs = true) }.getOrNull().orEmpty()
            val error = agentErrorNotice(screen, p.agent, p.agentName)
            keep(log.add(AwayEvent(
                if (error != null) AwayKind.FAILED else AwayKind.FINISHED, serverId, label, p.id, p.agentName,
                at ?: was.readAt, if (at != null) AwayWhen.EXACT else AwayWhen.AFTER, error?.summary ?: lastLine(screen, p.agent),
            )))
        }
    }

    /** A watched agent's turn has ended for good: its error or its last line, for the finish [seen] noted. */
    fun ended(serverId: String, paneId: String, error: String?, line: String) {
        val e = log.events.firstOrNull { it.serverId == serverId && it.paneId == paneId && it.kind == AwayKind.FINISHED } ?: return
        keep(log.add(if (error != null) e.copy(kind = AwayKind.FAILED, text = error) else e.copy(text = line)))
    }

    fun sendFailed(serverId: String, label: String, paneId: String, text: String) {
        if (!log.away) return
        val name = log.servers[serverId]?.panes?.get(paneId)?.name ?: vm.sessions().firstOrNull { it.server.id == serverId && it.pane.id == paneId }?.pane?.agentName
        keep(log.add(AwayEvent(AwayKind.SEND_FAILED, serverId, label, paneId, name ?: "an agent", now(), AwayWhen.EXACT, text)))
    }

    private fun show() {
        if (log.back == 0L) return
        val known = vm.servers.mapTo(HashSet()) { it.id }
        val next = log.copy(events = log.events.filter { it.serverId in known }).summary(pending.filterTo(HashSet()) { it in known }) ?: return
        card = next
        prefs.awayCard = next.save()
        if (pending.isEmpty()) keep(AwayLog())
    }

    fun dismiss() {
        card = null
        prefs.awayCard = ""
        if (!log.away) { pending = emptySet(); job?.cancel(); keep(AwayLog()) }
    }

    companion object {
        const val MIN_AWAY_MS = 30 * 60_000L
        /** How long the card waits for every server before it says which one is missing. */
        const val WAIT_MS = 45_000L
        private const val LOOK_MS = 25_000L
        private const val LOOK_AT = 12
        private const val SAVE_MS = 5 * 60_000L

        /** When the agent last wrote something, on the phone's clock; null without a time, or when the last word was yours. */
        fun endOf(r: TranscriptRead, now: Long): Long? {
            val last = r.items.lastOrNull { it.optString("t") != "note" }?.takeIf { r.ok && it.optString("t") != "user" } ?: return null
            val at = last.optLong("ts").takeIf { it > 0 } ?: last.optLong("at").takeIf { it > 0 } ?: return null
            return if (r.hostNow > 0) minOf(now, at + now - r.hostNow) else at
        }
    }
}
