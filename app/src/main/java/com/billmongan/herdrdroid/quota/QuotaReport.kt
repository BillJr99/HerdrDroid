package com.billmongan.herdrdroid.quota

import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.ago
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** One pane's quota hold state, read from Hermes's saved subscription report. */
data class QuotaHold(val pane: String, val usedPercent: Double, val held: Boolean)

/** The saved report's holds, when it was made ([observedAtMs], null when it doesn't say) and whether that check [failed]. */
data class QuotaReport(val holds: List<QuotaHold> = emptyList(), val observedAtMs: Long? = null, val failed: Boolean = false) {
    /** Whether the drawer has anything to list. */
    val shown: Boolean get() = failed || holds.isNotEmpty()

    /** Why the figures don't describe the holds now, with the report's age; null when they do. */
    fun note(nowMs: Long): String? {
        // A time more than five minutes ahead is no time at all, as for a pane's own reading.
        val age = observedAtMs?.takeIf { it <= nowMs + 5 * 60_000L }?.let { ago(it, nowMs) }
        return when {
            failed -> "Quota check failed · ${age ?: "time unknown"}"
            age == null -> "Quota report of unknown age"
            nowMs - checkNotNull(observedAtMs) > QUOTA_REPORT_MAX_AGE_MS -> "Old quota report · $age"
            else -> null
        }
    }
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
    val at = root.optDouble("observed_at", Double.NaN).takeIf { it.isFinite() && it > 0.0 }
    val error = root.opt("error")
    return QuotaReport(quotaHolds(root), at?.let { (it * 1000).toLong() },
        failed = error != null && error != JSONObject.NULL && error != false && error != "")
}

private fun quotaHolds(root: JSONObject): List<QuotaHold> {
    val providers = root.optJSONObject("providers") ?: return emptyList()
    val out = mutableListOf<QuotaHold>()
    for (key in providers.keys()) {
        val pane = PROVIDER_PANES[key] ?: continue
        val windows = providers.optJSONObject(key)?.optJSONArray("windows") ?: continue
        var used: Double? = null
        for (i in 0 until windows.length()) {
            val window = windows.optJSONObject(i) ?: continue
            val percent = window.optDouble("used_percent", Double.NaN)
            if (!percent.isFinite() || percent < 0.0) continue
            if (used == null || percent > used) used = percent
        }
        val value = used ?: continue
        out += QuotaHold(pane, value, value >= QUOTA_HOLD_PERCENT)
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
