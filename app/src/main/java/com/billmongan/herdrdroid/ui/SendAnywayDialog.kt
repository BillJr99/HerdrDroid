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
/** hd232-place item 7: shown on the dialog when its own tap went stale, instead of a toast after it closed. */
internal const val SEND_ANYWAY_STALE_ON_DIALOG =
    "This choice went stale while it was open: the connection changed. Tap the action again."
/** The connection, server or lock changed while the dialog was up. */
internal const val SEND_ANYWAY_STALE = "Not sent: the connection changed while this was shown. Tap the action again."
/** Final review of 2.2.15 (codex finding 1): a newer request replaced the one this button was drawn for. */
internal const val SEND_ANYWAY_REPLACED = "Not sent: a newer request replaced this one. Check the dialog now shown."

/** The toast for a tap that did not act, or null when it did. */
internal fun sendAnywayTapNote(t: SendAnyway.Tap): String? = when (t) {
    SendAnyway.Tap.DONE -> null
    SendAnyway.Tap.STALE -> SEND_ANYWAY_STALE
    SendAnyway.Tap.REPLACED -> SEND_ANYWAY_REPLACED
}

@Composable
internal fun SendAnywayPrompt() {
    val ask = SendAnyway.ask ?: return
    val context = androidx.compose.ui.platform.LocalContext.current
    // A choice for another server, or while locked, is never shown (and never acts: see SendAnyway.confirm).
    if (!ask.valid()) return
    // Each button is bound to the request it was drawn for (codex finding 1), never to whatever is live at the tap.
    // hd232-place item 7: a stale tap leaves this dialog up and shows its note on it; only a replaced request
    // (a newer dialog has taken its place) still tells you in a toast.
    fun note(t: SendAnyway.Tap) {
        if (t == SendAnyway.Tap.REPLACED) {
            sendAnywayTapNote(t)?.let { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show() }
        }
    }
    AlertDialog(
        onDismissRequest = { SendAnyway.dismiss(ask) },
        modifier = Modifier.semantics { contentDescription = "Send anyway" },
        title = { Text(ask.title) },
        text = {
            Column {
                Text("What the app saw:", color = Palette.Ink)
                ask.readings.forEach { Text("• $it", color = Palette.Ink) }
                // hd232-place item 7: a tap that went stale leaves this dialog up and says so here.
                SendAnyway.staleNote?.let { Text(it, color = Palette.OrangeInk) }
            }
        },
        confirmButton = {
            Row {
                if (ask.paneId != null) TextButton(onClick = { note(SendAnyway.showTerminal(ask)) }) { Text("Show terminal") }
                // Never a dead button (review): a choice that went stale or was replaced while shown says so.
                ask.onConfirm?.let { TextButton(onClick = { note(SendAnyway.confirm(ask)) }) { Text(ask.confirmLabel) } }
            }
        },
        dismissButton = { TextButton(onClick = { SendAnyway.dismiss(ask) }) { Text(ask.dismissLabel) } },
    )
}
