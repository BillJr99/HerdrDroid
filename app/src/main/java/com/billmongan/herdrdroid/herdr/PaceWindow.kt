package com.billmongan.herdrdroid.herdr

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** One reset time the app has seen for one quota window (2.3.24). [at] is when it read it, [reset] what it named. */
internal data class SeenReset(val at: Long, val reset: Long, /** The provider's own reset text, kept so the same reset read in another time zone collapses. */
                              val text: String? = null, /** True when the moment was a refill the app saw, not a reset the provider named. */
                              val inferred: Boolean = false)

/**
 * The window pace is measured against (2.3.24). It is the provider's own start and end when they are known,
 * else the agent's default month or a cadence seen from earlier resets; [estimated] says which.
 */
data class PaceWindow(val start: Long, val end: Long, val estimated: Boolean)

/** A cadence shorter than an hour is never a window: relative labels move by minutes between readings. */
internal const val MIN_CADENCE_MS = 3_600_000L

/** The cadence seen for one window: its last reset moment and the smallest plausible gap between resets. */
private data class Cadence(val anchor: Long, val length: Long)

/**
 * Vibe and Kiro report a plan without naming its window length, so their pace uses the calendar month
 * (Bill, 2027-01-01: "infer these from the last reset when not explicitly known"). No other agent has a default.
 */
internal fun isMonthDefaultAgent(agent: String?): Boolean =
    QuotaProfiles.forAgent(agent)?.agents?.first() in setOf("vibe", "kiro")

/** The first instant of the calendar month that holds [at]. */
internal fun calendarMonthStart(at: Long, zone: ZoneId): Long =
    Instant.ofEpochMilli(at).atZone(zone).let {
        it.withDayOfMonth(1).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
    }

/** The first instant of the next calendar month, for the pace window of a default month. */
internal fun calendarMonthEnd(at: Long, zone: ZoneId): Long =
    Instant.ofEpochMilli(at).atZone(zone).let {
        it.withDayOfMonth(1).toLocalDate().plusMonths(1).atStartOfDay(zone).toInstant().toEpochMilli()
    }

/** One calendar month before [reset], keeping its time of day; a provider's reset ends its month here. */
private fun monthStartBefore(reset: Long, zone: ZoneId): Long =
    ZonedDateTime.ofInstant(Instant.ofEpochMilli(reset), zone).minusMonths(1).toInstant().toEpochMilli()

/** One calendar month after [at], keeping its time of day (a refill's next window). */
private fun plusCalendarMonth(at: Long, zone: ZoneId): Long =
    ZonedDateTime.ofInstant(Instant.ofEpochMilli(at), zone).plusMonths(1).toInstant().toEpochMilli()

/**
 * Resolves the pace window of one real quota [item] for [agent], given the resets the app has seen for the
 * same account and window ([seen]) and the reading before this one ([previous]).
 *
 * Order (2.3.24): the provider's own duration and reset, then the label, then the cadence seen from earlier
 * resets of that account and window, then the agent's default (Vibe and Kiro: calendar month, only when no
 * cadence was ever seen). A provider's real value always wins, and a seen cadence replaces the default at once.
 * Null when there is no basis at all, so the caller keeps the plain figure.
 */
internal fun paceWindowFor(
    item: QuotaItem,
    agent: String?,
    zone: ZoneId,
    nowMs: Long,
    observedAt: Long = nowMs,
    seen: List<SeenReset> = emptyList(),
    previous: QuotaReading? = null,
    monthDefaultBlocked: Boolean = false,
): PaceWindow? {
    // An estimated percent and a limit the user set are not a real reading to infer from, and a free route has no plan.
    if (item.manual || item.estimated || QuotaProfiles.noPlan(agent)) return null
    val fresh = nowMs - observedAt <= READING_MAX_AGE_MS
    val fixed = item.durationSeconds?.takeIf { it > 0 && it <= observedAt / 1000 }
        ?: parsedDurationSeconds(item.label)
    val monthLabel = WINDOW_MONTH.containsMatchIn(item.label)
    val defaultMonth = isMonthDefaultAgent(agent)
    val providerReset = item.resets?.let { resetMillis(it, observedAt) }?.takeIf { it > 0 }
    val kept = distinctResets(seen)
    val cadence = cadenceOf(kept)
    val latestSeen = kept.map { it.reset }.filter { it > 0 }.maxOrNull()
    val latestInferred = latestSeen != null && kept.any { it.reset == latestSeen && it.inferred }

    // Source 1: the provider's own duration. Source 2: a label that names a length.
    if (fixed != null) {
        if (providerReset != null) return PaceWindow(providerReset - fixed * 1000, providerReset, false)
        if (fresh && cadence != null) return cadenceWindow(cadence, nowMs, zone)
        if (fresh && dropped(item, previous, observedAt)) {
            return PaceWindow(observedAt, observedAt + fixed * 1000, true)
        }
        // A known length with no reset at all has no pace: the month default never stands in for a week or 5-hour label.
        return null
    }
    if (monthLabel) {
        if (providerReset != null) return PaceWindow(monthStartBefore(providerReset, zone), providerReset, false)
        if (fresh && cadence != null) return cadenceWindow(cadence, nowMs, zone)
        if (fresh && dropped(item, previous, observedAt)) {
            return PaceWindow(observedAt, plusCalendarMonth(observedAt, zone), true)
        }
        if (fresh && !monthDefaultBlocked) return defaultMonthWindow(item, previous, nowMs, observedAt, zone)
        return null
    }

    // Sources 3 and 4 need a current reading: neither an invented reset nor a stale one shows pace.
    if (!fresh) return null
    if (cadence != null) return cadenceWindow(cadence, nowMs, zone)
    if (!defaultMonth) return null
    // A reset the provider named ends the month there. A refill the app saw starts one month from that moment.
    if (providerReset != null) return PaceWindow(monthStartBefore(providerReset, zone), providerReset, true)
    if (latestInferred && latestSeen != null) {
        return PaceWindow(latestSeen, plusCalendarMonth(latestSeen, zone), true)
    }
    if (latestSeen != null) return PaceWindow(monthStartBefore(latestSeen, zone), latestSeen, true)
    if (monthDefaultBlocked) return null
    return defaultMonthWindow(item, previous, nowMs, observedAt, zone)
}

