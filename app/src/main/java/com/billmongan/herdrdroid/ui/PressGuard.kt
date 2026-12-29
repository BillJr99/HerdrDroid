package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.withoutVolatileRows
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/*
 * A tap does nothing only when the card under the finger changed to a different question or command ([PressGuard]):
 * between the finger going down and going up, or less than [CARD_STILL_MS] before it went down, when a different card
 * stood in that place ([replaced]). The card then says so. A card that merely moved is not a changed card, and no tap
 * waits for a card to be scrolled, read or at rest.
 *
 * A question card is still kept where it is: once it has stood still, its options keep their heights
 * ([PressGuard.height]), the chat does not follow its end ([CardPlace.stands]) and scrolls by just as much as the card
 * would have moved ([CardPlace.hold]). That only places the card; it refuses no tap.
 */

/**
 * How long a card must have been still before a chat keeps it where it is, and how long the place of a card that was
 * replaced takes no tap: a person needs about that long to react to what changed.
 */
internal const val CARD_STILL_MS = 300L

/** How many frames a chat has to put its card back. */
private const val PUT_BACK_FRAMES = 6

/**
 * How often a chat may put its card back before the next frame. A scroll is laid out at once, with no frame between, so
 * two that answer each other would keep the phone busy for ever.
 */
private const val PUT_BACKS_A_FRAME = 4

/** How long a control says that a tap on it did not count. */
private const val SIGN_MS = 1_000L
private const val CHANGED_SIGN = "It changed. Tap again."

/** A view this much shorter than the one the card came to rest in has the keyboard over it. */
private const val KEYBOARD_SHARE = 0.8f

/** A card that stood at [area] of the screen [root] until a moment ago. */
private class Gone(val root: LayoutCoordinates, val area: Rect, val identity: Any)

/** The places where another card, question or command stood less than [CARD_STILL_MS] ago, in every list. */
private val replaced = mutableListOf<Gone>()

/** The same card, with perhaps more of its text read. */
private fun sameAs(a: Any, b: Any) = a == b || a is PressIdentity && b is PressIdentity && a.sameCard(b)

private val CHECKBOX = Regex("""^\[[ xX✓✔]]\s*""")

/** What a card asks, the same for every redraw of it: not the highlight, the ticks or a running timer. */
internal data class PressIdentity(val text: String, val answers: List<Any?>, val rest: List<Any?>) {
    /** The same question with more of its text read: its options stay where they are. */
    fun sameCard(o: PressIdentity) = answers == o.answers && answers.isNotEmpty() && (text in o.text || o.text in text)
}

internal fun pressIdentity(p: Prompt): PressIdentity {
    val q = withoutVolatileRows(p)
    // A card of the raw screen: its question and its menu, not every row that ticks on it.
    q.region?.takeIf { q.choices.isEmpty() }?.let { return PressIdentity("", emptyList(), listOf(steadyRow(q.question), menuRows(it), q.terminalReview)) }
    return PressIdentity((q.parts?.blocks?.joinToString("") { it.text } ?: q.question).filterNot { it.isWhitespace() },
        q.choices.map { it.keys to it.label.replace(CHECKBOX, "") },
        listOf(q.question, q.parts?.blocks, q.parts?.tabs?.map { it.title to it.current }, q.terminalReview))
}

private val MENU_ROW = Regex("""^\s*(\d{1,2}[.)]\s|\[[ xX✓✔]]|[☐☒☑◉○●◯]\s)|\?\s*$""")
private val TICK = Regex("""\[[ xX✓✔]]|[☐☒☑◉○●◯✓✔]""")
private val MEASURE = Regex("""\d+(?:\.\d+)?\s?(?:ms|s|m|h|min|sec|%|[kKMG]?B)\b|\d+%|[⠀-⣿]""")

/** [row] without its tick and without a running time, size or spinner. */
private fun steadyRow(row: String) = row.replace(TICK, "").replace(MEASURE, "#").trim()

