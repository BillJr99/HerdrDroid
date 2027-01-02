package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.border

import androidx.compose.material3.TextButton
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.transcript.ActivityRow
import com.billmongan.herdrdroid.transcript.DiffData
import com.billmongan.herdrdroid.transcript.ImageItem
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.nextMessageAfter
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.QState
import com.billmongan.herdrdroid.transcript.QuestionItem
import com.billmongan.herdrdroid.transcript.QuestionLog
import com.billmongan.herdrdroid.transcript.Row as ChatRow
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ThinkItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.transcript.Transcript
import com.billmongan.herdrdroid.transcript.UserItem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the chat needs from its screen. */
class ChatActions(
    val onQuote: (String) -> Unit,
    /** Sends a reply on to another agent (opens it with the reply in its message box). */
    val onForward: ((String) -> Unit)? = null,
    /** Reads the part of the log before what is shown, and adds it at the top. */
    val onLoadEarlier: (() -> Unit)? = null,
    val loadingEarlier: Boolean = false,
    /** Shown above pending messages while the agent works: they wait in its own queue. */
    val queuedNote: String? = null,
    /** hd2217-chat-queued: a held (never typed) send reads "Not sent yet: ...". It renders above the
     * pending section on its own; when typed pendings are also showing, [queuedNote] renders too. */
    val heldNote: String? = null,
    /** 2.2.20: what the last tap on a greyed message could not do, shown under it. */
    val pendingNote: ((String, Long) -> String?)? = null,
    /** Opens a message full screen, to read, copy, quote or share. */
    val onOpen: ((String) -> Unit)? = null,
    /** Search outlines the selected row and marks the matching words. */
    val focusKey: String? = null,
    val focusText: String = "",
    /**
     * 2.2.8: Send immediately on a greyed message (one in the agent's own queue), by its text and
     * time; null when the agent can't be helped along. [sendPendingNowOff] says why a tap may not send now.
     */
    val onSendPendingNow: ((String, Long) -> Unit)? = null,
    val sendPendingNowOff: String? = null,
    val questionOpen: Boolean = false,
    /**
     * 2.2.18: Remove on a greyed message, taking it out of the agent's own queue (it asks first); null hides the
     * item. [removePendingOff] says why it is off for this agent (shown disabled with the reason).
     */
    val onRemovePending: ((String, Long) -> Unit)? = null,
    val removePendingOff: String? = null,
    /** 2.2.18: what Send immediately does for this agent ([com.billmongan.herdrdroid.herdr.sendImmediatelyNote]). */
    val sendPendingNowNote: String? = null,
    /** 2.2.19: what one greyed message's Send immediately is doing now (being sent again), by its text and time, or null. */
    val sendPendingNowBusy: ((String, Long) -> String?)? = null,
    /** 2.3.1: "Undo to here" on one of your messages, by its key; null where there is no pane to undo in. */
    val undo: ((String) -> UndoOffer)? = null,
    val relayReceipts: (@Composable (String) -> Unit)? = null,
)

/**
 * The structured conversation, drawn like the commercial chat apps: your messages as bubbles,
 * the agent's replies as formatted text, and its work (tool calls, reasoning) folded into one
 * expandable activity row between replies. New items fade in; the view follows the bottom while
 * you are there and offers a "↓" button when you have scrolled up.
 */
/**
 * Whether the chat follows the bottom, kept with the pane rather than inside the chat view, so that
 * switching to the terminal view and back, or leaving the app and returning, leaves the chat where
 * you put it (the user, 2026-11-13: "don't always auto scroll [to] the bottom ... leave it where I put it").
 */
class ChatFollow {
    val stick = androidx.compose.runtime.mutableStateOf(true)
    val first = androidx.compose.runtime.mutableStateOf(true)
    /** The question card last shown here, so one that came while you were on another pane still counts as new (2.2.20). */
    internal var footerKey: Any? = UNSEEN
    internal companion object { val UNSEEN = Any() }
}

/**
 * What the Chat's footer question card is (2.2.20): OpenCode approvals all share the "Permission
 * required" heading, so a second approval for another command replaces the first under the same
 * question key and the chat never comes down to it. Key those by their stable dialog identity plus
 * the heading; everything else keeps the question key. The identity is the dialog's plain rows, so
 * focus moves, spinner animation and scrollback outside the dialog do not change it. Null for none.
 */
internal fun chatFooterKey(prompt: com.billmongan.herdrdroid.herdr.Prompt?): String? {
    val p = prompt ?: return null
    return if (p.openCodePermission && p.approvalIdentity != null) "${p.approvalIdentity}\n${p.question}" else p.question
}

/**
 * 2.3.0 (the user: "take me to the bottom of it rather than the top and I will scroll up to read it"): as the offset of a
 * jump to the last item, the end of that item and not its start; a list stops at its end. The question card is in it.
 */
internal const val TO_ITS_END = 1_000_000

/**
 * Brings the end of the last item, [index], into view. Straight there when some of that item is in view already: 2.3.5 (reported:
 * "the screen jerks back and forth ... while a question card is visible"), by way of its start, a card taller than the screen
 * went up to its top and down again each time the agent wrote something.
 */
private suspend fun LazyListState.toTheEnd(index: Int) {
    if (layoutInfo.visibleItemsInfo.lastOrNull()?.index != layoutInfo.totalItemsCount - 1) animateScrollToItem(index)
    scrollToItem(index, TO_ITS_END)
}

