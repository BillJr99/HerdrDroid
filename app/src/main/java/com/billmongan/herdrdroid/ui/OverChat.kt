package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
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
 * just as it was tapped.
 */
@Composable
internal fun OverChat(notice: String?, onDismiss: () -> Unit, notes: List<String> = emptyList()) {
    // 2.3.0: that something went through needs no tap: such a notice has no button and goes by itself.
    val went = notice?.takeIf(::wentThrough)
    if (notice == null && notes.isEmpty()) return
    Box(Modifier.zIndex(1f).layout { content, limits ->
        val it = content.measure(limits.copy(minHeight = 0))
        layout(it.width, 0) { it.place(0, 0) }
    }) {
        Column(Modifier.fillMaxWidth().testTag("over-chat")) {
            if (went == null) notice?.let { ErrorBanner(it, onAction = onDismiss) }
            (listOfNotNull(went) + notes).forEach { QuietNote(it) }
        }
    }
}

/**
 * 2.3.24: a note that went through, drawn as one quiet line with no button, because it goes away by itself. The chat
 * ([OverChat]) and a server screen ([ServerBanners]) share it, so both show the same words the same way.
 */
@Composable
internal fun QuietNote(text: String) {
    Text(text, color = Palette.Muted, fontSize = 12.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().background(Palette.Ground).padding(horizontal = 16.dp, vertical = 2.dp).polite())
}

/**
 * 2.3.24: a note that only says a command was sent, is running or finished well. The three exact shapes the app writes:
 * "Command sent to <agent>. Check the chat for the result.", "Running in Command tab <tab>." and "<agent> ran the
 * command" with a "." or ": <said>" after it. A question or an error that quotes those words is not one.
 */
internal fun isRunNote(text: String): Boolean {
    if (text.startsWith("Delivered to ") && " (pane " in text && text.endsWith(").") && '\n' !in text) return true
    if (text.startsWith("Command sent to ") && text.endsWith(". Check the chat for the result.") &&
        text.length > "Command sent to . Check the chat for the result.".length
    ) return true
    if (text.startsWith("Running in Command tab ")) {
        val tab = text.removePrefix("Running in Command tab ")
        if (tab.length > 1 && tab.endsWith(".") && tab.indexOf('.') == tab.length - 1) return true
    }
    val at = text.indexOf(" ran the command")
    if (at <= 0) return false
    val agent = text.substring(0, at)
    if (agent.any { it in ".!?,;:\n" }) return false
    val rest = text.substring(at + " ran the command".length)
    return rest == "." || rest.startsWith(": ")
}

/** "Sent 1 to Claude: Yes", "Answered.", a run note: nothing about it is left to be read or done. */
internal fun wentThrough(notice: String): Boolean =
    isRunNote(notice) ||
        ((notice.startsWith("Sent ") || notice == "Answered." || notice.startsWith("Answered: ")) &&
            ", but " !in notice && "; check" !in notice)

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
