package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.TmpOpenState
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.approvedAgents

/**
 * S3 New temporary pane sheet (PLAN 3.1, picker selection): the approved agents from the pinned
 * probe (excluded ones never appear), a model override only where the agent takes a launch model,
 * an optional card, and Create, which starts exactly one open through the existing VM. The default
 * agent is the live pane's agent when approved, else pi, else the first approved. Create is enabled
 * only for a selected approved agent in an explicit new-attempt state (Idle or Refused): while
 * Opening, Unknown (Check status reconciles read-only), Starting, AgentFailed, Ready or Found it
 * stays disabled and sends nothing. Ready and Found transition to the verified pane's chat and reset
 * the state so a future create works; if the pane is not yet in inventory they stay visible and
 * Open pane retries read-only. The sheet never invents a result.
 */
@Composable
internal fun NewTmpPaneDialog(vm: AppViewModel, serverId: String, serverLabel: String, onDismiss: () -> Unit) {
    LaunchedEffect(serverId) { if (vm.tmpProbeFor(serverId) !is TmpProbeResult.Supported) vm.refreshTmpProbe(serverId) }
    val probe = vm.tmpProbeFor(serverId)
    val agents = (probe as? TmpProbeResult.Supported)?.probe?.approvedAgents().orEmpty()
    val state = vm.tmpOpenStateFor(serverId)
    val currentAgent = (vm.screen as? Screen.Agent)?.paneId?.let { vm.pane(it)?.agent }
    val defaultAgent = listOfNotNull(
        currentAgent?.takeIf { n -> agents.any { it.name == n } },
        "pi".takeIf { n -> agents.any { it.name == n } },
        agents.firstOrNull()?.name,
    ).firstOrNull()
    var pickedAgent by remember(serverId) { mutableStateOf<String?>(null) }
    val agent = pickedAgent ?: defaultAgent
    var model by remember(serverId) { mutableStateOf("") }
    var card by remember(serverId) { mutableStateOf("") }
    // A model override only applies to the agent it was typed for: clear it on any agent change.
    LaunchedEffect(agent) { model = "" }
    val modelFlag = agents.firstOrNull { it.name == agent }?.modelFlag == true
    val approved = agent != null && agents.any { it.name == agent }
    val busy = state is TmpOpenState.Opening
    val writable = state is TmpOpenState.Idle || state is TmpOpenState.Refused
    val canCreate = probe is TmpProbeResult.Supported && (probe.probe.launcher) && approved && !busy && writable && vm.sessionBusy == null
    var navTick by remember(serverId) { mutableIntStateOf(0) }
    // Ready/Found: go to the chat only for a pane verified on the pinned target server (tab IDs are reused
    // across servers, and Ready also pins the exact pane ID). If no such pane is in the target server's
    // inventory yet, stay on the visible result: nothing resets, nothing dismisses, and Open pane retries.
    LaunchedEffect(state, navTick) {
        val tab = when (state) {
            is TmpOpenState.Ready -> state.tab
            is TmpOpenState.Found -> state.tab
            else -> null
        } ?: return@LaunchedEffect
        val paneId = (state as? TmpOpenState.Ready)?.pane
        val target = com.billmongan.herdrdroid.herdr.tmpNavigationTarget(vm.sessions(), serverId, tab, paneId)
        if (target != null) {
            vm.switchTo(serverId, target.pane.id)
            vm.clearTmpOpenState(serverId)
            onDismiss()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        modifier = Modifier.padding(horizontal = 16.dp),
        title = { Text("New temporary pane") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("On $serverLabel", color = Palette.Muted, fontSize = 12.sp)
                when (probe) {
                    null -> Text("Reading the server…", color = Palette.Muted, fontSize = 13.sp)
                    TmpProbeResult.Unsupported -> Text("Temporary panes are not set up on this computer.", color = Palette.Muted, fontSize = 13.sp)
                    TmpProbeResult.Unknown -> Text("Couldn't read the server just now.", color = Palette.Muted, fontSize = 13.sp)
                    is TmpProbeResult.Supported -> {
                        Text("Agent", color = Palette.Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        if (agents.isEmpty()) {
                            Text("No agent can be opened here.", color = Palette.Muted, fontSize = 13.sp)
                        } else {
                            for (a in agents) {
                                val on = a.name == agent
                                Row(
                                    Modifier.fillMaxWidth()
                                        .background(if (on) Palette.BlueSoft else Palette.Ground, RoundedCornerShape(10.dp))
                                        .clickable { pickedAgent = a.name }
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                        .testTag("tmpagent-${a.name}"),
                                ) {
                                    Text(a.name, color = Palette.Ink, fontSize = 14.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                                }
                            }
                        }
                        if (modelFlag) {
                            OutlinedTextField(
                                model, { model = it }, singleLine = true,
                                label = { Text("Model") },
                                placeholder = { Text("Default (the launcher's model)") },
                                modifier = Modifier.fillMaxWidth().testTag("tmp-model"),
                            )
                        }
                        OutlinedTextField(
                            card, { card = it }, singleLine = true,
                            label = { Text("Card (optional)") },
                            modifier = Modifier.fillMaxWidth().testTag("tmp-card"),
                        )
                        Text(statusLine(state), color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.testTag("tmp-status"))
                    }
                }
            }
        },
        confirmButton = {
            if (state is TmpOpenState.Ready || state is TmpOpenState.Found) {
                TextButton(onClick = { navTick += 1 }, modifier = Modifier.testTag("tmp-open-pane")) { Text("Open pane") }
            }
            if (state is TmpOpenState.Unknown) {
                TextButton(onClick = { vm.reconcileTmpPane(serverId) }, modifier = Modifier.testTag("tmp-reconcile")) { Text("Check status") }
            }
            Button(
                enabled = canCreate,
                onClick = { if (canCreate) vm.openTmpPane(serverId, agent!!, model.trim().ifBlank { null }, "bill", card.trim().ifBlank { "-" }) },
                modifier = Modifier.testTag("tmp-create"),
            ) { Text(if (busy) "Opening…" else "Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** One short line for the current open state, for the sheet (no invented detail). */
private fun statusLine(state: TmpOpenState): String = when (state) {
    TmpOpenState.Idle -> "Ready to open."
    TmpOpenState.Opening -> "Opening…"
    TmpOpenState.Unsupported -> "Temporary panes are not set up on this computer."
    TmpOpenState.Unknown -> "The last attempt is unsure; check status (it is never reopened automatically)."
    is TmpOpenState.Ready -> "Opened ${state.label}."
    is TmpOpenState.Starting -> "Opening ${state.label}… (still starting)"
    is TmpOpenState.AgentFailed -> "${state.label} could not start; its tab and row were kept."
    is TmpOpenState.Refused -> "Refused: ${state.why}"
    is TmpOpenState.Found -> "Opened ${state.label}."
}
