package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.liveItems
import com.billmongan.herdrdroid.questions.ASK_CODE
import com.billmongan.herdrdroid.questions.ASK_MASKED
import com.billmongan.herdrdroid.questions.ASK_NO_WHOLE
import com.billmongan.herdrdroid.questions.AskRow
import com.billmongan.herdrdroid.questions.AskTerminal
import com.billmongan.herdrdroid.questions.Undo
import com.billmongan.herdrdroid.questions.askConfirmWhy
import com.billmongan.herdrdroid.questions.inert
import com.billmongan.herdrdroid.questions.inertLine
import com.billmongan.herdrdroid.questions.namesQueueList
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import kotlinx.coroutines.delay

/*
 * 2.2.33: requests from the approval queue as cards in the chat of the pane that filed them ([QueueCards]). Everything
 * on a card comes from the queue's own list, and is drawn as plain characters ([inert]).
 */

/** What a card shows of a request besides the request itself. [held]: the answer that waits for the connection. */
internal data class AskCardState(
    val whole: String?, val note: String? = null, val busy: Boolean = false, val masked: Boolean = false,
    val held: Boolean? = null, val offline: Boolean = false,
) {
    /** The tool takes a yes only in a terminal, or the whole command can be read only there. */
    val terminal: Boolean get() = masked || whole == null && note != null
}

/** Calls [onSeen] once every part of this text was on the screen, from its first line to its last. */
@Composable
private fun Modifier.onceSeen(identity: Any, onSeen: () -> Unit): Modifier {
    val told = rememberUpdatedState(onSeen)
    val upTo = remember(identity) { floatArrayOf(0f) }
    return onGloballyPositioned { at ->
        val shown = at.boundsInWindow()
        val top = at.positionInWindow().y
        if (shown.height > 0f && shown.top - top <= upTo[0] + 1f) upTo[0] = maxOf(upTo[0], shown.bottom - top)
        if (upTo[0] >= at.size.height - 1f) told.value()
    }
}

/** The whole command in a box that scrolls. Its colour and its last line say when there is more. */
@Composable
private fun AskCommandBox(text: String, height: Dp, identity: Any, onSeen: () -> Unit) {
    val shown = remember(text) { inert(text) }
    val scroll = rememberScrollState()
    Surface(shape = RoundedCornerShape(8.dp), color = Palette.Code, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.heightIn(max = height).testTag("queue-command-box").verticalScroll(scroll)) {
            Text(commandText(shown), color = Palette.Ink, fontSize = 13.sp, fontFamily = Fonts.Mono,
                modifier = Modifier.padding(8.dp).testTag("queue-command").onceSeen(identity, onSeen))
        }
    }
    if (scroll.canScrollForward) Text("There is more below. Scroll the command to read it.", color = Palette.OrangeInk, fontSize = 12.5.sp, modifier = Modifier.testTag("queue-more"))
    GapNote(shown)
    if ("[masked]" in shown) Text("[masked] stands for a key, token or password.", color = Palette.Muted, fontSize = 12.5.sp)
}

