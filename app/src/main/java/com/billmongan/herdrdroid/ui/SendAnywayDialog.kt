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
/** The connection, server or lock changed while the dialog was up. */
internal const val SEND_ANYWAY_STALE = "Not sent: the connection changed while this was shown. Tap the action again."

@Composable
internal fun SendAnywayPrompt() {
    val ask = SendAnyway.ask ?: return
    val context = androidx.compose.ui.platform.LocalContext.current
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
                // Never a dead button (review): a choice that went stale while shown says so.
                ask.onConfirm?.let { TextButton(onClick = {
                    if (!SendAnyway.confirm()) android.widget.Toast.makeText(context, SEND_ANYWAY_STALE, android.widget.Toast.LENGTH_LONG).show()
                }) { Text(ask.confirmLabel) } }
            }
        },
        dismissButton = { TextButton(onClick = { SendAnyway.dismiss() }) { Text("Cancel") } },
    )
}
