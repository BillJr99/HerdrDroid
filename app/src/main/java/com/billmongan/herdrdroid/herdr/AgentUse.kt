package com.billmongan.herdrdroid.herdr

import org.json.JSONObject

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