/** One request in the chat of the pane that filed it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatAskCard(
    row: AskRow, name: String, state: AskCardState, now: Long, compact: Boolean,
    onSeen: () -> Unit, onApprove: () -> Unit, onDeny: () -> Unit, onShowAll: () -> Unit, onTerminal: () -> Unit, onCancelHold: () -> Unit,
) {
    val item = row.item
    Surface(shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.5.dp, Palette.Orange),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).tapsOnlyAtRest(row.key to state.held).testTag("queue-card")) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 8.dp)) {
            Text("$name asks for your approval", color = Palette.OrangeInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() }.testTag("queue-title"))
            state.note?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.polite().testTag("queue-note")) }
            Text(inertLine(item.summary).ifBlank { "It asks to run a command." }, color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.testTag("queue-summary"))
            if (item.reason.isNotBlank()) Text("Why it asks: ${inertLine(item.reason)}", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("queue-reason"))
            when {
                item.command.isBlank() -> {
                    Text("The command is not shown, because the pane is private.", color = Palette.Muted, fontSize = 13.sp)
                    LaunchedEffect(row.key) { onSeen() }
                }
                state.whole == null -> Text(if (state.note == null) "Reading the whole command…" else "Only the start of the command is known here.",
                    color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("queue-reading"))
                else -> {
                    AskCommandBox(state.whole, if (compact) 96.dp else 180.dp, row.key, onSeen)
                    if (longCommand(state.whole))
                        TextButton(onClick = onShowAll, modifier = Modifier.testTag("queue-all")) { Text("Open the whole command") }
                }
            }
            Text(undoText(item.undo), color = if (item.undo == Undo.YES) Palette.Green else Palette.OrangeInk, fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("queue-undo"))
            Text(listOfNotNull(item.cwd.takeIf { it.isNotBlank() }?.let { "Folder ${inertLine(it)}" }, waitingText(row.since, now)).joinToString(" · "),
                color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("queue-where"))
            if (state.masked) Text(ASK_MASKED, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("queue-masked"))
            if (state.held != null) Text("Not connected. Your ${if (state.held) "yes" else "no"} is kept and goes out when the app is connected again, if the request is still the same.",
                color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.polite().testTag("queue-held"))
            else if (state.offline) Text("Not connected. You can answer now; it goes out when the app is connected again.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("queue-offline"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (state.held != null) OutlinedButton(onClick = onCancelHold, modifier = Modifier.testTag("queue-cancel")) { Text("Take it back") }
                else {
                    if (state.terminal) Button(onClick = onTerminal, enabled = !state.busy, modifier = Modifier.testTag("queue-terminal")) { Text("Approve in a terminal") }
                    else Button(onClick = onApprove, enabled = !state.busy, modifier = Modifier.testTag("queue-approve")
                        .semantics { contentDescription = "Approve for $name: ${inertLine(item.summary)}" }) { Text(if (state.busy) "Sending…" else "Approve") }
                    OutlinedButton(onClick = onDeny, enabled = !state.busy, modifier = Modifier.testTag("queue-deny")
                        .semantics { contentDescription = "Deny for $name: ${inertLine(item.summary)}" }) { Text("Deny") }
                }
            }
        }
    }
}

/** The whole command on a page of its own, with the buttons. [confirm]: Approve was tapped, and this is the second look. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AskWholeDialog(row: AskRow, name: String, state: AskCardState, confirm: Boolean, onSeen: () -> Unit,
                            onApprove: () -> Unit, onDeny: () -> Unit, onTerminal: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("queue-dialog"),
        title = { Text(if (confirm) "Approve this?" else "$name asks") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.note?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.polite()) }
                Text(inertLine(row.item.summary), color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                if (confirm) Text(listOfNotNull(askConfirmWhy(row.item), "$name may run it once. Nothing is sent until you confirm.").joinToString(" "),
                    color = Palette.OrangeInk, fontSize = 14.sp, modifier = Modifier.testTag("queue-why"))
                if (row.item.command.isNotBlank()) {
                    if (state.whole == null) Text(if (state.terminal) ASK_NO_WHOLE else "Reading the whole command…", color = Palette.Muted, fontSize = 13.sp)
                    else Surface(shape = RoundedCornerShape(8.dp), color = Palette.Code, modifier = Modifier.fillMaxWidth()) {
                        Text(commandText(remember(state.whole) { inert(state.whole) }), color = Palette.Ink, fontSize = 13.sp, fontFamily = Fonts.Mono,
                            modifier = Modifier.padding(8.dp).testTag("queue-dialog-command").onceSeen(row.key, onSeen))
                    }
                }
            }
        },
        confirmButton = {
            // Another button in the same place takes no tap that was meant for the one before.
            FlowRow(Modifier.tapsOnlyAtRest(row.key to confirm), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("queue-dialog-close")) { Text(if (confirm) "Cancel" else "Close") }
                if (!confirm) TextButton(onClick = onDeny, enabled = !state.busy, modifier = Modifier.testTag("queue-dialog-deny")) { Text("Deny") }
                if (state.terminal) TextButton(onClick = onTerminal, modifier = Modifier.testTag("queue-dialog-terminal")) { Text("Approve in a terminal") }
                else TextButton(onClick = onApprove, enabled = !state.busy && (state.whole != null || row.item.command.isBlank()),
                    modifier = Modifier.testTag("queue-dialog-approve")) { Text(if (confirm) "Yes, approve" else "Approve") }
            }
        },
    )
}

/** The second look at several at once: each request with its command, and why it needs the look. */
@Composable
private fun AskAllDialog(rows: List<AskRow>, name: (AskRow) -> String, whole: (AskRow) -> String?, onConfirm: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.testTag("queue-all-dialog"),
    title = { Text(if (rows.size == 1) "Approve this?" else "Approve all ${rows.size}?") },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("${rows.map(name).distinct().singleOrNull() ?: "The agents"} may run each one once. Nothing is sent until you confirm.", color = Palette.Ink, fontSize = 14.sp)
            rows.forEach { r -> key(r.key) {
                Column {
                    Text(inertLine(r.item.summary), color = Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    askConfirmWhy(r.item)?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp) }
                    Text(commandText(inert(whole(r).orEmpty())), color = Palette.Ink, fontSize = 12.5.sp, fontFamily = Fonts.Mono)
                }
            } }
        }
    },
    confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.testTag("queue-all-confirm")) { Text("Yes, approve ${rows.size}") } },
    dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("queue-all-cancel")) { Text("Cancel") } },
)

