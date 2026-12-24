package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.asksPermission
import com.billmongan.herdrdroid.herdr.ApprovalScope
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.approvalScope
import kotlinx.coroutines.launch

/**
 * 2.2.8 (the user: "make sure all the question text is visible and well formatted especially code"):
 * the most a question's body takes of the window's height before it scrolls inside the card, so a
 * long question never pushes its answers off the screen and nothing of it is folded away.
 */
internal const val CARD_BODY_MAX_FRACTION = 0.6f

@Composable
private fun cardBodyMax(): androidx.compose.ui.unit.Dp {
    val window = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp
    return (window * CARD_BODY_MAX_FRACTION).coerceAtLeast(160.dp)
}

/** Whether the text is taller than its room; false too before it has been measured. */
private val ScrollState.scrolls get() = maxValue in 1 until Int.MAX_VALUE

/**
 * 2.2.33 (reported: "had a long question and the full text didn't render in the question card"; it was there, but
 * nothing said that it scrolls): under a text taller than its room, whether there is more, and a tap for the next part.
 * It stays at the end too, so that nothing below it moves.
 */
@Composable
private fun ScrollCue(scroll: ScrollState, onTap: () -> Unit) {
    if (!scroll.scrolls) return
    val scope = rememberCoroutineScope()
    val more = scroll.canScrollForward
    TextButton(onClick = { onTap(); scope.launch { if (more) scroll.animateScrollBy(scroll.viewportSize * 0.85f) else scroll.animateScrollTo(0) } },
        modifier = Modifier.fillMaxWidth().testTag("card-body-more")) {
        Text(if (more) "More of the question below ↓" else "End of the question. Back to its start ↑", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** What a card's body shows, and whether the user has scrolled it since that question came. */
private class Opened {
    var words = ""
        private set
    var byHand = false
    /** Another question starts afresh; more of the same one does not. */
    fun shows(now: String) {
        if (now !in words && words !in now) byHand = false
        words = now
    }
}

internal const val READ_FIRST = "Read from the start, then tap again."

/**
 * 2.3.0: whether the text of the card on the screen was seen from its first line to its last ([onceSeen]). A card opens at
 * its end, so the start of a long command may never have been on the screen: then the first tap that would allow it
 * sends nothing and shows that start, and the next one sends. A refusal, and any question that allows nothing, goes at once.
 */
internal class BodyRead(private val approval: Boolean) {
    /** What has to be seen: the text, and each script that scrolls in a box of its own. */
    var parts: Set<Any> = setOf(Unit)
    private val seen = HashSet<Any>()
    fun saw(part: Any) { seen += part }

    /** A tap found it unread: the card says what to do. */
    var asked by mutableStateOf(false)
        private set
    /** The card is on its way to its start. */
    var toStart by mutableStateOf(false)

    /** Whether the answer [c] goes now. */
    fun allows(c: Choice): Boolean {
        if (!approval || asked || seen.containsAll(parts) || c.approvalScope() == ApprovalScope.REFUSAL) return true
        asked = true
        toStart = true
        return false
    }
}

/** The [BodyRead] of [p] in the pane or list entry [place]; another question starts afresh. */
@Composable
internal fun rememberBodyRead(place: Any?, p: Prompt?): BodyRead {
    val identity = remember(p) { p?.let(::pressIdentity) }
    return remember(place, identity) { BodyRead(p != null && asksPermission(p)) }
}

/**
 * A question card's body (2.1.1): the question bold and first, paragraphs rewrapped, lists as
 * lists, and commands, paths and diffs in monospace blocks. "Show raw" puts back the parser's text
 * exactly as before, so nothing is hidden or reworded.
 */
@Composable
internal fun CardBody(parts: QuestionParts, screen: String?, read: BodyRead? = null, showTop: suspend () -> Unit = {}) {
    val blocks = remember(parts, screen) { CardFormat.format(parts, screen) }
    var raw by remember(parts) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // 2.2.8: the whole question, every line of it; a long one scrolls inside the card.
        // 2.3.0: it opens at its end, next to the answers, and stays there as more of it is read, until he scrolls.
        val scroll = rememberScrollState(Int.MAX_VALUE)
        val opened = remember { Opened() }
        opened.shows(parts.blocks.joinToString("\n") { it.text })
        LaunchedEffect(scroll) { scroll.interactionSource.interactions.collect { if (it is DragInteraction.Start) opened.byHand = true } }
        LaunchedEffect(opened.words, scroll.maxValue) { if (!opened.byHand && scroll.maxValue < Int.MAX_VALUE) scroll.scrollTo(scroll.maxValue) }
        if (read != null) {
            read.parts = buildSet { add(raw); if (!raw) addAll(blocks.filter { it.scrollsInside }) }
            LaunchedEffect(read, read.toStart) {
                if (!read.toStart) return@LaunchedEffect
                opened.byHand = true
                scroll.scrollTo(0)
                showTop()
                read.toStart = false
            }
        }
        SelectionContainer(Modifier.heightIn(max = cardBodyMax()).scrollMark(scroll).verticalScroll(scroll).testTag("card-body-scroll")) {
            // Another question in its place is laid out anew: one of the same size would not be told where it is.
            key(read) { Column(Modifier.fillMaxWidth().then(if (read == null) Modifier else Modifier.onceSeen(read to raw) { read.saw(raw) })
                .padding(end = if (scroll.scrolls) 8.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (raw) parts.blocks.forEach { b ->
                    Text(b.text, fontFamily = Fonts.Mono, fontSize = 13.sp, lineHeight = 18.sp, color = Palette.Ink,
                        modifier = Modifier.testTag("card-raw"))
                } else blocks.forEachIndexed { i, b -> CardBlockView(b, first = i == 0,
                    seen = if (read == null || !b.scrollsInside) Modifier else Modifier.onceSeen(read to b) { read.saw(b) }) }
            } }
        }
        ScrollCue(scroll) { opened.byHand = true }
        TextButton(onClick = { raw = !raw }, modifier = Modifier.testTag("card-raw-toggle")) {
            Text(if (raw) "Show formatted" else "Show raw", fontSize = 12.5.sp)
        }
    }
}

@Composable
internal fun CardBlockView(b: CardBlock, first: Boolean, seen: Modifier = Modifier) {
    when (b) {
        is CardBlock.Headline -> Text(withInlineCode(b.text), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, lineHeight = 24.sp,
            color = Palette.Ink, modifier = Modifier.testTag("card-headline"))
        is CardBlock.Caption -> Text(b.text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Palette.Muted,
            modifier = Modifier.padding(top = if (first) 0.dp else 2.dp))
        is CardBlock.Subhead -> Text(b.text, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, lineHeight = 21.sp, color = Palette.Ink)
        is CardBlock.Prose -> Text(withInlineCode(b.text), fontSize = 15.sp, lineHeight = 21.sp, color = Palette.Ink)
        is CardBlock.Labelled -> Text(buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = Palette.Muted)) { append(b.label + ": ") }
            append(withInlineCode(b.value))
        }, fontSize = 14.5.sp, lineHeight = 20.sp, color = Palette.Ink)
        is CardBlock.Items -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            b.items.forEach { item ->
                Row {
                    val ordered = item.mark.first().isDigit()
                    Text(if (ordered) item.mark else "•", fontSize = 15.sp, lineHeight = 21.sp, color = Palette.Muted,
                        modifier = Modifier.widthIn(min = if (ordered) 24.dp else 16.dp).padding(end = 4.dp))
                    Text(withInlineCode(item.text), fontSize = 15.sp, lineHeight = 21.sp, color = Palette.Ink)
                }
            }
        }
        is CardBlock.Code -> CardCode(b, seen)
    }
}

