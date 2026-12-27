package com.billmongan.herdrdroid

import android.app.Application
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.notify.WidgetState
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.Waiting
import com.billmongan.herdrdroid.questions.bangCardsShown
import com.billmongan.herdrdroid.questions.distinctWaitingRows
import com.billmongan.herdrdroid.store.AppPrefs

/**
 * 2.3.7 (hd237-needs-you): keeps widget, quick-settings tile, and waiting summary notification counts
 * equal to [AppViewModel.openQuestionCount], including approval queue requests, stuck messages,
 * commands, and Hermes prompts across all connected servers.
 */
internal fun AppViewModel.serverWaitingCount(serverId: String): Int {
    val onOpen = serverId == current?.id
    val entries = visibleQuestions().filter { it.source.serverId == serverId && it.state != EntryState.ANSWERED }
    val rows = buildList<Waiting> {
        entries.forEach { add(Waiting.Question(it)) }
        if (onOpen) {
            hermesPromptCards.forEach { add(Waiting.Hermes(it)) }
            additionalGatewayPrompts.forEach { add(Waiting.Gateway(it, 0L)) }
        }
    }
    val blocked = sessions().count { it.server.id == serverId && !it.pane.isProbe && it.status == Status.NEEDS_YOU }
    val bang = if (onOpen) bangCardsShown().count { !bangRun(it).tapped } else 0
    return (blocked - entries.size).coerceAtLeast(0) + distinctWaitingRows(rows, current?.id).size + bang +
        waiting.open().count { it.serverId == serverId } +
        waiting.messages().count { it.serverId == serverId } +
        prose.open().count { it.serverId == serverId }
}

internal fun AppViewModel.extraWaitingForWidget(serverId: String, paneWaitingCount: Int): Int =
    (serverWaitingCount(serverId) - paneWaitingCount).coerceAtLeast(0)

internal fun AppViewModel.syncWidgetWaitingCounts() {
    val app = getApplication<Application>()
    val prefs = AppPrefs(app)
    val before = WidgetState.read(prefs.widgetState)
    if (before.servers.isEmpty()) return
    val updated = before.servers.mapValues { (id, server) ->
        val extra = extraWaitingForWidget(id, server.waiting.size)
        if (extra == server.extra) server else server.copy(extra = extra)
    }
    if (updated != before.servers) {
        prefs.widgetState = before.copy(servers = updated).save()
    }
}
