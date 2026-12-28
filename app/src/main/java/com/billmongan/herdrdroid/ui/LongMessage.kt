package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import com.billmongan.herdrdroid.transcript.Row as ChatRow
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem

/*
 * 2.3.0: a long message in the chat shows only its first lines until it is expanded. Only the drawing is cut: Copy,
 * Share, Quote, Save, Read aloud, the export and what is kept on the phone have the whole text.
 */

/** The first lines of a long message ([text], cut as Markdown that is still whole) and how many [more] there are. */
internal data class LongMessage(val text: String, val more: Int)

/** About how many characters a phone shows in a row. It only has to tell a long message from a short one. */
private const val ROW = 44
private const val SHOWN_ROWS = 8
/** Cut only when that hides a good deal: a message of a screen or less is there as it is. */
private const val LONG_ROWS = 24

private fun rows(line: String): Int = (line.length + ROW - 1) / ROW

/** [text] as the chat shows it at first, or null when it is not long. */
internal fun longMessage(text: String): LongMessage? {
    val lines = text.trimEnd().lines()
    val all = lines.sumOf(::rows)
    if (all <= LONG_ROWS) return null
    val out = ArrayList<String>()
    var used = 0
    var fence: String? = null
    for (line in lines) {
        if (used >= SHOWN_ROWS) break
        val room = (SHOWN_ROWS - used) * ROW
        out += if (line.length <= room) line else line.take(room).let { s ->
            val cut = if (s.last().isHighSurrogate()) s.dropLast(1) else s
            (cut.substringBeforeLast(' ', "").ifBlank { cut }) + "…"
        }
        used += minOf(rows(line), SHOWN_ROWS - used)
        val mark = line.trimStart().takeWhile { it == '`' || it == '~' }.takeIf { it.length >= 3 }
        if (mark != null) fence = if (fence == null) mark else if (mark.startsWith(fence)) null else fence
    }
    fence?.let(out::add)
    return LongMessage(out.joinToString("\n").trimEnd(), maxOf(1, all - used))
}

/** The expander's look: the link color, semibold, like "Show all N lines". Read each time, so a theme or palette switch is followed. */
internal val MoreLinesStyle get() = TextStyle(color = Palette.Blue, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)

/** Under a cut message: how much more there is. A tap on it expands too. */
@Composable
internal fun MoreLines(more: Int, onExpand: () -> Unit) = Text(
    "About $more more ${if (more == 1) "line" else "lines"}", style = MoreLinesStyle,
    modifier = Modifier.clickable(role = Role.Button, onClickLabel = "Expand the message", onClick = onExpand)
        .heightIn(min = 40.dp).padding(vertical = 10.dp).testTag("message-more"),
)

internal const val EXPAND_MESSAGE = "Expand message"
internal const val COLLAPSE_MESSAGE = "Collapse message"

@Composable
internal fun ChatOptionItems(options: List<CustomAccessibilityAction>, onDismiss: () -> Unit) {
    options.forEach { option -> androidx.compose.runtime.key(option.label) {
        DropdownMenuItem(
            text = { Text(option.label) },
            onClick = { option.action(); onDismiss() },
            modifier = if (option.label == EXPAND_MESSAGE || option.label == COLLAPSE_MESSAGE)
                Modifier.testTag("message-expand") else Modifier,
        )
    } }
}

/** What "Find in chat" searches: the whole text of a message, however much of it is shown. */
internal fun ChatRow.findable(): String? = when (val it = (this as? OneRow)?.item) {
    is UserItem -> it.text
    is TextItem -> it.text
    else -> null
}

/** Goes to the message at [index], which Find shows whole, and in a tall one to about where [find] is in its [text]. */
internal suspend fun LazyListState.showMatch(index: Int, text: String, find: String) {
    animateScrollToItem(index)
    withFrameNanos { }
    val height = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.size ?: return
    val view = layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset
    val at = text.indexOf(find, ignoreCase = true)
    if (height <= view || at < 0) return
    val rowsBefore = text.take(at).lines().sumOf { maxOf(1, rows(it)) }
    val all = text.lines().sumOf { maxOf(1, rows(it)) }
    scrollToItem(index, (height.toLong() * rowsBefore / all - view / 3).coerceAtLeast(0).toInt())
}
