package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.liveItems
import com.billmongan.herdrdroid.questions.AskRow
import com.billmongan.herdrdroid.questions.AskTerminal
import com.billmongan.herdrdroid.questions.TerminalStep
import com.billmongan.herdrdroid.questions.terminalRequest
import com.billmongan.herdrdroid.questions.inert
import com.billmongan.herdrdroid.questions.inertLine
import com.billmongan.herdrdroid.questions.namesQueueList
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem

/*
 * 2.2.33: requests from the approval queue as cards in the chat of the pane that filed them ([QueueCards]). Everything
 * on a card comes from the queue's own list, and is drawn as plain characters ([inert]).
 */

/** The terminal for a request that the computer lets you approve only there. Approve/Deny appear once the prompt line stands. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AskTerminalDialog(t: AskTerminal, server: String, onType: (String) -> Unit, onClose: () -> Unit,
                               linkLive: Boolean = true, onRetry: () -> Unit = {}) {
    val failed = !linkLive || !t.running
    val step = if (failed) TerminalStep.WAIT else t.step
    val action = if (t.last == "no") "Deny" else "Approve"
    fun send(word: String) {
        if (linkLive && t.running && step == t.step) onType(word)
    }
    AlertDialog(
        // 2.3.2: Back is Close. A touch beside the dialog is not.
        onDismissRequest = onClose,
        properties = DialogProperties(dismissOnClickOutside = false, securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
        modifier = Modifier.testTag("queue-terminal-dialog"),
        title = { Text("Terminal on $server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val scroll = rememberScrollState()
                // 2.3.2: new lines move the view only when it is at the end already.
                var end by rememberSaveable { mutableIntStateOf(0) }
                LaunchedEffect(scroll.maxValue) {
                    if (scroll.maxValue == Int.MAX_VALUE) return@LaunchedEffect // not laid out yet
                    val follow = scroll.value >= end - 32
                    end = scroll.maxValue
                    if (follow) scroll.scrollTo(scroll.maxValue)
                }
                Surface(shape = RoundedCornerShape(8.dp), color = Palette.Code, modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    Text(inert(terminalRequest(t.text)).ifBlank { "Opening…" }, color = Palette.Ink, fontSize = 12.5.sp, fontFamily = Fonts.Mono,
                        modifier = Modifier.verticalScroll(scroll).padding(8.dp).testTag("queue-terminal-text"))
                }
                if (step == TerminalStep.CHOOSE) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        AskTerminalChoice("Approve", "Approve. Types yes and sends it to the terminal. It may run this once", "queue-terminal-approve") { send("yes") }
                        AskTerminalChoice("Deny", "Deny. Types no and sends it to the terminal. It is not run", "queue-terminal-deny") { send("no") }
                    }
                }
                when {
                    failed -> Text(t.failure ?: t.linkFailure(), color = Palette.OrangeInk,
                        modifier = Modifier.polite().verticalScroll(rememberScrollState()).testTag("queue-terminal-error"))
                    step == TerminalStep.CODE -> Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text("One code for this request only. Enter the six digits from your authenticator, then tap $action.",
                            color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.polite())
                        ApprovalDigits(server, t.line, { t.line = it.filter { c -> c in '0'..'9' }.take(6) },
                            busy = false, others = false, tag = "queue-terminal-code")
                    }
                    step == TerminalStep.OTHER -> {
                        val (value, change) = atEnd(t.line) { t.line = it }
                        OutlinedTextField(value, change, singleLine = true, label = { Text("Type what it asks for") },
                            modifier = Modifier.fillMaxWidth().testTag("queue-terminal-line"))
                    }
                    t.codeSent -> Text("Sending…", modifier = Modifier.polite())
                }
            }
        },
        confirmButton = {
            when {
                failed -> Button(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp).testTag("queue-terminal-retry")) { Text("Try again") }
                step == TerminalStep.CODE -> Button(onClick = { send(t.line) }, enabled = t.line.length == 6,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("queue-terminal-confirm")) { Text(action) }
                step == TerminalStep.OTHER -> TextButton(onClick = { send(t.line) }, enabled = t.line.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("queue-terminal-send")) { Text("Send") }
            }
        },
        dismissButton = { TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp).testTag("queue-terminal-close")) { Text("Close") } },
    )
}

@Composable
private fun AskTerminalChoice(label: String, spoken: String, tag: String, onClick: () -> Unit) = OutlinedButton(
    onClick = onClick,
    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
    shape = RoundedCornerShape(14.dp),
    border = BorderStroke(1.dp, Palette.Line),
    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = spoken }.testTag(tag),
) { Text(label, color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }

@Composable
internal fun AskTerminalHost(vm: AppViewModel) {
    val chat = vm.waiting.chat
    chat.terminal?.takeIf { !vm.locked }?.let { t ->
        key(t) {
            AskTerminalDialog(t, t.row.serverLabel, onType = { chat.type(t, it) }, onClose = chat::closeTerminal,
                linkLive = chat.terminalLive(t), onRetry = { if (chat.terminal === t) chat.openTerminal(t.row) })
        }
    }
}

/** The newest text in [pane]'s chat: the end of its log, or what its terminal shows for one without a log. */
internal fun AppViewModel.newestText(pane: Pane): String =
    if (transcriptPaneId == pane.id && liveItems.isNotEmpty()) liveItems.mapNotNull { (it as? TextItem)?.text ?: (it as? UserItem)?.text }.takeLast(NEWEST_ITEMS).joinToString("\n")
    else if (paneTextPane == pane.id) stripAnsi(paneText) else ""

