package com.billmongan.herdrdroid.notify

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import org.json.JSONObject

/** An agent that waits on you, and since when the app has seen it wait. [who] tells it from a later one in the same pane. */
internal data class WidgetAgent(val who: String, val name: String, val since: Long)

/** One server as the app last read it, at [at]. An agent is counted once: waiting, else working, else held. [extra]: waiting items not shown as a blocked pane (such as approval queue requests or stuck messages). */
internal data class WidgetServer(val label: String, val at: Long, val waiting: Map<String, WidgetAgent>, val working: Int, val held: Int, val extra: Int = 0) {
    fun same(o: WidgetServer?) = o != null && copy(at = o.at) == o
}

/** 2.2.33: what the home-screen widget shows, over every server the app has read. */
internal data class WidgetState(val servers: Map<String, WidgetServer> = emptyMap()) {
    val waiting get() = servers.values.sumOf { it.waiting.size + it.extra }
    val working get() = servers.values.sumOf { it.working }
    val held get() = servers.values.sumOf { it.held }

    /** Every waiting agent with its server's name, the longest wait first. */
    fun queue(): List<Pair<WidgetAgent, String>> = servers.values.flatMap { s -> s.waiting.values.map { it to s.label } }.sortedBy { it.first.since }

    /** [panes] as they are [now]; [read] is when the server's whole list was last read. */
    fun seen(id: String, label: String, panes: List<Pane>, now: Long, read: Long = now, asks: (Pane) -> Boolean = { false }, extra: Int = 0, held: (Pane) -> Boolean): WidgetState {
        val agents = panes.filter { it.agent != null && !it.isProbe }
        val before = servers[id]?.waiting.orEmpty()
        val waiting = agents.filter { it.status == Status.NEEDS_YOU || asks(it) }.associate { p ->
            val who = p.terminalId.orEmpty() + "|" + p.agent
            p.id to WidgetAgent(who, p.agentName, before[p.id]?.takeIf { it.who == who }?.since ?: now)
        }
        val rest = agents.filter { it.id !in waiting }
        return copy(servers = servers + (id to WidgetServer(label, read, waiting,
            rest.count { it.status == Status.WORKING }, rest.count { it.status != Status.WORKING && held(it) }, extra)))
    }

    /** The servers not read for [STALE_MS]: how many, and when the oldest of them was. */
    fun stale(now: Long): Pair<Int, Long>? = servers.values.filter { now - it.at >= STALE_MS }.takeIf { it.isNotEmpty() }?.let { s -> s.size to s.minOf { it.at } }

    /** The oldest reading among the servers that are not [stale]. */
    fun fresh(now: Long): Long? = servers.values.map { it.at }.filter { now - it < STALE_MS }.minOrNull()

    /**
     * How long what is drawn [now] stays right: until the next server turns old, and never longer than the ages take to
     * move on, which is hours once nothing was read for a day. Null with nothing to age.
     */
    fun redrawIn(now: Long): Long? = servers.values.map { it.at }.takeIf { it.isNotEmpty() }?.let { read ->
        val ages = if (now - read.max() < DAY_MS) TICK_MS else SLOW_TICK_MS
        minOf(ages, read.map { it + STALE_MS - now }.filter { it > 0 }.minOrNull() ?: ages)
    }

    fun save(): String = JSONObject().put("servers", JSONObject(servers.mapValues { (_, s) ->
        JSONObject().put("label", s.label).put("at", s.at).put("working", s.working).put("held", s.held)
            .apply { if (s.extra > 0) put("extra", s.extra) }
            .put("waiting", JSONObject(s.waiting.mapValues { (_, a) -> JSONObject().put("who", a.who).put("name", a.name).put("since", a.since) }))
    })).toString()

    companion object {
        /** Even with the screen off a watched server is read more often than this. */
        const val STALE_MS = 5 * 60_000L
        const val TICK_MS = 10 * 60_000L
        const val SLOW_TICK_MS = 60 * 60_000L
        private const val DAY_MS = 24 * 60 * 60_000L

        fun read(saved: String): WidgetState = runCatching {
            val all = JSONObject(saved).getJSONObject("servers")
            WidgetState(all.keys().asSequence().associateWith { id ->
                val s = all.getJSONObject(id)
                val w = s.getJSONObject("waiting")
                WidgetServer(s.getString("label"), s.getLong("at"), w.keys().asSequence().associateWith { p ->
                    w.getJSONObject(p).let { WidgetAgent(it.getString("who"), it.getString("name"), it.getLong("since")) }
                }, s.getInt("working"), s.getInt("held"), s.optInt("extra", 0))
            })
        }.getOrDefault(WidgetState())

        /** "12 min", "3 h", "2 days"; null for less than a minute, or a clock that was set back. */
        fun age(ms: Long): String? = (ms / 60_000).let { min ->
            when {
                min < 1 -> null
                min < 60 -> "$min min"
                min < 48 * 60 -> "${min / 60} h"
                else -> "${min / (24 * 60)} days"
            }
        }
    }
}
