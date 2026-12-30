package com.billmongan.herdrdroid.quota

import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.UsageRequest
import com.billmongan.herdrdroid.herdr.UsageWindow
import com.billmongan.herdrdroid.herdr.windows
import com.billmongan.herdrdroid.herdr.ago
import com.billmongan.herdrdroid.herdr.isEstimableWindow
import com.billmongan.herdrdroid.herdr.realUsedPercent
import com.billmongan.herdrdroid.herdr.sameResetTime
import com.billmongan.herdrdroid.herdr.pickPlan
import com.billmongan.herdrdroid.herdr.resetTime
import com.billmongan.herdrdroid.herdr.withNewest
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** A measured token delta scales the change between real readings. Only display code uses it. */
internal fun estimateQuota(
    previous: QuotaReading?, latest: QuotaReading?, nowMs: Long,
    growth: (QuotaItem) -> Double? = { null },
): QuotaReading? {
    val last = latest ?: return null
    if (last.past || last.estimated || previous?.estimated == true) return last
    // One estimate per window: every real plan window moves on its own rate, not just the fullest one.
    val items = last.items.map { estimateItem(it, previous, last.at, nowMs, growth) }
    return last.copy(items = items, estimated = items.any { it.estimated })
}

/** A single window's estimate; a context gauge or session spend is copied unchanged. */
private fun estimateItem(item: QuotaItem, previous: QuotaReading?, at: Long, nowMs: Long, growth: (QuotaItem) -> Double?): QuotaItem {
    if (!item.isEstimableWindow() || item.estimated || item.manual || item.resets == null) return item
    val real = item.realUsedPercent()
    // The new window is unknown until the first real reading. Keep the dated reading.
    val reset = resetTime(item.resets, Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())) ?: return item
    if (reset.toInstant().toEpochMilli() <= nowMs) return item
    // 2.3.3: at 99% or more there is nothing left to estimate, and a range from 100 to 99 crashed the app.
    if (real >= ESTIMATE_MAX_PERCENT) return item
    val before = previous ?: return item
    // A reading just read is still the real figure: wait a minute before showing it as an estimate.
    // Whole-number percents need a base of at least ten minutes or the rate is noise.
    if (before.at >= at || at - before.at < ESTIMATE_MIN_BASE_MS ||
        nowMs - at < ESTIMATE_MIN_AGE_MS || nowMs - at > ESTIMATE_MAX_AGE_MS) return item
    val prior = before.items.singleOrNull { b ->
        !b.estimated && !b.manual && b.label == item.label && b.group == item.group &&
            b.durationSeconds == item.durationSeconds && sameResetTime(b.resets, before.at, item.resets, at)
    } ?: return item
    val ratio = growth(item)?.takeIf { it.isFinite() && it > 0 } ?: return item
    val value = (real + (real - prior.realUsedPercent()) * ratio).coerceIn(real, ESTIMATE_MAX_PERCENT)
    if (value <= real) return item
    return item.copy(usedPercent = value, estimated = true, realPercent = real)
}

/** An estimate never says more than this: only a real reading may show a plan as used up. */
internal const val ESTIMATE_MAX_PERCENT = 99.0

/** The estimate is only worth showing within two hours of a real reading. */
internal const val ESTIMATE_MAX_AGE_MS = 2 * 3_600_000L

/** A fresh reading stands as the real figure for a minute before an estimate is shown. */
internal const val ESTIMATE_MIN_AGE_MS = 60_000L

/** Two readings closer together than this give a noisy rate for whole-number percents, so they are not an estimate. */
internal const val ESTIMATE_MIN_BASE_MS = 10 * 60_000L

/** One pane's quota hold state, read from Hermes's saved subscription report; [observedAtMs] is its provider's own time, if it has one. */
data class QuotaHold(val pane: String, val usedPercent: Double, val held: Boolean, val observedAtMs: Long? = null)

