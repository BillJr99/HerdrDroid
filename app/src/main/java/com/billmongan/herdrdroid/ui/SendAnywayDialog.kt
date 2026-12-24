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
/** Final review of 2.2.15 (codex finding 1): a newer request replaced the one this button was drawn for. */
internal const val SEND_ANYWAY_REPLACED = "Not sent: a newer request replaced this one. Check the dialog now shown."

/** The toast for a tap that did not act, or null when it did. */
internal fun sendAnywayTapNote(t: SendAnyway.Tap): String? = when (t) {
    SendAnyway.Tap.DONE -> null
    SendAnyway.Tap.STALE -> SEND_ANYWAY_STALE
    SendAnyway.Tap.REPLACED -> SEND_ANYWAY_REPLACED
}

@Composable
internal fun SendAnywayPrompt(openPaneId: String?, openServerId: String?) {
    val ask = SendAnyway.ask ?: return
    val context = androidx.compose.ui.platform.LocalContext.current
    // Two servers can have a pane with the same id, so the pane counts only on the server that the choice was first shown for.
    val server = androidx.compose.runtime.remember(ask) { openServerId.takeIf { ask.valid() } }
    val samePane = ask.paneId != null && ask.paneId == openPaneId && server != null && server == openServerId
    // A choice for another server, or while locked, is never shown (and never acts: see SendAnyway.confirm).
    // Item 7 (2.3.2): the pane still on screen stays, so a stale tap can say so on the dialog.
    if (!ask.valid() && !samePane) return
    // Each button is bound to the request it was drawn for (codex finding 1), never to whatever is live at the tap.
    // A tap that leaves the dialog up says so on the dialog; one that closes it toasts, as before.
    fun tap(t: SendAnyway.Tap) { if (SendAnyway.ask !== ask) sendAnywayTapNote(t)?.let { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show() } }
    AlertDialog(
        onDismissRequest = { SendAnyway.dismiss(ask) },
        modifier = Modifier.semantics { contentDescription = "Send anyway" },
        title = { Text(ask.title) },
        text = {
            Column {
                Text("What the app saw:", color = Palette.Ink)
                ask.readings.forEach { Text("• $it", color = Palette.Ink) }
                SendAnyway.staleNote?.let { Text(it, color = Palette.Ink) }
            }
        },
        confirmButton = {
            Row {
                if (ask.paneId != null) TextButton(onClick = { tap(SendAnyway.showTerminal(ask, samePane)) }) { Text("Show terminal") }
                // Never a dead button (review): a choice that went stale or was replaced while shown says so.
                // A stale tap on this pane disables Send anyway until a fresh check offers a new dialog.
                ask.onConfirm?.let { TextButton(onClick = { tap(SendAnyway.confirm(ask, samePane)) }, enabled = SendAnyway.staleNote == null) { Text(ask.confirmLabel) } }
            }
        },
        dismissButton = { TextButton(onClick = { SendAnyway.dismiss(ask) }) { Text(ask.dismissLabel) } },
    )
}
