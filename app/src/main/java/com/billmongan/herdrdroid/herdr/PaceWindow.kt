package com.billmongan.herdrdroid.herdr

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** One reset time the app has seen for one quota window (2.3.24). [at] is when it read it, [reset] what it named. */
internal data class SeenReset(val at: Long, val reset: Long)

/**
 * The window pace is measured against (2.3.24). It is the provider's own start and end when they are known,
 * else the agent's default month or a length inferred from earlier resets; [estimated] says which.
 */
internal data class PaceWindow(val start: Long, val end: Long, val estimated: Boolean)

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

/** One calendar month after [at], keeping its time of day (a sharp refill's next window). */
private fun plusCalendarMonth(at: Long, zone: ZoneId): Long =
    ZonedDateTime.ofInstant(Instant.ofEpochMilli(at), zone).plusMonths(1).toInstant().toEpochMilli()

/**
 * Resolves the pace window of one real quota [item] for [agent], given the resets the app has seen for the
 * same account and window ([seen]) and the reading before this one ([previous]).
 *
 * Order (2.3.24): the provider's own duration and reset, then the label, then the cadence seen from earlier
 * resets of that account and window, then the agent's known default (Vibe and Kiro: calendar month, only when
 * nothing was ever seen). A provider's real value always wins, and a seen cadence replaces the default at once.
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
): PaceWindow? {
    // An estimated percent and a limit the user set are not a real reading to infer from, and a free route has no plan.
    if (item.manual || item.estimated || QuotaProfiles.noPlan(agent)) return null
    val fresh = nowMs - observedAt <= READING_MAX_AGE_MS
    val fixed = item.durationSeconds?.takeIf { it > 0 && it <= observedAt / 1000 }
        ?: parsedDurationSeconds(item.label)
    val monthLabel = WINDOW_MONTH.containsMatchIn(item.label)
    val defaultMonth = isMonthDefaultAgent(agent)
    val providerReset = item.resets?.let { resetMillis(it, observedAt) }?.takeIf { it > 0 }
    val seenResets = seen.map { it.reset }.filter { it > 0 }.distinct().sorted()
    val anchor = providerReset ?: seenResets.lastOrNull()
    val cadence = seenResets.takeIf { it.size >= 2 }?.let { it.last() - it[it.size - 2] }?.takeIf { it > 0 }

    // Source 1: the provider's own duration. Source 2: a label that names a length.
    if (fixed != null) {
        if (anchor != null) return PaceWindow(anchor - fixed * 1000, anchor, false)
        if (fresh && cadence != null) return cadenceWindow(seenResets.last(), cadence, nowMs) ?: null
        if (fresh && dropped(item, previous, observedAt)) {
            return PaceWindow(observedAt, observedAt + fixed * 1000, true)
        }
        if (fresh && defaultMonth) return defaultMonthWindow(nowMs, zone)
        return null
    }
    if (monthLabel) {
        if (anchor != null) {
            val start = windowStart(item.label, anchor, zone) ?: return null
            return PaceWindow(start, anchor, false)
        }
        if (fresh && cadence != null) return cadenceWindow(seenResets.last(), cadence, nowMs) ?: null
        if (fresh && dropped(item, previous, observedAt)) {
            return PaceWindow(observedAt, plusCalendarMonth(observedAt, zone), true)
        }
        if (fresh && defaultMonth) return defaultMonthWindow(nowMs, zone)
        return null
    }

    // Source 3: the cadence this account's window has been seen to keep, for every agent.
    if (fresh && cadence != null) return cadenceWindow(seenResets.last(), cadence, nowMs) ?: null
    // Source 4: the agent's default, only when no reset was ever seen.
    if (fresh && defaultMonth) return defaultMonthWindow(nowMs, zone)
    return null
}

/** A window of the [length] seen between two resets, rolled forward from the last one to hold [nowMs]. */
private fun cadenceWindow(last: Long, length: Long, nowMs: Long): PaceWindow? {
    var end = last
    if (end <= nowMs) end += (nowMs - end) / length * length + length
    val start = end - length
    if (end > nowMs && nowMs >= start) return PaceWindow(start, end, true)
    return null
}

/** The calendar month from its first day, marked estimated: Bill's rule for an agent with no reset known. */
private fun defaultMonthWindow(nowMs: Long, zone: ZoneId): PaceWindow {
    val start = calendarMonthStart(nowMs, zone)
    return PaceWindow(start, calendarMonthEnd(nowMs, zone), true)
}

/** A sharp fall between two real readings of the same window is a refill, so its moment starts the next window. */
private fun dropped(item: QuotaItem, previous: QuotaReading?, observedAt: Long): Boolean {
    val before = previous ?: return false
    if (before.estimated || before.at >= observedAt || observedAt - before.at > READING_MAX_AGE_MS) return false
    val prior = before.items.firstOrNull {
        it.label == item.label && it.group == item.group && !it.estimated && !it.manual
    } ?: return false
    return refill(prior.usedPercent, item.usedPercent)
}
