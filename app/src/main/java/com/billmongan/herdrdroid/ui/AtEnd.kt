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
    val shown = if (field.text == text) field else TextFieldValue(text, TextRange(text.length))
    return shown to { next -> field = next; if (next.text != text) set(next.text) }
}
