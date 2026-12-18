package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.withoutVolatileRows
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

/*
 * 2.2.20 (card hd2220-press-identity): a tap answers only what was under the finger when the finger went down.
 *
 * Seen on the emulator: with the chat scrolled up a little, one new row above pushed the question card down by more
 * than one option, and a finger aimed at Green pressed Red. First, nothing moves: once a card has stood still, its
 * options keep their heights ([PressGuard.height]), the chat does not follow its end ([CardPlace.stands]) and scrolls
 * by just as much as the card would have moved ([CardPlace.hold]). Second, a card whose options did move, or whose question was replaced, ignores taps until it has been
 * still for [CARD_STILL_MS] ([PressGuard]).
 */

/**
 * How long a card must have been still when a finger goes down on it. A person needs about a quarter of a second to
 * react to something that moved, so a faster tap was aimed at what was there before; much longer feels like a dead button.
 */
internal const val CARD_STILL_MS = 300L

/** How many frames a chat has to put its card back. */
private const val PUT_BACK_FRAMES = 6

private val CHECKBOX = Regex("""^\[[ xX✓✔]]\s*""")

/** What a card asks, the same for every redraw of it: not the highlight, the ticks or a running timer. */
internal data class PressIdentity(val text: String, val answers: List<Any?>, val rest: List<Any?>) {
    /** The same question with more of its text read: its options stay where they are. */
    fun sameCard(o: PressIdentity) = answers == o.answers && answers.isNotEmpty() && (text in o.text || o.text in text)
}

internal fun pressIdentity(p: Prompt): PressIdentity {
    val q = withoutVolatileRows(p)
    return PressIdentity((q.parts?.blocks?.joinToString("") { it.text } ?: q.question).filterNot { it.isWhitespace() },
        q.choices.map { it.keys to it.label.replace(CHECKBOX, "") },
        listOf(q.question, q.parts?.blocks, q.parts?.tabs?.map { it.title to it.current }, q.terminalReview,
            // A card of the raw screen: without its focus marker, so the arrow keys can be pressed one after the other.
            q.region?.takeIf { q.choices.isEmpty() }?.let { CardFormat.regionView(it).rows }))
}

/** Where a chat keeps its question card. */
internal abstract class CardPlace {
    /** The user's own drag or fling is moving the chat. */
    abstract val userScrolling: Boolean

    /** How far the rows of the chat moved since the last call, with whatever scrolled them; null when none can tell. */
    protected abstract fun moved(): Float?

    /** The chat shows its end and nothing is scrolling it. */
    protected abstract val atEnd: Boolean

    private var held: Any? = null
    private var target = 0f
    private var at = 0f
    /** What [scroll] did since the last [hold]. */
    private var own = 0f
    private var due = false

    /** The options of the card [id] are at [y] on the screen: true when the chat moves itself to put them back. */
    fun hold(id: Any, y: Float): Boolean {
        val moved = moved()
        val others = (moved ?: 0f) + own // a scroll by n moves the rows by -n
        own = 0f
        at = y
        if (held != id || moved == null) { held = id; target = y; return false }
        // The user, or a jump he asked for, scrolled the card with the chat: that is its place now. But a chat that
        // shows its end moves down by itself when its view grows or a row goes, and that is put back.
        if (!(others > 0 && atEnd)) target += others
        if (abs(y - target) < 1f) return false
        // At its end the chat can't scroll further: the room is asked for now, which saves a frame.
        if (owed == 0f) { if (atEnd && y > target) makeRoom(y - target) else schedule() }
        return true
    }

    private fun schedule() {
        if (due) return
        due = true
        soon { due = false; putBack(at - target) }
    }

    /** The card is off its place and about to be put back. */
    val off: Boolean get() = due || owed > 0f || abs(at - target) >= 1f

    /** The card came to rest at [y], even if the chat could not scroll far enough to put it back: it stays there now. */
    fun rests(y: Float) { target = y }

    protected abstract fun scroll(by: Float): Float

    /** Runs [scroll] where it is safe: a lazy list lays itself out inside it, which must not happen during a layout. */
    protected abstract fun soon(scroll: () -> Unit)

    /** How much of the view is still empty: at most that much more is needed before it scrolls at all. */
    protected abstract fun empty(): Int

    /** The card this chat keeps where it is: the first one that has stood still. */
    var owner by mutableStateOf<Any?>(null)

    /** Empty space under a chat too short to scroll, so that its card can be put back ([CardRoom]). */
    var room by mutableFloatStateOf(0f)
        private set
    private var owed = 0f

    /** Scrolls by [by]. With nowhere to scroll to, the room for it comes with the next frame. */
    private fun putBack(by: Float) {
        scrolling = true
        val done = scroll(by)
        scrolling = false
        own += done
        if (by - done >= 1f) makeRoom(by - done)
        after?.let { after = null; it() }
    }

