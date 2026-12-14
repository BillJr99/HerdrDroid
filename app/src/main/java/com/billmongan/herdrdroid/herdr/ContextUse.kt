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

/** A token quantity such as "202K", "82.4k", "1M", or "500000", parsed to a whole token count. */
internal fun parseTokenSize(text: String): Long? {
    val t = text.trim()
    val unit = t.lastOrNull()?.lowercaseChar()
    val mult = when (unit) {
        'k' -> 1_000.0
        'm' -> 1_000_000.0
        else -> 1.0
    }
    val numText = if (unit == 'k' || unit == 'm') t.dropLast(1) else t
    val n = numText.toDoubleOrNull() ?: return null
    val total = n * mult
    return if (total.isFinite() && total >= 1.0 && total <= 1e9) Math.round(total) else null
}

private val HERMES_CTX_TOKENS = Regex("""~?(\d+(?:\.\d+)?[KkMm]?)/(\d+(?:\.\d+)?[KkMm])(?=\s*(?:[·│]|$))""")
private val HERMES_CTX_BAR = Regex("""\[[^\]]*]\s*~?(\d+(?:\.\d+)?)%""")
private val HERMES_CTX_COMPACT = Regex("""☤\s+\S[^·│]*[·│]\s*~?(\d+(?:\.\d+)?)%\s*(?:[·│]|$)""")
private val OMP_CTX_GAUGE = Regex("""▶[─━╶╴╎┃.\u2026\s]*?(\d+(?:\.\d+)?)%[─━╶╴╎┃.\u2026\s]*?(\d+(?:\.\d+)?[KkMm])[─━\s]*$""")
private val PI_CTX_USAGE = Regex("""(?<!CH)\b(\d+(?:\.\d+)?)%/(\d+(?:\.\d+)?[KkMm])\b""")
private val VIBE_CTX_TOKENS = Regex("""·\s*ctx\s+[▏▎▍▌▋▊▉█░▓▒\s]*(\d+(?:\.\d+)?[KkMm]?)/(\d+(?:\.\d+)?[KkMm])\b""", RegexOption.IGNORE_CASE)
private val VIBE_CTX_COMPACT = Regex("""·\s*ctx\s+[▏▎▍▌▋▊▉█░▓▒\s]*(\d+(?:\.\d+)?)%(?:\s|$)""", RegexOption.IGNORE_CASE)
private val JUNIE_CTX_GAUGE = Regex("""^\s*~\s+junie\s+.*⌘.+\s+(\d+)% context used\s*$""")
private val KIRO_CTX_GAUGE = Regex("""·\s*[◔◕◑◐○●]\s*(\d+(?:\.\d+)?)%(?:\s|$)""")
private val OPENCODE_CTX_USAGE = Regex("""\b\d+(?:\.\d+)?[KkMm]?\s*\((\d+(?:\.\d+)?)%\)\s+ctrl\+p\s+commands\b""", RegexOption.IGNORE_CASE)

/**
 * 2.2.13: context window usage read directly from the visible footer of agents that print it
 * (Hermes, Kiro, Mistral Vibe, Pi, Oh My Pi, OpenCode), for panes whose snapshot row is missing
 * or stale or while connecting to a server without a snapshot file.
 */