/** The saved report's holds, when it was made ([observedAtMs], null when it doesn't say) and whether that check [failed]. */
data class QuotaReport(val holds: List<QuotaHold> = emptyList(), val observedAtMs: Long? = null, val failed: Boolean = false,
    /** Each provider's plan windows by agent, for the figures every place shows (2.2.20); none from a report that can't be dated. */
    val readings: Map<String, QuotaReading> = emptyMap()) {
    /** Whether the drawer has anything to list. */
    val shown: Boolean get() = failed || holds.isNotEmpty()

    /** Why the figures don't describe the holds now, with the report's age; null when they do. */
    fun note(nowMs: Long): String? {
        val age = usableTime(observedAtMs, nowMs)?.let { ago(it, nowMs) }
        return when {
            failed -> "Quota check failed · ${age ?: "time unknown"}"
            age == null -> "Quota report of unknown age"
            nowMs - checkNotNull(observedAtMs) > QUOTA_REPORT_MAX_AGE_MS -> "Old quota report · $age"
            else -> null
        }
    }

    /**
     * The age of one provider's figure when it was read long before the rest (some are read once a day), else null.
     * Under a [note] the report's age is already shown, so only a figure older than the report itself gets one.
     */
    fun ageOf(hold: QuotaHold, nowMs: Long): String? {
        val shownAt = if (note(nowMs) == null) nowMs else usableTime(observedAtMs, nowMs) ?: nowMs
        return hold.observedAtMs?.takeIf { shownAt - it > QUOTA_REPORT_MAX_AGE_MS }?.let { ago(it, nowMs) }
    }

    /** This report with the figures [quotas] shows everywhere else; a hold whose window has reset since is left out. */
    internal fun showing(quotas: Map<String, QuotaReading>, nowMs: Long): QuotaReport {
        val newest = readings.withNewest(quotas, nowMs)
        return copy(holds = holds.mapNotNull { hold ->
            if (hold.pane !in readings) return@mapNotNull hold
            val r = newest.getValue(hold.pane).current(nowMs)
            r?.plan?.let { hold.copy(usedPercent = it.usedPercent, held = it.usedPercent >= QUOTA_HOLD_PERCENT, observedAtMs = r.at) }
        })
    }
}

/** [atMs], or null when it is missing or more than five minutes ahead, which is no time at all (as for a pane's own reading). */
private fun usableTime(atMs: Long?, nowMs: Long): Long? = atMs?.takeIf { it <= nowMs + 5 * 60_000L }

/** An `observed_at` of the report, in epoch seconds there and milliseconds here. */
private fun observedAt(o: JSONObject): Long? =
    o.optDouble("observed_at", Double.NaN).takeIf { it.isFinite() && it > 0.0 }?.let { (it * 1000).roundToLong() }

private fun failed(root: JSONObject): Boolean = root.opt("error").let { it != null && it != JSONObject.NULL && it != false && it != "" }

/**
 * When [provider]'s figures in the saved report were read: its own time, else the report's. Null when the check
 * failed or there is no usable time, so the figures can't be dated and must not pass for new ones.
 */
private fun reportTime(root: JSONObject, provider: String, nowMs: Long): Long? {
    if (failed(root)) return null
    return usableTime(root.optJSONObject("providers")?.optJSONObject(provider)?.let(::observedAt) ?: observedAt(root), nowMs)
}

/** The report is made every hour, so one older than this has missed at least one run. */
internal const val QUOTA_REPORT_MAX_AGE_MS = 2 * 3_600_000L

/** The pane each Hermes provider is reported under. Providers with no pane (LongCat, OpenMathModel) are skipped. */
private val PROVIDER_PANES = mapOf(
    "claude" to "claude",
    "codex" to "codex",
    "copilot" to "copilot",
    "gemini" to "agy",
    "grok" to "grok",
    "kiro" to "kiro",
    "muse" to "muse",
    "vibe" to "vibe",
)

/** Hermes holds a pane at 95% of a provider window. */
const val QUOTA_HOLD_PERCENT = 95.0

/**
 * Parses the JSON `subscription_quota_entrypoint.py --report` prints. Each provider contributes one
 * hold: the highest used percent across its windows, under the pane that provider is reported for.
 * A provider with no windows, no usable percent, or no pane is skipped. The report's own `observed_at`
 * (epoch seconds) and `error` say whether those figures describe the holds now ([QuotaReport.note]).
 */
fun parseQuotaReport(json: String): QuotaReport {
    val root = try {
        JSONObject(json)
    } catch (_: org.json.JSONException) {
        return QuotaReport()
    }
    val readings = PROVIDER_PANES.entries.mapNotNull { (provider, agent) -> reading(root, provider, System.currentTimeMillis())?.let { agent to it } }
    return QuotaReport(quotaHolds(root), observedAt(root), failed(root), readings.toMap())
}

/** The report also covers providers without a pane. They take part in scheduling only. */
internal data class ReportWindows(val windows: List<UsageWindow>, val retryClaude: Boolean)

