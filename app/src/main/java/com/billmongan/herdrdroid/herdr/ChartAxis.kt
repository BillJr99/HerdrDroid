package com.billmongan.herdrdroid.herdr

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The time axis of a usage chart. [reset] is the next one, only when it is still ahead; [guides] are whole clock times. */
internal data class ChartAxis(val from: Long, val now: Long, val end: Long, val reset: Long?, val guides: List<Long>, val byDay: Boolean)

private const val HOUR_MS = 3_600_000L
private const val DAY_MS = 24 * HOUR_MS

/** When the window that ends at [reset] began; null when [label] does not say how long it is. */
internal fun windowStart(label: String, reset: Long, zone: ZoneId): Long? {
    val length = quotaWindowName(label)?.split(' ') ?: return null
    return when (length.last()) {
        "week" -> reset - 7 * DAY_MS
        "5h" -> reset - 5 * HOUR_MS
        "day" -> reset - DAY_MS
        "days" -> length.getOrNull(length.size - 2)?.toLongOrNull()?.let { reset - it * DAY_MS }
        "month" -> Instant.ofEpochMilli(reset).atZone(zone).minusMonths(1).toInstant().toEpochMilli()
        else -> null
    }
}

/**
 * A window's length in milliseconds, from the same rule [windowStart] uses; null when the label does not say.
 * This is the one source for a window whose length depends on the date, such as a calendar month.
 */
internal fun windowLengthMs(label: String, reset: Long, zone: ZoneId): Long? {
    val start = windowStart(label, reset, zone) ?: return null
    return reset - start
}

/**
 * When a quota [item]'s window began: its explicit duration when it has one, else its label's rule, and for an
 * agent whose plan has no known length (Vibe, Kiro) the calendar month ending at [reset]. Older saved readings may
 * have only the label.
 */
internal fun usageWindowStart(item: QuotaItem, reset: Long, zone: ZoneId, agent: String? = null): Long? {
    val nominal = nominalStart(item, reset, zone, agent) ?: return null
    return item.observedReset?.takeIf { it in nominal until reset } ?: nominal
}

/** End of a hypothetical window starting now. Never stored or used for quota holds. */
internal fun QuotaItem.pacePreviewEnd(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
    if (!isEstimableWindow() || estimated || manual || usedPercent != 0.0 || resets != null) return null
    if (durationSeconds == null && WINDOW_MONTH.containsMatchIn(label)) {
        return Instant.ofEpochMilli(now).atZone(zone).plusMonths(1).toInstant().toEpochMilli()
    }
    val seconds = durationSeconds ?: parsedDurationSeconds(label) ?: return null
    if (seconds <= 0 || seconds > (Long.MAX_VALUE - now) / 1000) return null
    return now + seconds * 1000
}

/** A refill can happen before the provider's scheduled reset, even if its next deadline stays fixed. */
internal fun QuotaReading.afterResets(previous: QuotaReading?): QuotaReading {
    if (previous == null || previous.at >= at || previous.estimated || estimated) return this
    return copy(items = items.map { item ->
        if (item.estimated || item.manual || item.resets == null) return@map item
        val old = previous.items.singleOrNull {
            it.label == item.label && it.group == item.group && !it.estimated && !it.manual &&
                it.durationSeconds == item.durationSeconds
        } ?: return@map item
        val deadline = old.resets?.let { resetMillis(it, previous.at) }
        val start = when {
            deadline != null && deadline in (previous.at + 1)..at -> deadline
            refill(old.usedPercent, item.usedPercent) -> at
            else -> old.observedReset
        }
        item.copy(observedReset = start)
    })
}

internal fun refill(before: Double, after: Double): Boolean =
    (before > 0 && after == 0.0) || usageChange(before, after) == UsageChange.Reset

private fun nominalStart(item: QuotaItem, reset: Long, zone: ZoneId, agent: String? = null): Long? {
    val seconds = item.durationSeconds
    if (seconds != null) return seconds.takeIf { it > 0 && it <= reset / 1000 }?.let { reset - it * 1000 }
    windowStart(item.label, reset, zone)?.let { return it }
    parsedDurationSeconds(item.label)?.let { parsed ->
        return parsed.takeIf { it > 0 && it <= reset / 1000 }?.let { reset - it * 1000 }
    }
    // Vibe's gauge and Kiro's report can name a reset without a length; their pace is the calendar month.
    if (isMonthDefaultAgent(agent)) {
        return windowStart("Kiro monthly", reset, zone)
    }
    return null
}

