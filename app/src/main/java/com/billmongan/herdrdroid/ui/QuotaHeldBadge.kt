package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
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
import com.billmongan.herdrdroid.herdr.pacePreviewEnd
import com.billmongan.herdrdroid.herdr.usageWindowStart
import com.billmongan.herdrdroid.herdr.PaneQuotaHold
import com.billmongan.herdrdroid.herdr.PaceWindow
import com.billmongan.herdrdroid.herdr.PaneQuotaReading
import com.billmongan.herdrdroid.herdr.real
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.itemsForModel
import com.billmongan.herdrdroid.herdr.isEstimableWindow
import com.billmongan.herdrdroid.herdr.parsedDurationSeconds
import com.billmongan.herdrdroid.herdr.planForModel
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
    val held = liveHold(reading, model, hold)
    val missingModel = figure == null && reading?.plan != null
    if (held == null && figure == null && (missingModel || QuotaProfiles.noPlan(agent))) return
    val pace = reading?.takeIf { it.planForModel(model) != null }?.let { paceStatus(it.itemsForModel(model), now.toEpochMilli(), it.estimated, it.at, agent = agent) }
    val stale = (figure != null && quotaAge(figure, now) != null) || reading?.paceExpired(now) == true
    val label = drawerPace(pace, stale)
    if (figure != null && (reading?.planForModel(model) == null || held != null || stale)) PaneQuotaText(figure, withServer)
    if (held == null && figure != null && reading?.planForModel(model) != null) {
        if (stale) Text(label, color = Palette.Muted, fontSize = 12.sp)
        else AgentPaceRows(reading, model, now.toEpochMilli(), figure.from, agent)
    }
    if (held == null) {
        val status = quotaStatus(figure, reading, held, now, agent, hold, model)
        // Keep hold, remote account and limit notices alongside the drawer's pace.
        if (figure == null || pace == null || reading?.from != null || reading?.plan == null ||
            figure.usedPercent >= QUOTA_HOLD_PERCENT || status.startsWith("At limit") || status == "Was at limit") {
            Text(status, color = Palette.Muted, fontSize = 12.sp)
        }
    } else {
        if (figure == null && !missingModel && !QuotaProfiles.noPlan(agent)) Text(quotaMissing(reading, agent), color = Palette.Muted, fontSize = 12.sp)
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
}

/**
 * 2.3.11 (hd2311-pace): one line per real window of the active model group, each with its own
 * percent, a bar whose contrasting tick marks how much of the window has passed, and the direction
 * in words. A known percentage without a reset or length still has a bar, with no pace tick.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AgentPaceRows(reading: QuotaReading?, model: String?, nowMs: Long, from: String?, agent: String? = null) {
    if (reading?.planForModel(model) == null) return
    val rows = reading.itemsForModel(model)
        .map { item -> item to paceOf(item, nowMs, reading.estimated, reading.at, agent = agent) }
        .distinctBy { it.first.label + "|" + (it.first.group ?: "") + "|" + (it.first.resets ?: "") }
    if (rows.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        rows.forEach { (item, pace) ->
            val window = item.pace?.let { paceWindowName(item.label, it) } ?: paceWindow(item.label)
            val ink = pace?.let { paceInk(it.word) } ?: Palette.Muted
            val preview = item.pacePreviewEnd(nowMs) != null
            val direction = when {
                preview -> "If started now"
                pace != null -> paceWord(pace) + if (pace.estimated) " (estimated)" else ""
                item.resets == null -> "Reset unknown"
                else -> "Pace unavailable"
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth().testTag("agent-pace-row-$window").semantics {
                    contentDescription = "$direction ($window), ${quotaPercent(item.usedPercent)} used" +
                        (pace?.let { ", ${quotaPercent(it.elapsedPercent)} elapsed" } ?: "") +
                        from?.let { " from $it" }.orEmpty()
                },
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(window, color = Palette.Muted, fontSize = 12.sp, maxLines = 1)
                if (from != null) Text("from $from", color = Palette.Muted, fontSize = 12.sp)
                Text(quotaPercent(item.usedPercent), color = Palette.Muted, fontSize = 12.sp, maxLines = 1)
                PaceCanvas(item.usedPercent, if (preview) 0.0 else pace?.elapsedPercent, ink, window)
                Text(direction, color = ink, fontSize = 12.sp, maxLines = 1, modifier = Modifier.testTag("agent-pace-direction-$window"))
            }
        }
    }
}

/** The fill is usage. A contrasting tick marks elapsed time even inside the fill. */
@Composable
private fun PaceCanvas(usedPercent: Double, elapsedPercent: Double?, ink: Color, window: String) {
    val track = Palette.Line
    val gap = Palette.Card
    val fill = Palette.Muted
    Canvas(Modifier.size(68.dp, 14.dp).testTag("agent-pace-bar-$window")) {
        val width = size.width - 8.dp.toPx()
        val start = Offset(2.dp.toPx(), center.y)
        val used = width * (usedPercent / 100).toFloat().coerceIn(0f, 1f)
        drawLine(track, start, start.copy(x = start.x + width), 4.dp.toPx())
        drawLine(fill, start, start.copy(x = start.x + used), 4.dp.toPx())
        if (elapsedPercent == null) return@Canvas
        val tick = start.x + width * (elapsedPercent / 100).toFloat().coerceIn(0f, 1f)
        val top = Offset(tick, 1.dp.toPx())
        val bottom = Offset(tick, size.height - 1.dp.toPx())
        drawLine(gap, top, bottom, 4.dp.toPx())
        drawLine(ink, top, bottom, 2.dp.toPx())
    }
}