/** What a raw screen asks: its option rows and question rows, without the highlight, the ticks and what counts by itself. */
internal fun menuRows(screen: List<String>): List<String> =
    CardFormat.regionView(screen).rows.let { rows ->
        // No numbered, ticked or questioned row: every menu without numbers looked the same, so a
        // replaced menu counted at once. Fall back to all rows, still without timers and ticks.
        (if (rows.none { MENU_ROW.containsMatchIn(it) }) rows else rows.filter { MENU_ROW.containsMatchIn(it) }).map(::steadyRow)
    }

/** Where a chat keeps its question card. */
internal abstract class CardPlace {
    /** The user's own drag or fling is moving the chat. */
    abstract val userScrolling: Boolean

    /** The user, or a jump he asked for, is moving the chat. */
    protected abstract val jumping: Boolean

    /** The chat shows its end. */
    protected abstract val atEnd: Boolean

    private var held: Any? = null
    private var target = 0f
    private var at = 0f
    private var due = false

    /**
     * His finger or its fling has just scrolled the chat, and that may not be laid out yet. Set by the scroll itself:
     * a whole drag can begin and end within one frame, before anything that watches for a drag has run.
     */
    private var byHand = false
    private var handScrolls by mutableIntStateOf(0)
    // What the user scrolls to is what he looks at: no place counts as just replaced.
    fun scrolledByHand() { byHand = true; handScrolls++; replaced.clear() }
    suspend fun watchHand() = snapshotFlow { handScrolls }.collectLatest { if (it > 0) { repeat(2) { withFrameNanos { } }; byHand = false } }
    val moving: Boolean get() = byHand || userScrolling

    /** The heights [cardScroll] measures: all it scrolls, the card at its end, and what stood above that the last time. */
    var content = 0
    var tail = 0
    private var above = -1

    /** [scroll] was at [was] before this layout: the card stays where it was in the [view], when any of it was in view. */
    fun keep(was: Int, view: Int, scroll: ScrollState) {
        val before = above
        above = if (tail > 0) content - tail else -1
        if (above < 0 || before < 0 || above == before || before - was >= view || before + tail <= was) return
        Snapshot.withoutReadObservation { scroll.dispatchRawDelta(((was + above - before).coerceIn(0, scroll.maxValue) - scroll.value).toFloat()) }
    }

    /** The view this chat scrolls in; null: not known, and then every card counts as in view. */
    var view: LayoutCoordinates? = null
    private val inView: ClosedFloatingPointRange<Float>? get() = view?.takeIf { it.isAttached }?.let { v -> v.positionInRoot().y.let { it..it + v.size.height } }
    /** Room for the Latest button, which stands over the end of the view. */
    var under = 0f
    /** The height of the view when the card came to its place. */
    private var full = 0f

    /** All options of the held card are in view. */
    var whole by mutableStateOf(true)
        private set

    /** The answers of the card reach into the band at the view's end where the Latest button stands: it goes to the top. */
    var atBottom by mutableStateOf(false)
        private set
    /** And into the one at its top too: there is no room for the button, and a drag still scrolls. */
    var fills by mutableStateOf(false)
        private set

    /**
     * What each card on this view reports: whether its answers reach the band at the view's end, and the one
     * at its top too. Several guards share one view (the question and its answers, every entry of a list), and
     * each writes its own values on every layout: last-writer-wins flipped between them for ever, so the view
     * never went idle. The aggregate only changes when some card's own values do, so it comes to rest.
     */
    private val bands = HashMap<Any, Pair<Boolean, Boolean>>()

