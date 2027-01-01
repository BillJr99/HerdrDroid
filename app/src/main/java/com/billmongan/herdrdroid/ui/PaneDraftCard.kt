package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.herdr.Pane
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.DRAFT_WAITS
import com.billmongan.herdrdroid.herdr.isPasteLabelOnly
import com.billmongan.herdrdroid.herdr.sameDraftText
import com.billmongan.herdrdroid.herdr.sameKeyOccupant
import com.billmongan.herdrdroid.herdr.sameShownDraft

/**
 * A draft typed in the pane's input box at the computer (2.1.0, the user: "show it in chat view and
 * give me the option to send or clear it there in the app"). Send draft presses Enter once; Clear
 * draft asks first, then presses only Backspace. Neither runs without a tap.
 *
 * [canAct] is false when the app can't see where the draft ends or who is in the pane: Clear draft is off. Both buttons
 * stay tappable in every other state (2.3.6, the user: "Pink draft in pane card disables send draft button"): a busy pane,
 * a status left stale by the server, an unread screen, a card or answer in flight, a link down, or a read that failed is
 * only a note on the card, since the tap takes the action at once and the app itself waits out what passes by itself.
 * Only a real question, approval, picker or code prompt on the screen holds the tap: then the card says so in one line
 * and goes after that is answered. [canClear] is false for agents whose input box the app hasn't checked for a safe
 * clear. [sendNote], when set, says why a tap would wait rather than type now.
 *
 * The confirmation holds the [draft] as it was when Clear draft was tapped, shows its text, and is
 * dismissed if the draft on screen changes meanwhile, so it never clears something else.
 *
 * 2.3.24 (the user: "add a button to the pink draft card to copy text in pane to clipboard"): Copy puts the exact
 * text the card shows on the phone's clipboard, keeps its line breaks, and never writes to the pane. It works
 * whatever state Send or Clear is in. [partial] says the box holds more rows than the screen shows, so the copy
 * notice says only the visible rows went. A paste label is not copied, because the agent keeps that text off the
 * screen; the note above already says the app can't show or copy it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> PaneDraftCard(
    agent: String,
    draft: T?,
    text: String?,
    canAct: Boolean,
    canClear: Boolean,
    busy: String?,
    sendNote: String?,
    onSend: (T) -> Unit,
    onClear: (T) -> Unit,
    onShowTerminal: () -> Unit,
    /** 2.2.32: ends a send or a clear that waits to be tried again. */
    onCancel: () -> Unit = {},
    holdNote: String? = null,
    blockedNote: String? = null,
    lastVerified: Boolean = false,
    literalLabel: Boolean = false,
    /** 2.3.0: an automatic message the app typed itself, still in the box after its first 20 seconds. */
    automaticNotice: Boolean = false,
    /** 2.3.24: the box holds more rows than the screen shows, so Copy can take only what is visible. */
    partial: Boolean = false,
    /** 2.3.6 A: the app is looking in the agent's log to see whether the draft went. */
    watching: String? = null,
    /** Whether two drafts are of the same pane, so an open Send question may send the newer one. */
    sameTarget: (T, T) -> Boolean = { a, b -> a == b },
) {
    var confirmClear by remember { mutableStateOf<Pair<T, String>?>(null) }
    var confirmSend by remember { mutableStateOf<Pair<T, String>?>(null) }
    val copy = rememberCopier()
    val labelOnly = isPasteLabelOnly(text)
    // 2.3.6: a verified draft is tappable in every state but one. A real question or approval on the screen holds the
    // tap ([heldOpen]: the card's own line, and nothing opens); every other note is a wait the tap takes at once, so the
    // app reads again and waits out what passes by itself.
    val heldOpen = blockedNote != null && lastVerified
    val canSend = draft != null && text != null && !heldOpen
    // Clear's own rule stays [canAct] (the box's end is known) and [canClear] (a checked clear key).
    val interact = canAct && canSend
    LaunchedEffect(draft, text, interact, canClear) {
        if (!interact || !canClear || confirmClear?.let { it.first != draft || it.second != text } == true)
            confirmClear = null
        // A redraw that only wraps the same words again keeps the question open.
        if (!canSend || confirmSend?.let {
                !sameConfirmed(it.second, text.orEmpty()) || draft == null || !sameTarget(it.first, draft)
            } == true)
            confirmSend = null
    }
    Surface(
        shape = RoundedCornerShape(14.dp), color = Palette.DraftPinkSoft, border = BorderStroke(1.dp, Palette.DraftPink),
        modifier = Modifier.fillMaxWidth().testTag("pane-draft-card"),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Draft in the pane", color = Palette.DraftPinkInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(
                when {
                    text == null -> "There may be unsent text in $agent's input box at the computer."
                    // 2.3.0: the app typed this itself; it is on its way, not something the user wrote.
                    automaticNotice -> "${com.billmongan.herdrdroid.herdr.AUTOMATIC_NOTICE_STILL}. It was typed in $agent's input box at the computer and hasn't been sent. " +
                        "Messages from the app wait until it is sent or cleared."
                    lastVerified -> "Last verified draft. The open question covers the input box."
                    else -> "Unsent text in the input box. This is typed in $agent's input box at the computer and hasn't been sent. " +
                        "Messages from the app wait until it is sent or cleared."
                },
                color = Palette.Muted, fontSize = 12.5.sp,
            )
            if (labelOnly) Text(
                if (literalLabel) "These words were typed as plain text. They are not a real paste, so nothing pasted is behind them. " +
                    (if (canClear) "Clear draft removes them. " else "") + "Messages from the app wait until it is sent or cleared."
                else "$agent shows only a label for pasted content, so the app can't show or copy what is in it. " +
                    "The label below is not the message. Messages from the app wait until it is sent or cleared.",
                color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.testTag("pane-draft-note"),
            )
            if (holdNote != null) Text(holdNote, color = Palette.Muted, fontSize = 12.5.sp)
            if (text != null) {
                Surface(shape = RoundedCornerShape(8.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line)) {
                    SelectionContainer {
                        Text(
                            text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = Palette.Ink,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState())
                                .padding(10.dp).testTag("pane-draft-text"),
                        )
                    }
                }
            }
            // 2.3.6: the note says why a tap would wait, never why the button is grey. Only [heldOpen] (a real question,
            // approval, picker or code prompt on the screen) holds the buttons; every other note sits beside them.
            blockedNote?.let {
                Text(it, color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.testTag("pane-draft-blocked-note"))
            } ?: run {
                sendNote?.let { Text(it, color = Palette.Muted, fontSize = 12.5.sp) }
                if (draft == null || text == null) Text("Waiting for a verified view of the draft.", color = Palette.Muted, fontSize = 12.5.sp)
                if ((!canClear || !canAct) && canSend)
                    Text("Clear draft is off for this draft. Clear it at the computer.", color = Palette.Muted, fontSize = 12.5.sp)
            }
            // The buttons belong to a draft; the watch's own line stands alone when the box has emptied.
            // 2.3.24: Copy joins Send and Clear, and the row wraps so all three fit a narrow pane or a large font.
            if (draft != null && text != null) FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = { if (canSend && draft != null && text != null) confirmSend = draft to text },
                    enabled = canSend, modifier = Modifier.testTag("pane-draft-send")) {
                    Text(if (busy == "send") "Sending…" else "Send draft")
                }
                OutlinedButton(onClick = { if (interact && canClear && draft != null && text != null) confirmClear = draft to text },
                    enabled = interact && canClear, modifier = Modifier.testTag("pane-draft-clear")) {
                    Text(if (busy == "clear") "Clearing…" else "Clear draft")
                }
                // 2.3.24: the text the card shows, on the phone's clipboard, with nothing written to the pane. A label
                // the agent drew is not copied: it keeps the pasted text off the screen. Words typed as that label are
                // copied, since they are really on the screen.
                if (!labelOnly || literalLabel) OutlinedButton(
                    onClick = { text?.let { copy(it, if (partial) "Copied the visible rows" else "Copied") } },
                    modifier = Modifier.testTag("pane-draft-copy").semantics { contentDescription = "Copy draft" },
                ) { Text("Copy") }
            }
            // 2.3.6 A: the log's verdict on the send that just went, as one plain row with no toast.
            watching?.let {
                Text(it, color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.testTag("pane-draft-watching"))
            }
            if (busy == DRAFT_WAITS) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Waiting for the pane. It goes by itself.", color = Palette.Muted, fontSize = 12.5.sp)
                TextButton(onClick = onCancel, modifier = Modifier.testTag("pane-draft-cancel")) { Text("Cancel") }
            }
            TextButton(onClick = onShowTerminal, modifier = Modifier.testTag("pane-draft-terminal")) { Text("Show terminal") }
        }
    }
    confirmClear?.takeIf { interact && canClear && it.first == draft && it.second == text }?.let { (captured, capturedText) ->
        AlertDialog(
            onDismissRequest = { confirmClear = null },
            title = { Text("Clear the draft?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (labelOnly && !literalLabel) "This deletes what is in $agent's input box at the computer, which the app can't show or copy. The app can't bring it back. Enter is not pressed."
                        else "This deletes this text from $agent's input box at the computer. The app can't bring it back. Enter is not pressed.")
                    Text(
                        capturedText, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                        modifier = Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()).testTag("pane-draft-confirm-text"),
                    )
                }
            },
            confirmButton = {
                Button(onClick = { confirmClear = null; onClear(captured) }, modifier = Modifier.testTag("pane-draft-confirm-clear")) { Text("Clear draft") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = null }) { Text("Keep it") } },
        )
    }
    confirmSend?.takeIf {
        canSend && sameConfirmed(it.second, text.orEmpty()) && draft != null && sameTarget(it.first, draft)
    }?.let { (_, capturedText) ->
        AlertDialog(
            onDismissRequest = { confirmSend = null },
            title = { Text("Send the draft?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (labelOnly && !literalLabel) "This presses Enter once to send what is in $agent's input box at the computer. The app can't show it; $agent draws only this label for it."
                        else "This presses Enter once to send this text from $agent's input box at the computer.")
                    Text(
                        capturedText, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                        modifier = Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()).testTag("pane-draft-confirm-send-text"),
                    )
                }
            },
            confirmButton = {
                Button(onClick = { confirmSend = null; draft?.let(onSend) }, modifier = Modifier.testTag("pane-draft-confirm-send")) { Text("Send draft") }
            },
            dismissButton = { TextButton(onClick = { confirmSend = null }) { Text("Cancel") } },
        )
    }
}

