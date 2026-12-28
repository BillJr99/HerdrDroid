package com.billmongan.herdrdroid.quota

import androidx.compose.runtime.mutableStateMapOf
import com.billmongan.herdrdroid.herdr.AgentUse
import com.billmongan.herdrdroid.herdr.QuotaItem

/** Complete log totals near the two real readings, and the latest count from each distinct folder. */
internal class TokenSamples {
    private data class Source(val server: String, val agent: String, val folder: String)
    private data class Sample(val at: Long, val totals: Map<String, Long>)
    private val history = mutableStateMapOf<Source, List<Sample>>()

    fun record(server: String, folder: String, read: AgentUse, now: Long) {
        val key = Source(server, read.agent, folder.trimEnd('/'))
        val totals = if (read.complete && read.why == null)
            read.rows.groupBy { it.model.lowercase() }.mapValues { (_, rows) -> rows.sumOf { it.kinds() } }
        else emptyMap()
        val samples = history[key].orEmpty().filter { it.at < now && now - it.at <= 4 * 3_600_000L }
        history[key] = samples.takeLast(50) + Sample(now, totals)
    }

    /** Ratio of tokens since the second reading to tokens between the two. Never combine servers. */
    fun growth(server: String, agent: String?, item: QuotaItem, before: Long, at: Long, now: Long): Double? {
        val label = item.label.lowercase()
        val family = listOf("opus", "sonnet", "haiku", "fable").firstOrNull { it in label }
        val provider = label.substringBefore(' ')
        fun matches(model: String) = when (agent) {
            "claude" -> family == null || family in model
            "codex" -> true
            "omp" -> model.startsWith("$provider/")
            else -> false
        }
        var base = 0L
        var extra = 0L
        for ((key, samples) in history) {
            if (key.server != server || key.agent != agent) continue
            val latest = samples.last()
            if (now - latest.at !in 0..360_000L || latest.at <= at) continue
            fun near(time: Long) = samples.minByOrNull { kotlin.math.abs(it.at - time) }
                ?.takeIf { kotlin.math.abs(it.at - time) <= 90_000 && it.totals.isNotEmpty() }
            val first = near(before) ?: continue
            val second = near(at) ?: continue
            if (latest.at <= second.at || latest.totals.isEmpty()) continue
            if ((first.totals.keys + second.totals.keys).any { matches(it) && it !in latest.totals }) return null
            for ((model, count) in latest.totals) {
                if (!matches(model)) continue
                val a = first.totals[model] ?: 0L
                val b = second.totals[model] ?: 0L
                if (a < 0 || b < a || count < b) return null
                base += b - a
                extra += count - b
            }
        }
        return if (base > 0 && extra > 0) extra.toDouble() / base else null
    }
}
