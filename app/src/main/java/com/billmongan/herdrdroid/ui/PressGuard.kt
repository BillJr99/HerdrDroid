package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.withoutVolatileRows
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlin.math.abs

/*
 * 2.2.20 (card hd2220-press-identity): a tap answers only what was under the finger when the finger went down.
 *
 * Seen on the emulator: with the chat scrolled up a little, one new row above pushed the question card down by more
 * than one option, and a finger aimed at Green pressed Red. The chat now holds the card where it is on the screen
 * ([CardPlace.hold]), and a card whose options did move, or whose question was replaced, ignores taps until it has been
 * still for [CARD_STILL_MS] ([PressGuard]).
 */

/**
 * How long a card must have been still when a finger goes down on it. A person needs about a quarter of a second to
 * react to something that moved, so a faster tap was aimed at what was there before; much longer feels like a dead button.
 */
internal const val CARD_STILL_MS = 300L

private val CHECKBOX = Regex("""^\[[ xX✓✔]]\s*""")

/** What a card asks, the same for every redraw of it: not the highlight, the ticks or a running timer. */
internal fun pressIdentity(p: Prompt): Any {
    val q = withoutVolatileRows(p)
    return listOf(q.question, q.parts?.blocks, q.parts?.tabs?.map { it.title to it.current }, q.terminalReview,
        q.choices.map { it.keys to it.label.replace(CHECKBOX, "") },
        // A card of the raw screen: without its focus marker, so the arrow keys can be pressed one after the other.
        q.region?.takeIf { q.choices.isEmpty() }?.let { CardFormat.regionView(it).rows })
}

/** Where a chat keeps its question card. */
internal interface CardPlace {
    /** The user's own drag or fling is moving the chat. */
    val userScrolling: Boolean

    /** The options of the card [id] are at [y] on the screen: true when the chat moved itself to put them back. */
    fun hold(id: Any, y: Float): Boolean
}

internal val LocalCardPlace = staticCompositionLocalOf<CardPlace?> { null }

/** True from the start of the user's drag until its fling has settled. */
private class UserScroll(private val source: InteractionSource, private val moving: () -> Boolean) {
    var active = false
        private set

    suspend fun watch() = source.interactions.collectLatest {
        when (it) {
            is DragInteraction.Start -> active = true
            is DragInteraction.Stop, is DragInteraction.Cancel -> {
                withFrameNanos { }
                snapshotFlow(moving).first { m -> !m }
                withFrameNanos { } // the last step of the fling is laid out
                active = false
            }
        }
    }
}

/** [CardPlace] for a scrolling column. */
@Composable
internal fun rememberCardPlace(scroll: ScrollState, following: () -> Boolean): CardPlace {
    val user = remember(scroll) { UserScroll(scroll.interactionSource) { scroll.isScrollInProgress } }
    LaunchedEffect(user) { user.watch() }
    return remember(scroll) {
        object : CardPlace {
            private var last: Pair<Any, Float>? = null
            override val userScrolling get() = user.active
            override fun hold(id: Any, y: Float): Boolean {
                // Scrolling alone never changes this sum; a row or a banner above the card does.
                val at = y + scroll.value
                val before = last?.takeIf { it.first == id }?.second
                last = id to at
                val by = at - (before ?: return false)
                return abs(by) >= 1f && !following() && abs(scroll.dispatchRawDelta(by) - by) < 1f
            }
        }
    }
}

/** [CardPlace] for a lazy list. [following] always true: only tells a user's scroll from other moves. */
@Composable
internal fun rememberCardPlace(state: LazyListState, following: () -> Boolean): CardPlace {
    val user = remember(state) { UserScroll(state.interactionSource) { state.isScrollInProgress } }
    LaunchedEffect(user) { user.watch() }
    return remember(state) {
        object : CardPlace {
            private var last: Triple<Any, Float, Map<Any, Int>>? = null
            override val userScrolling get() = user.active
            override fun hold(id: Any, y: Float): Boolean {
                val rows = state.layoutInfo.visibleItemsInfo.associate { it.key to it.offset }
                val before = last?.takeIf { it.first == id }
                last = Triple(id, y, rows)
                if (before == null) return false
                // Scrolling moves the top row and the card alike; a row or a banner between them moves the card only.
                val top = before.third.entries.firstOrNull { it.key in rows } ?: return false
                val by = (y - before.second) - (rows.getValue(top.key) - top.value)
                return abs(by) >= 1f && !following() && abs(state.dispatchRawDelta(by) - by) < 1f
            }
        }
    }
}