    /** The answers and keys of the card [key] are from [top] to [bottom]; null when it is gone. */
    fun answersAt(key: Any, top: Float?, bottom: Float) {
        if (top == null) bands.remove(key)
        else {
            val v = inView
            val at = v != null && bottom > v.start && top < v.endInclusive
            val end = at && bottom > v!!.endInclusive - under
            bands[key] = end to (end && top < v!!.start + under)
        }
        var end = false
        var full = false
        for ((e, f) in bands.values) { end = end || e; full = full || f }
        if (end != atBottom) atBottom = end
        if (full != fills) fills = full
    }

    /** Any part of a card from [y] to [bottom] is in view. */
    fun sees(y: Float, bottom: Float): Boolean = inView?.let { bottom > it.start && y < it.endInclusive } ?: true

    /** The view itself moved or has another size: the card in it may not be told. */
    var viewChanged: (() -> Unit)? = null

    /** The keyboard came up over the options: their place is now just above it, or at the top of what is left. */
    private fun clearKeyboard(height: Float) {
        val v = inView ?: return
        if (v.endInclusive - v.start < full * KEYBOARD_SHARE && target + height > v.endInclusive)
            target = minOf(target, maxOf(v.start, v.endInclusive - height - under))
    }

    /** The options of the card [id] are from [y] to [bottom] on the screen: true when the chat moves itself to put them back. */
    fun hold(id: Any, y: Float, bottom: Float): Boolean {
        at = y
        whole = inView?.let { y >= it.start - 1f && bottom <= it.endInclusive + 1f } ?: true
        val height = inView?.let { it.endInclusive - it.start } ?: 0f
        // Scrolled with the chat: that is its place now. Whatever else moved it (a row, a banner, the chat's own end) is put back.
        if (held != id || moving || jumping) { held = id; target = y; full = height; return false }
        full = maxOf(full, height)
        clearKeyboard(bottom - y)
        if (abs(y - target) < 1f) return false
        // At its end the chat can't scroll further: the room is asked for now, which saves a frame.
        if (owed == 0f) { if (atEnd && y > target) makeRoom(y - target) else schedule() }
        return true
    }

    private fun schedule() {
        if (due) return
        if (++putBacks > PUT_BACKS_A_FRAME) { target = at; return }
        due = true
        soon { due = false; putBack(at - target) }
    }

    private var putBacks = 0
    /** Another frame has come ([PressGuard.Settle] runs while a card is off its place). */
    fun nextFrame() { putBacks = 0 }

    /** The card is off its place and about to be put back. */
    val off: Boolean get() = due || owed > 0f || abs(at - target) >= 1f

    /** The card came to rest at [y], even if the chat could not scroll far enough to put it back: it stays there now. */
    fun rests(y: Float) { target = y; owed = 0f }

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
        stale = true
        val done = scroll(by)
        if (done == 0f) stale = false
        scrolling = false
        if (by - done >= 1f) makeRoom(by - done)
        after?.let { after = null; it() }
    }

    private fun makeRoom(by: Float) { owed = by; room += by + empty() }

    /** True inside [scroll]. A lazy list can lay itself out there, before the scroll is over. */
    var scrolling = false
        private set
    /** This has scrolled, and the card is not laid out again yet: it still says its old place. */
    var stale = false
    /** What to do once that scroll is over. */
    var after: (() -> Unit)? = null

    /** The new room is laid out. */
    fun roomMade() { if (owed > 0f) { owed = 0f; schedule() } }

    fun release(card: Any) { if (owner === card) { owner = null; held = null; stale = false; room = 0f; owed = 0f; whole = true; viewChanged = null } }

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

/** True while anything but [CardPlace] scrolls the chat, and until its last step is laid out. */
private class Jumps(private val moving: () -> Boolean) {
    private var last = false
    val active get() = last || moving()

    suspend fun watch() = snapshotFlow(moving).collectLatest {
        if (it) last = true else { repeat(2) { withFrameNanos { } }; last = false }
    }
}

