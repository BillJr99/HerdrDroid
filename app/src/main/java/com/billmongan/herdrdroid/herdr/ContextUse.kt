package com.billmongan.herdrdroid.herdr

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * How much of an agent session's context window is in use, read from the server (2.2.12). [window] is the real
 * size in tokens the snapshot gives for that session; a reading is only built when it is known.
 */
data class ContextReading(val percent: Double, val at: Long, val window: Long? = null)

/** Where the percent falls against the handoff (70) and reset (85) thresholds. */
enum class ContextBand { OK, HANDOFF, RESET }

internal const val CONTEXT_WARN_PERCENT = 70.0
internal const val CONTEXT_HIGH_PERCENT = 85.0
internal const val CONTEXT_OUTPUT_LIMIT = 64 * 1024
internal const val CONTEXT_STALE_MILLIS = 2 * 60 * 60_000L
internal const val CONTEXT_SKEW_MILLIS = 5 * 60_000L

/**
 * The context snapshot, an optional file any server can provide (see the README): one read-only `cat`. A
 * missing file prints nothing and the indicator stays hidden.
 */
internal const val CONTEXT_COMMAND =
    "f=\"\$HOME/.local/state/herdrdroid/context-use.json\"; [ -f \"\$f\" ] && timeout 10 cat \"\$f\""

/**
 * Parses the snapshot: {"generated_at": unix seconds, "panes": [{"pane", "pct", "window", "used"}]}. A snapshot
 * that is not clean JSON, has no usable generated_at, is older than the stale limit or is dated more than
 * five minutes ahead gives an empty map (unknown). A row is kept only when both its percent (0 to 100) and its
 * window (tokens) are known, because the label says "of <window>". The reading's time is the snapshot's own.
 */
internal fun parseContextUse(text: String, now: Long): Map<String, ContextReading> {
    if (text.length > CONTEXT_OUTPUT_LIMIT) return emptyMap()
    val doc = try {
        val tokens = JSONTokener(text)
        (tokens.nextValue() as? JSONObject)?.takeIf { tokens.nextClean() == '\u0000' }
    } catch (_: org.json.JSONException) {
        null
    } ?: return emptyMap()
    val gen = (doc.opt("generated_at") as? Number)?.toDouble() ?: return emptyMap()
    if (!gen.isFinite() || gen < 0.0 || gen > 1e11) return emptyMap()
    val at = Math.round(gen * 1000.0)
    if (now - at > CONTEXT_STALE_MILLIS || at - now > CONTEXT_SKEW_MILLIS) return emptyMap()
    val rows = doc.optJSONArray("panes") ?: return emptyMap()
    return buildMap {
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val label = (row.opt("pane") as? String)?.takeIf { it.isNotBlank() } ?: continue
            val pct = (row.opt("pct") as? Number)?.toDouble() ?: continue
            if (!pct.isFinite() || pct < 0.0 || pct > 100.0) continue
            val window = parseContextWindow(row.opt("window")) ?: continue
            put(label, ContextReading(pct, at, window))
        }
    }
}

/** A window in tokens: a positive whole number from the report, else null (never a guessed size). */
internal fun parseContextWindow(value: Any?): Long? {
    val n = (value as? Number)?.toDouble() ?: return null
    return if (n.isFinite() && n >= 1.0 && n <= 1e9) Math.round(n) else null
}

/** "1M", "1.5M", "202K", "128K": a short name for a window size in tokens. */
internal fun contextWindowText(window: Long): String = when {
    window >= 1_000_000L -> {
        val m = window / 1_000_000.0
        val text = if (Math.abs(m - Math.round(m)) < 0.005) "${Math.round(m)}" else String.format(java.util.Locale.US, "%.2f", m).trimEnd('0').trimEnd('.')
        text + "M"
    }
    window >= 1_000L -> "${Math.round(window / 1_000.0)}K"
    else -> "$window"
}

internal fun contextBand(percent: Double): ContextBand = when {
    percent >= CONTEXT_HIGH_PERCENT -> ContextBand.RESET
    percent >= CONTEXT_WARN_PERCENT -> ContextBand.HANDOFF
    else -> ContextBand.OK
}

/** The wedge angle in degrees for the pie, clamped to a full circle. */
internal fun contextSweep(percent: Double): Float = (percent.coerceIn(0.0, 100.0) / 100.0 * 360.0).toFloat()

internal fun contextLabel(percent: Double): String = "context ${Math.round(percent)}%"

internal fun contextDescription(percent: Double, window: Long? = null): String {
    val note = when (contextBand(percent)) {
        ContextBand.OK -> ""
        ContextBand.HANDOFF -> ", time to write a handoff"
        ContextBand.RESET -> ", close to full"
    }
    val of = if (window != null) " of ${contextWindowText(window)}" else ""
    return "Context window ${Math.round(percent)} percent$of in use$note"
}

/** A reading is shown only while it is recent; an old one reads as unknown. */
internal fun contextFresh(reading: ContextReading?, now: Long): ContextReading? =
    reading?.takeIf { now - it.at <= CONTEXT_STALE_MILLIS }
