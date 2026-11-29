package com.billmongan.herdrdroid.herdr

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** How much of an agent session's context window is in use, read from the server (2.2.12). */
data class ContextReading(val percent: Double, val at: Long)

/** Where the percent falls against the handoff (70) and reset (85) thresholds. */
enum class ContextBand { OK, HANDOFF, RESET }

internal const val CONTEXT_WARN_PERCENT = 70.0
internal const val CONTEXT_HIGH_PERCENT = 85.0
internal const val CONTEXT_OUTPUT_LIMIT = 64 * 1024
internal const val CONTEXT_STALE_MILLIS = 2 * 60 * 60_000L

/**
 * The server-side report, read-only: the script's --dry-run keeps no state and sends nothing, and a
 * missing script just leaves no output (the indicator then stays hidden).
 */
internal const val CONTEXT_COMMAND =
    "f=\"\$HOME/.hermes/scripts/bill-context-check.py\"; [ -f \"\$f\" ] && timeout 30 python3 -I \"\$f\" --dry-run --json"

/**
 * Parses the report: a JSON list of rows with a pane label and a percent. A row whose percent is
 * missing, not a number, negative or above 100 (a window size that was only assumed) is left out, so
 * the pane reads as unknown. Anything that is not a clean JSON list gives an empty map.
 */
internal fun parseContextUse(text: String, now: Long): Map<String, ContextReading> {
    if (text.length > CONTEXT_OUTPUT_LIMIT) return emptyMap()
    val rows = try {
        val tokens = JSONTokener(text)
        (tokens.nextValue() as? JSONArray)?.takeIf { tokens.nextClean() == '\u0000' }
    } catch (_: org.json.JSONException) {
        null
    } ?: return emptyMap()
    return buildMap {
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val label = (row.opt("pane") as? String)?.takeIf { it.isNotBlank() } ?: continue
            val pct = (row.opt("pct") as? Number)?.toDouble() ?: continue
            if (!pct.isFinite() || pct < 0.0 || pct > 100.0) continue
            put(label, ContextReading(pct, now))
        }
    }
}

internal fun contextBand(percent: Double): ContextBand = when {
    percent >= CONTEXT_HIGH_PERCENT -> ContextBand.RESET
    percent >= CONTEXT_WARN_PERCENT -> ContextBand.HANDOFF
    else -> ContextBand.OK
}

/** The wedge angle in degrees for the pie, clamped to a full circle. */
internal fun contextSweep(percent: Double): Float = (percent.coerceIn(0.0, 100.0) / 100.0 * 360.0).toFloat()

internal fun contextLabel(percent: Double): String = "context ${Math.round(percent)}%"

internal fun contextDescription(percent: Double): String {
    val note = when (contextBand(percent)) {
        ContextBand.OK -> ""
        ContextBand.HANDOFF -> ", time to write a handoff"
        ContextBand.RESET -> ", close to full"
    }
    return "Context window ${Math.round(percent)} percent in use$note"
}

/** A reading is shown only while it is recent; an old one reads as unknown. */
internal fun contextFresh(reading: ContextReading?, now: Long): ContextReading? =
    reading?.takeIf { now - it.at <= CONTEXT_STALE_MILLIS }