/** [CardPlace] for a scrolling column. */
@Composable
internal fun rememberCardPlace(scroll: ScrollState): CardPlace {
    val user = remember(scroll) { UserScroll(scroll.interactionSource) { scroll.isScrollInProgress } }
    LaunchedEffect(user) { user.watch() }
    val jump = remember(scroll) { Jumps { scroll.isScrollInProgress } }
    LaunchedEffect(jump) { jump.watch() }
    val place = remember(scroll) {
        object : CardPlace() {
            override fun scroll(by: Float) = scroll.dispatchRawDelta(by)
            override fun soon(scroll: () -> Unit) = scroll()
            override fun empty() = if (scroll.maxValue == 0) scroll.viewportSize else 0
            override val userScrolling get() = user.active
            override val jumping get() = jump.active
            override val atEnd get() = scroll.value == scroll.maxValue
        }
    }
    place.under = with(LocalDensity.current) { 56.dp.toPx() }
    LaunchedEffect(place) { place.watchHand() }
    return place
}

/** [CardPlace] for a lazy list. */
@Composable
internal fun rememberCardPlace(state: LazyListState): CardPlace {
    val scope = rememberCoroutineScope()
    val user = remember(state) { UserScroll(state.interactionSource) { state.isScrollInProgress } }
    LaunchedEffect(user) { user.watch() }
    val jump = remember(state) { Jumps { state.isScrollInProgress } }
    LaunchedEffect(jump) { jump.watch() }
    val place = remember(state) {
        object : CardPlace() {
            override fun scroll(by: Float) = state.dispatchRawDelta(by)
            override fun soon(scroll: () -> Unit) { scope.launch { scroll() } }
            override fun empty() = state.layoutInfo.let { i -> i.viewportEndOffset - (i.visibleItemsInfo.lastOrNull()?.let { it.offset + it.size } ?: 0) }.coerceAtLeast(0)
            override val userScrolling get() = user.active
            override val jumping get() = jump.active
            override val atEnd get() = !state.canScrollForward
        }
    }
    place.under = with(LocalDensity.current) { 56.dp.toPx() }
    LaunchedEffect(place) { place.watchHand() }
    return place
}

internal class PressGuard(private val slop: Float) {
    /** One control of the card: where it stood when it was last still. A new one has no such place yet. */
    private class Spot {
        var at: LayoutCoordinates? = null
        var node: Any? = null
        var rest = Float.NaN
        private var lastTop = Float.NaN
        private var since = -1L

        val top: Float? get() = at?.takeIf { it.isAttached }?.positionInRoot()?.y
        fun covers(p: Offset): Boolean = at?.takeIf { it.isAttached }?.let { c ->
            val o = c.positionInRoot()
            p.x >= o.x && p.x < o.x + c.size.width && p.y >= o.y && p.y < o.y + c.size.height
        } == true
        fun restAt(y: Float) { rest = y }

        /** One frame later: true while it is at rest. */
        fun settled(now: Long): Boolean {
            val y = top ?: return true
            if (abs(y - rest) < 1f) { since = -1L; return true }
            if (since < 0 || lastTop.isNaN() || abs(y - lastTop) >= 1f) { since = now; lastTop = y }
            if (now - since < CARD_STILL_MS) return false
            restAt(y); since = -1L
            return true
        }
    }
    /** A finger on the card: whether its tap counts (the card has not changed since), and what it went down on. */
    private class Press(val at: Offset, val key: Any?) { var counts = true }
    private class Sign(val key: Any?)

    private val spots = HashMap<Any, Spot>()
    private val presses = HashMap<PointerId, Press>()
    /** Inside the event of a finger that lifts: whether its tap counts. Null for every other click. */
    private var lifting: Boolean? = null
    private var sign by mutableStateOf<Sign?>(null)
    internal var words: TextMeasurer? = null