/** The terminal for a request that the computer lets you approve only there. You type the answer yourself. */
@Composable
internal fun AskTerminalDialog(t: AskTerminal, server: String, onType: (String) -> Unit, onClose: () -> Unit) {
    var line by remember(t) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = {},
        modifier = Modifier.testTag("queue-terminal-dialog"),
        title = { Text("Terminal on $server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val scroll = rememberScrollState()
                LaunchedEffect(t.text, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
                Surface(shape = RoundedCornerShape(8.dp), color = Palette.Code, modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    Text(inert(t.text).ifBlank { "Opening…" }, color = Palette.Ink, fontSize = 12.5.sp, fontFamily = Fonts.Mono,
                        modifier = Modifier.verticalScroll(scroll).padding(8.dp).testTag("queue-terminal-text"))
                }
                if (t.running) OutlinedTextField(line, { line = it }, singleLine = true, label = { Text("Type yes or no") },
                    modifier = Modifier.fillMaxWidth().testTag("queue-terminal-line"))
                else Text("The terminal has ended. Close it and look at the card.", color = Palette.Muted, fontSize = 13.sp)
            }
        },
        confirmButton = { if (t.running) TextButton(onClick = { onType(line); line = "" }, enabled = line.isNotBlank(), modifier = Modifier.testTag("queue-terminal-send")) { Text("Send") } },
        dismissButton = { TextButton(onClick = onClose, modifier = Modifier.testTag("queue-terminal-close")) { Text("Close") } },
    )
}

@Composable
internal fun AskTerminalHost(vm: AppViewModel) {
    val chat = vm.waiting.chat
    chat.terminal?.takeIf { !vm.locked }?.let { t -> AskTerminalDialog(t, t.row.serverLabel, onType = { chat.type(t, it) }, onClose = chat::closeTerminal) }
}

/** Six digits from the user's authenticator. The caller holds [code] in plain memory and clears it as it sends. [onDone]: the keyboard's own Done key. */
@Composable
internal fun CodeField(code: String, onCode: (String) -> Unit, enabled: Boolean = true, focus: FocusRequester = remember { FocusRequester() }, onDone: () -> Unit = {}) = OutlinedTextField(
    code, { onCode(it.filter { c -> c in '0'..'9' }.take(6)) }, enabled = enabled, singleLine = true,
    label = { Text("6-digit code") }, supportingText = { Text("From your authenticator app") },
    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { onDone() }),
    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("code-field"),
)