@Composable
fun TranscriptChat(
    rows: List<ChatRow>,
    working: Boolean,
    workingLabel: String,
    agentName: String,
    /** Messages you sent that the agent's log doesn't show yet, oldest first. */
    pending: List<Pair<String, Long>>,
    more: Boolean,
    size: Float,
    family: FontFamily,
    actions: ChatActions,
    header: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    /** 2.2.19: what the footer's question card is (null for none); a new one brings the chat down to it once. */
    footerKey: Any? = null,
    state: LazyListState,
    modifier: Modifier = Modifier,
    follow: ChatFollow = remember(state) { ChatFollow() },
    itemTimes: Map<String, Long> = emptyMap(),
    chatQueue: (@Composable () -> Unit)? = null,
    lastQueuedId: Long? = null,
    /** 2.3.1: what stands under the row with this key (the proof of a finished turn). */
    under: (@Composable (String) -> Unit)? = null,
    /** Given by the live chats: they open at the first message not read yet. */
    mark: ReadMark? = null,
    /** 2.3.8: a past-session search result's row to scroll to once; [onJump] says if it came into view. */
    jumpKey: String? = null,
    onJump: ((Boolean) -> Unit)? = null,
    readQuestionFirst: Boolean = false,
) {
    val opening = remember(state, mark?.chat) { ChatOpening(mark?.last) }
    val scope = rememberCoroutineScope()
    val total = rows.size + 3
    // At the bottom when the list can't scroll further, or its last item ends within a few pixels
    // of the end. Going by the last visible item's index alone left the "N new" pill up at the very
    // bottom (2026-11-13): the trailing items (unsent messages, the working line) can be empty and
    // then don't count as visible.
    val slackPx = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.roundToPx() }
    val atBottom by remember(state, slackPx) {
        derivedStateOf {
            val info = state.layoutInfo
            if (info.totalItemsCount == 0 || !state.canScrollForward) return@derivedStateOf true
            val last = info.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf true
            // 1.2.8: only the true end counts. Before, seeing either of the last two items counted
            // as the bottom, so reading a tall question card (or the message above it) and then any
            // update snapped the chat down (the user: "it snap scrolls when I try to scroll up").
            last.index == info.totalItemsCount - 1 &&
                last.offset + last.size <= info.viewportEndOffset - info.afterContentPadding + slackPx
        }
    }
    var unseen by remember { mutableStateOf(0) }
    // Item 10 (2.3.2): the row key the jump below pulled the chat away from; the Back chip returns to it once.
    var backKey by remember { mutableStateOf<Any?>(null) }
    var lastCount by remember { mutableStateOf(rows.size) }
    var first by follow.first
    val lastKey = rows.lastOrNull()?.key
    val lastSig = rows.lastOrNull()?.let { r -> if (r is ActivityRow) r.items.size.toString() + r.running else (r as OneRow).item.hashCode().toString() }
    // The chat sticks to the bottom: on opening, on coming back to the app, and while anything
    // below grows (the fresh read after the cached chat, images, a long reply), until the user drags
    // it up. Dragging back down to the bottom sticks it again. The app's own jumps never count.
    var stick by follow.stick
    // 2.2.20: while a question card stands in the chat, nothing scrolls it but the user ([CardPlace.stands]).
    val place = rememberCardPlace(state)
    // 2.3.1: a search result's message wins over the New line and the end: the chat stays where Find puts it.
    if (mark?.found == true) LaunchedEffect(state) { first = false; stick = false }
    LaunchedEffect(state) {
        state.interactionSource.interactions.collect {
            when (it) {
                is androidx.compose.foundation.interaction.DragInteraction.Start -> stick = false
                is androidx.compose.foundation.interaction.DragInteraction.Stop,
                is androidx.compose.foundation.interaction.DragInteraction.Cancel -> {
                    kotlinx.coroutines.delay(400) // let a fling settle
                    if (!state.canScrollForward) stick = true
                }
            }
        }
    }
    LaunchedEffect(state) {
        androidx.compose.runtime.snapshotFlow { Triple(state.layoutInfo.totalItemsCount, state.canScrollForward, stick && !place.stands) }
            .collect { (count, more, s) ->
                if (s && count > 0 && more && !state.isScrollInProgress) {
                    state.scrollToItem(count - 1, TO_ITS_END)
                    unseen = 0
                }
            }
    }
    // Back in front (from another app, or the screen turned on): to the bottom only if it was
    // following the bottom; a chat you had scrolled up stays where you left it (1.2.7).
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle, state) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME && stick && !place.stands) {
                scope.launch { val n = state.layoutInfo.totalItemsCount; if (n > 0) state.scrollToItem(n - 1, TO_ITS_END) }
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    // A message you just sent takes the chat to the bottom once; one that stays unsent does not
    // pull it down again on every update (1.2.8).
    var lastPending by remember(state) { mutableStateOf(pending.size) }
    var previousQueuedId by remember(state) { mutableStateOf(lastQueuedId) }
    var jumped by remember(jumpKey) { mutableStateOf(jumpKey == null) }
    val jumpedTo by rememberUpdatedState(onJump)
    LaunchedEffect(rows.size, lastKey, lastSig, pending.map { it.first }, working, lastQueuedId, mark?.chat, mark?.settled) {
        val appended = lastQueuedId != null && lastQueuedId > (previousQueuedId ?: Long.MIN_VALUE)
        previousQueuedId = lastQueuedId
        if (rows.isEmpty() && !appended && !readQuestionFirst) return@LaunchedEffect
        val pendingGrew = pending.size > lastPending || appended
        lastPending = pending.size
        // 2.3.1: while a search result's message is shown, nothing here moves the chat, to the New line or to its end.
        // A message you just sent still does.
        if (mark?.found == true && !pendingGrew) {
            first = false
            stick = false
            if (mark.settled) opening.done = true
            lastCount = rows.size
            return@LaunchedEffect
        }
        if (jumpKey != null && !jumped) {
            first = false
            stick = false
            lastCount = rows.size
            return@LaunchedEffect
        }
        // Where this opening goes: the first unread message, once the log has answered. Not under a question card (the chat
        // then opens at its end), and not when you had scrolled up here before.
        if (mark != null && !opening.done) {
            val line = com.billmongan.herdrdroid.transcript.newLineAt(rows, opening.since, more)
            opening.line = line
            opening.lineKey = line?.let { rows[it.index].key }
            val go = line != null && !mark.cardUp && footerKey == null && (first || stick)
            if (go) {
                first = false
                stick = false
                // Item 0 is the head, so row i is item i + 1; the older note opens with the head in view.
                state.scrollToItem(if (line!!.older) 0 else line.index + 1)
                // Everything new fits: that is the bottom, and it is followed as before.
                if (!state.canScrollForward) stick = true
            }
            if (mark.settled) opening.done = true
            if (go) { lastCount = rows.size; return@LaunchedEffect }
        }
        if (first) {
            first = false
            if (readQuestionFirst) stick = false
            state.scrollToItem(total - 1, if (readQuestionFirst) 0 else TO_ITS_END)
        } else if (!state.isScrollInProgress && !place.stands && (stick || atBottom || pendingGrew)) {
            if (pendingGrew) stick = true
            state.toTheEnd(total - 1)
            unseen = 0
        } else if (rows.size > lastCount) {
            unseen += rows.size - lastCount
        }
        if (atBottom) unseen = 0
        // The question is over and the chat went on: Back has had its time.
        if (footerKey == null && rows.size > lastCount || rows.none { it.key == backKey }) backKey = null
        lastCount = rows.size
    }
    // 2.3.8: a past-session search result opens at its message; if that row cannot be brought into view,
    // HistoryScreen opens at the top and says so.
    LaunchedEffect(jumpKey, rows) {
        if (jumpKey == null || jumped || rows.isEmpty()) return@LaunchedEffect
        val idx = rows.indexOfFirst { it.key == jumpKey }
        if (idx < 0) return@LaunchedEffect
        first = false
        stick = false
        state.scrollToItem(idx + 1)
        androidx.compose.runtime.withFrameNanos { }
        val key = rows[idx].key
        val shown = state.layoutInfo.visibleItemsInfo.any { it.key == key }
        if (!shown) {
            state.scrollToItem(0)
            androidx.compose.runtime.withFrameNanos { }
        }
        jumped = true
        jumpedTo?.invoke(shown)
    }
    // 2.2.19: the question card is drawn in the
    // last item, so in a long chat you have scrolled up it sat below the fold with nothing to say it was there. A new
    // card brings the chat down to it once; the same card redrawn (a highlight moving) leaves the chat where it is.
    LaunchedEffect(follow, footerKey) {
        val fresh = footerKey != null && follow.footerKey !== ChatFollow.UNSEEN && footerKey != follow.footerKey
        follow.footerKey = footerKey
        if (fresh) androidx.compose.runtime.withFrameNanos { } // the new card is drawn, or this is more text of the same one
        // Not under a finger: once it is up.
        val waited = fresh && place.pressed
        if (waited) androidx.compose.runtime.snapshotFlow { place.pressed }.first { !it }
        if (fresh && !first && (!place.stands || waited && !place.whole)) {
            // Item 10 (2.3.2): remember the row on screen before the jump, unless already at the bottom.
            // If its row is gone when Back is tapped, the chip stays off.
            if (!atBottom) backKey = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index in 1..rows.size }?.key
            stick = !readQuestionFirst
            if (readQuestionFirst) {
                // The last item starts with the question. Its answers can be several screens below it.
                state.scrollToItem(total - 1)
            } else {
                state.toTheEnd(total - 1)
                androidx.compose.runtime.withFrameNanos { }
                if (state.canScrollForward) state.scrollToItem(total - 1, TO_ITS_END)
            }
            unseen = 0
        }
    }
    // Read means it was on screen: the lowest message row in view, noted once the chat has opened.
    if (mark != null && opening.done) LaunchedEffect(opening, rows) {
        androidx.compose.runtime.snapshotFlow {
            val info = state.layoutInfo
            info.visibleItemsInfo.lastOrNull { it.index in 1..rows.size && it.offset < info.viewportEndOffset }?.index
        }.collect { i ->
            if (i != null) com.billmongan.herdrdroid.transcript.readUpTo(rows, i - 1, opening.reached)?.let {
                opening.reached = it
                mark.onRead(it)
            }
        }
    }
    // Whenever the list is at the bottom, nothing is unseen: after you scroll down, after new items
    // land while you are there, and after the chat reloads.
    LaunchedEffect(state) {
        androidx.compose.runtime.snapshotFlow { atBottom }.collect { if (it) unseen = 0 }
    }

    val hand = remember(place) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (consumed.y != 0f) place.scrolledByHand()
                return Offset.Zero
            }
        }
    }
    Box(modifier.nestedScroll(hand)) {
        LazyColumn(
            state = state,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize().cardView(place),
        ) {
            item(key = "_head") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    header?.invoke()
                    if (more) {
                        val load = actions.onLoadEarlier
                        if (load != null) {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                TextButton(onClick = load, enabled = !actions.loadingEarlier) {
                                    Text(if (actions.loadingEarlier) "Loading earlier messages…" else "Load earlier messages")
                                }
                            }
                        } else Text(
                            "Showing the latest part of this conversation",
                            color = Palette.Muted, fontSize = 12.sp,
                            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        )
                    }
                    if (rows.isEmpty() && pending.isEmpty() && chatQueue == null) {
                        Text(
                            "No messages in this session yet.",
                            color = Palette.Muted, fontSize = 14.sp,
                            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        )
                    }
                }
            }
            itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
                val focused = row.key == actions.focusKey
                // Rows slide into place but never fade: a re-read that rebuilt a row made it blink.
                Box(Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null).then(
                    if (focused) Modifier.border(BorderStroke(2.dp, Palette.Blue), RoundedCornerShape(12.dp)).padding(6.dp) else Modifier,
                )) { Column {
                    opening.line?.takeIf { row.key == opening.lineKey }?.let { NewLineRule(it.older) }
                    when (row) {
                        is OneRow -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            val item = row.item
                            CompositionLocalProvider(LocalChatFind provides if (focused) actions.focusText else "") {
                                ItemView(item, rows, index, size, family, actions, itemTimes)
                            }
                            if (item !is QuestionItem) ChatTimestamp(itemTimes[item.key], end = item is UserItem || (item is ImageItem && item.user))
                        }
                        is ActivityRow -> ActivityView(row, live = working && row.key == lastKey, size, itemTimes)
                    }
                    under?.invoke(row.key)
                } }
            }
            // Grok's live card answers the pane's current question, not anything in its queue.
            // Keep the queue below the complete card in its own bounded, labelled section.
            val grokQueue = agentName == "Grok"
            val pendingMessages: @Composable () -> Unit = {
                // hd2217-chat-queued round 2: a held send is removable, so it is not in
                // [pending]; its note composes on its own, above the pending section.
                actions.heldNote?.let { note ->
                    Text(
                        note,
                        color = Palette.Muted, fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth(),
                    )
                    ReportButton(note)
                }
                // A changing height above the answers would move them again after the guard restores their position.
                AnimatedVisibility(pending.isNotEmpty(),
                    enter = if (footerKey == null) fadeIn() + expandVertically() else EnterTransition.None,
                    exit = if (footerKey == null) fadeOut() + shrinkVertically() else ExitTransition.None,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (grokQueue || pending.size > 1 || working) {
                            Text(
                                if (grokQueue) actions.queuedNote ?: "Queued in Grok · not yet in the conversation"
                                else if (working) actions.queuedNote ?: "${pending.size} waiting for ${agentName}"
                                else "${pending.size} on the way",
                                color = Palette.Muted, fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Column(
                            modifier = if (grokQueue) Modifier.heightIn(max = 96.dp).verticalScroll(rememberScrollState()) else Modifier,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            pending.forEach { (text, at) ->
                                androidx.compose.runtime.key(at, text) {
                                    Column {
                                        UserBubble(text, size, sending = true, onQuote = actions.onQuote,
                                            questionOpen = actions.questionOpen,
                                            onSendNow = actions.onSendPendingNow?.let { f -> { f(text, at) } },
                                            sendNowOff = actions.sendPendingNowBusy?.invoke(text, at) ?: actions.sendPendingNowOff, sendNowNote = actions.sendPendingNowNote,
                                            onRemove = actions.onRemovePending?.let { f -> { f(text, at) } },
                                            removeOff = actions.removePendingOff)
                                        actions.pendingNote?.invoke(text, at)?.let { note ->
                                            Text(note, color = Palette.Muted, fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth())
                                            ReportButton(note)
                                        }
                                        ChatTimestamp(at, end = true)
                                    }
                                }
                            }
                        }
                    }
                }
                chatQueue?.invoke()
            }
            if (!grokQueue) item(key = "_pending") { pendingMessages() }
            item(key = "_tail") {
                // 2.3.5: over a card the line keeps its room once it was there. An agent whose status goes back and forth moved the card each time.
                var carded by remember { mutableStateOf(false) }
                var roomy by remember { mutableStateOf(working) }
                LaunchedEffect(working, carded) { roomy = working || roomy && carded }
                Column {
                    AnimatedVisibility(working || roomy && carded,
                        enter = if (footerKey == null) fadeIn() else EnterTransition.None,
                        exit = if (footerKey == null) fadeOut() else ExitTransition.None,
                    ) {
                        if (working) WorkingLine(workingLabel, agentName) else Text("", fontSize = 13.5.sp, modifier = Modifier.padding(vertical = 4.dp))
                    }
                    footer?.let { Column(Modifier.gapAbove(8.dp).onSizeChanged { size -> carded = size.height > 0 }, verticalArrangement = Arrangement.spacedBy(8.dp)) { HeldInPlace(place, it) } }
                    if (place.room > 0) Column(Modifier.gapAbove(8.dp)) { CardRoom(place) }
                }
            }
            if (grokQueue) item(key = "_pending") { pendingMessages() }
        }
        // Item 10 (2.3.2): after a question card pulls the chat down, the chip offers Back to the row
        // left behind, for one tap. Back scrolls there and stops following; Latest, as before, follows.
        val goBack = backKey != null && unseen == 0
        AnimatedVisibility(
            !place.fills && (!atBottom || backKey != null) && rows.isNotEmpty() && !(stick && place.owner != null && place.whole),
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(if (place.atBottom) Alignment.TopCenter else Alignment.BottomCenter).padding(vertical = 12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Palette.Card,
                border = BorderStroke(1.dp, Palette.Line),
                shadowElevation = 4.dp,
                modifier = Modifier.clickable {
                    if (goBack) {
                        val key = backKey
                        backKey = null
                        stick = false
                        scope.launch {
                            val idx = rows.indexOfFirst { it.key == key }
                            // Item 0 is the head, so row i is item i + 1; a gone row leaves the chip off.
                            if (idx >= 0) { state.animateScrollToItem(idx + 1); state.scrollToItem(idx + 1) }
                        }
                    } else {
                        backKey = null
                        stick = true
                        scope.launch { state.toTheEnd(total - 1) }
                    }
                },
            ) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (goBack) Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Back to where you were reading", tint = Palette.Blue, modifier = Modifier.size(18.dp))
                    else Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Jump to the latest", tint = Palette.Blue, modifier = Modifier.size(18.dp))
                    Text(
                        if (goBack) " Back" else if (unseen > 0) " $unseen new" else " Latest",
                        color = Palette.Blue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun ItemView(item: Item, rows: List<ChatRow>, index: Int, size: Float, family: FontFamily, actions: ChatActions, itemTimes: Map<String, Long>) {
    when (item) {
        is UserItem -> UserBubble(item.text, size, sending = item.sending, onQuote = actions.onQuote, found = actions.focusKey == item.key,
            undo = if (item.sending) null else actions.undo?.invoke(item.key))
        is TextItem -> {
            val original = item
            val item = if (actions.relayReceipts != null && "HDMSG2 " in original.text) {
                actions.relayReceipts.invoke(original.text)
                val plain = remember(original.text) { com.billmongan.herdrdroid.herdr.relayDisplay(original.text).text }
                if (plain.isBlank()) return
                original.copy(text = plain)
            } else original
            val next = rows.nextMessageAfter(index)
            val files = remember(item.text) { mentionedFiles(item.text) }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                // 2.2.0: long-press for Copy, Copy for each box, and Select text (which selects as before).
                var selecting by remember(item.key) { mutableStateOf(false) }
                var menu by remember(item.key) { mutableStateOf(false) }
                // 2.3.0: a long reply is cut to its first lines, but not the newest one: that is the one being read.
                val newest = next == null
                var expanded by rememberSaveable(item.key) { mutableStateOf<Boolean?>(null) }
                val cut = remember(item.text) { longMessage(item.text) }
                val whole = selecting || cut == null || actions.focusKey == item.key || (expanded ?: newest)
                val options = chatOptions(item.text, actions.onQuote, whole.takeIf { cut != null && actions.focusKey != item.key },
                    onExpand = { expanded = it }, onSelect = { selecting = true }, onOpen = actions.onOpen)
                val boxes = remember(item.text) { BoxCopy.markdownBoxes(item.text) }
                val commands = remember(item.text, menu) { if (menu) com.billmongan.herdrdroid.herdr.BangCommands.offered(item.text) else emptyList() }
                Box {
                    if (selecting) SelectionContainer { MarkdownText(item.text, size * 1.12f, family) }
                    else MarkdownText(if (whole) item.text else cut!!.text, size * 1.12f, family, Modifier
                        .semantics { customActions = options }
                        .onLongPress("Message options") { menu = true })
                    CopyMenu(menu, item.text, boxes, onDismiss = { menu = false }, commands = commands, options = options)
                }
                if (!whole) MoreLines(cut!!.more) { expanded = true }
                if (selecting) Pill("Done selecting") { selecting = false }
                MentionedFiles(files)
            }
        }
        is ThinkItem -> ThinkView(item, size)
        is NoteItem -> Text(
            item.text,
            color = Palette.Muted, fontSize = 12.5.sp, fontFamily = Fonts.Mono,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        )
        is ToolItem -> ToolView(item, size, live = false)
        is ImageItem -> AttachmentView(item)
        is QuestionItem -> if (item.btw) BtwView(item, size, family)
            else QuestionView(item, size, item.key.takeIf { it.startsWith("ask:") }?.removePrefix("ask:")?.let(itemTimes::get))
    }
}

/**
 * A /btw side question in the chat (2.1.4): a small "btw" label, the question as you asked it, and
 * the answer as ordinary Markdown, without the panel's rule, indent or key hints. Kept on the phone
 * with the pane's question history; never sent anywhere.
 */
@Composable
internal fun BtwView(q: QuestionItem, size: Float, family: FontFamily = FontFamily.Default, onClose: (() -> Unit)? = null) {
    val part = q.parts.firstOrNull() ?: return
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("btw", color = Palette.OnBlue, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.background(Palette.Blue, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
            Text("Side question to ${q.agent ?: "the agent"}", color = Palette.Muted, fontSize = 12.5.sp)
        }
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(part.question.removePrefix("/btw ").trim(), color = Palette.Ink, fontSize = (size * 1.05f).sp,
                    fontWeight = FontWeight.SemiBold, lineHeight = (size * 1.05f * 1.4f).sp)
                part.answer?.takeIf { it.isNotBlank() }?.let { MarkdownText(it, size * 1.05f, family) }
                    ?: Text("No answer was shown.", color = Palette.Muted, fontSize = 12.5.sp)
            }
        }
        q.action?.let { Text(it, color = Palette.Muted, fontSize = 12.sp) }
        onClose?.let { close -> Pill("Close") { close() } }
        ChatTimestamp(q.at)
    }
}