    private fun makeRoom(by: Float) { owed = by; room += by + empty() }

    /** True inside [scroll]. A lazy list can lay itself out there, before [own] knows how far it went. */
    var scrolling = false
        private set
    /** What to do once that scroll is over. */
    var after: (() -> Unit)? = null

    /** The new room is laid out. */
    fun roomMade() { if (owed > 0f) { owed = 0f; schedule() } }

    fun release(card: Any) { if (owner === card) { owner = null; held = null; room = 0f; owed = 0f } }

    /** A finger is on a card. */
    var pressed by mutableStateOf(false)

    /** The chat must not scroll by itself: a card he can answer stands in it, or he is pressing one. */
    val stands: Boolean get() = owner != null || pressed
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
internal fun rememberCardPlace(scroll: ScrollState): CardPlace {
    val user = remember(scroll) { UserScroll(scroll.interactionSource) { scroll.isScrollInProgress } }
    LaunchedEffect(user) { user.watch() }
    return remember(scroll) {
        object : CardPlace() {
            private var last = scroll.value
            override fun scroll(by: Float) = scroll.dispatchRawDelta(by)
            override fun soon(scroll: () -> Unit) = scroll()
            override fun empty() = if (scroll.maxValue == 0) scroll.viewportSize else 0
            override val userScrolling get() = user.active
            override val atEnd get() = scroll.value == scroll.maxValue && !scroll.isScrollInProgress
            override fun moved() = (last - scroll.value).toFloat().also { last = scroll.value }
        }
    }
}

/** [CardPlace] for a lazy list. */
@Composable
internal fun rememberCardPlace(state: LazyListState): CardPlace {
    val scope = rememberCoroutineScope()
    val user = remember(state) { UserScroll(state.interactionSource) { state.isScrollInProgress } }
    LaunchedEffect(user) { user.watch() }
    return remember(state) {
        object : CardPlace() {
            private var last = emptyMap<Any, Int>()
            override fun scroll(by: Float) = state.dispatchRawDelta(by)
            override fun soon(scroll: () -> Unit) { scope.launch { scroll() } }
            override fun empty() = state.layoutInfo.let { i -> i.viewportEndOffset - (i.visibleItemsInfo.lastOrNull()?.let { it.offset + it.size } ?: 0) }.coerceAtLeast(0)
            override val userScrolling get() = user.active
            override val atEnd get() = !state.canScrollForward && !state.isScrollInProgress
            override fun moved(): Float? {
                val rows = state.layoutInfo.visibleItemsInfo.associate { it.key to it.offset }
                val was = last
                last = rows
                // A row or a banner between the top row and the card moves the card only.
                return was.entries.firstOrNull { it.key in rows }?.let { (rows.getValue(it.key) - it.value).toFloat() }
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
    /** Stands for the card in [CardPlace.hold]: kept while more of the same question is read. */
    private var card = Any()
    /** The card is new and has not been still since: being in the old place does not make it ready. */
    private var fresh = true
    private var stirs by mutableIntStateOf(0)
    private var place: CardPlace? = null
    private var holds = false
    /** The height each option had when the card came to rest; a change waits until the user scrolls. */
    private val heights = mutableMapOf<Any, Int>()
    private var width = 0
    private var freed by mutableIntStateOf(0)
    private var scrolled = false
    /** Counts the times the chat had to put a settled card back, so that one it could not put back settles again. */
    private var away by mutableIntStateOf(0)
    /** [Settle] is at work. A chat that puts its card back does not start it afresh: with steady output it would never end. */
    private var settling = true
    /** Since when the card has been at [calmY]; kept here, as a screen may build the card anew on every read. */
    private var since = -1L
    private var calmY = 0f

    /** Whether a tap that ends now counts. */
    fun allows(): Boolean = down ?: still

    /** The card [now] is about to be drawn. */
    fun shows(now: Any) {
        val old = id
        id = now
        if (old == null || old == now) return
        fresh = true
        if (old !is PressIdentity || now !is PressIdentity || !old.sameCard(now)) {
            restY = null
            card = Any()
            heights.clear()
            leave()
        }
        stir()
    }

    /** The card left the screen, or another took its place: the chat may follow its end again. */
    fun leave() { place?.release(this) }

    /** The height to give the option [key], whose content is [height] high now. */
    fun height(key: Any, height: Int, width: Int): Int {
        if (freed < 0) return height // read here, so that a scroll lays the options out again
        if (width != this.width) { this.width = width; heights.clear() }
        if (fresh && place?.owner !== this) heights[key] = height
        return heights.getOrPut(key) { height }
    }

    private fun scrolls(now: Boolean) {
        if (now && !scrolled && heights.isNotEmpty()) { heights.clear(); freed++ }
        scrolled = now
    }

    private fun stir() { still = false; if (down == true) down = false; settle(); stirs++ }

    private fun settle() { settling = true; since = -1L }

    fun at(now: Float, place: CardPlace?, held: Boolean) {
        this.place = place
        holds = held
        scrolls(place?.userScrolling == true)
        claim()
        y = now
        if (place?.scrolling == true) { place.after = { at(now, place, held) }; return }
        // Being put back, which takes a frame: nothing may be pressed in it, but a press that began before goes on.
        if (place != null && place.owner === this && place.hold(card, now)) {
            still = false
            if (!settling) { settle(); away++ }
            return
        }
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
        LaunchedEffect(stirs, away) {
            if (!settling) return@LaunchedEffect
            var out = 0
            while (settling) {
                val now = withFrameMillis { it }
                // Off its place for a frame or two is being put back; longer, and the chat could not: this is its place now.
                if (place?.let { it.owner === this@PressGuard && it.off } == true && ++out <= PUT_BACK_FRAMES) continue
                if (out > PUT_BACK_FRAMES) place?.rests(y)
                out = 0
                if (since < 0 || abs(y - calmY) > slop) { since = now; calmY = y }
                if (now - since >= CARD_STILL_MS) settling = false
            }
            restY = y
            place?.let { if (it.owner === this) it.rests(y) }
            fresh = false
            still = true
            if (claim()) place?.hold(card, y)
        }
    }

    /** The guard is gone with its card. */
    fun end() { leave(); if (down != null) place?.pressed = false }

    private fun claim(): Boolean {
        val place = place ?: return false
        if (!holds || fresh || place.owner != null) return false
        place.owner = this
        return true
    }

    /**
     * Around everything that sends: no control inside sees a tap that began, or is held, while this is not still. A
     * drag still scrolls the chat, which takes a finger another has already used.
     */
    val watchFinger = Modifier.pointerInput(this) {
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            down = still
            place?.pressed = true
            if (!still) first.consume()
            try {
                do {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    if (down != true) e.changes.forEach { if (it.changedToUpIgnoreConsumed()) it.consume() }
                    val last = awaitPointerEvent(PointerEventPass.Final)
                } while (last.changes.any { it.pressed })
            } finally {
                down = null
                place?.pressed = false
            }
        }
    }
}

/** [content] has the question card of the scrolling view of [place]. */
@Composable
internal fun HeldInPlace(place: CardPlace, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalCardPlace provides place, content = content)

/** At the end of what the chat of [place] scrolls, when its [CardPlace.room] is not 0. */
@Composable
internal fun CardRoom(place: CardPlace) =
    Spacer(Modifier.height(with(LocalDensity.current) { place.room.toDp() }).onGloballyPositioned { place.roomMade() })

@Composable
private fun newPressGuard(): PressGuard {
    val slop = with(LocalDensity.current) { 8.dp.toPx() }
    val guard = remember { PressGuard(slop) }
    DisposableEffect(guard) { onDispose { guard.end() } }
    return guard
}

internal val LocalKeptGuard = staticCompositionLocalOf<PressGuard?> { null }

/** For a screen that builds its question card anew on every read: the card's place and guard outlive that. */
@Composable
internal fun KeepGuard(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalKeptGuard provides newPressGuard(), content = content)

/** The guard of one card on screen. Put [PressGuard.watchFinger] around the card and [optionsPlace] on its options. */
@Composable
internal fun rememberPressGuard(identity: Any, kept: PressGuard? = null): PressGuard {
    val guard = kept ?: newPressGuard()
    remember(identity) { guard.shows(identity) }
    guard.Settle()
    return guard
}

@Composable
internal fun Modifier.optionsPlace(guard: PressGuard, held: Boolean = true): Modifier {
    val place = LocalCardPlace.current
    return onGloballyPositioned { guard.at(it.positionInRoot().y, place, held) }
}

/** One option of the card: a redraw that makes it taller or shorter does not move the ones under it. */
internal fun Modifier.optionHeight(guard: PressGuard, key: Any): Modifier = clipToBounds().layout { content, limits ->
    val it = content.measure(limits)
    layout(it.width, guard.height(key, it.height, limits.maxWidth)) { it.place(0, 0) }
}

/** The same guard for the other cards that send to the pane. [held]: the chat keeps this one in its place too. */
@Composable
internal fun Modifier.pressGuarded(identity: Any, held: Boolean = false): Modifier {
    val guard = rememberPressGuard(identity)
    return then(guard.watchFinger).optionsPlace(guard, held)
}