/** The direction word for a row: the same "Ahead of pace" form the drawer uses, not the status's "Above pace". */
private fun paceWord(pace: PaceStatus): String = when (pace.word) {
    "At limit" -> "At limit"
    "Above pace" -> paceDirection(pace.usedPercent, pace.elapsedPercent)
    else -> pace.word
}

/** Subtle theme ink for a direction: orange for ahead or at limit, green for behind, muted for on pace. */
private fun paceInk(word: String): Color = when (word) {
    "At limit", "Above pace" -> Palette.OrangeInk
    "Behind pace" -> Palette.Green
    else -> Palette.Muted
}

/** The worst window's pace against the part of it that has passed (2.3.5, the user plans by pace). */
internal data class PaceStatus(
    val word: String, val window: String, val usedPercent: Double, val elapsedPercent: Double, val estimated: Boolean,
    /** The short name to show, when the resolved length is known; empty means [paceWindow] reads the label. */
    val windowName: String = "",
)

internal fun QuotaReading.paceExpired(now: java.time.Instant) =
    past || offline || now.toEpochMilli() - at > QUOTA_REPORT_MAX_AGE_MS

internal fun drawerPace(pace: PaceStatus?, stale: Boolean): String {
    if (stale || pace == null) return "Pace unavailable"
    val label = paceDirection(pace.usedPercent, pace.elapsedPercent)
    return "$label (${paceDisplayName(pace)})" + if (pace.estimated) " (estimated)" else ""
}

/** The window's shown name: the resolved length's own short name, else the label's word. */
private fun paceDisplayName(pace: PaceStatus): String = pace.windowName.ifEmpty { paceWindow(pace.window) }

private fun paceDirection(used: Double, elapsed: Double) = when {
    used > elapsed + 1.0 -> "Ahead of pace"
    used < elapsed - 1.0 -> "Behind pace"
    else -> "On pace"
}

/** Compare use to elapsed time within one percentage point. A limit takes priority. */
internal fun paceStatus(items: List<QuotaItem>, nowMs: Long, estimated: Boolean = false, observedAt: Long = nowMs,
                        zone: java.time.ZoneId = java.time.ZoneId.systemDefault(), agent: String? = null): PaceStatus? {
    var worst: PaceStatus? = null
    for (item in items) {
        val pace = paceOf(item, nowMs, estimated, observedAt, zone, agent) ?: continue
        if (worst == null || paceRank(pace.word) > paceRank(worst.word)) worst = pace
    }
    return worst
}

/** One window's pace against the part of it that has passed, or null when it has no reset or length to compare. */
private fun paceOf(item: QuotaItem, nowMs: Long, estimated: Boolean = false, observedAt: Long = nowMs,
                    zone: java.time.ZoneId = java.time.ZoneId.systemDefault(), agent: String? = null): PaceStatus? {
    // 2.3.24: a resolved window from the provider's own duration, the label, the agent's default or earlier resets.
    item.pace?.let { win ->
        if (nowMs < win.start || win.end <= nowMs) return null
        val elapsed = (nowMs - win.start).toDouble() / (win.end - win.start)
        val word = paceWord(item.usedPercent, elapsed * 100.0)
        return PaceStatus(word, item.label, item.usedPercent, elapsed * 100.0,
            estimated || item.estimated || win.estimated, paceWindowName(item.label, win))
    }
    val reset = item.resets?.let { com.billmongan.herdrdroid.herdr.resetMillis(it, observedAt) } ?: return null
    val start = usageWindowStart(item, reset, zone, agent) ?: return null
    if (nowMs < start || reset <= nowMs) return null
    val elapsed = (nowMs - start).toDouble() / (reset - start)
    val direction = paceDirection(item.usedPercent, elapsed * 100.0)
    val word = when {
        item.usedPercent >= QUOTA_HOLD_PERCENT -> "At limit"
        direction == "Ahead of pace" -> "Above pace"
        else -> direction
    }
    return PaceStatus(word, item.label, item.usedPercent, elapsed * 100.0, estimated || item.estimated, paceWindow(item.label))
}