/**
 * A question the agent asked, kept in the chat as plain text (1.3.0): who asked and how it ended,
 * the question (each step of a multi-question dialog in turn), the options offered and the answer.
 * Not a card: the orange card is only for answering a question that is open now.
 */
@Composable
fun QuestionView(q: QuestionItem, size: Float, loggedAt: Long? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        QuestionContent(q, size)
        ChatTimestamp(loggedAt ?: q.at)
    }
}

@Composable
internal fun ChatTimestamp(at: Long?, end: Boolean = false) {
    if (at == null || at <= 0L) return
    val context = LocalContext.current
    val date = java.util.Date(at)
    val label = android.text.format.DateFormat.getMediumDateFormat(context).format(date) + " · " +
        android.text.format.DateFormat.getTimeFormat(context).format(date)
    Text(label, color = Palette.Muted, fontSize = 11.sp, textAlign = if (end) TextAlign.End else TextAlign.Start,
        modifier = Modifier.fillMaxWidth())
}

@Composable
private fun QuestionContent(q: QuestionItem, size: Float) {
    SelectionContainer {
        Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(QuestionLog.label(q), color = Palette.Muted, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            q.parts.forEach { p ->
                // 2.2.2: shown as the card shows it (QuestionText); the record itself is unchanged.
                p.title?.takeIf { q.parts.size >= 2 }?.let { Text(QuestionText.title(it), color = Palette.Muted, fontSize = (size * 0.95f).sp, fontWeight = FontWeight.SemiBold) }
                // 2.2.2 review: the layout is worked out once per saved part, not on every recomposition.
                val question = remember(p) { QuestionText.prose(p.question) }
                val details = remember(p) {
                    p.details.filter { QuestionText.prose(it).let { t -> t.isNotEmpty() && t != question } }.flatMap(CardFormat::detail)
                }
                val cmd = remember(p) { p.command?.let { BoxCopy.cleanBlock(it.lines()).joinToString("\n") } }
                if (p.question.isNotBlank()) Text(withInlineCode(question), color = Palette.Ink, fontSize = (size * 1.08f).sp, fontWeight = FontWeight.SemiBold,
                    lineHeight = (size * 1.08f * 1.4f).sp)
                // 2.2.2: each saved line laid out as the card lays it out (a path or an edit in monospace).
                details.forEach { b ->
                        if (b is CardBlock.Prose) Text(withInlineCode(b.text), color = Palette.Ink, fontSize = (size * 1.0f).sp, lineHeight = (size * 1.4f).sp)
                        else CardBlockView(b, first = false)
                    }
                cmd?.let { cmd ->
                    // 2.2.2: without terminal glyphs, shown and copied the same.
                    // 2.2.0: long-press the command to copy it.
                    val copy = rememberCopier()
                    DisableSelection {
                        Text(cmd, color = Palette.Ink, fontFamily = Fonts.Mono, fontSize = (size * 0.92f).sp,
                            modifier = Modifier.onLongPress("Copy this box") { copy(cmd, "Copied box") })
                    }
                }
                // 2.2.19: every option a multi-select answer ticked is highlighted, not only an answer equal to one label.
                val picks = remember(p) { QuestionLog.picks(p) }
                if (p.options.isNotEmpty()) Column(Modifier.padding(start = 8.dp)) {
                    p.options.forEach { o ->
                        val picked = o in picks
                        Text("- ${QuestionText.label(o)}" + if (picked) "   (your answer)" else "", color = if (picked) Palette.Blue else Palette.Muted,
                            fontSize = (size * 0.98f).sp, fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
                p.answer?.takeIf { picks.isEmpty() }?.let {
                    Text("Your answer: $it", color = Palette.Blue, fontSize = (size * 1.0f).sp, fontWeight = FontWeight.SemiBold)
                }
                QuestionLog.noAnswerNote(q, p)?.let { Text(it, color = Palette.Muted, fontSize = 12.5.sp) }
            }
            q.action?.let { Text("Then: $it", color = Palette.Blue, fontSize = (size * 0.98f).sp) }
            q.recorded?.let { Text("Recorded answer: $it", color = Palette.Muted, fontSize = (size * 0.95f).sp) }
            if (q.state == QState.ELSEWHERE && q.parts.none { it.answer != null }) Text("Answered outside the app; the answer wasn't seen here.", color = Palette.Muted, fontSize = 12.5.sp)
        }
    }
}

// ---- Your messages ---------------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun UserBubble(
    text: String, size: Float, sending: Boolean = false, onQuote: (String) -> Unit,
    /** 2.2.8: a greyed message's Send immediately, and why it is off (2.2.19: shown enabled, with the reason under it). */
    onSendNow: (() -> Unit)? = null, sendNowOff: String? = null, sendNowNote: String? = null,
    /** 2.2.18: a greyed message's Remove (out of the agent's own queue), and why it is off. */
    onRemove: (() -> Unit)? = null, removeOff: String? = null,
    /** 2.3.0: "Find in chat" is on it, so it is shown whole. */
    found: Boolean = false,
    undo: UndoOffer? = null,
    questionOpen: Boolean = false,
) {
    var menu by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    // 2.2.7: a long message that went as a file: a small label, and the original text collapsed.
    val file = remember(text) { com.billmongan.herdrdroid.herdr.LongText.parseFileLine(text) }
    val original = remember(text) { file?.let { com.billmongan.herdrdroid.herdr.SentFiles.original(it.second) } }
    var opened by rememberSaveable(text.hashCode()) { mutableStateOf(false) }
    val expanded = found || opened
    val shown = original ?: text
    val cut = remember(shown) { if (file == null) longMessage(shown) else null }
    val options = chatOptions(shown, onQuote, expanded.takeIf { !found && (cut != null || file != null) },
        onExpand = { opened = it })
    val actions = Modifier.messageActions("Send immediately", onSendNow.takeIf { sending }, null,
        onRemove.takeIf { sending && removeOff == null }, "Remove from queue", options)
    Box(Modifier.fillMaxWidth().padding(start = 48.dp), contentAlignment = Alignment.CenterEnd) {
        Box {
            if (file != null) androidx.compose.foundation.layout.Column(
                Modifier
                    .alpha(if (sending) 0.55f else 1f)
                    .clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                    .background(Palette.Bubble)
                    .then(actions)
                    .combinedClickable(onClick = { opened = !expanded }, onLongClickLabel = "Message options", onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress); menu = true
                    })
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text("sent as a file (${file.first})", color = Palette.Muted, fontSize = (size * 0.85f).sp)
                Text(
                    AnnotatedString(shown).markChatMatches(), color = Palette.Ink, fontFamily = Fonts.Sans, fontSize = (size * 1.12f).sp,
                    lineHeight = (size * 1.12f * 1.45f).sp,
                    maxLines = if (expanded) Int.MAX_VALUE else 4,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            } else androidx.compose.foundation.layout.Column(
                Modifier
                    .alpha(if (sending) 0.55f else 1f)
                    .clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                    .background(Palette.Bubble)
                    .then(actions)
                    .combinedClickable(onClick = {}, onLongClickLabel = "Message options", onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress); menu = true
                    })
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) { Text(
                AnnotatedString(if (expanded || cut == null) text else cut.text).markChatMatches(),
                color = Palette.Ink,
                fontFamily = Fonts.Sans,
                fontSize = (size * 1.12f).sp,
                lineHeight = (size * 1.12f * 1.45f).sp,
            )
                if (!expanded && cut != null) MoreLines(cut.more) { opened = true }
            }
            MessageMenu(menu, shown, onDismiss = { menu = false }, onQuote = onQuote,
                options = options,
                sendNow = if (sending) onSendNow else null, sendNowOff = sendNowOff,
                sendNowNote = sendNowNote, questionOpen = questionOpen,
                remove = if (sending && onRemove != null) onRemove else null, removeOff = removeOff, undo = undo)
        }
    }
}

