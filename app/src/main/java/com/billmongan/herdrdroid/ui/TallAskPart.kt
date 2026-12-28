package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.OmpAsk
import com.billmongan.herdrdroid.herdr.Prompt

/**
 * 2.2.33: an Oh My Pi question of which the box shows only some rows, while the app reads the rest: those rows to read, with
 * no choice buttons, and a box for an answer in words.
 */
@Composable
internal fun TallAskPart(p: Prompt, reading: Boolean, sending: Boolean, onTyped: (Choice) -> Unit, onShowTerminal: (() -> Unit)?) {
    Text("Part of the question is not on screen.", color = Palette.Muted, fontSize = 12.5.sp)
    Text(if (reading) "Reading the other choices\u2026" else "You can type your own answer here.",
        color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.testTag("card-more-choices"))
    SelectionContainer {
        Text(p.region.orEmpty().joinToString("\n"), color = Palette.TerminalInk, fontFamily = Fonts.Mono, fontSize = 12.sp,
            modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState())
                .background(Palette.Terminal, RoundedCornerShape(10.dp)).padding(10.dp).testTag("card-review-visible-text"))
    }
    OutlinedButton(enabled = !sending && !reading, onClick = { onTyped(Choice("Other: type your own", OmpAsk.OTHER_UNREAD, false)) },
        shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("card-type-answer")) { Text("Type your own answer") }
    onShowTerminal?.let { show -> TextButton(onClick = show, modifier = Modifier.fillMaxWidth()) { Text("Show terminal") } }
}