internal fun footerContext(agent: String?, screen: String, now: Long): ContextReading? {
    val kind = ruleAgent(agent) ?: return null
    val lines = stripAnsi(screen).lines().map { it.trimEnd() }.filter { it.isNotBlank() }.takeLast(10)
    if (lines.isEmpty()) return null
    for (line in lines.asReversed()) {
        val hit: Pair<Double, Long?>? = when (kind) {
            "hermes" -> if ('☤' in line) {
                val tokMatch = HERMES_CTX_TOKENS.find(line)
                val win = tokMatch?.groupValues?.get(2)?.let(::parseTokenSize)
                val barPct = HERMES_CTX_BAR.find(line)?.groupValues?.get(1)?.toDoubleOrNull()
                val compactPct = if (barPct == null) HERMES_CTX_COMPACT.find(line)?.groupValues?.get(1)?.toDoubleOrNull() else null
                val pct = barPct ?: compactPct ?: tokMatch?.let { m ->
                    val rawUsed = m.groupValues[1]
                    val usedNum = rawUsed.toDoubleOrNull()
                    val used = if (usedNum == 0.0) 0.0 else parseTokenSize(rawUsed)?.toDouble()
                    if (used != null && win != null && win > 0L) used / win * 100.0 else null
                }
                pct?.let { it to win }
            } else null
            "omp" -> if ('▶' in line) {
                OMP_CTX_GAUGE.find(line)?.let { m ->
                    val pct = m.groupValues[1].toDoubleOrNull()
                    val win = parseTokenSize(m.groupValues[2])
                    if (pct != null && win != null) pct to win else null
                }
            } else null
            "pi" -> {
                val usage = if ('↑' in line || '↓' in line) PI_CTX_USAGE.find(line) else null
                if (usage != null) {
                    val pct = usage.groupValues[1].toDoubleOrNull()
                    val win = parseTokenSize(usage.groupValues[2])
                    if (pct != null && win != null) pct to win else null
                } else if ('▶' in line && line.trimStart().startsWith("π")) {
                    OMP_CTX_GAUGE.find(line)?.let { m ->
                        val pct = m.groupValues[1].toDoubleOrNull()
                        val win = parseTokenSize(m.groupValues[2])
                        if (pct != null && win != null) pct to win else null
                    }
                } else null
            }
            "vibe" -> {
                val tok = VIBE_CTX_TOKENS.find(line)
                if (tok != null) {
                    val rawUsed = tok.groupValues[1]
                    val used = if (rawUsed.toDoubleOrNull() == 0.0) 0.0 else parseTokenSize(rawUsed)?.toDouble()
                    val win = parseTokenSize(tok.groupValues[2])
                    if (used != null && win != null && win > 0L) (used / win * 100.0) to win else null
                } else {
                    VIBE_CTX_COMPACT.find(line)?.groupValues?.get(1)?.toDoubleOrNull()?.let { it to null }
                }
            }
            "junie" -> if (line == lines.last()) JUNIE_CTX_GAUGE.find(line)?.groupValues?.get(1)?.toDoubleOrNull()?.let { it to null } else null
            "kiro", "kiro-cli" -> KIRO_CTX_GAUGE.find(line)?.groupValues?.get(1)?.toDoubleOrNull()?.let { it to null }
            "opencode" -> OPENCODE_CTX_USAGE.find(line)?.groupValues?.get(1)?.toDoubleOrNull()?.let { it to null }
            else -> null
        }
        if (hit != null && hit.first.isFinite() && hit.first in 0.0..100.0) {
            return ContextReading(hit.first, now, hit.second)
        }
    }
    return null
}

/**
 * Combines the server snapshot map with live footer context from [screen]. A live footer reading
 * supplies the freshest percentage when [screenReadAt] is positive and newer than the snapshot.
 * An unstamped footer can fill missing context. Probe panes never report context.
 */
internal fun resolveContext(
    pane: Pane?,
    snapshotMap: Map<String, ContextReading>,
    screen: String,
    now: Long,
    screenReadAt: Long = now,
): ContextReading? {
    if (pane == null || pane.isProbe) return null
    val rawSnapshot = when {
        pane.tabLabel.isNotBlank() -> snapshotMap[pane.tabLabel]
            ?: snapshotMap.entries.firstOrNull { it.key.equals(pane.tabLabel, ignoreCase = true) }?.value
        !pane.agent.isNullOrBlank() -> snapshotMap.entries.firstOrNull { it.key.equals(pane.agent, ignoreCase = true) }?.value
        else -> null
    }
    val snapshot = contextFresh(rawSnapshot, now)
    val live = footerContext(pane.agent, screen, screenReadAt)
    return if (live != null && (snapshot == null || (screenReadAt > 0L && live.at > snapshot.at)))
        live.copy(window = live.window ?: snapshot?.window) else snapshot
}

/**
 * The screen text that may supply a footer context reading: only text from a pane read that succeeded.
 * While the latest read failed, do not use retained text as evidence of current context.
 */
internal fun contextScreenEvidence(readProblem: String?, screen: String): String =
    if (readProblem == null) screen else ""

/** A reading is shown only while it is recent; an old one reads as unknown. */
internal fun contextFresh(reading: ContextReading?, now: Long): ContextReading? =
    reading?.takeIf { now - it.at <= CONTEXT_STALE_MILLIS }
