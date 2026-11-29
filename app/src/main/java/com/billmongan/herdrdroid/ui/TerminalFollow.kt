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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.sha256Hex
import com.billmongan.herdrdroid.herdr.stripAnsi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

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
    var epoch by mutableIntStateOf(0)
        private set

    /** The view opens, a dialog appears or the user answers: show the live bottom again. */
    fun reopen() { epoch++; following = true }

    /** A finger went down on the view: stop following at once so new output cannot pull it mid-drag. */
    fun onDragStart() { epoch++; following = false }

    /** The finger lifted and the fling settled: follow again only when left at the bottom. [since] is the epoch when the drag ended. */
    fun onSettled(atBottom: Boolean, since: Int = epoch) { if (since == epoch) following = atBottom }
}

private fun promptDialogDigest(prompt: Prompt): String {
    val card = prompt.copy(selected = null).forCard()
    val summary = buildString {
        append(card.question).append('\u0000')
        append(card.approvalIdentity.orEmpty()).append('\u0000')
        append(card.openCodeQuestionFrame.orEmpty()).append('\u0000')
        card.parts?.tabs?.forEach { t ->
            append(t.title).append('|').append(t.done).append('|').append(t.current).append('|').append(t.submit).append('\n')
        }
        card.parts?.blocks?.forEach { b ->
            append(b.kind.name).append('|').append(b.text).append('\n')
        }
        card.choices.forEach { c ->
            append(c.keys).append('|').append(c.label).append('\n')
        }
        card.region?.forEach { r -> append(r).append('\n') }
    }
    return sha256Hex(summary.toByteArray(Charsets.UTF_8))
}

internal fun terminalDialogIdentity(
    frameText: String?,
    agent: String?,
    version: String?,
    cardPrompt: Prompt?,
    status: Status,
): String? {
    val verifiedFrame = frameText?.let { detectPrompt(it, blocked = false, agent = agent, version = version) }
        ?.takeUnless { it.unreadQuestion || it.readingQuestion }
    val verifiedCard = if (frameText == null) {
        cardPrompt?.takeUnless { it.unreadQuestion || it.readingQuestion }
    } else null
    val active = verifiedFrame ?: verifiedCard
    return if (active != null) "dialog:" + promptDialogDigest(active)
    else if (status == Status.NEEDS_YOU) "needs-you"
    else null
}

internal fun shouldReopenForDialog(previous: String?, current: String?): Boolean {
    if (current == null || current == previous) return false
    if (current.startsWith("dialog:")) return true
    // Stale "needs-you" after a verified dialog vanished must not pull a scrolled-up user back.
    return previous == null
}

private val FOCUSED_OPTION_LINE = Regex("""^\s*(?:[❯›]\s*(?:\d{1,2}\.\s+\S|(?:Next|Submit|Chat about this)\s*$)|>\s+\S)""")
private val DIALOG_FOOTER_HINT = Regex("""(?i)(?:enter to (?:select|submit|confirm)|esc to (?:cancel|interrupt|close)|(?:↑/↓|arrow keys|tab)[^\n]{0,40}to (?:navigate|select|submit|amend))""")

internal fun terminalFocusedLineIndex(text: String): Int? {
    val lines = stripAnsi(text).lines()
    val lastNonBlank = lines.indexOfLast { it.isNotBlank() }
    if (lastNonBlank < 0) return null
    val tail = lines.subList(0, lastNonBlank + 1).filter { it.isNotBlank() }.takeLast(8)
    val hasDialogFooter = tail.any { DIALOG_FOOTER_HINT.containsMatchIn(it) }
    val searchStart = (lastNonBlank - 60).coerceAtLeast(0)
    val idx = (lastNonBlank downTo searchStart).firstOrNull { FOCUSED_OPTION_LINE.containsMatchIn(lines[it]) }
        ?: return null
    return idx.takeIf { hasDialogFooter || lastNonBlank - idx <= 6 }
}