/** The same absolute reset text read again, even in another time zone, is one reset, not a cadence. */
private fun distinctResets(seen: List<SeenReset>): List<SeenReset> {
    val out = mutableListOf<SeenReset>()
    for (entry in seen) {
        val text = entry.text?.trim()?.takeIf { it.isNotEmpty() }
        if (text != null && isAbsoluteResetText(text) && out.any { it.text?.trim() == text }) continue
        out += entry
    }
    return out
}

private fun isAbsoluteResetText(text: String): Boolean =
    Regex("\\d{4}").containsMatchIn(text) || Regex("[A-Za-z]{3,9}\\.?\\s+\\d{1,2}").containsMatchIn(text)

/** A window of the cadence seen between resets, rolled forward from the last one to hold [nowMs]. */
private fun cadenceWindow(cadence: Cadence, nowMs: Long, zone: ZoneId): PaceWindow? {
    // A gap of a month belongs to the calendar, not to a flat length: January 31 to February 28 is a month.
    if (cadence.length in 28 * 86_400_000L..31 * 86_400_000L) {
        var end = cadence.anchor
        while (end <= nowMs) end = plusCalendarMonth(end, zone)
        val start = monthStartBefore(end, zone)
        return PaceWindow(start, end, true).takeIf { end > nowMs && nowMs >= start }
    }
    var end = cadence.anchor
    if (end <= nowMs) end += (nowMs - end) / cadence.length * cadence.length + cadence.length
    val start = end - cadence.length
    if (end > nowMs && nowMs >= start) return PaceWindow(start, end, true)
    return null
}

/**
 * The cadence seen from the resets kept for one window. Moments closer together than the smallest plausible
 * window, or than five percent of the usual gap, are one reset seen twice through a moving relative label. A
 * gap that is a double (a reset missed while the phone was off) is not the cadence: the smallest plausible gap wins.
 */
private fun cadenceOf(seen: List<SeenReset>): Cadence? {
    val times = seen.map { it.reset }.filter { it > 0 }.distinct().sorted()
    if (times.size < 2) return null
    val gaps = times.zipWithNext { a, b -> b - a }
    val usual = gaps.filter { it >= MIN_CADENCE_MS }.minOrNull() ?: return null
    val join = maxOf(MIN_CADENCE_MS, usual / 20)
    val clusters = mutableListOf<MutableList<Long>>()
    for (t in times) {
        val last = clusters.lastOrNull()
        if (last != null && t - last.last() < join) last += t else clusters += mutableListOf(t)
    }
    val reps = clusters.map { it.first() }
    val length = reps.zipWithNext { a, b -> b - a }.filter { it >= MIN_CADENCE_MS }.minOrNull() ?: return null
    return Cadence(reps.last(), length)
}

/** A calendar month from its first day, when the reading fits it: no rise across the boundary and no early high figure. */
private fun defaultMonthWindow(item: QuotaItem, previous: QuotaReading?, nowMs: Long, observedAt: Long, zone: ZoneId): PaceWindow? {
    // A reading from an earlier month cannot pace this one.
    if (calendarMonthStart(nowMs, zone) != calendarMonthStart(observedAt, zone)) return null
    if (monthRefuted(item, previous, observedAt, zone)) return null
    val start = calendarMonthStart(nowMs, zone)
    return PaceWindow(start, calendarMonthEnd(nowMs, zone), true)
}

/** A refill is a fall to empty, or the provider naming a new reset. A sharp accounting correction is neither. */
private fun dropped(item: QuotaItem, previous: QuotaReading?, observedAt: Long): Boolean {
    val before = previous ?: return false
    if (before.estimated || before.at >= observedAt || observedAt - before.at > READING_MAX_AGE_MS) return false
    val prior = before.items.firstOrNull {
        it.label == item.label && it.group == item.group && !it.estimated && !it.manual
    } ?: return false
    if (prior.usedPercent > 0 && item.usedPercent == 0.0) return true
    val oldReset = prior.resets
    val newReset = item.resets
    return oldReset != null && newReset != null && !sameResetTime(oldReset, before.at, newReset, observedAt)
}

/** True when the reading itself, at the time it was taken, shows the calendar month did not start at its first day. */
internal fun monthRefuted(item: QuotaItem, previous: QuotaReading?, observedAt: Long, zone: ZoneId): Boolean {
    val start = calendarMonthStart(observedAt, zone)
    val before = previous?.takeIf { it.at < start && !it.estimated }?.items?.firstOrNull {
        it.label == item.label && it.group == item.group && !it.estimated && !it.manual
    }
    if (before != null && item.usedPercent >= before.usedPercent) return true
    return observedAt - start < 3 * 86_400_000L && item.usedPercent > 50.0
}
