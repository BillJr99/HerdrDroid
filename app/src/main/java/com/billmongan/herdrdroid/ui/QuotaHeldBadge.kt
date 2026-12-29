package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaProfiles
import com.billmongan.herdrdroid.herdr.WINDOW_DAY
import com.billmongan.herdrdroid.herdr.WINDOW_FIVE_HOUR
import com.billmongan.herdrdroid.herdr.WINDOW_MONTH
import com.billmongan.herdrdroid.herdr.WINDOW_WEEK
import com.billmongan.herdrdroid.herdr.windowLengthMs
import com.billmongan.herdrdroid.herdr.PaneQuotaHold
import com.billmongan.herdrdroid.herdr.PaneQuotaReading
import com.billmongan.herdrdroid.herdr.real
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.itemsForModel
import com.billmongan.herdrdroid.herdr.quotaGroupNote
import com.billmongan.herdrdroid.herdr.quotaHeldLabel
import com.billmongan.herdrdroid.quota.QUOTA_HOLD_PERCENT
import com.billmongan.herdrdroid.quota.QUOTA_REPORT_MAX_AGE_MS
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

internal val LocalDayFirst = androidx.compose.runtime.compositionLocalOf { false }
internal val LocalQuotaClock24 = androidx.compose.runtime.compositionLocalOf { false }

@Composable
internal fun quotaResetText(raw: String): String? =
    com.billmongan.herdrdroid.herdr.holdReset(raw, ZonedDateTime.now(), LocalQuotaClock24.current, LocalDayFirst.current)

@Composable
internal fun AgentQuota(figure: PaneQuotaReading?, reading: QuotaReading?, model: String?, hold: PaneQuotaHold?, agent: String? = null, withServer: Boolean = true) {
    val now by produceState(java.time.Instant.now(), figure) {
        value = java.time.Instant.now()
        if (figure != null) {
            while (true) {
                delay(30_000)
                value = java.time.Instant.now()
            }
        }
    }
    figure?.let { PaneQuotaText(it, withServer) }
    val held = liveHold(reading, model, hold)
    val pace = reading?.let { paceStatus(it.itemsForModel(model), now.toEpochMilli(), it.estimated, it.at) }
    val label = drawerPace(pace, figure != null && quotaAge(figure, now) != null)
    if (held == null && figure != null) {
        if (pace == null || quotaAge(figure, now) != null) Text(label, color = Palette.Muted, fontSize = 12.sp)
        else PaceBar(pace, label)
    }
    if (held == null) {
        val status = quotaStatus(figure, reading, held, now, agent, hold, model)
        // Keep hold, remote account and limit notices alongside the drawer's pace.
        if (figure == null || pace == null || reading?.from != null || reading?.plan == null ||
            figure.usedPercent >= QUOTA_HOLD_PERCENT || status.startsWith("At limit") || status == "Was at limit") {
            Text(status, color = Palette.Muted, fontSize = 12.sp)
        }
    } else {
        if (figure == null && !QuotaProfiles.noPlan(agent)) Text(quotaMissing(reading, agent), color = Palette.Muted, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics {
            contentDescription = if (pace == null || figure == null) held else "$held, $label"
        }) {
            val ink = Palette.Muted
            Canvas(Modifier.size(16.dp)) {
                for (x in listOf(3.dp, 8.dp)) drawLine(ink, Offset(x.toPx(), 3.dp.toPx()), Offset(x.toPx(), 13.dp.toPx()), 3.dp.toPx())
            }
            Text(held, color = ink, fontSize = 12.sp)
        }
    }
    quotaGroupNote(reading, model)?.let { Text(it, color = Palette.Muted, fontSize = 12.sp) }
}

/** The fill is usage. A contrasting tick marks elapsed time even inside the fill. */
@Composable
private fun PaceBar(pace: PaceStatus, label: String) {
    val ink = Palette.Muted
    val track = Palette.Line
    val gap = Palette.Card
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics {
        contentDescription = "$label, ${quotaPercent(pace.usedPercent)} used, ${quotaPercent(pace.elapsedPercent)} elapsed"
    }) {
        Canvas(Modifier.size(68.dp, 14.dp)) {
            val width = size.width - 8.dp.toPx()
            val start = Offset(2.dp.toPx(), center.y)
            val tick = start.x + width * (pace.elapsedPercent / 100).toFloat().coerceIn(0f, 1f)
            val used = width * (pace.usedPercent / 100).toFloat().coerceIn(0f, 1f)
            drawLine(track, start, start.copy(x = start.x + width), 4.dp.toPx())
            drawLine(ink, start, start.copy(x = start.x + used), 4.dp.toPx())
            val top = Offset(tick, 1.dp.toPx())
            val bottom = Offset(tick, size.height - 1.dp.toPx())
            drawLine(gap, top, bottom, 4.dp.toPx())
            drawLine(ink, top, bottom, 2.dp.toPx())
        }
        Text(paceWindow(pace.window), color = ink, fontSize = 12.sp)
    }
}

