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
import kotlinx.coroutines.delay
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

/** A watched agent stopped working: an error or a followed agent alerts, anything else is a quiet line. */
internal fun AppViewModel.noteFinish(serverId: String, serverLabel: String, p: Pane, before: Status?, client: () -> Herdr?) {
    if (before != Status.WORKING || !p.status.over || p.agent == null) return
    viewModelScope.launch {
        delay(Follows.SETTLE_MS)
        val key = serverId to p.id
        if (!watching || lastStatus[key]?.over != true || probePane(serverId, p.id)) return@launch
        val app = getApplication<Application>()
        val prefs = AppPrefs(app)
        val text = runCatching { client()?.read(p.id, NOTIFY_READ_LINES, preserveGlyphs = true) }.getOrNull().orEmpty()
        if (lastStatus[key]?.over != true) return@launch
        val followed = Follows.has(prefs, serverId, p)
        if (followed) Follows.set(prefs, serverId, p, false)
        if (paneOnScreen(serverId, p.id)) return@launch
        val error = com.billmongan.herdrdroid.herdr.agentErrorNotice(text, p.agent, p.agentName)
        away.ended(serverId, p.id, error?.summary, lastLine(text, p.agent))
        when {
            error != null -> if (!errorAcknowledged(serverId, p, error)) Notify.agentError(app, serverId, serverLabel, p.id, p.agentName, error.summary)
            followed -> Notify.done(app, serverId, serverLabel, p.id, p.agentName, lastLine(text, p.agent))
            !foreground -> QuietSummary.add(app, "done|$serverId|${p.id}",
                listOf(p.agentName + " finished", p.folder, serverLabel).filter { it.isNotBlank() }.joinToString(" · "))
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

/** Back in front: what the quiet summary and the failed-send alerts said is on screen now. */
internal fun AppViewModel.quietReturn() {
    away.returned()
    QuietSummary.clear(getApplication())
    Notify.clearSendFailed(getApplication())
}