internal fun reportWindows(json: String, now: Long): ReportWindows? = runCatching {
    val root = JSONObject(json)
    val providers = root.optJSONObject("providers") ?: return null
    val readings = providers.keys().asSequence().associateWith { reading(root, it, now) }
    val claude = readings["claude"]
    val retry = "claude" in readings && (claude == null || now - claude.at > QUOTA_REPORT_MAX_AGE_MS)
    ReportWindows(readings.values.flatMap { it?.windows().orEmpty() }, retry)
}.getOrNull()

/** [provider]'s plan windows in the saved report [json], dated by when they were read; null when it has none or no usable time. */
internal fun savedReportReading(json: String, provider: String): QuotaReading? =
    try { reading(JSONObject(json.trim()), provider, System.currentTimeMillis()) } catch (_: org.json.JSONException) { null }

private fun reading(root: JSONObject, provider: String, nowMs: Long): QuotaReading? {
    val at = reportTime(root, provider, nowMs) ?: return null
    val windows = root.optJSONObject("providers")?.optJSONObject(provider)?.optJSONArray("windows") ?: return null
    val seen = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
    val items = (0 until windows.length()).mapNotNull { i ->
        val w = windows.optJSONObject(i) ?: return@mapNotNull null
        val used = w.optDouble("used_percent", Double.NaN).takeIf { it.isFinite() && it >= 0.0 } ?: return@mapNotNull null
        // A label may be relative to the reading ("in 2h 23m"), so it is turned into a time here.
        val resets = w.optDouble("reset_at", 0.0).takeIf { it > 0 }?.let { Instant.ofEpochSecond(it.toLong()).toString() }
            ?: (w.opt("reset_label") as? String)?.let { label -> resetTime(label, seen)?.toInstant()?.toString() ?: label }
        QuotaItem(
            windowLabel(provider, w), used.coerceAtMost(100.0), resets,
            w.optString("scope").takeIf { it.endsWith("-shared") },
            durationSeconds = (w.opt("duration_seconds") as? Number)?.toLong()?.takeIf { it > 0 },
        )
    }
    return items.takeIf { it.isNotEmpty() }?.let { QuotaReading(at, it) }
}

/** "Codex weekly", "Gemini 5-hour", "Claude sonnet weekly"; the same names the agents' own readings use, so the charts go on. */
private fun windowLabel(provider: String, w: JSONObject): String {
    val scope = w.optString("scope")
    val name = when {
        scope == "claude-gpt-shared" -> "Claude and GPT"
        scope == "gemini-shared" -> "Gemini"
        provider == "gemini" || (provider == "claude" && scope !in setOf("", "all")) ->
            provider.replaceFirstChar { it.uppercase() } + " " + scope.removePrefix("$provider-").replace('-', ' ')
        else -> provider.replaceFirstChar { it.uppercase() }
    }
    val length = when (w.optDouble("duration_seconds", 0.0)) {
        604800.0 -> "weekly"
        18000.0 -> "5-hour"
        else -> (w.opt("period") as? String)?.removePrefix("native ") ?: if (provider == "kiro") "monthly" else "usage"
    }
    return "$name $length"
}

private fun quotaHolds(root: JSONObject): List<QuotaHold> {
    val providers = root.optJSONObject("providers") ?: return emptyList()
    val out = mutableListOf<QuotaHold>()
    for (key in providers.keys()) {
        val pane = PROVIDER_PANES[key] ?: continue
        val provider = providers.optJSONObject(key) ?: continue
        val windows = provider.optJSONArray("windows") ?: continue
        val seen = (0 until windows.length()).mapNotNull { i ->
            val window = windows.optJSONObject(i) ?: return@mapNotNull null
            val percent = window.optDouble("used_percent", Double.NaN)
            if (!percent.isFinite() || percent < 0.0) null else (window.optString("scope").takeIf { it.endsWith("-shared") }) to percent
        }
        // As the plan figure: the group with the most room stands for a provider that has several.
        val used = pickPlan(seen, { it.first }, { it.second })?.second
        val value = used ?: continue
        out += QuotaHold(pane, value, value >= QUOTA_HOLD_PERCENT, observedAt(provider))
    }
    return out.sortedBy { it.pane }
}

/** Reads and parses the report over the server's SSH connection; empty when it is unavailable. */
internal suspend fun Herdr.readQuotaReport(request: UsageRequest = UsageRequest.NORMAL): QuotaReport {
    val json = try {
        savedReport(request)
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        null
    }
    return json?.let(::parseQuotaReport) ?: QuotaReport()
}