internal fun Modifier.messageActions(
    sendLabel: String?, send: (() -> Unit)?, edit: (() -> Unit)?, remove: (() -> Unit)?, removeLabel: String = "Remove",
    options: List<CustomAccessibilityAction> = emptyList(),
) = semantics {
    customActions = buildList {
        if (sendLabel != null && send != null) add(CustomAccessibilityAction(sendLabel) { send(); true })
        if (edit != null) add(CustomAccessibilityAction("Edit") { edit(); true })
        if (remove != null) add(CustomAccessibilityAction(removeLabel) { remove(); true })
        addAll(options)
    }
}

@Composable
internal fun MessageMenu(
    open: Boolean, text: String, onDismiss: () -> Unit, onQuote: ((String) -> Unit)?,
    sendNow: (() -> Unit)? = null, sendNowOff: String? = null, sendNowNote: String? = null,
    remove: (() -> Unit)? = null, removeOff: String? = null,
    options: List<CustomAccessibilityAction>? = null,
    undo: UndoOffer? = null,
    questionOpen: Boolean = false,
    sendLabel: String? = if (sendNow != null) "Send immediately" else null,
    showEdit: Boolean = false, edit: (() -> Unit)? = null,
) {
    val items = options ?: chatOptions(text, onQuote)
    val copy = rememberCopier()
    val boxes = remember(text) { BoxCopy.markdownBoxes(text) }
    DropdownMenu(expanded = open, onDismissRequest = onDismiss) {
        if (sendLabel != null) DropdownMenuItem(
            enabled = sendNow != null,
            text = {
                androidx.compose.foundation.layout.Column {
                    Text(sendLabel)
                    if (onQuote != null) Text(if (questionOpen) ANSWER_FIRST else sendNowOff ?: sendNowNote ?: com.billmongan.herdrdroid.herdr.sendImmediatelyNote(null), fontSize = 12.sp, color = Palette.Muted)
                }
            },
            // A tap checks the pane again even when the last read showed a question.
            onClick = { sendNow?.invoke(); onDismiss() },
        )
        if (showEdit) DropdownMenuItem(text = { Text("Edit") }, enabled = edit != null,
            onClick = { edit?.invoke(); onDismiss() })
        ChatOptionItems(items, onDismiss)
        // 2.2.0: each box in the message too, by its first line.
        boxes.forEach { b -> DropdownMenuItem(text = { Text("Copy box: " + BoxCopy.label(b)) }, onClick = { copy(b, "Copied box"); onDismiss() }) }
        if (onQuote != null) SaveMessageItem(text, onDismiss)
        if (undo != null) UndoItems(undo, onDismiss)
        if (remove != null) DropdownMenuItem(
            text = {
                androidx.compose.foundation.layout.Column {
                    Text(if (onQuote == null) "Remove" else "Remove from queue")
                    if (onQuote != null) Text(removeOff ?: "Takes it out of the agent's own queue, after you confirm", fontSize = 12.sp, color = Palette.Muted)
                }
            },
            enabled = removeOff == null,
            onClick = { remove(); onDismiss() },
        )
    }
}

