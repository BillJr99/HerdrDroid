package com.billmongan.herdrdroid.quota

import com.billmongan.herdrdroid.herdr.Herdr
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** One pane's quota hold state, read from Hermes's saved subscription report. */
data class QuotaHold(val pane: String, val usedPercent: Double, val held: Boolean)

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
 * A provider with no windows, no usable percent, or no pane is skipped.
 */
fun parseQuotaReport(json: String): List<QuotaHold> {
    val root = try {
        JSONObject(json)
    } catch (_: org.json.JSONException) {
        return emptyList()
    }
    val providers = root.optJSONObject("providers") ?: return emptyList()
    val out = mutableListOf<QuotaHold>()
    for (key in providers.keys()) {
        val pane = PROVIDER_PANES[key] ?: continue
        val windows = providers.optJSONObject(key)?.optJSONArray("windows") ?: continue
        var used: Double? = null
        for (i in 0 until windows.length()) {
            val window = windows.optJSONObject(i) ?: continue
            val percent = window.optDouble("used_percent", Double.NaN)
            if (!percent.isFinite() || percent !in 0.0..100.0) continue
            if (used == null || percent > used) used = percent
        }
        val value = used ?: continue
        out += QuotaHold(pane, value, value >= QUOTA_HOLD_PERCENT)
    }
    return out.sortedBy { it.pane }
}

private const val QUOTA_REPORT_COMMAND = "python3 -B ~/.hermes/scripts/subscription_quota_entrypoint.py --report"
private const val QUOTA_REPORT_TIMEOUT_SECONDS = 30L
private const val QUOTA_REPORT_OUTPUT_LIMIT = 256 * 1024

/** Reads and parses the report over the server's SSH connection; empty when it is unavailable. */
internal suspend fun Herdr.readQuotaReport(): List<QuotaHold> {
    val result = try {
        transport.exec(QUOTA_REPORT_COMMAND, QUOTA_REPORT_TIMEOUT_SECONDS)
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        return emptyList()
    }
    if (result.exit != 0 || result.out.length > QUOTA_REPORT_OUTPUT_LIMIT) return emptyList()
    return parseQuotaReport(result.out)
}
