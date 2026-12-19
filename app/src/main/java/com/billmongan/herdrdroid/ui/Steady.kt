package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.TextUnit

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

/**
 * A text that changes while the buttons under it stay: as high as the tallest of [among] at this width and font size.
 * A longer one, such as an error from the computer, scrolls in that room.
 */
@Composable
internal fun SteadyText(text: String, among: List<String>, color: Color, fontSize: TextUnit) {
    Box(Modifier.fillMaxWidth()) {
        among.forEach { Text(it, fontSize = fontSize, modifier = Modifier.alpha(0f).clearAndSetSemantics { }) }
        Box(Modifier.matchParentSize().verticalScroll(rememberScrollState())) { Text(text, color = color, fontSize = fontSize) }
    }
}

/** Whether a card may be answered yet; [early] says so on the card when it may not. */
internal class Ready {
    internal var on = false
    internal var early: () -> Unit = {}
    operator fun invoke(): Boolean = on.also { if (!it) early() }
}

/**
 * False until the card or dialog [id] has been on screen for [CARD_STILL_MS]. [PressGuard] lets every click through that
 * has no finger (a screen reader, a switch, a key held down), so what sends or drops something for good asks this too.
 * In a list, [place] is its number there: one that moves up into the place of a card just answered starts again.
 * Give it to [pressGuarded], which shows a click that came too early.
 */
@Composable
internal fun rememberReady(id: Any, place: Int = 0): Ready {
    val ready = remember(id, place) { Ready() }
    LaunchedEffect(ready) {
        val from = withFrameMillis { it }
        while (withFrameMillis { it } - from < CARD_STILL_MS) Unit
        ready.on = true
    }
    return ready
}