private fun share(context: android.content.Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(send, null))
}

/** The menu and TalkBack both act on the complete message, even when only the first lines are visible. */
@Composable
private fun chatOptions(
    text: String, quote: ((String) -> Unit)?, expanded: Boolean? = null, onExpand: (Boolean) -> Unit = {},
    onSelect: (() -> Unit)? = null, onOpen: ((String) -> Unit)? = null,
): List<CustomAccessibilityAction> {
    val copy = rememberCopier()
    val context = LocalContext.current
    return buildList {
        if (expanded != null) add(CustomAccessibilityAction(if (expanded) COLLAPSE_MESSAGE else EXPAND_MESSAGE) {
            onExpand(!expanded); true
        })
        add(CustomAccessibilityAction("Copy") { copy(text, "Copied"); true })
        add(CustomAccessibilityAction("Share") { share(context, text); true })
        if (quote != null) {
            add(CustomAccessibilityAction("Quote in reply") { quote(text); true })
            val key = text.hashCode().toString()
            add(CustomAccessibilityAction(if (Speaker.speakingKey == key) "Stop" else "Read aloud") {
                Speaker.speak(context, key, text); true
            })
        }
        if (onSelect != null) add(CustomAccessibilityAction("Select text") { onSelect(); true })
        if (onOpen != null) add(CustomAccessibilityAction("Open full screen") { onOpen(text); true })
    }
}

