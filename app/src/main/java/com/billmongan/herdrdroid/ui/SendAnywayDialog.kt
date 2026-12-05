package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.billmongan.herdrdroid.herdr.SendAnyway

/**
 * 2.2.15: the one dialog a held action ends in (see herdr/RefusalPolicy.kt): what the app saw, then Send
 * anyway (the action without the check that held it), Show terminal, or Cancel. Every tap ends in sent,
 * queued with a visible status, or this choice; never a dead button.
 */
@Composable
internal fun SendAnywayPrompt() {
    val ask = SendAnyway.ask ?: return
    // A choice for another server, or while locked, is never shown (and never acts: see SendAnyway.confirm).
    if (!ask.valid()) return
    AlertDialog(
        onDismissRequest = { SendAnyway.dismiss() },
        modifier = Modifier.semantics { contentDescription = "Send anyway" },
        title = { Text(ask.title) },
        text = {
            Column {
                Text("What the app saw:", color = Palette.Ink)
                ask.readings.forEach { Text("• $it", color = Palette.Ink) }
            }
        },
        confirmButton = {
            Row {
                if (ask.paneId != null) TextButton(onClick = { SendAnyway.showTerminal() }) { Text("Show terminal") }
                ask.onConfirm?.let { TextButton(onClick = { SendAnyway.confirm() }) { Text(ask.confirmLabel) } }
            }
        },
        dismissButton = { TextButton(onClick = { SendAnyway.dismiss() }) { Text("Cancel") } },
    )
}