/** The worst window's pace against the part of it that has passed (2.3.5, the user plans by pace). */
internal data class PaceStatus(
    val word: String, val window: String, val usedPercent: Double, val elapsedPercent: Double, val estimated: Boolean,
)

internal fun drawerPace(pace: PaceStatus?, stale: Boolean): String {
    if (pace == null) return "Pace unavailable"
    val label = paceDirection(pace.usedPercent, pace.elapsedPercent)
    val prefix = if (stale) "Was " + label.lowercase() else label
    return "$prefix (${paceWindow(pace.window)})" + if (pace.estimated) " (estimated)" else ""
}

private fun paceDirection(used: Double, elapsed: Double) = when {
    used > elapsed + 1.0 -> "Ahead of pace"
    used < elapsed - 1.0 -> "Behind pace"
    else -> "On pace"
}

/** Compare use to elapsed time within one percentage point. A limit takes priority. */
internal fun paceStatus(items: List<QuotaItem>, nowMs: Long, estimated: Boolean = false, observedAt: Long = nowMs,
                        zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): PaceStatus? {
    var worst: PaceStatus? = null
    for (item in items) {
        val reset = item.resets?.let { com.billmongan.herdrdroid.herdr.resetMillis(it, observedAt) } ?: continue
        // The item's own duration when it has one, else the same rule the chart uses, so a restored
        // reading (which loses durationSeconds) and a multi-day or calendar-month label stay right.
        val lengthMs = item.durationSeconds?.times(1000L) ?: windowLengthMs(item.label, reset, zone)
            ?: com.billmongan.herdrdroid.herdr.durationOf(item.label)?.times(1000L) ?: continue
        if (lengthMs <= 0L || reset <= nowMs) continue
        val elapsed = 1.0 - (reset - nowMs).toDouble() / lengthMs
        if (elapsed < 0.0) continue
        val direction = paceDirection(item.usedPercent, elapsed * 100.0)
        val word = when {
            item.usedPercent >= QUOTA_HOLD_PERCENT -> "At limit"
            direction == "Ahead of pace" -> "Above pace"
            else -> direction
        }
        if (worst == null || paceRank(word) > paceRank(worst.word)) {
            worst = PaceStatus(word, item.label, item.usedPercent, elapsed * 100.0, estimated || item.estimated)
        }
    }
    return worst
}

private fun paceRank(word: String): Int = when (word) {
    "At limit" -> 3
    "Above pace" -> 2
    "On pace" -> 1
    else -> 0
}

/** "week", "5h", "month": the window's short name for the menu form. */
internal fun paceWindow(label: String): String = when {
    WINDOW_FIVE_HOUR.containsMatchIn(label) -> "5h"
    WINDOW_WEEK.containsMatchIn(label) -> "week"
    WINDOW_MONTH.containsMatchIn(label) -> "month"
    WINDOW_DAY.containsMatchIn(label) -> "day"
    else -> label
}

