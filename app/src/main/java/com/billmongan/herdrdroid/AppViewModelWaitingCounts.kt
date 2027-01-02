package com.billmongan.herdrdroid

import android.app.Application
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.LogQuestionState
import com.billmongan.herdrdroid.herdr.Occupant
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
    val entries = visibleQuestions().filter { submissionStatus(it.source.serverId, it.source.pane) == null && it.source.serverId == serverId && it.state != EntryState.ANSWERED }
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
    val entries = visibleQuestions().filter { submissionStatus(it.source.serverId, it.source.pane) == null && it.state != com.billmongan.herdrdroid.questions.EntryState.ANSWERED && !mine(it.source.serverId, it.source.pane.id) }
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

/** A final tap covers just this pane occupant and this question until a fresh read supersedes it. */
internal fun AppViewModel.submissionStatus(server: String?, pane: Pane): Status? {
    if (server == null || pane.status != Status.NEEDS_YOU || locked) return null
    val key = server to pane.id
    val held = heldAnswers[key]
    val plan = questionRuns[key]?.plan
    val sent = submittedQuestions[key]
    if (held == null && plan?.submitting != true && sent == null) return null
    if (!serverLive(server)) return null
    val entry = questionsFeed.entries.firstOrNull { it.source.serverId == server && it.source.pane.id == pane.id &&
        it.state != EntryState.ANSWERED }
    val live = entry?.prompt
    val covers = when {
        held != null -> held.phase == AnswerPhase.SENDING && held.pane.sameCardOccupant(pane) && held.endsDialog() &&
            (live == null || submittingCard(server, pane, live)) &&
            (entry == null || held.questionGeneration == null || entry.generation == held.questionGeneration)
        plan?.submitting == true -> plan.binding.getOrNull(1) == Occupant.of(pane) &&
            (logQuestionState(server, pane.id, pane.agent) as? LogQuestionState.Open)?.question == plan.ask &&
            (live == null || live.claudeAsk && live.shownParts().tabs.map { it.title } == plan.binding.getOrNull(2))
        sent != null -> sent.pane.sameCardOccupant(pane) && (live == null || sameAsk(sent.prompt, live))
        else -> false
    }
    if (!covers) return null
    val list = if (server == current?.id) panes else fleetStates[server]?.panes ?: serverPanes[server].orEmpty()
    if (waiting.lineOf(server, pane, list) != null || waiting.messages().any { it.serverId == server && it.paneId == pane.id } ||
        prose.of(server, pane) != null) return null
    return Status.WORKING
}
