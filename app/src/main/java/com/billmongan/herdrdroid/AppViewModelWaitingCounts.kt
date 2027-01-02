package com.billmongan.herdrdroid

import android.app.Application
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.notify.WidgetState
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.Waiting
import com.billmongan.herdrdroid.questions.bangCardsWaiting
import com.billmongan.herdrdroid.questions.bangCardsShown
import com.billmongan.herdrdroid.questions.bangRun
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
    val blocked = sessions().count { it.server.id == serverId && !it.pane.isProbe && countsTerminalWait(it) }
    val bang = if (onOpen) bangCardsWaiting() else 0
    return (blocked - entries.size).coerceAtLeast(0) + distinctWaitingRows(rows, current?.id).size + bang +
        waiting.listed().count { it.serverId == serverId } +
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

/** A gateway wait can promote a finished Hermes session in the drawer. Its terminal has no question to read. */
internal fun AppViewModel.Session.waitsOnTerminal() = status == Status.NEEDS_YOU &&
    !(pane.agent == "hermes" && pane.status != Status.NEEDS_YOU)

// While the feed is reading Muse, its entries decide when the wait counts. With the
// feed closed there is no reader, so keep the server badge for an unattended pane.
private fun AppViewModel.countsTerminalWait(session: AppViewModel.Session) =
    session.waitsOnTerminal() && !feedbackOnly(session.server.id, session.pane) && (!questionsFeed.visible || !session.pane.agent.equals("muse", true) ||
        questionsFeed.entries.any { it.source.serverId == session.server.id && it.source.pane.id == session.pane.id &&
            it.state != EntryState.ANSWERED })

internal fun AppViewModel.countWaiting(own: com.billmongan.herdrdroid.ui.ChatOwn?): Int {
    fun mine(server: String, pane: String) = own?.pane(server, pane) == true
    val entries = visibleQuestions().filter { it.state != com.billmongan.herdrdroid.questions.EntryState.ANSWERED && !mine(it.source.serverId, it.source.pane.id) }
    val rows = buildList<Waiting> {
        entries.forEach { add(Waiting.Question(it)) }
        hermesPromptCards.filterNot { own?.draws(it.key.sessionId, it.key.promptId) == true }
            .forEach { add(Waiting.Hermes(it)) }
        additionalGatewayPrompts.filterNot { own?.draws(it.sessionId, it.promptId) == true }
            .forEach { add(Waiting.Gateway(it, 0L)) }
    }
    val blocked = sessions().count { !it.pane.isProbe && countsTerminalWait(it) && !mine(it.server.id, it.pane.id) }
    return (blocked - entries.size).coerceAtLeast(0) + distinctWaitingRows(rows, current?.id).size +
        bangCardsShown().count { !bangRun(it).tapped && !mine(it.serverId, it.paneId) } +
        waiting.count(own)
}
