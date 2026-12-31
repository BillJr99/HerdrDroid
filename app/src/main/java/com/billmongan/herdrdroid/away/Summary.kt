package com.billmongan.herdrdroid.away

import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.quotaHeldLabel
import com.billmongan.herdrdroid.paneIsPrivateForReport
import com.billmongan.herdrdroid.ui.sessionName
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import org.json.JSONArray
import org.json.JSONObject

/*
 * 2.3.2: the Summary page: what waits on you, what is stuck and what finished, on every server. It reads only what the
 * app already has: the pane lists, the Waiting on you list, quota holds and [Away]'s record of finishes.
 */

internal const val SUMMARY_DAY_MS = 24 * 60 * 60_000L
private const val SUMMARY_KEEP = 50

/** Finished since it was last marked as read, or else in the last 24 hours. */
internal fun List<AwayEvent>.finishedSince(readAt: Long, now: Long) =
    filter { it.kind == AwayKind.FINISHED && it.at > if (readAt > 0) readAt else now - SUMMARY_DAY_MS }.sortedByDescending { it.at }

/** An agent stopped on an error stays for a day, or until it works again. Marking as read is only about finishes. */
internal fun List<AwayEvent>.failedSince(now: Long) =
    filter { it.kind == AwayKind.FAILED && it.at > now - SUMMARY_DAY_MS }.sortedByDescending { it.at }

/** This record with the finishes and errors of [new]: one line for each agent, the newer one, keeping words it has. */
internal fun List<AwayEvent>.noting(new: List<AwayEvent>, readAt: Long, now: Long): List<AwayEvent> {
    val lines = LinkedHashMap<List<Any>, AwayEvent>()
    forEach { lines[it.line] = it }
    for (e in new) {
        if (e.kind != AwayKind.FINISHED && e.kind != AwayKind.FAILED) continue
        val old = lines[e.line]
        lines[e.line] = when {
            old == null -> e
            e.at < old.at -> old.copy(text = old.text.ifBlank { e.text })
            else -> e.copy(text = e.text.ifBlank { if (e.at == old.at) old.text else "" })
        }
    }
    return lines.values.filter { e ->
        if (e.kind == AwayKind.FAILED) e.at > now - SUMMARY_DAY_MS else readAt == 0L || e.at > readAt
    }.sortedByDescending { it.at }.take(SUMMARY_KEEP)
}

internal fun readDone(saved: String): List<AwayEvent> = runCatching { readEvents(JSONArray(saved)) }.getOrDefault(emptyList())

internal fun readNews(saved: String): Map<String, Long> = runCatching {
    val o = JSONObject(saved)
    o.keys().asSequence().associateWith { o.getLong(it) }
}.getOrDefault(emptyMap())

/** The three numbers of the morning notification, true at [at]. */
internal data class SummaryCounts(val waiting: Int, val stuck: Int, val finished: Int, val at: Long) {
    fun save(): String = JSONObject().put("w", waiting).put("s", stuck).put("f", finished).put("at", at).toString()

    companion object {
        fun read(saved: String): SummaryCounts? = runCatching {
            val o = JSONObject(saved)
            SummaryCounts(o.getInt("w"), o.getInt("s"), o.getInt("f"), o.getLong("at"))
        }.getOrNull()
    }
}

/** One row. [open] is null when there is nothing to open. */
internal data class SummaryLine(val text: String, val urgent: Boolean = false, val opens: String = "", val open: (() -> Unit)? = null)

/** "Alpha: claude finished at 9:40 · Done." */
internal fun awayLine(e: AwayEvent, manyServers: Boolean, clock: (Long) -> String): String {
    val time = when (e.on) {
        AwayWhen.EXACT -> (if (e.kind == AwayKind.NEEDS_YOU) " since " else " at ") + clock(e.at)
        AwayWhen.AFTER -> " some time after " + clock(e.at)
        AwayWhen.BEFORE_LEAVING -> ""
    }
    val said = when (e.kind) {
        AwayKind.NEEDS_YOU -> if (e.on == AwayWhen.BEFORE_LEAVING) "${e.name} still needs you" else "${e.name} needs you"
        AwayKind.SEND_FAILED -> "A message to ${e.name} didn't go through"
        AwayKind.FAILED -> "${e.name} stopped on an error"
        AwayKind.FINISHED -> "${e.name} finished"
        AwayKind.ANSWERED -> "${e.name}'s question was answered"
    }
    return (if (manyServers) "${e.server}: " else "") + said + time + (if (e.closed) ", tab closed since" else "") + (if (e.text.isBlank()) "" else " · ${e.text}")
}