    private var restY: Float? = null
    private var y = 0f
    private var options: LayoutCoordinates? = null
    private var id: Any? = null
    /** Stands for the card in [CardPlace.hold]: kept while more of the same question is read. */
    private var card = Any()
    /** The card is new and has not been still since: it is not held in a place yet. */
    private var fresh = true
    private var stirs by mutableIntStateOf(0)
    private var place: CardPlace? = null
    private var holds = false
    /** The height each option had when the card came to rest; a change waits until the user scrolls. */
    private val heights = mutableMapOf<Any, Int>()
    private var width = 0
    private var freed by mutableIntStateOf(0)
    private var scrolled = false
    /** Counts the times something settled moved, so that it settles again. */
    private var away by mutableIntStateOf(0)
    /** [Settle] is at work. A chat that puts its card back does not start it afresh: with steady output it would never end. */
    private var settling = true
    private var cardSettled = false
    /** Since when the card has been at [calmY]; kept here, as a screen may build the card anew on every read. */
    private var since = -1L
    private var calmY = 0f
    /** Where the card stands on its screen, kept for when it is gone. */
    private var stood: Pair<LayoutCoordinates, Rect>? = null
    /** Runs on the frames of the screen, also after the card has left it. */
    internal var frames: CoroutineContext? = null

    /** A different card may come to where this one, [identity], stands now. */
    private fun vacate(identity: Any) {
        val (root, area) = stood ?: return
        val context = frames ?: return
        val gone = Gone(root, area, identity)
        replaced += gone
        CoroutineScope(context).launch {
            try {
                val from = withFrameMillis { it }
                while (withFrameMillis { it } - from < CARD_STILL_MS) Unit
            } finally { replaced -= gone }
        }
    }

    /** A card is drawn with this guard; a kept guard can be without one for a while ([KeepGuard]). */
    private var present = true
    private var comings by mutableIntStateOf(0)

    /** Whether the click that runs now counts. A refused tap never gets this far: its finger is used up in [watchFinger]. */
    fun allows(): Boolean = lifting != false

    /** The card [now] is drawn. */
    fun shows(now: Any) {
        val old = id
        id = now
        if (old == null || present && old == now) return
        if (present && !sameAs(old, now)) vacate(old)
        fresh = true
        presses.values.forEach { it.counts = false }
        if (!present || old !is PressIdentity || now !is PressIdentity || !old.sameCard(now)) {
            restY = null
            card = Any()
            heights.clear()
            spots.values.forEach { it.rest = Float.NaN }
            leave()
        }
        stir()
    }

    fun comes() { present = true; comings++ }
    fun goes() { present = false; comings++; id?.let(::vacate) }
    /** Gone, and no card took its place in the same frame. */
    suspend fun watchGone() = snapshotFlow { comings }.collect { if (!present) leave() }

    /** The card left the screen, or another took its place: the chat may follow its end again. */
    fun leave() { place?.release(this) }

    /** The height already locked for [key] at [width], or null while the card may still measure freely. */
    fun heldHeight(key: Any, width: Int): Int? {
        if (freed < 0) return null
        if (width != this.width) { this.width = width; heights.clear(); return null }
        if (fresh && place?.owner !== this) return null
        return heights[key]
    }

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

    private fun stir() { settle(); stirs++ }

    private fun settle() { settling = true; cardSettled = false; since = -1L }

    private fun moved() { if (!settling) { settling = true; away++ } }

    /** The control [key] is drawn at [at]. */
    fun spot(key: Any, node: Any, at: LayoutCoordinates) {
        val s = spots.getOrPut(key) { Spot() }
        s.node = node; s.at = at
        val y = s.top ?: return
        // The finger is synchronous ground truth that the user is in control; the drag and fling
        // signals lag it by a frame or more, and a layout in between must not count as a move.
        if ((place?.moving == true || place?.pressed == true) && !s.rest.isNaN()) s.restAt(y)
        if (!(abs(y - s.rest) < 1f)) moved()
    }

    /** It is gone, unless the same one is drawn anew in this frame: [Settle] looks after that. */
    fun noSpot(key: Any, node: Any) { spots[key]?.takeIf { it.node === node }?.let { it.node = null; it.at = null; moved() } }