internal class PressGuard(private val slop: Float) {
    /** False from the first frame of a card: another question may have been in its place a moment ago. */
    private var still = false
    /** Whether the card was still when the finger now on it went down; null with no finger on it. */
    private var down: Boolean? = null
    private var restY: Float? = null
    private var y = 0f
    private var id: Any? = null
    /** The card is new and has not been still since: being in the old place does not make it ready. */
    private var fresh = true
    private var stirs by mutableIntStateOf(0)

    /** Whether a tap that ends now counts. */
    fun allows(): Boolean = down ?: still

    /** The card [now] is about to be drawn. */
    fun shows(now: Any) {
        val other = id != null && id != now
        id = now
        if (other) { fresh = true; restY = null; stir() }
    }

    private fun stir() { still = false; if (down == true) down = false; stirs++ }

    fun at(now: Float, place: CardPlace?, held: Boolean) {
        if (held && place?.hold(checkNotNull(id), now) == true) return // put back before it is drawn
        y = now
        val rest = restY
        when {
            rest == null -> restY = now
            place?.userScrolling == true -> restY = now
            abs(now - rest) > slop -> stir()
            !fresh -> still = true // a chat that follows its end has put the card back
        }
    }

    @Composable
    fun Settle() {
        LaunchedEffect(stirs) {
            if (still) return@LaunchedEffect
            val from = withFrameMillis { it }
            while (withFrameMillis { it } - from < CARD_STILL_MS) Unit
            restY = y
            fresh = false
            still = true
        }
    }

    /**
     * Around everything that sends: no control inside sees a tap that began, or is held, while this is not still. A
     * drag still scrolls the chat, which takes a finger another has already used.
     */
    val watchFinger = Modifier.pointerInput(this) {
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            down = still
            if (!still) first.consume()
            try {
                do {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    if (down != true) e.changes.forEach { if (it.changedToUpIgnoreConsumed()) it.consume() }
                    val last = awaitPointerEvent(PointerEventPass.Final)
                } while (last.changes.any { it.pressed })
            } finally {
                down = null
            }
        }
    }
}

/** [content] is a question card inside the scrolling column of [scroll]: held in place while [following] is false. */
@Composable
internal fun HeldInPlace(scroll: ScrollState, following: () -> Boolean, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalCardPlace provides rememberCardPlace(scroll, following), content = content)

@Composable
internal fun HeldInPlace(state: LazyListState, following: () -> Boolean, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalCardPlace provides rememberCardPlace(state, following), content = content)

/** The guard of one card on screen. Put [PressGuard.watchFinger] around the card and [optionsPlace] on its options. */
@Composable
internal fun rememberPressGuard(identity: Any): PressGuard {
    val slop = with(LocalDensity.current) { 8.dp.toPx() }
    val guard = remember { PressGuard(slop) }
    remember(identity) { guard.shows(identity) }
    guard.Settle()
    return guard
}

@Composable
internal fun Modifier.optionsPlace(guard: PressGuard, held: Boolean = true): Modifier {
    val place = LocalCardPlace.current
    return onGloballyPositioned { guard.at(it.positionInRoot().y, place, held) }
}

/** The same guard for the other things beside a card that send to the pane; only the card itself holds the chat. */
@Composable
internal fun Modifier.pressGuarded(identity: Any): Modifier {
    val guard = rememberPressGuard(identity)
    return then(guard.watchFinger).optionsPlace(guard, held = false)
}