/** The direction word for one resolved window; [paceDirection] names the same three ways. */
private fun paceWord(usedPercent: Double, elapsedPercent: Double): String = when {
    usedPercent >= QUOTA_HOLD_PERCENT -> "At limit"
    paceDirection(usedPercent, elapsedPercent) == "Ahead of pace" -> "Above pace"
    else -> paceDirection(usedPercent, elapsedPercent)
}

private fun paceRank(word: String): Int = when (word) {
    "At limit" -> 3
    "Above pace" -> 2
    "On pace" -> 1
    else -> 0
}

/** The window's short name for one with a resolved pace: its length, unless the label's own word measures the same. */
private fun paceWindowName(label: String, win: PaceWindow): String {
    val length = win.end - win.start
    val named = paceWindow(label)
    if (named != label && namesLength(named, length)) return named
    return when {
        length == 18_000_000L -> "5h"
        length in 6 * 86_400_000L..8 * 86_400_000L -> "week"
        length in 28 * 86_400_000L..31 * 86_400_000L -> "month"
        length >= 86_400_000L -> "${length / 86_400_000L} day"
        else -> label
    }
}

private fun namesLength(name: String, length: Long): Boolean = when (name) {
    "5h" -> length == 18_000_000L
    "week" -> length in 6 * 86_400_000L..8 * 86_400_000L
    "month" -> length in 28 * 86_400_000L..31 * 86_400_000L
    "day" -> length in 22 * 3_600_000L..26 * 3_600_000L
    else -> false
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
    val old = quotaAge(figure, now) != null || reading.paceExpired(now)
    // 2.2.32: an old figure stands beside this with its age, so it says what was so then.
    if (old && (realPercent ?: 0.0) >= QUOTA_HOLD_PERCENT) return "Was at limit"
    val pace = paceStatus(reading.itemsForModel(model), now.toEpochMilli(), reading.estimated, reading.at, agent = agent)
    if (pace == null) {
        // No reset or no duration: no word on pace, only the figure and what is missing (2.3.5; 2.3.24).
        val pct = quotaPercent(realPercent ?: figure.usedPercent)
        if (old) return "Was $pct used"
        val windows = reading.itemsForModel(model).filter { it.isEstimableWindow() }
        val missing = when {
            windows.isEmpty() -> "no usage window known"
            windows.none { it.resets != null } -> "no reset known"
            windows.none {
                it.durationSeconds != null || parsedDurationSeconds(it.label) != null || WINDOW_MONTH.containsMatchIn(it.label)
            } -> "no window length known"
            else -> "outside the window"
        }
        return "$pct used · $missing"
    }
    val est = if (pace.estimated) " (estimated)" else ""
    if (old) return "Pace unavailable"
    return when (pace.word) {
        "At limit" -> "At limit" + est
        "Above pace" -> "Above pace (${paceDisplayName(pace)})" + est
        "Behind pace" -> "Behind pace (${paceDisplayName(pace)})" + est
        else -> "On pace (${paceDisplayName(pace)})" + est
    }
}

/** The Usage screen's longer form: "Above pace this week, 35% used, 17% of the time gone". */
internal data class PaceDetail(val text: String, val highlight: Boolean)

internal fun quotaStatusDetail(reading: QuotaReading?, now: java.time.Instant = java.time.Instant.now(), agent: String? = null): PaceDetail? {
    if (reading?.plan == null) return null
    val pace = paceStatus(reading.items, now.toEpochMilli(), reading.estimated, reading.at, agent = agent) ?: return null
    if (reading.paceExpired(now)) return PaceDetail("Pace unavailable", false)
    val est = if (pace.estimated) " (estimated)" else ""
    val window = paceDisplayName(pace)
    val thisWindow = if (window == "5h") "this 5 hours" else "this $window"
    return PaceDetail(
        pace.word + " " + thisWindow + ", ${quotaPercent(pace.usedPercent)} used, ${quotaPercent(pace.elapsedPercent)} of the time gone" + est,
        highlight = pace.word == "Above pace" || pace.word == "At limit",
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