/** The newest text in [pane]'s chat: the end of its log, or what its terminal shows for one without a log. */
private fun AppViewModel.newestText(pane: Pane): String =
    if (transcriptPaneId == pane.id && liveItems.isNotEmpty()) liveItems.mapNotNull { (it as? TextItem)?.text ?: (it as? UserItem)?.text }.takeLast(NEWEST_ITEMS).joinToString("\n")
    else if (paneTextPane == pane.id) stripAnsi(paneText) else ""

/**
 * Requests on a server that takes answers only with a code: a choice for each, one field for the code and one Send, since
 * a code works for one line. The code is in no saved state and is gone from the field once it is sent. [chosen]: the answer
 * that was tapped before the code was asked for, which needs no second tap.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AskCodeCard(rows: List<AskRow>, name: (AskRow) -> String, state: (AskRow) -> AskCardState, busy: Boolean, note: String?, chosen: (AskRow) -> Boolean?,
                         onSend: (List<Pair<AskRow, Boolean>>, String) -> Unit) {
    // By the whole request: one that changed has no choice any more.
    val choices = remember { mutableStateMapOf<String, Boolean>().apply { rows.forEach { r -> chosen(r)?.let { put(r.key, it) } } } }
    val seen = remember { mutableStateMapOf<String, Boolean>() }
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (choices.isNotEmpty()) field.requestFocus() }
    var code by remember { mutableStateOf("") }
    var asked by remember { mutableStateOf<List<Pair<AskRow, Boolean>>?>(null) }
    val picks = rows.mapNotNull { r -> choices[r.key]?.let { r to it } }.filter { (r, yes) -> !yes || state(r).let { !it.masked && (it.whole != null || r.item.command.isBlank()) } }
    LaunchedEffect(rows) { if (asked?.any { it.first !in rows } == true) asked = null }
    fun send(p: List<Pair<AskRow, Boolean>>) { val c = code; code = ""; asked = null; onSend(p, c) }
    val ready = !busy && code.length == 6 && picks.isNotEmpty()
    /** One that can't be undone, or was not read to its end, gets a second look. */
    fun go() {
        if (!ready) return
        if (picks.any { (r, yes) -> yes && chosen(r) != true && (askConfirmWhy(r.item) != null || r.key !in seen && r.item.command.isNotBlank()) }) asked = picks else send(picks)
    }
    Surface(shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.5.dp, Palette.Orange),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).heightIn(max = CARDS_HEIGHT).tapsOnlyAtRest(rows.map { it.key }).testTag("code-card")) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // The requests scroll; the field and Send under them stay in view, with large text and the keyboard too.
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).testTag("code-rows"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (rows.size == 1) "Answer this request with a code" else "Answer these ${rows.size} requests with a code", color = Palette.OrangeInk, fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                rows.forEach { r -> key(r.key) {
                    val s = state(r)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        s.note?.takeIf { it != ASK_CODE }?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.polite()) }
                        Text("${name(r)}: ${inertLine(r.item.summary)}", color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        if (r.item.reason.isNotBlank()) Text("Why it asks: ${inertLine(r.item.reason)}", color = Palette.Muted, fontSize = 13.sp)
                        if (r.item.command.isBlank()) Text("The command is not shown, because the pane is private.", color = Palette.Muted, fontSize = 13.sp)
                        else if (s.whole == null) Text(if (s.note == null || s.note == ASK_CODE) "Reading the whole command…" else "Only the start of the command is known here.", color = Palette.Muted, fontSize = 13.sp)
                        else Surface(shape = RoundedCornerShape(8.dp), color = Palette.Code, modifier = Modifier.fillMaxWidth()) {
                            Text(commandText(remember(s.whole) { inert(s.whole) }), color = Palette.Ink, fontSize = 13.sp, fontFamily = Fonts.Mono,
                                modifier = Modifier.padding(8.dp).onceSeen(r.key) { if (r.key !in seen) seen[r.key] = true })
                        }
                        Text(undoText(r.item.undo), color = if (r.item.undo == Undo.YES) Palette.Green else Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        if (r.item.cwd.isNotBlank()) Text("Folder ${inertLine(r.item.cwd)}", color = Palette.Muted, fontSize = 13.sp)
                        if (s.masked) Text(CODE_MASKED, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("code-masked-${r.item.id}"))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!s.masked) CodeMark("Approve", "code-yes-${r.item.id}", choices[r.key] == true, !busy && (s.whole != null || r.item.command.isBlank())) { choices[r.key] = true }
                            CodeMark("Deny", "code-no-${r.item.id}", choices[r.key] == false, !busy) { choices[r.key] = false }
                            CodeMark("Leave", "code-leave-${r.item.id}", choices[r.key] == null, !busy) { choices.remove(r.key) }
                        }
                    }
                } }
            }
            note?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.polite().testTag("code-note")) }
            CodeField(code, { code = it }, enabled = !busy, focus = field, onDone = ::go)
            Button(onClick = ::go, enabled = ready, modifier = Modifier.testTag("code-send")) {
                Text(if (busy) "Sending…" else if (picks.isEmpty()) "Send" else "Send ${picks.size} ${if (picks.size == 1) "answer" else "answers"}")
            }
        }
    }
    asked?.let { p -> AskAllDialog(p.filter { it.second }.map { it.first }, name, { state(it).whole }, onConfirm = { send(p) }, onDismiss = { asked = null }) }
}

