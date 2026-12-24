package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/**
 * 2.3.2: a text field over [text] that is kept outside the composition. Where it comes back with words in it, after a
 * turn of the phone, the cursor is after them, not before. Returns the field's value and its onValueChange.
 */
@Composable
internal fun atEnd(text: String, set: (String) -> Unit): Pair<TextFieldValue, (TextFieldValue) -> Unit> {
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    if (field.text != text) field = TextFieldValue(text, TextRange(text.length))
    // Only a change of the words is reported, each once: the keyboard also reports moves of the cursor, and the sixth
    // digit of a code must not be sent a second time, to the next server.
    return field to { next -> val changed = next.text != field.text; field = next; if (changed) set(next.text) }
}
