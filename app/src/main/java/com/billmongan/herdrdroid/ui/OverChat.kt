package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.billmongan.herdrdroid.herdr.Prompt

/** A screen reader says this text when it comes, once it is done with what it is saying. */
internal fun Modifier.polite(): Modifier = semantics { liveRegion = LiveRegionMode.Polite }

/**
 * 2.2.20: the notices that come and go by themselves, drawn over the top of the chat that follows in the column. They
 * take no height there, because a banner that left after five seconds moved a question card up by more than an option
 * just as it was tapped. When they go, their place takes no tap for [CARD_STILL_MS]: a finger on its way to
 * "Dismiss" must not press the option that comes into view.
 */
@Composable
internal fun OverChat(notice: String?, onDismiss: () -> Unit, notes: List<String> = emptyList()) {
    // 2.3.0: that something went through needs no tap: such a notice has no button and goes by itself.
    val went = notice?.takeIf(::wentThrough)
    val shown = notice != null || notes.isNotEmpty()
    var keep by remember { mutableStateOf(false) }
    val size = remember { IntArray(1) }
    LaunchedEffect(shown) {
        if (!shown && keep) {
            val from = withFrameMillis { it }
            while (withFrameMillis { it } - from < CARD_STILL_MS) Unit
        }
        keep = shown
    }
    if (!shown && !keep) return
    Box(Modifier.zIndex(1f).layout { content, limits ->
        val it = content.measure(limits.copy(minHeight = 0))
        size[0] = it.height
        layout(it.width, 0) { it.place(0, 0) }
    }) {
        if (shown) Column(Modifier.fillMaxWidth().testTag("over-chat")) {
            if (went == null) notice?.let { ErrorBanner(it, onAction = onDismiss) }
            (listOfNotNull(went) + notes).forEach {
                Text(it, color = Palette.Muted, fontSize = 12.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().background(Palette.Ground).padding(horizontal = 16.dp, vertical = 2.dp).polite())
            }
        } else Box(Modifier.fillMaxWidth().height(with(LocalDensity.current) { size[0].toDp() }).pointerInput(Unit) {
            awaitEachGesture { awaitPointerEvent().changes.forEach { it.consume() } }
        })
    }
}

/** "Sent 1 to Claude: Yes", "Answered.": nothing about it is left to be read or done. */
internal fun wentThrough(notice: String): Boolean =
    (notice.startsWith("Sent ") || notice == "Answered." || notice.startsWith("Answered: ")) && ", but " !in notice && "; check" !in notice

/**
 * 2.2.20: which key buttons a question card offers beside its options. Claude's edit approval reads Shift+Tab as "Yes,
 * and switch to accept edits", and the button sat right under "No". A key the dialog itself gives to an option has
 * that option's button, which asks first when it grants more; the terminal and the message box still have every key.
 */
internal object CardKeys {
    /** Only between the questions of a dialog with more than one step. */
    fun shiftTab(p: Prompt): Boolean = p.shownParts().tabs.isNotEmpty() && !named(p, "shift+tab")
    fun tab(p: Prompt): Boolean = !named(p, "tab")
    private fun named(p: Prompt, key: String) = p.choices.any { "($key)" in it.label.lowercase() }
}