/**
 * From the window's [start] to its next [reset]; with no reset ahead, the last week of readings up to [now], as before.
 * Guides are midnights for more than two days, else whole hours at a step that gives at most eight.
 */
internal fun chartAxis(first: Long, now: Long, reset: Long?, start: Long?, zone: ZoneId): ChartAxis {
    val next = reset?.takeIf { it > now }
    val from = start?.takeIf { next != null && it <= now } ?: maxOf(first, now - PLOT_MS)
    val end = next ?: now
    val span = end - from
    val byDay = span > 2 * DAY_MS
    // Days are calendar days, so a day of 23 or 25 hours still ends at midnight. Past six weeks, about ten lines.
    val dates = generateSequence(Instant.ofEpochMilli(from).atZone(zone).toLocalDate()) {
        it.plusDays(if (span > 45 * DAY_MS) span / (10 * DAY_MS) + 1 else 1)
    }.takeWhile { it.atStartOfDay(zone).toInstant().toEpochMilli() < end }
    val step = listOf(1, 2, 3, 6).firstOrNull { span <= 8 * it * HOUR_MS } ?: 6
    val times = if (byDay) dates.map { it.atStartOfDay(zone).toInstant().toEpochMilli() } else dates.flatMap { date ->
        // A clock time the day skips gives nothing, one it repeats gives both.
        (0 until 24 step step).asSequence().flatMap { h ->
            val clock = LocalDateTime.of(date, java.time.LocalTime.of(h, 0))
            zone.rules.getValidOffsets(clock).asSequence().map { clock.toInstant(it).toEpochMilli() }
        }
    }
    return ChartAxis(from, now, end, next, times.filter { it > from && it < end }.toList(), byDay)
}

private fun format(t: Long, zone: ZoneId, pattern: String) =
    DateTimeFormatter.ofPattern(pattern, Locale.US).format(Instant.ofEpochMilli(t).atZone(zone))

private fun clock(t: Long, zone: ZoneId, is24: Boolean) = format(
    t, zone, if (is24) "HH:mm" else if (Instant.ofEpochMilli(t).atZone(zone).minute == 0) "h a" else "h:mm a")

/** A guide's label: its weekday, its date on an axis longer than a week, or its time. */
internal fun guideLabel(t: Long, axis: ChartAxis, zone: ZoneId, is24: Boolean, dayFirst: Boolean = false): String = when {
    axis.byDay && axis.end - axis.from > 8 * DAY_MS -> format(t, zone, if (dayFirst) "d/M" else "M/d")
    axis.byDay || Instant.ofEpochMilli(t).atZone(zone).toLocalTime() == java.time.LocalTime.MIDNIGHT -> format(t, zone, "EEE")
    else -> clock(t, zone, is24)
}

/** "Resets Thu 3 AM"; a reset a week or more away has its date too. */
internal fun resetLabel(reset: Long, now: Long, zone: ZoneId, is24: Boolean, dayFirst: Boolean = false): String =
    "Resets ${format(reset, zone, if (reset - now < 6 * DAY_MS) "EEE" else if (dayFirst) "EEE d/M" else "EEE M/d")} ${clock(reset, zone, is24)}"

/**
 * The left edge of each label, centred on its line where it fits, or null for one that would overlap. [firstChoice]
 * is placed before the others, which go from left to right.
 */
internal fun placeLabels(centers: List<Float>, widths: List<Int>, total: Int, gap: Int, firstChoice: Int): List<Int?> {
    val out = MutableList<Int?>(centers.size) { null }
    for (i in listOf(firstChoice) + centers.indices.filter { it != firstChoice }) {
        if (widths[i] > total) continue
        val left = (centers[i] - widths[i] / 2f).toInt().coerceIn(0, total - widths[i])
        val clear = out.indices.all { k -> out[k]?.let { left >= it + widths[k] + gap || it >= left + widths[i] + gap } ?: true }
        if (clear) out[i] = left
    }
    return out
}