@Composable
private fun Pill(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = Palette.Muted, fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
    )
}

// ---- Reasoning -------------------------------------------------------------------------------

@Composable
private fun ThinkView(item: ThinkItem, size: Float) {
    var open by rememberSaveable(item.key) { mutableStateOf(false) }
    val label = item.ms?.let { "Thought for ${seconds(it)}" } ?: "Thought"
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        Row(
            Modifier.clip(RoundedCornerShape(14.dp)).clickable { open = !open }.padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("✻ ", color = Palette.Muted, fontSize = 13.sp)
            Text(label, color = Palette.Muted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(if (open) "  ▾" else "  ▸", color = Palette.Muted, fontSize = 12.sp)
        }
        if (open && item.text.isNotBlank()) {
            Row(Modifier.padding(start = 6.dp, top = 4.dp)) {
                Box(Modifier.width(2.dp).heightIn(min = 16.dp).background(Palette.Line))
                Text(
                    item.text.trim(),
                    color = Palette.Muted, fontStyle = FontStyle.Italic,
                    fontSize = (size * 0.98f).sp, lineHeight = (size * 1.5f).sp,
                    modifier = Modifier.padding(start = 10.dp),
                )
            }
        }
    }
}

private fun seconds(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(1)
    return if (s < 60) "${s}s" else "${s / 60}m ${s % 60}s"
}