internal fun terminalFollowTarget(scroll: ScrollState, text: String): Int {
    if (scroll.maxValue <= 0 || scroll.viewportSize <= 0) return scroll.maxValue
    val focusedLine = terminalFocusedLineIndex(text) ?: return scroll.maxValue
    val totalLines = text.lines().size.coerceAtLeast(1)
    val contentHeight = (scroll.maxValue + scroll.viewportSize).toFloat()
    val lineHeightPx = contentHeight / totalLines.toFloat()
    val focusTopPx = focusedLine * lineHeightPx
    if (focusTopPx >= scroll.maxValue) return scroll.maxValue
    return (focusTopPx - scroll.viewportSize / 4f).toInt().coerceIn(0, scroll.maxValue)
}

/**
 * Keeps [scroll] on the live bottom (or the focused row of a tall dialog) while [follow] says so:
 * when the screen text changes, when the content grows, when a fling ends after
 * [TerminalFollow.reopen], and when the view opens. Dragging stops it; letting go near the target resumes it.
 */
@Composable
internal fun TerminalFollowEffects(scroll: ScrollState, follow: TerminalFollow, text: String, enabled: Boolean = true) {
    val latestText by rememberUpdatedState(text)
    LaunchedEffect(scroll, follow) {
        // collectLatest: a new drag cancels a pending settle check at once.
        scroll.interactionSource.interactions.collectLatest {
            when (it) {
                is DragInteraction.Start -> follow.onDragStart()
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    val since = follow.epoch
                    delay(400) // let a fling settle
                    if (scroll.isScrollInProgress) {
                        snapshotFlow { scroll.isScrollInProgress }.first { !it }
                    }
                    val target = terminalFollowTarget(scroll, latestText)
                    // A reopen (a key, the Latest chip, a dialog) since then wins over this stale check.
                    follow.onSettled(abs(scroll.value - target) <= TERMINAL_BOTTOM_SLOP, since)
                }
            }
        }
    }
    // maxValue, viewportSize, and isScrollInProgress are keys: relayout or post-fling idle must reach target.
    LaunchedEffect(text, enabled, follow.following, follow.epoch, scroll.maxValue, scroll.viewportSize, scroll.isScrollInProgress) {
        if (enabled && follow.following && !scroll.isScrollInProgress) {
            val target = terminalFollowTarget(scroll, text)
            if (scroll.value != target) scroll.scrollTo(target)
        }
    }
}

@Composable
internal fun TerminalDialogFollowEffect(fullTerminal: Boolean, dialogIdentity: String?, follow: TerminalFollow) {
    var lastIdentity by remember(follow) { mutableStateOf<String?>(null) }
    LaunchedEffect(fullTerminal, follow) {
        if (fullTerminal) {
            follow.reopen()
            lastIdentity = dialogIdentity
        } else {
            lastIdentity = null
        }
    }
    LaunchedEffect(dialogIdentity, follow) {
        if (fullTerminal && shouldReopenForDialog(lastIdentity, dialogIdentity)) {
            follow.reopen()
        }
        if (fullTerminal) lastIdentity = dialogIdentity
    }
}

/** The "Latest" control: shown when the view is scrolled away from the bottom; tapping it follows again. */
@Composable
internal fun TerminalJumpToBottom(
    scroll: ScrollState,
    follow: TerminalFollow,
    scope: CoroutineScope,
    modifier: Modifier = Modifier,
    target: Int = scroll.maxValue,
) {
    // [scope] belongs to the caller: this chip leaves the screen the moment following resumes, and a
    // scope tied to it would cancel the scroll it just started.
    Surface(
        shape = RoundedCornerShape(20.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line), shadowElevation = 4.dp,
        modifier = modifier.clickable { follow.reopen(); scope.launch { scroll.animateScrollTo(target) } },
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Jump to the latest", tint = Palette.Blue, modifier = Modifier.size(18.dp))
            Text("Latest", color = Palette.Blue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