/** A script too long to stand whole in the card: its box has a scroll of its own. */
private val CardBlock.scrollsInside get() = this is CardBlock.Code && lines.size > 16

private enum class DiffKind { ADD, DEL, HUNK, NONE }

private fun diffKind(line: String): DiffKind {
    val t = line.trim().replaceFirst(Regex("""^\d+\s+"""), "")
    return when {
        t.startsWith("@@") -> DiffKind.HUNK
        t.startsWith("+") && !t.startsWith("+++") -> DiffKind.ADD
        t.startsWith("-") && !t.startsWith("---") -> DiffKind.DEL
        else -> DiffKind.NONE
    }
}

/**
 * A command, path or diff: monospace on the code background. 2.2.8 (the user: "make sure all the
 * question text is visible and well formatted especially code"): every line shows, none folded
 * away, and no line wraps: each keeps its indentation and the box scrolls sideways, a one-line
 * command or path as well as a script.
 */
@Composable
internal fun CardCode(b: CardBlock.Code, seen: Modifier = Modifier) {
    // 2.2.0: long-press the box to copy all of it, as it shows. 2.2.2: the lines are already clean
    // (BoxCopy.cleanBlock in CardFormat), so the copy is exactly what shows.
    val copy = rememberCopier()
    Surface(shape = RoundedCornerShape(10.dp), color = Palette.Code, border = BorderStroke(1.dp, Palette.Line),
        modifier = Modifier.fillMaxWidth().testTag(if (b.diff) "card-diff" else "card-code")
            .onLongPress("Copy this box") { copy(b.lines.joinToString("\n"), "Copied box") }) {
        DisableSelection {
            // One Text, so the script copies as a whole (long-press, 2.2.0); diff lines take their colours.
            val text = buildAnnotatedString {
                b.lines.forEachIndexed { i, line ->
                    if (i > 0) append('\n')
                    when (if (b.diff) diffKind(line) else DiffKind.NONE) {
                        DiffKind.ADD -> withStyle(SpanStyle(color = Palette.DiffAddInk, background = Palette.DiffAdd)) { append(line) }
                        DiffKind.DEL -> withStyle(SpanStyle(color = Palette.DiffDelInk, background = Palette.DiffDel)) { append(line) }
                        DiffKind.HUNK -> withStyle(SpanStyle(color = Palette.Blue)) { append(line) }
                        DiffKind.NONE -> append(line)
                    }
                }
            }
            val rows = rememberScrollState()
            val vScroll = if (b.scrollsInside) Modifier.heightIn(max = 320.dp).scrollMark(rows).verticalScroll(rows) else Modifier
            Text(text, fontFamily = Fonts.Mono, fontSize = 13.sp, lineHeight = 19.sp, color = Palette.Ink, softWrap = false,
                modifier = Modifier.fillMaxWidth().then(vScroll).horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 10.dp).then(seen))
        }
    }
}

