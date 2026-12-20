package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.runSheetCommand

private fun Pane.destination() = Redact.text("$id · ${tabLabel.ifBlank { agentName }} · $cwd")

/** Secure dialog for running a guarded shell command against [paneId] (re-checks occupant on submit). */
@Composable
internal fun RunCommandDialog(vm: AppViewModel, paneId: String, close: () -> Unit) {
    val submitted = remember { mutableStateOf(false) }
    Dialog(onDismissRequest = { if (!submitted.value) close() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            CommandForm(vm, paneId, submitted, close)
        }
    }
}

@Composable
internal fun CommandForm(vm: AppViewModel, paneId: String, submitted: MutableState<Boolean>, close: () -> Unit) {
    val origin = remember { vm.cardTarget(paneId) }
    val refused = remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    var selected by remember { mutableStateOf(origin?.pane ?: vm.pane(paneId).takeIf { vm.linkDown }) }
    var expanded by remember { mutableStateOf(false) }
    var command by remember { mutableStateOf("") }
    val card = selected?.let { BangCard(origin?.server.orEmpty(), it, BangCommands.plain(command), 0) }
    val preview = Redact.text(command)
    val masked = preview != command
    var low by remember { mutableStateOf(false) }
    Column(Modifier.watchLow { low = it }.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!low) Text("Run a command", style = MaterialTheme.typography.titleLarge)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (low) Text("Run a command", style = MaterialTheme.typography.titleMedium)
            Box {
                OutlinedButton(onClick = { expanded = true }, enabled = !submitted.value, modifier = Modifier.testTag("command-target")) {
                    Text(selected?.destination() ?: "Choose a pane")
                }
                DropdownMenu(expanded, { expanded = false }) {
                    vm.panes.filterNot { it.stale || it.isProbe || it.agent == null }.forEach { pane ->
                        DropdownMenuItem(text = { Text(pane.destination()) }, onClick = {
                            selected = pane
                            expanded = false
                        }, modifier = Modifier.testTag("command-${pane.id}"))
                    }
                }
            }
            // The exact command is always shown: masking a redactable token would hide what runs.
            OutlinedTextField(command, { command = it }, enabled = !submitted.value, label = { Text("Shell command") },
                modifier = Modifier.fillMaxWidth().testTag("command-input"), minLines = 2, maxLines = 6,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
            if (command.isNotEmpty()) {
                Text(card?.where ?: "Choose a pane")
                Text(preview, fontFamily = Fonts.Mono, modifier = Modifier.testTag("command-preview"))
                if (masked) Text(REDACTION_NOTICE)
                if (!BangCommands.valid(command)) Text("Copy only. Check the length and control characters.")
            }
        }
        if (refused.value != null) {
            Text(refused.value.orEmpty(), color = Palette.Red, style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = close, enabled = !submitted.value) { Text("Cancel") }
            if (card != null && command.isNotEmpty() && !card.runnable) {
                TextButton(onClick = { copyBangCommand(context, card) }) { Text("Copy") }
            } else {
                Button(enabled = !submitted.value && (origin != null || vm.linkDown) && card?.runnable == true,
                    modifier = Modifier.testTag("command-run"), onClick = {
                        // Read the pane again here: the sheet may have been open while the pane changed.
                        val fresh = vm.cardTarget(paneId)
                        // 2.2.20: with no link or behind what was sent before it, a command for the agent's own shell mode is queued like a message.
                        val bang = card?.takeIf { vm.goesBehind(it.pane) && it.composer && selected == it.pane }
                        if (!submitted.value && bang != null) {
                            if (vm.queueCommand(bang.pane, checkNotNull(bang.request.sendText))) close()
                            return@Button
                        }
                        if (!submitted.value && fresh != null && card != null &&
                            card.request.command == command && selected == card.pane
                        ) {
                            submitted.value = true
                            vm.runSheetCommand(fresh, card) { close() }
                        } else if (!submitted.value) {
                            refused.value = if (vm.linkDown) "Not run: the app isn't connected, and a new terminal needs the connection."
                            else "Not run: that pane is gone or moved. Close this and open its chat again."
                        }
                    }) { Text("Run") }
            }
        }
    }
}

/** A shell tab may not appear in the agent list. Read only the returned tab and pane on the same connection. */
@Composable
internal fun CommandOutput(vm: AppViewModel) {
    val tab = vm.bangCards.output ?: return
    if (vm.locked || vm.current?.id != tab.server) return
    var read by remember(tab) { mutableIntStateOf(0) }
    var output by remember(tab) { mutableStateOf("") }
    TextButton(onClick = { read++ }) { Text("View command tab ${tab.tab}") }
    if (read == 0) return
    LaunchedEffect(tab, read) {
        output = "Reading…"
        val h = vm.clientFor(tab.server)
        val text = runCatching {
            check(h != null && h.connectionIdentity === tab.connection)
            check(h.cardPane(tab.pane, tab.connection)?.tabId == tab.tab)
            val view = h.readStyledViewport(tab.pane, tab.connection)
            check(h.cardPane(tab.pane, tab.connection)?.tabId == tab.tab)
            Redact.text(stripAnsi(view))
        }.getOrNull()
        output = text ?: "Open tab ${tab.tab} on the computer to see its output."
    }
    AlertDialog(onDismissRequest = { read = 0 }, title = { Text("Command tab ${tab.tab}") },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        text = { Text(output, fontFamily = Fonts.Mono, modifier = Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = { read++ }) { Text("Refresh") } },
        dismissButton = { TextButton(onClick = { vm.bangCards.output = null }) { Text("Close") } })
}
