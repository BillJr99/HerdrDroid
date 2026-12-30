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
import com.billmongan.herdrdroid.herdr.GROK_PRIVACY_PROMPT
import com.billmongan.herdrdroid.herdr.GROK_ALWAYS_APPROVE
import com.billmongan.herdrdroid.herdr.GROK_UNNUMBERED_ALWAYS
import com.billmongan.herdrdroid.herdr.MENU_OPTION_ROW
import com.billmongan.herdrdroid.herdr.OmpAsk
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.cardRegionRow
import com.billmongan.herdrdroid.herdr.cardRows
import com.billmongan.herdrdroid.herdr.claudeAskFooterStart
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.isDialogFooterRow
import com.billmongan.herdrdroid.herdr.menuOptionKey
import com.billmongan.herdrdroid.herdr.menuOptionLabel
import com.billmongan.herdrdroid.herdr.sha256Hex
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.herdr.withoutClaudeChromeUnderDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

/** How close to the end still counts as "at the bottom", in pixels. */
internal const val TERMINAL_BOTTOM_SLOP = 24

/**
 * 2.2.12 (the user: a question dialog at the bottom of a pane could not be seen or answered in the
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

internal data class TerminalDialogState(
    val identity: String?,
    val focusedLine: Int?,
)

private val DIALOG_FOCUS_CURSOR = Regex("""^[\s│┃|]*([❯›>▶➤⟩→]|\[[ xX✓✔]\]|\d{1,2}\s+\([●◉]\))""")
private val DIALOG_BORDER_ONLY = Regex("""^[\s─━═│┃║┌┐└┘├┤┬┴┼╭╮╰╯]+$""")
private val DIALOG_SCROLL_HINT = Regex("""^(?:[↑↓↕](?:\s+\d+\s+more(?:\s+lines?)?)?|\(\d+/\d+\))$""")
private val HERMES_EMPTY_INPUT = Regex("""^(?:⚠\s*)?❯$""")
private val CODEX_UPDATE_FOOTER = Regex("""^Press enter to continue$""", RegexOption.IGNORE_CASE)

private fun activeDialogFooterStart(lines: List<String>, minIndex: Int, agent: String?): Int? {
    val lastNonBlank = lines.indexOfLast { it.isNotBlank() }
    if (lastNonBlank < minIndex) return null
    var effectiveBottom = lastNonBlank
    if (agent.equals("hermes", true) && HERMES_EMPTY_INPUT.matches(lines[effectiveBottom].trim())) {
        effectiveBottom = (effectiveBottom - 1 downTo 0).firstOrNull { lines[it].isNotBlank() } ?: return null
        if (effectiveBottom < minIndex) return null
    }
    fun footerStartAt(bottom: Int): Int? {
        if (isDialogFooterRow(lines[bottom], agent)) return bottom
        if (agent.equals("codex", true) && CODEX_UPDATE_FOOTER.matches(lines[bottom].trim())) return bottom
        val wrapped = claudeAskFooterStart(lines.take(bottom + 1))
        if (wrapped >= minIndex) return wrapped
        return null
    }
    footerStartAt(effectiveBottom)?.let { return it }
    if (DIALOG_BORDER_ONLY.matches(lines[effectiveBottom])) {
        var idx = effectiveBottom - 1
        while (idx >= minIndex && (lines[idx].isBlank() || DIALOG_BORDER_ONLY.matches(lines[idx]))) {
            idx--
        }
        if (idx >= minIndex) return footerStartAt(idx)
    }
    return null
}

private fun hasValidDialogTail(
    lines: List<String>,
    start: Int,
    end: Int,
    prompt: Prompt,
    agent: String?,
): Int? {
    if ((prompt.ompApproval || prompt.ompAsk != null || prompt.ompForm != null) &&
        isDialogFooterRow(lines[end], agent) &&
        OmpAsk.onlyStatusRows(lines.drop(end + 1))) {
        return end
    }
    val footerStart = activeDialogFooterStart(lines, start, agent) ?: return null
    if (footerStart > end) {
        val between = ((end + 1) until footerStart).filter { lines[it].isNotBlank() }
        if (between.size > 6) return null
        val lastDesc = prompt.choices.lastOrNull()?.description
        val actionLabel = prompt.claudeCheckboxAction?.label
        val grokAlwaysRow = if (agent.equals("grok", true) && prompt.choices.any { it.keys == GROK_ALWAYS_APPROVE }) end + 1 else -1
        val allValid = between.all { idx ->
            val line = lines[idx]
            DIALOG_BORDER_ONLY.matches(line) ||
                // 2.2.13: Grok 4.7's unnumbered always-approve row sits right under the numbered options, outside the
                // parsed span, in the box's own gutter. Only Grok's own parsed approval (its sentinel choice) may have it.
                (idx == grokAlwaysRow && GROK_UNNUMBERED_ALWAYS.matches(line) && line.trimStart().let { it.startsWith("┃") || it.startsWith("│") }) ||
                isDialogFooterRow(line, agent) ||
                DIALOG_SCROLL_HINT.matches(line.trim()) ||
                (actionLabel != null && actionLabel in line) ||
                (lastDesc != null &&
                    (line.startsWith("    ") || line.trimStart().startsWith("│    ") || line.trimStart().startsWith("┃    ")) &&
                    line.trim(' ', '│', '┃', '|').let { it.isNotEmpty() && it in lastDesc })
        }
        if (!allValid) return null
    }
    return footerStart
}

private fun isSelfFramedLivePrompt(p: Prompt): Boolean =
    p.ompAsk != null || p.ompForm != null || p.ompApproval || p.guardedShortcutApproval ||
        p.hermesClarify || p.openCodeQuestionFrame != null || p.openCodePermission ||
        p.openCodeForm || p.museQuota || p.claudeBackground || p == GROK_PRIVACY_PROMPT ||
        p.choices.map { it.keys } == listOf("y", "n")

private fun dialogCheckLines(frameText: String, agent: String?): List<String> {
    val rawLines = cardRows(stripAnsi(frameText))
    return if (agent.equals("claude", true)) {
        cardRows(withoutClaudeChromeUnderDialog(rawLines.joinToString("\n")))
    } else rawLines
}

private fun hasCurrentDialogEvidence(frameText: String, prompt: Prompt, agent: String?): Boolean {
    val plainLines = dialogCheckLines(frameText, agent)
    if (plainLines.isEmpty()) return false
    val trimmed = plainLines.map { cardRegionRow(it) }
    val dialog = prompt.dialogRows
    if (dialog != null && dialog.rows.isNotEmpty()) {
        if (dialog.rows.size > trimmed.size) return false
        val start = (trimmed.size - dialog.rows.size downTo 0).firstOrNull { offset ->
            trimmed.subList(offset, offset + dialog.rows.size) == dialog.rows
        } ?: return false
        return hasValidDialogTail(plainLines, start, start + dialog.rows.size - 1, prompt, agent) != null
    }
    val openCodeFrame = prompt.openCodeQuestionFrame
    if (openCodeFrame != null) {
        val frameRows = cardRows(stripAnsi(openCodeFrame)).map { cardRegionRow(it) }
        if (frameRows.isEmpty() || frameRows.size > trimmed.size) return false
        val start = (trimmed.size - frameRows.size downTo 0).firstOrNull { offset ->
            trimmed.subList(offset, offset + frameRows.size) == frameRows
        } ?: return false
        return hasValidDialogTail(plainLines, start, start + frameRows.size - 1, prompt, agent) != null
    }
    return activeDialogFooterStart(plainLines, 0, agent) != null || isSelfFramedLivePrompt(prompt)
}

internal fun verifiedDialogFocusedLineIndex(
    frameText: String,
    prompt: Prompt,
    agent: String? = null,
): Int? {
    val plainLines = dialogCheckLines(frameText, agent)
    if (plainLines.isEmpty()) return null
    val trimmed = plainLines.map { cardRegionRow(it) }

    val dialog = prompt.dialogRows
    if (dialog != null && dialog.rows.isNotEmpty() && dialog.rows.size <= trimmed.size) {
        val start = (trimmed.size - dialog.rows.size downTo 0).firstOrNull { offset ->
            trimmed.subList(offset, offset + dialog.rows.size) == dialog.rows
        } ?: return null
        val end = start + dialog.rows.size - 1
        val footerStart = hasValidDialogTail(plainLines, start, end, prompt, agent) ?: return null
        val answerChoices = prompt.choices.filter { ':' !in it.keys }
        if (prompt.selected != null) {
            val choiceIndex = answerChoices.indexOfFirst { it.keys == prompt.selected }
            if (choiceIndex in dialog.options.indices) {
                return (start + dialog.options[choiceIndex]).takeIf { it in start..end }
            }
            val action = prompt.claudeCheckboxAction
            if (action != null && prompt.selected == action.keys) {
                val searchEnd = maxOf(end, footerStart - 1).coerceAtMost(plainLines.lastIndex)
                return (start..searchEnd).firstOrNull { i ->
                    DIALOG_FOCUS_CURSOR.containsMatchIn(plainLines[i]) && action.label in plainLines[i]
                }
            }
            return null
        }
        return dialog.options
            .asSequence()
            .map { start + it }
            .firstOrNull { idx -> idx in start..end && DIALOG_FOCUS_CURSOR.containsMatchIn(plainLines[idx]) }
    }

    val openCodeFrame = prompt.openCodeQuestionFrame ?: return null
    val frameRows = cardRows(stripAnsi(openCodeFrame)).map { cardRegionRow(it) }
    if (frameRows.isEmpty() || frameRows.size > trimmed.size) return null
    val start = (trimmed.size - frameRows.size downTo 0).firstOrNull { offset ->
        trimmed.subList(offset, offset + frameRows.size) == frameRows
    } ?: return null
    val end = start + frameRows.size - 1
    if (hasValidDialogTail(plainLines, start, end, prompt, agent) == null) return null
    val selectedKey = prompt.selected ?: return null
    val selectedChoice = prompt.choices.firstOrNull { it.keys == selectedKey } ?: return null
    return (start..end).firstOrNull { idx ->
        val m = MENU_OPTION_ROW.find(trimmed[idx])
        m != null && menuOptionKey(m) == selectedKey && menuOptionLabel(m) == selectedChoice.label
    }
}

internal fun terminalDialogState(
    frameText: String?,
    agent: String?,
    version: String?,
    cardPrompt: Prompt?,
    status: Status,
): TerminalDialogState {
    val verifiedFrame = frameText?.let { text ->
        detectPrompt(text, blocked = false, agent = agent, version = version)
            ?.takeUnless { it.unreadQuestion || it.readingQuestion }
            ?.takeIf { hasCurrentDialogEvidence(text, it, agent) }
    }
    val verifiedCard = if (frameText == null) {
        cardPrompt?.takeUnless { it.unreadQuestion || it.readingQuestion }
    } else null
    val active = verifiedFrame ?: verifiedCard
    val identity = if (active != null) "dialog:" + promptDialogDigest(active)
    else if (status == Status.NEEDS_YOU) "needs-you"
    else null
    val focusedLine = if (frameText != null && verifiedFrame != null) {
        verifiedDialogFocusedLineIndex(frameText, verifiedFrame, agent)
    } else null
    return TerminalDialogState(identity = identity, focusedLine = focusedLine)
}

internal fun terminalDialogIdentity(
    frameText: String?,
    agent: String?,
    version: String?,
    cardPrompt: Prompt?,
    status: Status,
): String? = terminalDialogState(frameText, agent, version, cardPrompt, status).identity

internal fun shouldReopenForDialog(previous: String?, current: String?): Boolean {
    if (current == null || current == previous) return false
    if (current.startsWith("dialog:")) return true
    // Stale "needs-you" after a verified dialog vanished must not pull a scrolled-up user back.
    return previous == null
}

internal fun terminalFollowTarget(scroll: ScrollState, text: String, focusedLine: Int? = null): Int {
    if (focusedLine == null || scroll.maxValue <= 0 || scroll.viewportSize <= 0) return scroll.maxValue
    val totalLines = cardRows(stripAnsi(text)).size.coerceAtLeast(1)
    if (focusedLine !in 0 until totalLines) return scroll.maxValue
    val contentHeight = (scroll.maxValue + scroll.viewportSize).toFloat()
    val lineHeightPx = contentHeight / totalLines.toFloat()
    val focusTopPx = focusedLine * lineHeightPx
    if (focusTopPx >= scroll.maxValue) return scroll.maxValue
    return (focusTopPx - scroll.viewportSize / 4f).toInt().coerceIn(0, scroll.maxValue)
}

/**
 * Keeps [scroll] on the live bottom (or the verified focused row of a tall active dialog in full
 * Terminal view) while [follow] says so: when the screen text changes, when the content grows,
 * when a fling ends after [TerminalFollow.reopen], and when the view opens. Dragging stops it;
 * letting go near the target resumes it.
 */