internal data class Summary(
    val noNews: List<String>, val waiting: List<SummaryLine>, val stuck: List<SummaryLine>, val finished: List<SummaryLine>,
    /** As the Waiting on you badge counts, without the messages that are under Stuck. */
    val waitingCount: Int,
    /** 2.3.10: what changed on the boards since the last visit, from the cache alone. */
    val handoff: List<SummaryLine> = emptyList(),
)

internal fun AppViewModel.summary(now: Long, clock: (Long) -> String = { "" }): Summary {
    val sessions = sessions().filter { !it.pane.isProbe }
    val states = serverStates()
    val many = states.size > 1
    fun at(server: String, text: String) = if (many) "$server: $text" else text
    fun openPane(server: String, pane: String, name: String, text: String, urgent: Boolean) =
        SummaryLine(text, urgent, "Open $name") { switchTo(server, pane) }
    fun list(text: String) = SummaryLine(text, urgent = true, opens = "Open Waiting on you") { screen = Screen.Questions }

    val waits = sessions.filter { it.status == Status.NEEDS_YOU }
        .map { list(at(it.server.label, "${sessionName(it.pane)} needs you")) } +
        waiting.listed().map {
            list(at(it.serverLabel, if (waiting.fresh(it.serverId)) "${it.agentName} asks for approval" else "Approval needs a fresh check"))
        } +
        prose.open().map { list(at(it.serverLabel, "${sessionName(it.pane)} asked you a question")) }
    val messages = waiting.messages()
    val count = (openQuestionCount() - messages.size).coerceAtLeast(0)
    val rest = count - waits.size
    val waitingRows = if (rest > 0) waits + list(if (waits.isEmpty()) "$rest in Waiting on you" else "$rest more in Waiting on you") else waits

    /** The pane's words, only when the server says it is not private and the same agent is still in it. */
    fun words(e: AwayEvent): AwayEvent {
        val pane = paneOn(e.serverId, e.paneId)
        return if (pane != null && e.isBy(pane.who) && paneIsPrivateForReport(e.serverId, pane) == false) e else e.copy(text = "")
    }
    fun event(e: AwayEvent): SummaryLine {
        val pane = sessions.firstOrNull { it.server.id == e.serverId && it.pane.id == e.paneId }?.pane
        val gone = e.closed || pane != null && !e.isBy(pane.who)
        val text = awayLine(words(e).copy(closed = gone), many, clock)
        return if (gone) SummaryLine(text) else SummaryLine(text, e.kind == AwayKind.FAILED, "Open ${e.name}") { away.open(e) }
    }

    val stuck = sessions.filter { it.pane.stale }.map {
        openPane(it.server.id, it.pane.id, sessionName(it.pane), at(it.server.label, "${sessionName(it.pane)} has not changed for 10 minutes"), false)
    } + messages.map {
        openPane(it.serverId, it.paneId, it.agentName, at(it.serverLabel, "A message to ${it.agentName} didn't go through"), true)
    } + away.done.failedSince(now).filter { e -> servers.any { it.id == e.serverId } }.map(::event) +
        sessions.mapNotNull { s ->
            val held = quotaHeldLabel(quotaFor(s.server.id, s.pane, s.current), ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), ZoneId.systemDefault()),
                holdFor(s.server.id, s.pane), modelFor(s.server.id, s.pane.id)) ?: return@mapNotNull null
            openPane(s.server.id, s.pane.id, sessionName(s.pane), at(s.server.label, "${sessionName(s.pane)}: quota. $held"), false)
        } + states.filter { it.reachable == false }.map { SummaryLine("Lost the connection to ${it.server.label}", urgent = true) }

    val noNews = states.filter { it.reachable != true }.map { s ->
        away.news[s.server.id]?.let { "No news from ${s.server.label} since ${clock(it)}" } ?: "No news from ${s.server.label} yet"
    }
    val finished = away.done.finishedSince(away.readAt, now).filter { e -> servers.any { it.id == e.serverId } }.map(::event)
    // The visit is when you last looked: the start of the last time away, or of the Summary you marked as read.
    val visit = maxOf(away.card?.left ?: 0L, away.readAt)
    val handoff = handoffLines(
        servers.mapNotNull { s -> boardStore.state.value[s.id]?.let { HandoffBoard(s.label, s.id, it) } },
        if (visit > 0) visit else now - SUMMARY_DAY_MS,
        many,
        clock,
    ) { server -> openBoard(server) }
    return Summary(noNews, waitingRows, stuck, finished, count, handoff)
}
