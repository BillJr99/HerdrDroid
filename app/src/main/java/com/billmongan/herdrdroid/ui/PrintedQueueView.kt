package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.liveItems
import com.billmongan.herdrdroid.questions.PRINTED_MS
import com.billmongan.herdrdroid.questions.PrintedAsk
import com.billmongan.herdrdroid.questions.PrintedQueue
import com.billmongan.herdrdroid.questions.PrintedSend
import com.billmongan.herdrdroid.questions.inert
import com.billmongan.herdrdroid.questions.inertLine
import com.billmongan.herdrdroid.questions.printedAnswer
import com.billmongan.herdrdroid.questions.printedQueue
import com.billmongan.herdrdroid.questions.sendPrintedAnswer

internal const val PRINTED_MASKED = "A key or password is hidden in this command, so it can't be approved from a chat. You can deny it, and the agent can send it again without the key in it."
internal const val PRINTED_NOT_OWN = "A list of requests is in this chat, but the app can't tell that it is the one you ran here in the last 10 minutes. It can't be answered from a card."
internal const val PRINTED_BROKEN = "The list didn't come through whole, so nothing in it can be answered. Run it again."

/**
 * 2.2.33: the list that you ran in this chat, as a card: a choice for each request, one field for the code from your
 * authenticator, one Send ([PrintedQueue]). The code is in no saved state, and is gone from the field once Send is tapped.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PrintedQueueCard(q: PrintedQueue, send: PrintedSend, onRead: (PrintedAsk) -> Unit, onSend: (String) -> Unit, onAgain: () -> Unit, onClose: () -> Unit) {
    val choices = remember(q.key) { mutableStateMapOf<Int, Boolean>() }
    var code by remember(q.key) { mutableStateOf("") }
    // The tool has spoken: its words count, and answered rows have no choice any more.
    LaunchedEffect(q) { choices.keys.retainAll(q.open.map { it.number }.toSet()) }
    LaunchedEffect(q.answers) { if (q.answers > 0) send.note = null }
    val line = printedAnswer(q, choices.toMap(), code)
    Surface(shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.5.dp, Palette.Orange),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("printed-card")) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (q.open.isEmpty() || !q.own) "Approvals" else "Answer these requests", color = Palette.OrangeInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
            if (!q.own) Text(PRINTED_NOT_OWN, color = Palette.Ink, fontSize = 13.sp, modifier = Modifier.testTag("printed-not-own"))
            if (q.broken) Text(PRINTED_BROKEN, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("printed-broken"))
            Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                q.rows.forEach { r -> key(r.number) {
                    PrintedRow(r, q.outcomes[r.number], q.said[r.number], choices[r.number], !send.busy, onChoose = { if (it == null) choices.remove(r.number) else choices[r.number] = it }, onRead = { onRead(r) })
                } }
            }
            q.refusal?.let { Text("The tool said: ${inertLine(it)}", color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.polite().testTag("printed-refusal")) }
            send.note?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.polite().testTag("printed-note")) }
            if (q.open.isNotEmpty()) CodeField(code, { code = it }, enabled = !send.busy)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (q.open.isNotEmpty()) Button(onClick = { line?.let { code = ""; onSend(it) } }, enabled = line != null && !send.busy, modifier = Modifier.testTag("printed-send")) {
                    Text(if (send.busy) "Sending…" else if (choices.isEmpty()) "Send" else "Send ${choices.size} ${if (choices.size == 1) "answer" else "answers"}")
                }
                OutlinedButton(onClick = onAgain, enabled = !send.busy, modifier = Modifier.testTag("printed-again")) { Text("Run the list again") }
                TextButton(onClick = onClose, modifier = Modifier.testTag("printed-close")) { Text("Close") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrintedRow(r: PrintedAsk, outcome: String?, said: String?, choice: Boolean?, enabled: Boolean, onChoose: (Boolean?) -> Unit, onRead: () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    // Once answered, only the tool's own words say what was.
    Text(if (outcome != null) "${r.number}." else "${r.number}. ${inertLine(r.summary)}", color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("printed-summary"))
    if (outcome != null) Text(inertLine(outcome), color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.testTag("printed-outcome"))
    else {
        said?.let { Text("The tool didn't take your answer: ${inertLine(it)}", color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("printed-said")) }
        Text("${inertLine(r.pane)} · waited ${r.age}", color = Palette.Muted, fontSize = 13.sp)
        if (r.reason.isNotBlank()) Text("Why it asks: ${inertLine(r.reason)}", color = Palette.Muted, fontSize = 13.sp)
        Surface(shape = RoundedCornerShape(8.dp), color = Palette.Code, modifier = Modifier.fillMaxWidth()) {
            Text(commandText(remember(r.command) { inert(r.command) }), color = Palette.Ink, fontSize = 13.sp, fontFamily = Fonts.Mono, modifier = Modifier.padding(8.dp).testTag("printed-command"))
        }
        if (r.cwd.isNotBlank()) Text("Folder ${inertLine(r.cwd)}", color = Palette.Muted, fontSize = 13.sp)
        if (r.masked) Text(PRINTED_MASKED, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("printed-masked"))
        else if (r.partial) Text("Only a part of the command is here. Read all of it before you approve.", color = Palette.OrangeInk, fontSize = 13.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (r.partial && !r.masked) OutlinedButton(onClick = onRead, enabled = enabled, modifier = Modifier.testTag("printed-read-${r.number}")) { Text("Read all") }
            else if (!r.masked) PrintedMark("Approve", "printed-yes", r.number, choice == true, enabled) { onChoose(true) }
            PrintedMark("Deny", "printed-no", r.number, choice == false, enabled) { onChoose(false) }
            PrintedMark("Leave", "printed-leave", r.number, choice == null, enabled) { onChoose(null) }
        }
    }
}

@Composable
private fun PrintedMark(label: String, tag: String, number: Int, selected: Boolean, enabled: Boolean, onClick: () -> Unit) =
    FilterChip(selected = selected, onClick = onClick, enabled = enabled, label = { Text(label) },
        modifier = Modifier.testTag("$tag-$number").semantics { contentDescription = "$label request $number" })

/** The card in the open chat, where the app can't read this server's queue itself. A list goes from the chat's foot after an hour. */
@Composable
internal fun PanePrintedQueue(vm: AppViewModel, server: String, pane: Pane) {
    if (vm.locked || vm.transcriptPaneId != pane.id || !vm.waiting.unreadable(server)) return
    val items = vm.liveItems
    val run = vm.waiting.printed[server, pane.id]
    var old by remember(run?.at) { mutableStateOf(false) }
    LaunchedEffect(run?.at) { run?.let { kotlinx.coroutines.delay((it.at + PRINTED_MS + 1 - System.currentTimeMillis()).coerceAtLeast(0)); old = true } }
    val q = remember(items, run, old) { printedQueue(items, run) } ?: return
    val send = remember(server, pane.id, q.key) { PrintedSend() }
    var closed by remember(server, pane.id, q.key) { mutableStateOf(false) }
    val at = vm.transcriptLogTimes[q.key]
    if (closed || at != null && System.currentTimeMillis() - at > 3_600_000L) return
    PrintedQueueCard(q, send, onRead = { vm.executeCommand(pane, "! ${q.program} show ${it.number}") }, onSend = {
        // What the log holds now, at the tap, still has to be the list on the card.
        if (printedQueue(vm.liveItems, vm.waiting.printed[server, pane.id]) == q) vm.sendPrintedAnswer(pane, it, send)
        else send.note = "Nothing was sent: the list changed. Run it again."
    },
        onAgain = { vm.executeCommand(pane, "! ${q.program}") }, onClose = { closed = true })
}
