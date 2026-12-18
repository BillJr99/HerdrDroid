package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AnswerPhase
import com.billmongan.herdrdroid.HeldCard
import kotlinx.coroutines.delay

/** How long the reason an answer was dropped stays once it has been on screen. */
private const val DROPPED_NOTE_MS = 15_000L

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
            LaunchedEffect(a) { delay(DROPPED_NOTE_MS); held.cancel(a) }
            Text(a.note.orEmpty(), color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("held-answer-note"))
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
