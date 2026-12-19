package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/** One row of an open menu or dialog; [here] is false once what it names is gone, and the row is then drawn grey. */
internal data class SteadyRow<T>(val item: T, val here: Boolean)

/**
 * 2.2.20 (Bill, 2026-12-18: "Sometimes the UI shifts as I'm clicking too so a yes turns into a no"): the rows of a
 * menu or dialog that is open, in the order they had when it opened, so none moves under a finger. Call it inside
 * the open menu's or dialog's content: opening it again starts from the live list.
 *
 * A row keeps its place and takes its text from [live]. When what it names is gone, or is no longer the [same] thing
 * under the same [id] (another agent in a reused pane), it stays where it is with [SteadyRow.here] false. What
 * arrives later is left out until the menu opens again, or goes at the end with [late]. A list that opens empty
 * takes the first rows that arrive.
 */
@Composable
internal fun <T> rememberSteadyRows(
    live: List<T>,
    id: (T) -> Any,
    late: Boolean = false,
    same: (T, T) -> Boolean = { _, _ -> true },
): List<SteadyRow<T>> {
    val opened = remember { LinkedHashMap<Any, T>() }
    if (opened.isEmpty() || late) live.forEach { opened.putIfAbsent(id(it), it) }
    val now = live.associateBy(id)
    return opened.map { (key, first) ->
        now[key]?.takeIf { same(first, it) }?.let { SteadyRow(it, true) } ?: SteadyRow(first, false)
    }
}