@Composable
private fun CodeMark(label: String, tag: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) =
    FilterChip(selected = selected, onClick = onClick, enabled = enabled, label = { Text(label) }, modifier = Modifier.testTag(tag))

internal const val CODE_MASKED = "Part of this command is hidden, so it can't be approved with a code. You can deny it, and the agent can ask again without the hidden part."
private const val NEWEST_ITEMS = 8

/** [AskCodeCard] with what [vm] knows of [rows], all on [server]. */
@Composable
internal fun AskCodeCardFor(vm: AppViewModel, server: String, rows: List<AskRow>) {
    val waiting = vm.waiting
    AskCodeCard(rows, waiting.chat::nameOf, { r -> AskCardState(waiting.wholeOf(r), waiting.noteOf(r), waiting.busy(r), waiting.hidden(r)) },
        waiting.codeBusy(server), waiting.codeNote(server), waiting::chosen) { picks, code -> waiting.sendWithCode(server, picks, code) }
}

/** "2 more requests wait in other chats". */
internal fun othersText(n: Int): String = if (n == 1) "1 more request waits in another chat" else "$n more requests wait in other chats"

/**
 * The open chat's requests, over the message box. While a question is open, one that is new shows as a line, so that the
 * question keeps its place.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PaneAskCards(vm: AppViewModel, paneId: String, pane: Pane?, questionOpen: Boolean) {
    AskTerminalHost(vm)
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
    chat.stalled(server, pane).forEach { r -> key(r.key) { AskNudge(chat, r) } }
    if (all.isEmpty() && done.isEmpty() && others == 0) {
        // The queue's command has no Run card here, so its place says why there is nothing.
        if (waiting.fresh(server) && namesQueueList(text, vm.approvalTool(server))) Text("Nothing waits for your approval.", color = Palette.Muted, fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp).testTag("queue-none"))
        return
    }
    val rows = all.filter { !questionOpen || it.noteKey in placed }
    rows.forEach { placed += it.noteKey }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(20_000); now = System.currentTimeMillis() } }
    /** The request on a page of its own, and whether that is the second look. */
    var page by remember(server, paneId) { mutableStateOf<Pair<AskRow, Boolean>?>(null) }
    var allAsked by remember(server, paneId) { mutableStateOf<List<AskRow>?>(null) }
    fun state(r: AskRow) = AskCardState(waiting.wholeOf(r), waiting.noteOf(r), waiting.busy(r), waiting.hidden(r), chat.heldFor(r)?.approve, !waiting.fresh(server))
    val live = waiting.fresh(server)
    for (r in rows) key(r.key) { LaunchedEffect(live) { if (live && r.item.cut && waiting.wholeOf(r) == null) waiting.openWhole(r) } }
    /** Approve: at once for a plain request that was read to its end, and with a second look otherwise. */
    fun approve(r: AskRow) { if (askConfirmWhy(r.item) == null && chat.seen(r)) chat.tap(r, true) else page = r to true }

    val openList = { vm.screen = Screen.Questions }
    val withCode = waiting.needsCode(server)
    if (withCode) { if (rows.isNotEmpty()) AskCodeCardFor(vm, server, rows) }
    else Column(Modifier.heightIn(max = CARDS_HEIGHT).verticalScroll(rememberScrollState())) {
        rows.forEach { r -> key(r.key) {
            ChatAskCard(r, chat.nameOf(r), state(r), now, compact = rows.size > 1, onSeen = { if (!chat.seen(r)) chat.markSeen(r) },
                onApprove = { approve(r) }, onDeny = { chat.tap(r, false) }, onShowAll = { page = r to false },
                onTerminal = { chat.openTerminal(r) }, onCancelHold = { chat.cancelHold(r) })
        } }
    }
    done.forEach { d -> key(d.row.key) {
        Text(d.text, color = Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp).polite().testTag("queue-done"))
    } }
    val free = rows.filter { chat.heldFor(it) == null }
    if (free.size > 1 && !withCode) {
        if (free.all(chat::seen)) FlowRow(Modifier.padding(horizontal = 12.dp).tapsOnlyAtRest(free.map { it.key }), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val can = free.filterNot(waiting::hidden)
            if (can.size > 1) Button(onClick = { if (can.all { askConfirmWhy(it.item) == null }) chat.all(can, true) else allAsked = can }, enabled = !chat.allBusy(),
                modifier = Modifier.testTag("queue-approve-all")) { Text(if (can.size == free.size) "Approve all" else "Approve the ${can.size} that can be approved here") }
            OutlinedButton(onClick = { chat.all(free, false) }, enabled = !chat.allBusy(), modifier = Modifier.testTag("queue-deny-all")) { Text("Deny all") }
        } else Text("Scroll through every command to answer all of them at once.", color = Palette.Muted, fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp).testTag("queue-all-hint"))
    }
    val behind = all.size - rows.size
    if (behind > 0) AskLine(if (behind == 1) "1 request waits for your approval. Answer the question first, or open the list." else "$behind requests wait for your approval. Answer the question first, or open the list.", "queue-behind", openList)
    if (others > 0) AskLine(othersText(others), "queue-others", openList)

    page?.let { (asked, confirm) ->
        val r = waiting.current(asked)
        // Gone, or answered: there is nothing left to look at. Changed: the new one, without the yes to the old one.
        LaunchedEffect(r?.key) { if (r == null) page = null else if (r.key != asked.key) page = r to false }
        if (r != null) AskWholeDialog(r, chat.nameOf(r), state(r), confirm && r.key == asked.key, onSeen = { if (!chat.seen(r)) chat.markSeen(r) },
            onApprove = { if (confirm || askConfirmWhy(r.item) == null) { page = null; chat.tap(r, true) } else page = r to true },
            onDeny = { page = null; chat.tap(r, false) }, onTerminal = { page = null; chat.openTerminal(r) }, onDismiss = { page = null })
    }
    allAsked?.let { asked ->
        AskAllDialog(asked, chat::nameOf, waiting::wholeOf, onConfirm = { allAsked = null; chat.all(asked, true) }, onDismiss = { allAsked = null })
    }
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

private val CARDS_HEIGHT = 520.dp
internal fun longCommand(text: String): Boolean = text.length > LONG_COMMAND || text.count { it == '\n' } >= LONG_LINES
private const val LONG_COMMAND = 400
private const val LONG_LINES = 8