internal fun quotaStatus(figure: PaneQuotaReading?, reading: QuotaReading?, held: String?, now: java.time.Instant = java.time.Instant.now(), agent: String? = null, hold: PaneQuotaHold? = null, model: String? = null): String {
    // 2.3.0: an estimate never makes a pane look held; the status compares the last real figure. Only a reset that has
    // passed estimates less than that, and then the window is no longer at its limit.
    val last = figure?.realPercent ?: reading?.real()?.plan?.usedPercent ?: figure?.usedPercent
    val realPercent = if (figure?.estimated == true && last != null) minOf(last, figure.usedPercent) else last
    held?.let { return it }
    if (figure == null) {
        // A free route has no plan at all: the reason alone, with no hold note (2.2.32).
        if (QuotaProfiles.noPlan(agent)) return quotaMissing(reading, agent)
        return quotaMissing(reading, agent) + if (reading?.plan == null) " · ${unheld(hold)}" else ""
    }
    // 2.3.1: the user's own limit warns; a hold on it would have come first, as held.
    if (figure.manual && figure.usedPercent >= QUOTA_HOLD_PERCENT) {
        return (if (figure.usedPercent > 100) "Over" else "At") + " the limit you set"
    }
    // Another server's account at its limit is no hold on this pane; only this pane's own server can say that.
    if (reading?.from != null) {
        return if ((realPercent ?: 0.0) >= QUOTA_HOLD_PERCENT) "At limit on ${reading.from} · ${unheld(hold)}" else unheld(hold)
    }
    if (reading?.plan == null) return unheld(hold)
    val old = quotaAge(figure, now) != null
    // 2.2.32: an old figure stands beside this with its age, so it says what was so then.
    if (old && (realPercent ?: 0.0) >= QUOTA_HOLD_PERCENT) return "Was at limit"
    val pace = paceStatus(reading.itemsForModel(model), now.toEpochMilli(), reading.estimated, reading.at)
    if (pace == null) {
        // No reset or no duration: no word on pace, only the figure (2.3.5).
        val pct = quotaPercent(realPercent ?: figure.usedPercent)
        return if (old) "Was $pct used" else "$pct used"
    }
    val est = if (pace.estimated) " (estimated)" else ""
    if (old) {
        return when (pace.word) {
            "At limit" -> "Was at limit"
            "Above pace" -> "Was above pace"
            "Behind pace" -> "Was behind pace"
            else -> "Was on pace"
        } + est
    }
    return when (pace.word) {
        "At limit" -> "At limit" + est
        "Above pace" -> "Above pace (${paceWindow(pace.window)})" + est
        "Behind pace" -> "Behind pace (${paceWindow(pace.window)})" + est
        else -> "On pace (${paceWindow(pace.window)})" + est
    }
}

/** The Usage screen's longer form: "Above pace this week, 35% used, 17% of the time gone". */
internal data class PaceDetail(val text: String, val highlight: Boolean)

internal fun quotaStatusDetail(reading: QuotaReading?, now: java.time.Instant = java.time.Instant.now()): PaceDetail? {
    if (reading?.plan == null) return null
    val pace = paceStatus(reading.items, now.toEpochMilli(), reading.estimated, reading.at) ?: return null
    val stale = reading.past || reading.offline ||
        now.toEpochMilli() - reading.at > QUOTA_REPORT_MAX_AGE_MS
    val est = if (pace.estimated) " (estimated)" else ""
    val window = paceWindow(pace.window)
    val thisWindow = if (window == "5h") "this 5 hours" else "this $window"
    val word = if (stale) when (pace.word) {
        "At limit" -> "Was at limit"
        "Above pace" -> "Was above pace"
        "Behind pace" -> "Was behind pace"
        else -> "Was on pace"
    } else pace.word
    return PaceDetail(
        word + " " + thisWindow + ", ${quotaPercent(pace.usedPercent)} used, ${quotaPercent(pace.elapsedPercent)} of the time gone" + est,
        highlight = (pace.word == "Above pace" || pace.word == "At limit") && !stale,
    )
}

private fun unheld(hold: PaneQuotaHold?): String = if (hold?.none == true) "No hold" else "Hold unknown"

/**
 * Why a pane has no figure: its route has no plan, nothing reads its agent's usage, nothing was read yet, or its account
 * has a figure per model group and its model isn't known.
 */
internal fun quotaMissing(reading: QuotaReading?, agent: String?): String = when {
    reading?.plan != null -> "Quota depends on the model"
    QuotaProfiles.noPlan(agent) -> "No plan quota"
    agent != null && QuotaProfiles.forAgent(agent)?.hasPassiveSource != true -> "No quota to read"
    else -> "Quota unknown"
}

@Composable
internal fun QuotaHeldBadge(reading: QuotaReading?, model: String? = null, hold: PaneQuotaHold? = null) {
    liveHold(reading, model, hold)?.let { HeldText(it) }
    quotaGroupNote(reading, model)?.let { Text(it, color = Palette.Muted, fontSize = 12.sp) }
}

@Composable
private fun HeldText(label: String) {
    Text(label, color = Palette.OrangeInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
}

@Composable
internal fun liveHold(reading: QuotaReading?, model: String?, hold: PaneQuotaHold?): String? {
    val dayFirst = LocalDayFirst.current
    val clock24 = LocalQuotaClock24.current
    // A missing report can produce a fresh timestamp on every composition. Publish only
    // the displayed label so restarting the ticker cannot trigger another composition.
    fun label() = quotaHeldLabel(reading, ZonedDateTime.now(), hold, model, compact = true, clock24 = clock24, dayFirst = dayFirst)
    val initial = label() ?: return null
    val held by produceState<String?>(initial, reading, hold, model, clock24, dayFirst) {
        value = initial
        while (value != null) {
            delay(30_000)
            value = label()
        }
    }
    return held
}
