package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QuestionState

/** What Chat draws for the pane's question: its card and whether the fallback ([ChatRawAnswer]) is offered. */
internal data class QuestionView(val state: QuestionState, val prompt: Prompt?, val fallback: Boolean)

/**
 * 2.2.20: a good read that comes late replaces the fallback, but not while a finger is on it or an answer is half
 * typed in it: until then the view stays as it was.
 */
internal class FallbackInUse {
    var pressed by mutableStateOf(false)
    var typing by mutableStateOf(false)
    private var drawn: QuestionView? = null

    fun view(now: QuestionView): QuestionView {
        val keep = drawn?.takeIf { it.fallback && (pressed || typing && now.state != QuestionState.NONE) }
        return keep ?: now.also { drawn = it; if (!it.fallback) typing = false }
    }

    val watchFinger = Modifier.pointerInput(this) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            pressed = true
            try {
                // The end of the press reaches the fallback's own buttons before the view may change.
                do { val e = awaitPointerEvent(PointerEventPass.Final) } while (e.changes.any { it.pressed })
            } finally { pressed = false }
        }
    }
}

/** The space a question takes while it is read, which its card keeps: a shorter card then moves nothing. */
internal val QUESTION_PLACE = 240.dp

@Composable
internal fun QuestionPlace(reading: Boolean, content: @Composable () -> Unit) {
    var reserved by remember { mutableStateOf(reading) }
    if (reading) reserved = true
    Column(Modifier.fillMaxWidth().heightIn(min = if (reserved) QUESTION_PLACE else 0.dp).testTag("question-place")) { content() }
}
