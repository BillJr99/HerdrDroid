package com.billmongan.herdrdroid.away

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import org.json.JSONArray
import org.json.JSONObject

/** What an agent did while the app was away, in the order the summary puts them. */
internal enum class AwayKind { NEEDS_YOU, SEND_FAILED, FAILED, FINISHED, ANSWERED }

/** When something happened: seen or logged at that time ([EXACT]), only known to be [AFTER] it, or it was so when you left. */
internal enum class AwayWhen { EXACT, AFTER, BEFORE_LEAVING }

/** An agent as a pane list had it. [who] tells it from a later agent that got the same pane id. */
internal data class AwayPane(val who: String, val name: String, val status: Status)

/** One server's last complete pane list, and when it was read. */
internal data class AwayServer(val label: String, val readAt: Long, val panes: Map<String, AwayPane>)

internal data class AwayEvent(
    val kind: AwayKind, val serverId: String, val server: String, val paneId: String, val name: String,
    val at: Long, val on: AwayWhen, val text: String = "",
    /** The pane was closed since, so there is nothing to open. */
    val closed: Boolean = false,
)

/** A server that was not read again after you came back, so nothing is known of it since [since]. */
internal data class AwayGap(val serverId: String, val server: String, val since: Long)

/** The finished summary: what the card shows. */
internal data class AwaySummary(val left: Long, val back: Long, val events: List<AwayEvent>, val gaps: List<AwayGap>) {
    /** The rows of the short card: with the line about gaps at most [MAX_LINES]. */
    fun short(): List<AwayEvent> = (MAX_LINES - if (gaps.isEmpty()) 0 else 1).let { events.take(it).perServer() }
    fun all(): List<AwayEvent> = events.perServer()

    private fun List<AwayEvent>.perServer() = groupBy { it.serverId }.values.flatten()

    companion object { const val MAX_LINES = 8 }
}

/**
 * 2.2.33: what the app knows of the time since you left it at [left]: the last pane list of each server, and what
 * changed between two lists. Only the newest thing about each agent is kept. [back] is 0 while the app is away.
 */