    fun at(coords: LayoutCoordinates, place: CardPlace?, held: Boolean) {
        options = coords
        this.place = place
        holds = held
        if (place?.owner === this) place.stale = false
        look()
    }

    private fun look() {
        val coords = options?.takeIf { it.isAttached } ?: return
        val now = coords.positionInRoot().y
        val bottom = now + coords.size.height
        val place = place
        place?.answersAt(this, now, maxOf(bottom, frame?.takeIf { it.isAttached }?.let { it.positionInRoot().y + it.size.height } ?: bottom))
        scrolls(place?.moving == true)
        claim()
        y = now
        if (place?.scrolling == true) { place.after = ::look; return }
        // Being put back, which takes a frame: a press that began before goes on.
        if (place != null && place.owner === this) {
            if (place.hold(card, now, bottom)) {
                if (!settling || cardSettled) { val idle = !settling; settle(); if (idle) away++ }
                return
            }
            // Out of view: the chat belongs to what he reads there.
            if (!place.sees(now, bottom)) leave()
        }
        val rest = restY
        when {
            rest == null -> restY = now
            place?.moving == true || place?.pressed == true -> restY = now
            abs(now - rest) > slop -> stir()
        }
    }

    @Composable
    fun Settle() {
        LaunchedEffect(stirs, away) {
            var out = 0
            while (settling) {
                val now = withFrameMillis { it }
                place?.nextFrame()
                spots.values.removeAll { it.node == null }
                val calm = spots.values.count { !it.settled(now) } == 0
                if (cardSettled) { if (calm) settling = false; continue }
                // Off its place for a frame or two is being put back; longer, and the chat could not: this is its place now.
                if (place?.let { it.owner === this@PressGuard && it.off } == true && ++out <= PUT_BACK_FRAMES) continue
                if (out > PUT_BACK_FRAMES) place?.rests(y)
                out = 0
                if (since < 0 || abs(y - calmY) > slop) { since = now; calmY = y }
                if (now - since < CARD_STILL_MS) continue
                cardSettled = true
                restY = y
                place?.let { if (it.owner === this@PressGuard) it.rests(y) }
                fresh = false
                if (claim()) look()
            }
        }
        LaunchedEffect(Unit) { frames = coroutineContext.minusKey(Job) }
        LaunchedEffect(sign) { if (sign != null) { delay(SIGN_MS); sign = null } }
    }

    /** The guard is gone with its card. */
    fun end() { place?.answersAt(this, null, 0f); leave(); if (presses.isNotEmpty()) place?.pressed = false }

    private fun claim(): Boolean {
        val place = place ?: return false
        val at = options?.takeIf { it.isAttached } ?: return false
        if (!holds || fresh || place.owner != null) return false
        val y = at.positionInRoot().y
        if (!place.sees(y, y + at.size.height)) return false
        place.owner = this
        place.viewChanged = { if (!place.stale) look() }
        return true
    }

    private var frame: LayoutCoordinates? = null

    /** The finger [c] went down. */
    private fun down(c: PointerInputChange) {
        val on = frame?.takeIf { it.isAttached } ?: return
        val p = on.localToRoot(c.position)
        val root = on.findRootCoordinates()
        val press = Press(p, spots.entries.firstOrNull { it.value.covers(p) }?.key)
        // Another card stood under this finger a moment ago: it may have been what he aimed at.
        press.counts = replaced.none { it.root === root && it.area.contains(p) && !sameAs(it.identity, id ?: Unit) }
        presses[c.id] = press
    }

