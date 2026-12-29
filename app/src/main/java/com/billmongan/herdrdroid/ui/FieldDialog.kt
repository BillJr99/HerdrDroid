package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/** Below this height, such as over the keyboard of a phone on its side, a title and the buttons leave no room for a field. */
private val ROOM_FOR_A_TITLE = 260.dp

/** Says whether the window is too low for a title: by the room it gives, not by what is drawn, so it cannot go back and forth. */
internal fun Modifier.watchLow(tell: (Boolean) -> Unit): Modifier = layout { content, room ->
    tell(room.maxHeight < ROOM_FOR_A_TITLE.roundToPx())
    content.measure(room).let { layout(it.width, it.height) { it.place(0, 0) } }
}

/**
 * 2.2.20: a dialog to type in. What does not fit scrolls between the title and the buttons; in a low window the title
 * scrolls too, so the field keeps some room. [text] must not scroll by itself.
 */
@Composable
internal fun FieldDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    properties: DialogProperties = DialogProperties(),
) {
    var low by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        properties = properties,
        modifier = modifier.watchLow { low = it },
        title = title.takeUnless { low },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (low) CompositionLocalProvider(LocalContentColor provides AlertDialogDefaults.titleContentColor) {
                    ProvideTextStyle(MaterialTheme.typography.titleMedium, title)
                }
                text()
            }
        },
        confirmButton = confirmButton,
        dismissButton = dismissButton,
    )
}