internal data class AwayLog(
    val left: Long = 0, val back: Long = 0,
    val servers: Map<String, AwayServer> = emptyMap(), val events: List<AwayEvent> = emptyList(),
) {
    val away get() = left > 0 && back == 0L

    fun add(e: AwayEvent) = copy(events = events.filterNot { it.serverId == e.serverId && it.paneId == e.paneId } + e)

    /** [seen], one server's complete pane list read at [now], compared with the one before it. */
    fun read(serverId: String, label: String, seen: List<Pane>, now: Long): AwayLog {
        val before = servers[serverId] ?: return copy(servers = servers + (serverId to snapshot(label, seen, now)))
        val close = now - before.readAt in 0..GAP_MS
        val at = if (close) now else before.readAt
        val on = if (close) AwayWhen.EXACT else AwayWhen.AFTER
        var log = this
        for (p in seen) {
            if (!p.counts) continue
            val was = before.panes[p.id]?.takeIf { it.who == p.who }?.status
            val told = log.events.firstOrNull { it.serverId == serverId && it.paneId == p.id }
            fun event(kind: AwayKind) = AwayEvent(kind, serverId, label, p.id, p.agentName, at, on)
            when {
                p.status == Status.NEEDS_YOU && was != Status.NEEDS_YOU -> log = log.add(event(AwayKind.NEEDS_YOU))
                p.status == Status.NEEDS_YOU && told == null -> log = log.add(event(AwayKind.NEEDS_YOU).copy(at = left, on = AwayWhen.BEFORE_LEAVING))
                p.status != Status.NEEDS_YOU && p.status != Status.UNKNOWN && was == Status.NEEDS_YOU -> log = log.add(event(AwayKind.ANSWERED))
                p.status.over && was == Status.WORKING -> log = log.add(event(AwayKind.FINISHED))
                // Only a pause between two turns, or a new turn: it is not finished.
                p.status == Status.WORKING && told?.kind == AwayKind.FINISHED -> log = log.copy(events = log.events - told)
            }
        }
        val open = seen.mapTo(HashSet()) { it.id }
        return log.copy(
            servers = servers + (serverId to snapshot(label, seen, now)),
            events = log.events.mapNotNull {
                if (it.serverId != serverId || it.paneId in open) it
                else if (it.kind == AwayKind.NEEDS_YOU) null else it.copy(closed = true)
            },
        )
    }

    /** The summary at [back], or null when there is nothing to say. [unread] are the servers not read since. */
    fun summary(unread: Set<String>): AwaySummary? {
        val gaps = servers.filterKeys { it in unread }.map { (id, s) -> AwayGap(id, s.label, s.readAt) }
        if (events.isEmpty() && gaps.isEmpty()) return null
        return AwaySummary(left, back, events.sortedWith(compareBy<AwayEvent> { it.kind }.thenByDescending { it.at }), gaps)
    }

    fun save(): String = JSONObject().put("left", left).put("back", back).put("events", saveEvents(events))
        .put("servers", JSONObject(servers.mapValues { (_, s) ->
            JSONObject().put("label", s.label).put("at", s.readAt).put("panes", JSONObject(s.panes.mapValues { (_, p) ->
                JSONObject().put("who", p.who).put("name", p.name).put("status", p.status.name)
            }))
        })).toString()

    companion object {
        /** Two lists this close together place a change well enough to give its time. */
        const val GAP_MS = 2 * 60_000L

        fun snapshot(label: String, seen: List<Pane>, now: Long) =
            AwayServer(label, now, seen.filter { it.counts }.associate { it.id to AwayPane(it.who, it.agentName, it.status) })

        fun read(saved: String): AwayLog = runCatching {
            val o = JSONObject(saved)
            val s = o.getJSONObject("servers")
            AwayLog(o.getLong("left"), o.getLong("back"), s.keys().asSequence().associateWith { id ->
                val one = s.getJSONObject(id)
                val panes = one.getJSONObject("panes")
                AwayServer(one.getString("label"), one.getLong("at"), panes.keys().asSequence().associateWith { p ->
                    panes.getJSONObject(p).let { AwayPane(it.getString("who"), it.getString("name"), Status.valueOf(it.getString("status"))) }
                })
            }, readEvents(o.getJSONArray("events")))
        }.getOrDefault(AwayLog())
    }
}

internal val Status.over get() = this == Status.DONE || this == Status.IDLE
internal val Pane.counts get() = agent != null && !isProbe
internal val Pane.who get() = terminalId.orEmpty() + "|" + agent.orEmpty()

private fun saveEvents(events: List<AwayEvent>) = JSONArray(events.map {
    JSONObject().put("kind", it.kind.name).put("sid", it.serverId).put("server", it.server).put("pane", it.paneId).put("name", it.name)
        .put("at", it.at).put("on", it.on.name).put("text", it.text).put("closed", it.closed)
})

private fun readEvents(a: JSONArray) = (0 until a.length()).map { i ->
    a.getJSONObject(i).run {
        AwayEvent(AwayKind.valueOf(getString("kind")), getString("sid"), getString("server"), getString("pane"), getString("name"),
            getLong("at"), AwayWhen.valueOf(getString("on")), getString("text"), getBoolean("closed"))
    }
}

internal fun AwaySummary.save(): String = JSONObject().put("left", left).put("back", back).put("events", saveEvents(events))
    .put("gaps", JSONArray(gaps.map { JSONObject().put("sid", it.serverId).put("server", it.server).put("since", it.since) })).toString()

internal fun readAwaySummary(saved: String): AwaySummary? = runCatching {
    val o = JSONObject(saved)
    val g = o.getJSONArray("gaps")
    AwaySummary(o.getLong("left"), o.getLong("back"), readEvents(o.getJSONArray("events")),
        (0 until g.length()).map { i -> g.getJSONObject(i).run { AwayGap(getString("sid"), getString("server"), getLong("since")) } })
}.getOrNull()
