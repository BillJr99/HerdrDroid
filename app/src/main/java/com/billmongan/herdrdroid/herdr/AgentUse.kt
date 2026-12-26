package com.billmongan.herdrdroid.herdr

import org.json.JSONObject
import java.time.LocalDate

/** One agent's token totals for one day and model, read from its own session log. Numbers only. */
data class AgentUseRow(
    val day: String, val model: String, val input: Long, val cached: Long, val write: Long,
    val output: Long, val cost: Double, val replies: Long,
) {
    /** The four kinds the price table knows, in its order. */
    fun kinds(): Long = input + cached + write + output
}

/** What an agent's session logs hold, per day and model. [complete] is false while older days are still being read. */
data class AgentUse(val agent: String, val rows: List<AgentUseRow>, val complete: Boolean, val why: String? = null)

/** Reads the numbers of one agent's session logs from the server; null without an answer. */
internal fun parseAgentUse(reply: String, agent: String): AgentUse? = runCatching {
    val o = JSONObject(reply.trim())
    if (!o.optBoolean("ok")) return null
    val rows = o.getJSONArray("rows").let { a ->
        (0 until a.length()).map { i ->
            val r = a.getJSONObject(i)
            AgentUseRow(
                r.getString("day"), r.getString("model"), r.getLong("input"), r.getLong("cached"),
                r.getLong("write"), r.getLong("output"), r.getDouble("cost"), r.getLong("replies"),
            )
        }
    }
    AgentUse(agent, rows, o.optBoolean("complete"), if (o.isNull("why")) null else o.optString("why"))
}.getOrNull()

/** Runs the reader from memory on the server; null without an answer. Nothing is written but the app's own state file. */
internal suspend fun Herdr.readAgentUse(program: ByteArray, agent: String, cwd: String, seconds: Long): AgentUse? {
    val request = JSONObject().put("agent", agent).put("cwd", cwd).put("seconds", seconds.toDouble())
    val r = pollInput("$PY -I - ${shq(request.toString())}", program, timeoutSeconds = 40)
    return r.out.takeIf { r.exit == 0 }?.let { parseAgentUse(it, agent) }
}

/** The provider whose price page an agent's models are on, for the one price order. */
internal fun priceProvider(agent: String): String? = when (agent) {
    "claude" -> "anthropic"
    "codex" -> "openai"
    "grok" -> "xai"
    "agy" -> "google"
    else -> null
}

/** One agent row as the one price function sees it. */
internal fun agentUseRow(agent: String, row: AgentUseRow): UseRow {
    val provider = priceProvider(agent).orEmpty()
    return UseRow(store = "", provider = provider, model = row.model, tier = 0, requests = row.replies,
        input = row.input, output = row.output, reasoning = 0, cacheRead = row.cached, cacheWrite = row.write,
        cost = row.cost, uncosted = 0)
}

/** What the card and the Usage screen show of one agent's tokens: today, the seven days, and the dollars. */
internal data class AgentUseSummary(
    val today: Long,
    val week: Long,
    val dollars: UseDollars?,
    val counting: Boolean,
    val read: Boolean,
)

/** Sums [use] over today and the seven days, and prices them by the one order. A free route is $0. */
internal fun summarizeAgentUse(agent: String, use: AgentUse?, settings: UseSettings, now: Long = System.currentTimeMillis()): AgentUseSummary {
    if (use == null) return AgentUseSummary(0, 0, null, false, false)
    // A folder the reader cannot read says why; it is not a zero (F2).
    if (use.rows.isEmpty() && use.why != null) return AgentUseSummary(0, 0, null, false, false)
    val today = LocalDate.now()
    val cutoff = today.minusDays(6)
    fun day(r: AgentUseRow) = runCatching { LocalDate.parse(r.day) }.getOrNull()
    val week = use.rows.filter { day(it)?.isBefore(cutoff) == false }
    val todays = week.filter { day(it) == today }
    val tokens = { rows: List<AgentUseRow> -> rows.sumOf { it.kinds() } }
    val recorded = use.rows.sumOf { it.cost }
    val dollars = if (QuotaProfiles.noPlan(agent)) {
        // A free route is $0 unless its log recorded a real cost (F4).
        if (recorded > 0.0) UseDollars(recorded, null, estimated = false, known = true, missing = false, unpriced = emptyList())
        else UseDollars(0.0, KindDollars(0.0, 0.0, 0.0, 0.0), estimated = false, known = true, missing = false, unpriced = emptyList())
    } else {
        useDollars(week.map { agentUseRow(agent, it) }, settings)
    }
    return AgentUseSummary(tokens(todays), tokens(week), dollars, !use.complete, true)
}
