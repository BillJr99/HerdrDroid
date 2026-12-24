package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.store.Pins

private val TEMPORARY = Regex("""-tmp[0-9]+$""")

/** A temporary pane: its label ends in "-tmp" and a number. */
fun isTemporaryPane(p: Pane) = TEMPORARY.containsMatchIn(p.tabLabel) || p.serverTabLabel?.let(TEMPORARY::containsMatchIn) == true

/** A list of agents as both screens show it: pinned first, then the others, then each server's folded temporary panes. */
class Arranged<T>(val pinned: List<T>, val rest: List<T>, val temporary: Map<String, List<T>>)

/**
 * [rows] arranged: the pinned ones in the order they were pinned; the rest in the order given. With [fold], a temporary
 * pane goes under its server's line unless it is pinned or [waits] on you.
 */
fun <T> arrangePanes(rows: List<T>, pins: Set<String>, serverId: (T) -> String, pane: (T) -> Pane, waits: (T) -> Boolean, fold: Boolean = true): Arranged<T> {
    val ranked = rows.map { it to Pins.rank(pins, serverId(it), pane(it)) }
    val pinned = ranked.filter { it.second != null }.sortedBy { it.second }.map { it.first }
    val (temporary, rest) = ranked.filter { it.second == null }.map { it.first }
        .partition { fold && !waits(it) && isTemporaryPane(pane(it)) }
    return Arranged(pinned, rest, temporary.groupBy(serverId))
}
