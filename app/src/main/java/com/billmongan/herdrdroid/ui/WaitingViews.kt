package com.billmongan.herdrdroid.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.ASK_MASKED
import com.billmongan.herdrdroid.questions.ASK_NO_WHOLE
import com.billmongan.herdrdroid.questions.AskRow
import com.billmongan.herdrdroid.questions.ODD_COMMAND
import com.billmongan.herdrdroid.questions.StuckMessage
import com.billmongan.herdrdroid.questions.Undo
import com.billmongan.herdrdroid.questions.askConfirmWhy
import com.billmongan.herdrdroid.questions.inert

/*
 * 2.2.33: the rows that "Waiting on you" ([QuestionsScreen]) has besides the question cards, and the ways to and from it.
 */

/** "waiting 4m", "waiting less than a minute". */
internal fun waitingText(since: Long, now: Long): String =
    com.billmongan.herdrdroid.herdr.ago(since, now).let { if (it == "just now") "waiting less than a minute" else "waiting " + it.removeSuffix(" ago") }

/** One tap from the agent list; there only while something waits. */
@Composable
internal fun WaitingBar(count: Int, onClick: () -> Unit) {
    if (count == 0) return
    Surface(
        color = Palette.OrangeSoft, border = BorderStroke(1.dp, Palette.OrangeEdge), shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("waiting-bar"),
    ) {
        Row(Modifier.clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) { contentDescription = "Waiting on you, $count. Open the list" },
            verticalAlignment = Alignment.CenterVertically) {
            Text("Waiting on you", color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(count.toString(), color = Palette.OrangeInk, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** Back from a chat opened in the list goes to the list, where it was left. Any other way out of that chat ends this. */
@Composable
internal fun BackToWaiting(vm: AppViewModel, s: Screen) {
    val here = (s as? Screen.Agent)?.paneId?.let { "${vm.chatServerId}|$it" }
    LaunchedEffect(here, s) { if (here == null || here != vm.waiting.place.opened) vm.waiting.place.opened = null }
    BackHandler(enabled = here != null && here == vm.waiting.place.opened && !vm.drawerOpen) {
        vm.waiting.place.opened = null
        vm.screen = Screen.Questions
    }
}

/** Opens a pane's chat from the list. */
internal fun AppViewModel.openFromWaiting(serverId: String, paneId: String) {
    waiting.place.opened = "$serverId|$paneId"
    drawerOpen = false
    switchTo(serverId, paneId)
}

/** Who asks, on which server, and for how long, in the same place on every row. */
@Composable
private fun WaitingHead(name: String, server: String, since: Long, now: Long, onOpen: (() -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        AgentTile(name.take(1).uppercase(), Status.NEEDS_YOU, size = 30)
        Column(Modifier.weight(1f).then(if (onOpen == null) Modifier.semantics(mergeDescendants = true) { heading() }
            else Modifier.clickable(onClick = onOpen).semantics { contentDescription = "Open $name on $server" })) {
            Text(name, color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("$server · ${waitingText(since, now)}", color = Palette.Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

internal fun undoText(undo: Undo): String = when (undo) {
    Undo.YES -> "This can be undone."
    Undo.NO -> "This can't be undone."
    Undo.UNKNOWN -> "It isn't known whether this can be undone."
}

/** What the queue card shows of a request besides the request itself. */
internal data class AskView(val whole: String?, val note: String? = null, val busy: Boolean = false, val masked: Boolean = false)

/**
 * A request from a server's approval queue: what it does, whether it can be undone, why it asks, and where it runs. The
 * exact command is one tap away; a shortened one has to be opened, whole, before Approve works. The agent does not wait
 * on it, so nothing here is urgent enough for one careless tap: a card that just moved takes none ([tapsOnlyAtRest]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AskCard(row: AskRow, view: AskView, now: Long, onOpenWhole: () -> Unit, onApprove: () -> Unit, onDeny: () -> Unit, onTerminal: () -> Unit = {}) {
    val item = row.item
    var showing by remember(row.key) { mutableStateOf(false) }
    val seen = !item.cut || (showing && view.whole != null)
    val private = item.command.isBlank()
    Surface(shape = RoundedCornerShape(16.dp), color = Palette.Card,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).tapsOnlyAtRest(row.key).testTag("ask-card")) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WaitingHead(row.agentName, row.serverLabel, row.since, now)
            view.note?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.polite().testTag("ask-note")) }
            Text(item.summary.ifBlank { "It asks to run a command." }, color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.testTag("ask-summary"))
            Text(undoText(item.undo), color = if (item.undo == Undo.YES) Palette.Green else Palette.OrangeInk, fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("ask-undo"))
            if (item.reason.isNotBlank()) Text("Why it asks: ${item.reason}", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("ask-reason"))
            Text(listOfNotNull(item.cwd.takeIf { it.isNotBlank() }?.let { "Folder $it" }, "Computer ${item.host.ifBlank { row.serverLabel }}").joinToString(" · "),
                color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("ask-where"))
            if (!private) TextButton(onClick = { showing = !showing; if (showing && item.cut && view.whole == null) onOpenWhole() },
                modifier = Modifier.testTag("ask-show")) { Text(if (showing) "Hide command" else "Show command") }
            if (showing) {
                val text = view.whole ?: item.command
                Surface(shape = RoundedCornerShape(8.dp), color = Palette.Code, modifier = Modifier.fillMaxWidth()) {
                    Text(commandText(remember(text) { inert(text) }), color = Palette.Ink, fontSize = 13.sp, fontFamily = Fonts.Mono,
                        modifier = Modifier.padding(8.dp).testTag("ask-command"))
                }
                GapNote(text)
                if ("[masked]" in text) Text("[masked] stands for a key, token or password.", color = Palette.Muted, fontSize = 12.5.sp)
            }
            if (!seen) Text(if (showing) "This is only its beginning. The rest is being read, or could not be." else "The command is long. Open all of it before you approve.",
                color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("ask-cut"))
            val shown = view.whole ?: item.command
            if (!private && !BangCommands.valid(shown)) Text(ODD_COMMAND, color = Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("ask-odd"))
            if (view.masked) Text(ASK_MASKED, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("ask-masked"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = onApprove, enabled = seen && !view.busy && !view.masked, modifier = Modifier.testTag("ask-approve")
                    .semantics { contentDescription = "Approve for ${row.agentName} on ${row.serverLabel}" }) { Text(if (view.busy) "Sending…" else "Approve") }
                OutlinedButton(onClick = onDeny, enabled = !view.busy, modifier = Modifier.testTag("ask-deny")
                    .semantics { contentDescription = "Deny for ${row.agentName} on ${row.serverLabel}" }) { Text("Deny") }
                if (view.masked || view.note == ASK_NO_WHOLE) OutlinedButton(onClick = onTerminal, enabled = !view.busy, modifier = Modifier.testTag("ask-terminal")) { Text("Answer in a terminal") }
            }
        }
    }
}

/** A message that nothing sends without you. Its own chat has the rest: Send, Edit and Remove. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StuckMessageCard(m: StuckMessage, now: Long, onSend: (() -> Unit)?, onOpen: () -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), color = Palette.Card,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).tapsOnlyAtRest(m.key).testTag("stuck-message")) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WaitingHead(m.agentName, m.serverLabel, m.since, now, onOpen)
            Text("Your message to ${m.agentName} needs a tap.", color = Palette.Ink, fontSize = 15.sp)
            Text("“${m.text.trim()}”", color = Palette.Muted, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            m.note?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (onSend != null) Button(onClick = onSend, modifier = Modifier.testTag("stuck-send")) { Text("Send now") }
                OutlinedButton(onClick = onOpen, modifier = Modifier.testTag("stuck-open")) { Text("Open chat") }
            }
        }
    }
}

/** What waits for a second look before it is approved: the rows exactly as they were on screen at the tap. */
internal sealed interface AskConfirm {
    data class One(val row: AskRow) : AskConfirm
    data class Several(val rows: List<AskRow>) : AskConfirm
}

@Composable
internal fun AskConfirmDialog(c: AskConfirm, onOne: (AskRow) -> Unit, onSeveral: (List<AskRow>) -> Unit, onDismiss: () -> Unit) {
    when (c) {
        is AskConfirm.One -> ConfirmActionDialog(
            title = "Approve this?", label = c.row.item.summary.ifBlank { "Run a command" },
            text = listOfNotNull(askConfirmWhy(c.row.item), "${c.row.agentName} on ${c.row.serverLabel} may run it once. Nothing is sent until you confirm.").joinToString(" "),
            refused = false, onConfirm = { onOne(c.row); onDismiss() }, onCancel = onDismiss,
        )
        is AskConfirm.Several -> AlertDialog(
            onDismissRequest = onDismiss,
            modifier = Modifier.testTag("ask-several"),
            title = { Text("Approve these ${c.rows.size}?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Each can be undone, and each may run once. Nothing is sent until you confirm.", color = Palette.Ink, fontSize = 14.sp)
                    c.rows.forEach { r -> key(r.key) {
                        Column(Modifier.testTag("ask-several-row")) {
                            Text("${r.agentName} · ${r.serverLabel}", color = Palette.Muted, fontSize = 12.sp)
                            Text(r.item.summary, color = Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(commandText(inert(r.item.command)), color = Palette.Ink, fontSize = 12.5.sp, fontFamily = Fonts.Mono)
                        }
                    } }
                }
            },
            confirmButton = { TextButton(onClick = { onSeveral(c.rows); onDismiss() }, modifier = Modifier.testTag("ask-several-confirm")) { Text("Approve ${c.rows.size}") } },
            dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("ask-several-cancel")) { Text("Cancel") } },
        )
    }
}
