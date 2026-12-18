package com.billmongan.herdrdroid.quota

import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.ago
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** One pane's quota hold state, read from Hermes's saved subscription report; [observedAtMs] is its provider's own time, if it has one. */
data class QuotaHold(val pane: String, val usedPercent: Double, val held: Boolean, val observedAtMs: Long? = null)

/** The saved report's holds, when it was made ([observedAtMs], null when it doesn't say) and whether that check [failed]. */
data class QuotaReport(val holds: List<QuotaHold> = emptyList(), val observedAtMs: Long? = null, val failed: Boolean = false) {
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
internal fun savedReportTime(json: String, provider: String, nowMs: Long = System.currentTimeMillis()): Long? {
    val root = try { JSONObject(json.trim()) } catch (_: org.json.JSONException) { return null }
    if (failed(root)) return null
    return usableTime(root.optJSONObject("providers")?.optJSONObject(provider)?.let(::observedAt) ?: observedAt(root), nowMs)
}

/** The report is made every hour, so one older than this has missed at least one run. */
private const val QUOTA_REPORT_MAX_AGE_MS = 2 * 3_600_000L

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
    return QuotaReport(quotaHolds(root), observedAt(root), failed(root))
}

private fun quotaHolds(root: JSONObject): List<QuotaHold> {
    val providers = root.optJSONObject("providers") ?: return emptyList()
    val out = mutableListOf<QuotaHold>()
    for (key in providers.keys()) {
        val pane = PROVIDER_PANES[key] ?: continue
        val provider = providers.optJSONObject(key) ?: continue
        val windows = provider.optJSONArray("windows") ?: continue
        var used: Double? = null
        for (i in 0 until windows.length()) {
            val window = windows.optJSONObject(i) ?: continue
            val percent = window.optDouble("used_percent", Double.NaN)
            if (!percent.isFinite() || percent < 0.0) continue
            if (used == null || percent > used) used = percent
        }
        val value = used ?: continue
        out += QuotaHold(pane, value, value >= QUOTA_HOLD_PERCENT, observedAt(provider))
    }
    return out.sortedBy { it.pane }
}

private const val QUOTA_REPORT_COMMAND = com.billmongan.herdrdroid.herdr.SAVED_QUOTA_REPORT_COMMAND
private const val QUOTA_REPORT_TIMEOUT_SECONDS = 30L
private const val QUOTA_REPORT_OUTPUT_LIMIT = 256 * 1024

/** Reads and parses the report over the server's SSH connection; empty when it is unavailable. */
internal suspend fun Herdr.readQuotaReport(): QuotaReport {
    val result = try {
        transport.exec(QUOTA_REPORT_COMMAND, QUOTA_REPORT_TIMEOUT_SECONDS)
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        return QuotaReport()
    }
    if (result.exit != 0 || result.out.length > QUOTA_REPORT_OUTPUT_LIMIT) return QuotaReport()
    return parseQuotaReport(result.out)
}