// ---- The agent's work ------------------------------------------------------------------------

private fun summary(row: ActivityRow): String {
    val tools = row.tools
    if (tools.isEmpty()) return "Thought"
    val byKind = tools.groupingBy { it.kind }.eachCount()
    fun n(k: String) = byKind[k] ?: 0
    val parts = buildList {
        if (n("shell") > 0) add(if (n("shell") == 1) "ran a command" else "ran ${n("shell")} commands")
        if (n("edit") > 0) add(if (n("edit") == 1) "edited a file" else "edited ${n("edit")} files")
        if (n("read") > 0) add(if (n("read") == 1) "read a file" else "read ${n("read")} files")
        if (n("search") > 0) add(if (n("search") == 1) "searched" else "searched ${n("search")} times")
        if (n("web") > 0) add(if (n("web") == 1) "looked something up" else "made ${n("web")} web lookups")
        if (n("agent") > 0) add(if (n("agent") == 1) "ran a subagent" else "ran ${n("agent")} subagents")
        if (n("plan") > 0) add("updated the plan")
        if (n("other") > 0) add(if (n("other") == 1) "used a tool" else "used ${n("other")} tools")
    }
    val s = parts.take(3).joinToString(", ") + if (parts.size > 3) ", and more" else ""
    return s.replaceFirstChar { it.uppercase() }
}

private fun icon(kind: String) = when (kind) {
    "shell" -> "›_"
    "edit" -> "✎"
    "read" -> "◫"
    "search" -> "⌕"
    "web" -> "◍"
    "agent" -> "◈"
    "plan" -> "☰"
    else -> "◆"
}

