package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.ANSWER_MARKED
import com.billmongan.herdrdroid.AnswerPhase
import com.billmongan.herdrdroid.HeldAnswer
import com.billmongan.herdrdroid.HeldCard
import com.billmongan.herdrdroid.withChange
import kotlinx.coroutines.flow.first

/** 2.3.4: a note about a changed question is new on its card: once laid out it scrolls into view, whatever else the card has. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.comesIntoView(): Modifier {
    val place = LocalCardPlace.current
    val asks = remember { BringIntoViewRequester() }
    LaunchedEffect(asks) {
        withFrameNanos { }
        // Nothing moves under a finger.
        snapshotFlow { place?.pressed == true }.first { !it }
        asks.bringIntoView()
    }
    return bringIntoViewRequester(asks)
}

/**
 * 2.2.20: under a card's options, so they stay where they are: the answer that waits, with Cancel, or why one was
 * dropped. The card's title says the rest.
 */
@Composable
internal fun HeldAnswerLine(held: HeldCard) {
    val a = held.answer
    when (a.phase) {
        AnswerPhase.SENDING -> Unit
        AnswerPhase.HELD -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Your answer: ${a.label}", color = Palette.Ink, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).testTag("held-answer"))
            TextButton(onClick = { held.cancel(a) }, modifier = Modifier.testTag("held-answer-cancel")) { Text("Cancel") }
        }
        AnswerPhase.DROPPED -> {
            // It stays until it is read: he may have been with another agent when it was dropped.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val confirm = held.again?.takeIf { a.note == ANSWER_MARKED }
                val line = Modifier.weight(1f).then(if (a.note == ANSWER_MARKED || a.changed != null) Modifier.comesIntoView() else Modifier).testTag("held-answer-note")
                // Both taps start a new checked answer against the live card.
                Text(if (held.again != null && a.note != ANSWER_MARKED) "${a.note} Your answer: ${a.label}" else withChange(a.note.orEmpty(), a.changed), color = Palette.OrangeInk, fontSize = 13.sp, modifier = if (confirm == null) line else line.clickable(onClick = confirm))
                held.again?.let { again -> TextButton(onClick = again, modifier = Modifier.testTag("held-answer-again")) { Text("Send again") } }
                TextButton(onClick = { held.cancel(a) }) { Text("OK") }
            }
            if (a.note != ANSWER_MARKED) ReportButton(a.note, known = true)
        }
    }
}

/** The same with no card on screen, in the look of a queued message's row. */
@Composable
internal fun HeldAnswerRow(held: HeldCard) {
    Column(Modifier.fillMaxWidth().background(Palette.BlueSoft, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 6.dp)) {
        held.title?.let { Text(it, color = Palette.Blue, fontSize = 12.sp) }
        HeldAnswerLine(held)
    }
}

/**
 * The agent lists' mark for an answer that waits or was not sent, over the agent's tile or dot. It takes no room there,
 * so nothing moves when it comes or goes. 2.2.32: while the agent is still [asking], an answer that didn't go is a
 * question to answer, in the question card's own colour (its yellow, [Palette.Orange]); red is for one with no question left on the screen.
 */
@Composable
internal fun BoxScope.HeldAnswerMark(answer: HeldAnswer?, paneId: String, asking: Boolean, size: Dp = 15.dp, at: Alignment = Alignment.Center) {
    val (ink, dropped, says) = when (answer?.phase) {
        AnswerPhase.HELD -> Triple(Palette.Blue, false, "Answer waiting")
        AnswerPhase.DROPPED -> Triple(if (asking) Palette.Orange else Palette.Red, true, if (answer.mayHaveGone) "Answer may have been sent" else "Answer not sent")
        else -> return
    }
    Canvas(Modifier.align(at).requiredSize(size).testTag("held-mark-$paneId").semantics { contentDescription = says }) {
        drawCircle(ink)
        val dot = this.size.minDimension
        if (dropped && asking) {
            val pen = androidx.compose.ui.graphics.drawscope.Stroke(dot * 0.12f)
            drawArc(Palette.Card, 180f, 270f, false, Offset(dot * 0.34f, dot * 0.2f), androidx.compose.ui.geometry.Size(dot * 0.32f, dot * 0.32f), style = pen)
            drawLine(Palette.Card, Offset(dot / 2, dot * 0.5f), Offset(dot / 2, dot * 0.62f), dot * 0.12f)
            drawCircle(Palette.Card, dot * 0.08f, Offset(dot / 2, dot * 0.77f))
        } else if (dropped) {
            drawLine(Palette.Card, Offset(dot / 2, dot * 0.22f), Offset(dot / 2, dot * 0.55f), dot * 0.14f)
            drawCircle(Palette.Card, dot * 0.08f, Offset(dot / 2, dot * 0.74f))
        } else for (x in 1..3) drawCircle(Palette.Card, dot * 0.08f, Offset(dot * x / 4, dot / 2))
    }
}