    /** It lifts. Returns whether its click may run; what did not count says so. */
    private fun up(c: PointerInputChange, touchSlop: Float): Boolean? {
        val press = presses.remove(c.id) ?: return null
        val p = frame?.takeIf { it.isAttached }?.localToRoot(c.position) ?: return false
        val tap = (p - press.at).getDistance() <= touchSlop
        // Only a tap is used up here: a drag and its fling are the chat's, whatever they began on ([allows] stops a click).
        if (!press.counts && tap) { sign = Sign(press.key); c.consume() }
        return press.counts
    }

    /**
     * Around everything that sends: no control inside sees a tap that does not count. A drag still scrolls the chat,
     * which takes a finger another has already used.
     */
    val watchFinger: Modifier = Modifier
        .onGloballyPositioned { frame = it; stood = it.findRootCoordinates() to it.boundsInRoot() }
        .semantics { if (sign != null) stateDescription = CHANGED_SIGN }
        .drawWithContent { drawContent(); sign?.let { drawSign(it) } }
        .pointerInput(this) {
            awaitPointerEventScope {
                try {
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        e.changes.forEach { if (it.changedToDownIgnoreConsumed()) down(it) }
                        place?.pressed = e.changes.any { it.pressed }
                        lifting = e.changes.filter { it.changedToUpIgnoreConsumed() }.mapNotNull { up(it, viewConfiguration.touchSlop) }
                            .takeIf { it.isNotEmpty() }?.all { it }
                        awaitPointerEvent(PointerEventPass.Final)
                        lifting = null
                        if (e.changes.none { it.pressed }) presses.clear()
                    }
                } finally {
                    lifting = null
                    presses.clear()
                    place?.pressed = false
                }
            }
        }

    /** Over the control that was tapped, or the whole card: nothing is laid out for it, so nothing moves. */
    private fun DrawScope.drawSign(sign: Sign) {
        val on = sign.key?.let { spots[it]?.at }?.takeIf { it.isAttached }
        val from = on?.let { frame?.takeIf { f -> f.isAttached }?.localPositionOf(it, Offset.Zero) } ?: Offset.Zero
        val area = on?.let { Size(it.size.width.toFloat(), it.size.height.toFloat()) } ?: size
        drawRoundRect(Palette.Card.copy(alpha = 0.92f), from, area, CornerRadius(14.dp.toPx()))
        drawRoundRect(Palette.Orange, from, area, CornerRadius(14.dp.toPx()), style = Stroke(2.dp.toPx()))
        val text = words?.measure(CHANGED_SIGN, TextStyle(color = Palette.Ink, fontSize = 13.sp), TextOverflow.Ellipsis, maxLines = 1,
            constraints = Constraints(maxWidth = (area.width - 16.dp.toPx()).toInt().coerceAtLeast(0))) ?: return
        drawText(text, topLeft = from + Offset((area.width - text.size.width) / 2, (area.height - text.size.height) / 2))
    }
}

/** One control of the card of [guard], so that a tap on it is told from a tap on what stood there before. */
internal fun Modifier.pressSpot(guard: PressGuard, key: Any): Modifier = this then SpotElement(guard, key)

private data class SpotElement(val guard: PressGuard, val key: Any) : ModifierNodeElement<SpotNode>() {
    override fun create() = SpotNode(guard, key)
    override fun update(node: SpotNode) { if (node.guard !== guard || node.key != key) { node.onDetach(); node.guard = guard; node.key = key } }
}

private class SpotNode(var guard: PressGuard, var key: Any) : Modifier.Node(), GlobalPositionAwareModifierNode {
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) = guard.spot(key, this, coordinates)
    override fun onDetach() = guard.noSpot(key, this)
}

/** [content] has the question card of the scrolling view of [place]. */
@Composable
internal fun HeldInPlace(place: CardPlace, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalCardPlace provides place, content = content)

/** On what the chat of [place] scrolls in: a card out of this view is not held in its place, and his scrolling is never undone. */
internal fun Modifier.cardView(place: CardPlace): Modifier = onGloballyPositioned { place.view = it; place.viewChanged?.invoke() }
    .nestedScroll(object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (consumed.y != 0f) place.scrolledByHand()
            return Offset.Zero
        }
    })