@Composable
private fun ActivityView(row: ActivityRow, live: Boolean, size: Float, itemTimes: Map<String, Long>) {
    var open by rememberSaveable(row.key) { mutableStateOf(false) }
    val running = live && row.running
    val current = row.tools.lastOrNull { it.state == ToolState.RUNNING }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Palette.Activity,
        border = BorderStroke(1.dp, Palette.Line),
        modifier = Modifier.fillMaxWidth().animateContentSize(),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (running) {
                    CircularProgressIndicator(strokeWidth = 2.dp, color = Palette.Blue, modifier = Modifier.size(14.dp))
                } else {
                    Text(if (row.failed > 0) "!" else "✓", color = if (row.failed > 0) Palette.OrangeInk else Palette.Green, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(
                        summary(row) + if (row.failed > 0) " · ${row.failed} failed" else "",
                        color = Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    val sub = (if (running) current?.title else row.tools.lastOrNull()?.title)
                    if (sub != null) {
                        Text(
                            sub, color = Palette.Muted, fontSize = 12.5.sp, fontFamily = Fonts.Mono,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(if (open) "▾" else "▸", color = Palette.Muted, fontSize = 13.sp)
            }
            if (!open) itemTimes[row.items.first().key]?.let { at ->
                Box(Modifier.padding(start = 36.dp, end = 12.dp, bottom = 8.dp)) { ChatTimestamp(at) }
            }
            if (open) {
                Column(
                    Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    row.items.forEach { it2 ->
                        when (it2) {
                            is ToolItem -> ToolView(it2, size, live = live)
                            is ThinkItem -> Box(Modifier.padding(horizontal = 6.dp)) { ThinkView(it2, size) }
                            else -> {}
                        }
                        ChatTimestamp(itemTimes[it2.key])
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolView(t: ToolItem, size: Float, live: Boolean) {
    var open by rememberSaveable(t.key) { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (open) Palette.Card else Color.Transparent)
            .animateContentSize(),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(icon(t.kind), color = Palette.Muted, fontSize = 12.sp, fontFamily = Fonts.Mono, modifier = Modifier.width(22.dp))
            Text(
                t.title, color = Palette.Ink, fontSize = 13.sp, fontFamily = Fonts.Mono,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            when (t.state) {
                ToolState.RUNNING -> if (live) CircularProgressIndicator(strokeWidth = 1.5.dp, color = Palette.Blue, modifier = Modifier.size(12.dp))
                ToolState.ERROR -> Text("failed", color = Palette.OrangeInk, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                ToolState.OK -> {}
            }
        }
        if (open) {
            Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                t.path?.let { MentionedFiles(listOf(it)) }
                t.diff?.let { DiffCard(it, size) }
                t.patch?.let { CodeBlock(it, "diff", size) }
                t.input?.takeIf { it.isNotBlank() }?.let { Mono("Input", it, size) }
                t.out?.takeIf { it.isNotBlank() }?.let { Mono(if (t.state == ToolState.ERROR) "Error" else "Output", it, size) }
                if (t.out == null && t.state != ToolState.RUNNING) Text("No output", color = Palette.Muted, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun Mono(label: String, text: String, size: Float) {
    val clipboard = LocalClipboardManager.current
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label.uppercase(), color = Palette.Muted, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp)
            Spacer(Modifier.weight(1f))
            Text(
                "Copy", color = Palette.Blue, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { clipboard.setText(AnnotatedString(text)) }.padding(horizontal = 6.dp, vertical = 3.dp),
            )
        }
        SelectionContainer {
            Text(
                text,
                fontFamily = Fonts.Mono, fontSize = (size * 0.8f).sp, lineHeight = (size * 0.8f * 1.45f).sp,
                color = Palette.Ink, softWrap = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Palette.Code, RoundedCornerShape(8.dp))
                    .horizontalScroll(rememberScrollState())
                    .padding(10.dp),
            )
        }
    }
}

/** An edit as removed and added lines, with the file name on top. Long edits fold. */
@Composable
fun DiffCard(d: DiffData, size: Float) {
    var all by remember { mutableStateOf(false) }
    val old = if (d.old.isEmpty()) emptyList() else d.old.lines()
    val new = if (d.new.isEmpty()) emptyList() else d.new.lines()
    val lines = old.map { '-' to it } + new.map { '+' to it }
    val shown = if (all) lines else lines.take(40)
    Surface(shape = RoundedCornerShape(10.dp), color = Palette.Code, border = BorderStroke(1.dp, Palette.Line)) {
        Column {
            Row(Modifier.fillMaxWidth().background(Palette.CodeHead).padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(d.path?.substringAfterLast('/') ?: "edit", color = Palette.Ink, fontSize = 12.5.sp, fontFamily = Fonts.Mono, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (old.isNotEmpty()) Text("−${old.size} ", color = Palette.DiffDelInk, fontSize = 12.sp, fontFamily = Fonts.Mono)
                Text("+${new.size}", color = Palette.DiffAddInk, fontSize = 12.sp, fontFamily = Fonts.Mono)
            }
            Column(Modifier.horizontalScroll(rememberScrollState())) {
                shown.forEach { (sign, l) ->
                    Text(
                        "$sign $l",
                        fontFamily = Fonts.Mono, fontSize = (size * 0.8f).sp, lineHeight = (size * 0.8f * 1.4f).sp,
                        color = if (sign == '+') Palette.DiffAddInk else Palette.DiffDelInk, softWrap = false,
                        modifier = Modifier.background(if (sign == '+') Palette.DiffAdd else Palette.DiffDel).padding(horizontal = 10.dp, vertical = 1.dp).widthIn(min = 320.dp),
                    )
                }
            }
            if (lines.size > 40) {
                Text(
                    if (all) "Show less" else "Show all ${lines.size} lines",
                    color = Palette.Blue, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.fillMaxWidth().clickable { all = !all }.padding(10.dp),
                )
            }
        }
    }
}

// ---- Working ---------------------------------------------------------------------------------

@Composable
private fun WorkingLine(label: String, agentName: String) {
    var since by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        since = System.currentTimeMillis()
        while (true) { now = System.currentTimeMillis(); delay(1000) }
    }
    val pulse = rememberInfiniteTransition(label = "pulse")
    val a by pulse.animateFloat(0.3f, 1f, infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse), label = "a")
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).alpha(a).background(Palette.Blue, CircleShape))
        Text(
            "  ${label.ifBlank { "$agentName is working" }} · ${seconds(now - since)}",
            color = Palette.Muted, fontSize = 13.5.sp, modifier = Modifier.weight(1f),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

// The separate red Stop chip (2.2.11) is gone at the user's request: stopping now lives only in the
// composer, where the square shows while working with a blank draft and the blue Send menu offers
// Stop while working with a draft (Composer.kt). Both invoke the same guarded onStop.

/** The plain text of a whole conversation, for "Copy all". */
fun conversationText(items: List<Item>): String = items.joinToString("\n\n") { i ->
    when (i) {
        is UserItem -> "You: " + i.text
        is TextItem -> i.text
        else -> "[" + Transcript.plain(i).lines().first() + "]"
    }
}