@Composable
internal fun TerminalFollowEffects(
    scroll: ScrollState,
    follow: TerminalFollow,
    text: String,
    enabled: Boolean = true,
    focusedLine: Int? = null,
    /** 2.2.20: a question card stands in this view, so only the user scrolls it. */
    place: CardPlace? = null,
    readQuestionFirst: Boolean = false,
) {
    val stands = place?.stands == true
    val latestText by rememberUpdatedState(text)
    val latestFocusedLine by rememberUpdatedState(focusedLine)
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
                    val target = terminalFollowTarget(scroll, latestText, latestFocusedLine)
                    // A reopen (a key, the Latest chip, a dialog) since then wins over this stale check.
                    follow.onSettled(abs(scroll.value - target) <= TERMINAL_BOTTOM_SLOP, since)
                }
            }
        }
    }
    // Position a queued card once. Accessibility scrolling need not emit a drag.
    var positioned by remember(scroll, readQuestionFirst) { mutableStateOf(false) }
    // maxValue, viewportSize, focusedLine, and isScrollInProgress are keys: relayout or post-fling idle must reach target.
    LaunchedEffect(text, enabled, focusedLine, readQuestionFirst, follow.following, follow.epoch, scroll.maxValue, scroll.viewportSize, scroll.isScrollInProgress, stands) {
        if (enabled && !stands && follow.following && !scroll.isScrollInProgress) {
            val target = if (readQuestionFirst && place != null) {
                if (positioned || scroll.viewportSize <= 0 || place.tail <= 0) return@LaunchedEffect
                positioned = true
                // In screen chat the question and its answers share the last measured column.
                (scroll.maxValue - (place.tail - scroll.viewportSize).coerceAtLeast(0)).coerceAtLeast(0)
            } else terminalFollowTarget(scroll, text, focusedLine)
            if (scroll.value != target) scroll.scrollTo(target)
        }
    }
}

@Composable
internal fun TerminalDialogFollowEffect(fullTerminal: Boolean, dialogIdentity: String?, follow: TerminalFollow) {
    var lastIdentity by remember(follow) { mutableStateOf<String?>(null) }
    LaunchedEffect(fullTerminal, follow) {
        if (fullTerminal) {
            // 2.2.20: a terminal left scrolled up opens where it was left; a dialog still brings it down.
            if (follow.following || dialogIdentity != null) follow.reopen()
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