/**
 * verticalScroll for what has the card of [place] at its end ([CardAtEnd]). When what stands above the card gets taller or
 * shorter, the scroll follows in the same layout, so no frame shows the card somewhere else. 2.3.5 (reported: "the screen jerks
 * back and forth ... about once a second"): it was put back a frame later, and at the end of the chat too far at first.
 */
internal fun Modifier.cardScroll(place: CardPlace, scroll: ScrollState): Modifier = layout { view, limits ->
    val was = Snapshot.withoutReadObservation { scroll.value }
    val shown = view.measure(limits)
    place.keep(was, shown.height, scroll)
    layout(shown.width, shown.height) { shown.place(0, 0) }
}.verticalScroll(scroll).layout { content, limits ->
    content.measure(limits).let { place.content = it.height; layout(it.width, it.height) { it.place(0, 0) } }
}

/** The question card at the end of what [cardScroll] scrolls, [gap] under what stands above it. */
@Composable
internal fun CardAtEnd(place: CardPlace, gap: Dp, content: @Composable () -> Unit) =
    Column(Modifier.layout { m, limits -> m.measure(limits).let { place.tail = it.height; layout(it.width, it.height) { it.place(0, 0) } } }) {
        Column(Modifier.gapAbove(gap), verticalArrangement = Arrangement.spacedBy(gap)) { HeldInPlace(place, content) }
        if (place.room > 0) CardRoom(place)
    }

/** [gap] above it, and none when it is empty. */
internal fun Modifier.gapAbove(gap: Dp): Modifier = layout { m, limits ->
    m.measure(limits).let { val top = if (it.height > 0) gap.roundToPx() else 0; layout(it.width, it.height + top) { it.place(0, top) } }
}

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
internal fun KeepGuard(content: @Composable () -> Unit) {
    val guard = newPressGuard()
    LaunchedEffect(guard) { guard.watchGone() }
    CompositionLocalProvider(LocalKeptGuard provides guard, content = content)
}

/** The guard of one card on screen. Put [PressGuard.watchFinger] around the card and [optionsPlace] on its options. */
@Composable
internal fun rememberPressGuard(identity: Any, kept: PressGuard? = null): PressGuard {
    val guard = kept ?: newPressGuard()
    guard.words = rememberTextMeasurer()
    guard.shows(identity)
    DisposableEffect(guard) { guard.comes(); onDispose { guard.goes() } }
    guard.Settle()
    return guard
}

@Composable
internal fun Modifier.optionsPlace(guard: PressGuard, held: Boolean = true): Modifier {
    val place = LocalCardPlace.current
    return onGloballyPositioned { guard.at(it, place, held) }
}

/** One option of the card: a redraw that makes it taller or shorter does not move the ones under it. */
internal fun Modifier.optionHeight(guard: PressGuard, key: Any): Modifier = pressSpot(guard, key).clipToBounds().layout { content, limits ->
    val held = guard.heldHeight(key, limits.maxWidth)
    val bounded = if (held != null) {
        val h = held.coerceIn(limits.minHeight, limits.maxHeight)
        limits.copy(minHeight = h, maxHeight = h)
    } else limits
    val it = content.measure(bounded)
    layout(it.width, guard.height(key, it.height, limits.maxWidth)) { it.place(0, 0) }
}

/** The same guard for the other cards that send to the pane. [held]: the chat keeps this one in its place too. */
@Composable
internal fun Modifier.pressGuarded(identity: Any, held: Boolean = false): Modifier {
    val guard = rememberPressGuard(identity)
    return then(guard.watchFinger).optionsPlace(guard, held)
}

/** For a card with no options to keep in place: the same rule for a tap, by [identity]. */
@Composable
internal fun Modifier.sameCardTaps(identity: Any): Modifier = then(rememberPressGuard(identity).watchFinger)
