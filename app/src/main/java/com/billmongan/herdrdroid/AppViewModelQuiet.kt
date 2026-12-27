package com.billmongan.herdrdroid

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.away.over
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.redactCommandText
import com.billmongan.herdrdroid.notify.AlertRules
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.notify.QuietSummary
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.ui.cardLine
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** 2.2.33: which finished turns, errors and failed sends sound, and which only join the quiet summary. */
internal object Follows {
    /** An agent stays "done" this long before it counts as finished: some pause between two turns. */
    const val SETTLE_MS = 5_000L

    /** One agent in one terminal, so a pane id used again later is not followed. */
    fun key(serverId: String, p: Pane) = listOf(serverId, p.id, p.terminalId.orEmpty(), p.agent.orEmpty()).joinToString("|")
    fun has(prefs: AppPrefs, serverId: String, p: Pane) = key(serverId, p) in prefs.followed

    fun set(prefs: AppPrefs, serverId: String, p: Pane, on: Boolean) {
        val k = key(serverId, p)
        prefs.followed = if (on) prefs.followed + k else prefs.followed - k
    }
}

/** The finishes that wait to settle, one for each pane, and the agent each pane was last seen with. */
internal class Finishes {
    val jobs = HashMap<Pair<String, String>, Job>()
    val who = HashMap<Pair<String, String>, String>()
}

/**
 * A watched agent stopped working: an error or a followed agent alerts, anything else is a quiet line. It counts once
 * the same agent has not worked again for [Follows.SETTLE_MS].
 */
internal fun AppViewModel.noteFinish(serverId: String, serverLabel: String, p: Pane, before: Status?, client: () -> Herdr?) {
    // hd236-gone-elsewhere: herdr kept a blocked status after the question was answered elsewhere. The list
    // just proved the settled screen asks nothing, so its alert goes too; the next real change may raise it again.
    if (p.status == Status.NEEDS_YOU && p.openCodeStaleBlock && Notify.isShowing(getApplication(), serverId, p.id)) {
        Notify.clear(getApplication(), serverId, p.id)
    }
    val key = serverId to p.id
    val who = Follows.key(serverId, p)
    val replaced = finishes.who.put(key, who).let { it != null && it != who }
    if (replaced || p.status == Status.WORKING || p.status == Status.NEEDS_YOU) finishes.jobs.remove(key)?.cancel()
    if (replaced || before != Status.WORKING || !p.status.over || p.agent == null) return
    val ended = away.ending(serverId, p)
    val h = client()
    val connection = h?.connectionIdentity
    finishes.jobs[key] = viewModelScope.launch {
        delay(Follows.SETTLE_MS)
        // After a reconnect the pane id may belong to something else, so nothing is read, said or used up.
        fun over() = watching && lastStatus[key]?.over == true && finishes.who[key] == who && !probePane(serverId, p.id) &&
            h === client() && h?.connectionIdentity === connection
        if (!over()) return@launch
        val app = getApplication<Application>()
        val prefs = AppPrefs(app)
        val text = runCatching { h?.read(p.id, NOTIFY_READ_LINES, preserveGlyphs = true, expectedConnection = connection) }.getOrNull().orEmpty()
        ensureActive()
        if (!over()) return@launch
        val followed = Follows.has(prefs, serverId, p)
        if (followed) Follows.set(prefs, serverId, p, false)
        val error = com.billmongan.herdrdroid.herdr.agentErrorNotice(text, p.agent, p.agentName)
        ended(error?.summary, lastLine(text, p.agent))
        if (error == null) prose.read(serverId, p, text)
        val asks = prose.of(serverId, p)?.takeIf { !it.moved }
        if (paneOnScreen(serverId, p.id)) return@launch
        when {
            error != null -> if (!errorAcknowledged(serverId, p, error)) Notify.agentError(app, serverId, serverLabel, p.id, p.agentName, error.summary)
            followed -> Notify.done(app, serverId, serverLabel, p.id, p.agentName,
                asks?.let { com.billmongan.herdrdroid.herdr.redactCommandText(it.line()) } ?: lastLine(text, p.agent))
            !foreground -> QuietSummary.add(app, "done|$serverId|${p.id}",
                listOf(p.agentName + if (asks != null) " is waiting on you: question" else " finished", p.folder, serverLabel).filter { it.isNotBlank() }.joinToString(" · "))
        }
    }
}

/** The last line the agent printed, without its footer, with secrets masked. */
internal fun lastLine(text: String, agent: String?): String = text.lines().asReversed()
    .filter { com.billmongan.herdrdroid.herdr.footerModel(agent, it) == null }
    .firstNotNullOfOrNull { cardLine(it).ifBlank { null } }?.let(::redactCommandText).orEmpty()

/** A message or answer that failed while the app is behind. In front, the chat's own note says it. */
internal fun AppViewModel.alertFailedSend(serverId: String, paneId: String, text: String) {
    if (foreground || !AlertRules.failedSend(text)) return
    val server = servers.firstOrNull { it.id == serverId } ?: return
    away.sendFailed(serverId, server.label, paneId, com.billmongan.herdrdroid.herdr.redactCommandText(text))
    if (!watching) return
    Notify.sendFailed(getApplication(), serverId, server.label, paneId, text)
}

/**
 * [pane], "server, pane", came on screen: its chat and its terminal both show the note about a failed send. After
 * Android ended the app that note is gone, and the alert is all that is left of it.
 */
internal fun AppViewModel.failedSendSeen(pane: Pair<String, String>) {
    if (sendNotices.any { it.serverId == pane.first && it.paneId == pane.second }) Notify.clearSendFailed(getApplication(), pane.first, pane.second)
}

/** Back in front: the agent list says what the quiet summary said. A failed send stays until its own pane is on screen. */
internal fun AppViewModel.quietReturn() {
    away.returned()
    QuietSummary.clear(getApplication())
}