private const val NEWEST_ITEMS = 8

/** "3 more wait on you". */
internal fun othersText(n: Int): String = if (n == 1) "1 more waits on you" else "$n more wait on you"

/**
 * The open chat's requests, over the message box. While a question is open, one that is new shows as a line, so that the
 * question keeps its place.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PaneAskCards(vm: AppViewModel, paneId: String, pane: Pane?, questionOpen: Boolean) {
    // Under the sheet, the sheet has it.
    if (!vm.waitingSheet) AskTerminalHost(vm)
    val server = vm.current?.id ?: return
    if (pane == null) return
    val waiting = vm.waiting
    val chat = waiting.chat
    /** The cards that were on screen, which a question does not send away. */
    val placed = remember(server, paneId) { HashSet<String>() }
    val text = vm.newestText(pane)
    val all = chat.rows(server, pane, text)
    val done = chat.done(server, pane, placed)
    val others = chat.others(server, all)
    val batch = waiting.batch
    val place = "$server|$paneId"
    DisposableEffect(place) { batch.enter(place); onDispose { batch.exit(place) } }
    chat.stalled(server, pane).forEach { r -> key(r.key) { AskNudge(chat, r) } }
    val rows = all.filter { !questionOpen || it.noteKey in placed }
    rows.forEach { placed += it.noteKey }
    val sent = batch.resultsAt(place)
    if (!batch.frozen && all.isEmpty() && done.isEmpty() && others == 0 && sent.isEmpty()) {
        // The queue's command has no Run card here, so its place says why there is nothing.
        if (waiting.fresh(server) && namesQueueList(text)) Text("Nothing waits for your approval.", color = Palette.Muted, fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp).testTag("queue-none"))
        return
    }
    val openList = { vm.screen = Screen.Questions }
    ApprovalForm(vm, place, rows, formRoom())
    done.filter { d -> sent.none { it.row.noteKey == d.row.noteKey } }.forEach { d -> key(d.row.key) {
        Text(d.text, color = Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp).polite().testTag("queue-done"))
    } }
    val behind = all.size - rows.size
    if (behind > 0) AskLine(if (behind == 1) "1 request waits for your approval. Answer the question first, or open the list." else "$behind requests wait for your approval. Answer the question first, or open the list.", "queue-behind", openList)
}

/**
 * 2.3.0: everything that waits on you besides what this chat shows itself, one line under its title bar, where it does not
 * scroll away. A tap opens the [WaitingSheet].
 */
@Composable
internal fun OthersLine(vm: AppViewModel, pane: Pane?, liveSession: String?) {
    val own = vm.chatOwn(pane ?: return, liveSession) ?: return
    val others = vm.waitingCount(own)
    if (others > 0) AskLine(othersText(others), "queue-others") { vm.waitingSheet = true }
}

/** A minute after your yes the agent has not gone on: one button tells it, and nothing is run by the app. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AskNudge(chat: com.billmongan.herdrdroid.questions.QueueCards, row: AskRow) {
    val name = chat.nameOf(row)
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp).testTag("queue-stalled")) {
        Text("$name has not gone on since you approved ${row.item.id}: ${inertLine(row.item.summary)}", color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.polite())
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { chat.nudge(row) }, modifier = Modifier.testTag("queue-nudge")) { Text("Tell $name") }
            TextButton(onClick = { chat.leave(row) }, modifier = Modifier.testTag("queue-nudge-no")) { Text("Dismiss") }
        }
    }
}

@Composable
private fun AskLine(text: String, tag: String, onClick: () -> Unit) = Text(text, color = Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
    modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 24.dp, vertical = 14.dp).testTag(tag))

internal fun longCommand(text: String): Boolean = text.length > LONG_COMMAND || text.count { it == '\n' } >= LONG_LINES
private const val LONG_COMMAND = 400
private const val LONG_LINES = 8
