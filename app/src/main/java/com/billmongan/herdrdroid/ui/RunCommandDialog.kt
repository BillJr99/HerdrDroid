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
import com.billmongan.herdrdroid.questions.mayHaveRun
import com.billmongan.herdrdroid.questions.runChosen

private fun Pane.destination() = Redact.text("$id · ${tabLabel.ifBlank { agentName }} · $cwd")

/** Secure dialog for running a guarded shell command against [paneId] (re-checks occupant on submit). */
@Composable
internal fun RunCommandDialog(vm: AppViewModel, paneId: String, initial: String = "", at: Pane? = vm.pane(paneId), close: () -> Unit) {
    val submitted = remember { mutableStateOf(false) }
    Dialog(onDismissRequest = { if (!submitted.value) close() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            CommandForm(vm, paneId, submitted, initial, at, close)
        }
    }
}

@Composable
internal fun CommandForm(vm: AppViewModel, paneId: String, submitted: MutableState<Boolean>, initial: String = "", at: Pane? = vm.pane(paneId), close: () -> Unit) {
    val refused = remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    var selected by remember { mutableStateOf(at) }
    var expanded by remember { mutableStateOf(false) }
    var command by remember { mutableStateOf(initial) }
    val card = selected?.let { BangCard(vm.current?.id.orEmpty(), it, BangCommands.plain(command), 0) }
    val preview = BangCommands.shown(command)
    val masked = preview != command
    // What a long press put here runs only as it is shown; what you type yourself you know.
    val copyOnly = card?.runnable == false || masked && initial.isNotEmpty()
    var low by remember { mutableStateOf(false) }
    Column(Modifier.watchLow { low = it }.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!low) Text("Run a command", style = MaterialTheme.typography.titleLarge)
        val scroll = rememberScrollState()
        // A command from a message or the screen can't run while some of it is below the edge and was never in view.
        var readAll by remember { mutableStateOf(initial.isEmpty()) }
        if (scroll.maxValue != Int.MAX_VALUE && !scroll.canScrollForward && command.isNotEmpty()) LaunchedEffect(Unit) { readAll = true }
        Column(Modifier.weight(1f, fill = false).verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (low) Text("Run a command", style = MaterialTheme.typography.titleMedium)
            Box {
                OutlinedButton(onClick = { expanded = true }, enabled = !submitted.value, modifier = Modifier.testTag("command-target")) {
                    Text(selected?.destination() ?: "Choose a pane")
                }
                DropdownMenu(expanded, { expanded = false }) {
                    vm.panes.filterNot { it.stale || it.isProbe || it.agent == null }.forEach { pane ->
                        androidx.compose.runtime.key(pane.id, pane.terminalId, pane.sessionId) {
                            DropdownMenuItem(text = { Text(pane.destination()) }, onClick = {
                                selected = pane
                                expanded = false
                            }, modifier = Modifier.testTag("command-${pane.id}"))
                        }
                    }
                }
            }
            // The exact command is always shown: masking a redactable token would hide what runs.
            OutlinedTextField(command, { command = it }, enabled = !submitted.value, label = { Text("Shell command") },
                modifier = Modifier.fillMaxWidth().testTag("command-input"), minLines = 2, maxLines = 6,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii))
            if (command.isNotEmpty()) {
                if (initial.isNotEmpty()) Text("Taken off the screen. Check that the command is whole before you run it.")
                Text(card?.let { if (copyOnly) "Copy only" else "Runs in ${it.where}" } ?: "Choose a pane")
                BangCommands.warning(command)?.let { Text(it, color = Palette.OrangeInk) }
                card?.let { vm.mayHaveRun(it.pane, it.request) }?.let { Text(it, color = Palette.OrangeInk, modifier = Modifier.testTag("run-again-note")) }
                Text(commandText(preview), fontFamily = Fonts.Mono, modifier = Modifier.testTag("command-preview"))
                GapNote(preview)
                if (masked) Text(if (copyOnly) HIDDEN_PART else REDACTION_NOTICE)
                if (!BangCommands.valid(command)) Text(BangCommands.HIDDEN)
            }
        }
        if (scroll.maxValue != Int.MAX_VALUE && scroll.canScrollForward) Text("There is more. Scroll down to read the whole command.", color = Palette.OrangeInk, style = MaterialTheme.typography.bodySmall)
        if (refused.value != null) {
            Text(refused.value.orEmpty(), color = Palette.Red, style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = close, enabled = !submitted.value) { Text("Cancel") }
            if (card != null && command.isNotEmpty() && copyOnly) {
                TextButton(onClick = { copyBangCommand(context, card) }) { Text("Copy") }
            } else {
                Button(enabled = !submitted.value && card?.runnable == true && readAll,
                    modifier = Modifier.testTag("command-run"), onClick = {
                        val chosen = card ?: return@Button
                        if (submitted.value) return@Button
                        // Read the pane again here: the sheet may have been open while the pane changed.
                        if (vm.pane(chosen.paneId)?.let { chosen.sameOccupant(it) } != true)
                            refused.value = "Not run: that pane is gone or moved. Close this and open its chat again."
                        else if (vm.linkDown && !chosen.composer)
                            refused.value = "Not run: the app isn't connected, and a new terminal needs the connection."
                        else {
                            // 2.2.20: a command for the agent's own shell mode is queued like a message, and goes at once when it can.
                            submitted.value = !chosen.composer
                            vm.runChosen(chosen.pane, chosen.request, onRefused = { submitted.value = false; refused.value = it }) { close() }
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
    var read by remember(tab) { mutableIntStateOf(if (vm.bangCards.showOutput) 1 else 0) }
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