/**
 * An option's label for its button: its words, a key hint or tail in [quiet]. 2.2.2: shown through
 * [QuestionText.label] (no focus marker, gutter, trailing hint or repeated number [keys]); the
 * choice's own label, which its answer checks, is unchanged.
 */
internal fun optionLabel(label: String, quiet: Color, keys: String? = null): AnnotatedString {
    val (rawMain, rawTail) = CardFormat.labelParts(label)
    val main = QuestionText.label(rawMain, keys)
    val tail = if (rawTail.isEmpty()) "" else " " + QuestionText.label(rawTail)
    return buildAnnotatedString {
        append(withInlineCode(main, quiet))
        if (tail.isNotEmpty()) withStyle(SpanStyle(fontWeight = FontWeight.Normal, color = quiet)) { append(tail) }
    }
}

/**
 * 2.2.2: prose with its inline code ("run `make test` first") in monospace on the code
 * background, without the backticks; text with no code is returned as it is.
 * 2.2.18 (the user: the Codex "Update now" command "renders as black on black"): on a button, pass its
 * [ink]; the code then sits on a light tint of that ink instead of the page's code background, so
 * it reads on the highlighted button in either theme.
 */
internal fun withInlineCode(text: String, ink: Color? = null): AnnotatedString {
    val spans = QuestionText.codeSpans(text)
    if (spans.none { it.second }) return AnnotatedString(text)
    val background = ink?.copy(alpha = 0.12f) ?: Palette.Code
    return buildAnnotatedString {
        spans.forEach { (t, code) ->
            if (code) withStyle(SpanStyle(fontFamily = Fonts.Mono, background = background)) { append(t) } else append(t)
        }
    }
}

/**
 * 2.2.2: an option's description under its label: smaller and quieter prose, with any command or
 * fenced block in it as its own monospace box (long-press copies exactly the code).
 */
@Composable
internal fun OptionNote(note: String, color: Color) {
    val blocks = remember(note) { CardFormat.noteBlocks(note) }
    Column(Modifier.padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        blocks.forEach { b ->
            if (b is CardBlock.Code) CardCode(b)
            else Text(withInlineCode(CardFormat.plain(b), color), fontSize = 13.sp, lineHeight = 18.sp, color = color,
                modifier = Modifier.testTag("choice-note"))
        }
    }
}
