package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** How close to the end still counts as "at the bottom", in pixels. */
internal const val TERMINAL_BOTTOM_SLOP = 24

/**
 * 2.2.12 (Bill: a question dialog at the bottom of a pane could not be seen or answered in the
 * Terminal view): whether the terminal view is following the live bottom of the pane. It starts
 * following, [reopen] turns it back on (the view opening, a question or approval dialog appearing,
 * a key sent), and only the user dragging the view away from the bottom turns it off.
 */
internal class TerminalFollow(initial: Boolean = true) {
    var following by mutableStateOf(initial)

    /** Bumped by every newer decision, so a pending settle check from an older drag is ignored. */
    var epoch = 0
        private set

    /** The view opens, a dialog appears or the user answers: show the live bottom again. */
    fun reopen() { epoch++; following = true }

    /** A finger went down on the view: stop following at once so new output cannot pull it mid-drag. */
    fun onDragStart() { epoch++; following = false }

    /** The finger lifted and the fling settled: follow again only when left at the bottom. [since] is the epoch when the drag ended. */
    fun onSettled(atBottom: Boolean, since: Int = epoch) { if (since == epoch) following = atBottom }
}

/**
 * Keeps [scroll] at the bottom of the terminal while [follow] says so: when the screen text
 * changes, when the content grows (so a dialog drawn at the end stays in view), and when the
 * view opens. Dragging stops it; letting go at the bottom resumes it.
 */
@Composable
internal fun TerminalFollowEffects(scroll: ScrollState, follow: TerminalFollow, text: String, enabled: Boolean = true) {
    LaunchedEffect(scroll, follow) {
        // collectLatest: a new drag cancels a pending settle check at once.
        scroll.interactionSource.interactions.collectLatest {
            when (it) {
                is DragInteraction.Start -> follow.onDragStart()
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    val since = follow.epoch
                    delay(400) // let a fling settle
                    // A reopen (a key, the Latest chip, a dialog) since then wins over this stale check.
                    follow.onSettled(scroll.value >= scroll.maxValue - TERMINAL_BOTTOM_SLOP, since)
                }
            }
        }
    }
    // maxValue is a key: the text changing re-lays the column out after this effect first runs, so
    // scrolling to the stale maxValue left the newest lines (and any dialog) just below the view.
    LaunchedEffect(text, enabled, follow.following, scroll.maxValue) {
        if (enabled && follow.following && !scroll.isScrollInProgress && scroll.value != scroll.maxValue) scroll.scrollTo(scroll.maxValue)
    }
}

/** The "Latest" control: shown when the view is scrolled away from the bottom; tapping it follows again. */
@Composable
internal fun TerminalJumpToBottom(scroll: ScrollState, follow: TerminalFollow, scope: CoroutineScope, modifier: Modifier = Modifier) {
    // [scope] belongs to the caller: this chip leaves the screen the moment following resumes, and a
    // scope tied to it would cancel the scroll it just started.
    Surface(
        shape = RoundedCornerShape(20.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line), shadowElevation = 4.dp,
        modifier = modifier.clickable { follow.reopen(); scope.launch { scroll.animateScrollTo(scroll.maxValue) } },
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Jump to the latest", tint = Palette.Blue, modifier = Modifier.size(18.dp))
            Text("Latest", color = Palette.Blue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