/** Whether a draft now on the card is of the pane, and the agent in it, that an open Send question was asked about. */
internal fun sameDraftPane(serverA: String, a: Pane, serverB: String, b: Pane): Boolean =
    serverA == serverB && a.id == b.id && sameKeyOccupant(a, b)

/** The draft still says what the open Send question shows: a redraw may wrap it, but no typed character may differ. */
private fun sameConfirmed(shown: String, now: String): Boolean = sameDraftText(shown, now) && sameShownDraft(shown, now)

/**
 * 2.2.20: Force send on Oh My Pi or Copilot presses Ctrl+U first, which would delete a folded paste in the box. This asks
 * first and names the loss; Send anyway goes on, Keep it holds the message.
 */
@Composable
internal fun ForcePasteLossHost(vm: com.billmongan.herdrdroid.AppViewModel, paneId: String, agent: String) {
    // The question belongs to this chat: leaving it closes the question (2.2.20, review M1).
    androidx.compose.runtime.DisposableEffect(paneId) { onDispose { vm.cancelForceLoss() } }
    if (vm.forceLossConfirm?.isFor(vm.current?.id, paneId) != true) return
    val onSend = { vm.confirmForceLoss() }
    val onKeep = { vm.cancelForceLoss() }
    AlertDialog(
        onDismissRequest = onKeep,
        title = { Text("Send over the pasted text?") },
        text = {
            Text("$agent's input box holds pasted content that the app can't show or copy. Sending now clears the box first, " +
                "so that pasted content is lost and the app can't bring it back.")
        },
        confirmButton = { Button(onClick = onSend, modifier = Modifier.testTag("force-paste-loss-send")) { Text("Send anyway") } },
        dismissButton = { TextButton(onClick = onKeep, modifier = Modifier.testTag("force-paste-loss-keep")) { Text("Keep it") } },
    )
}
