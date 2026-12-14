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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.TmpOpenState
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.approvedAgents

/** Verified target handed to the S5 send-mode caller once open + inventory match succeeds. */
internal data class TmpSendTarget(
    val agent: String,
    val model: String?,
    val card: String,
    val tabId: String,
    val paneId: String,
)

private data class PendingTmpSend(
    val agent: String,
    val model: String?,
    val card: String,
)

/**
 * S3 New temporary pane sheet (PLAN 3.1, picker selection) and S5 send-mode sheet (PLAN 3.4):
 * the approved agents from the pinned probe (excluded ones never appear), a model override only
 * where the agent takes a launch model, an optional card, and Create (or Open and send when
 * [onSend] is provided), which starts exactly one open through the existing VM. The default
 * agent is the live pane's agent when approved, else pi, else the first approved. Create / Open
 * and send is enabled only for a selected approved agent in an explicit new-attempt state
 * (Idle or Refused): while Opening, Unknown (Check status reconciles read-only), Starting,
 * AgentFailed, Ready or Found it stays disabled and sends nothing. Ready and Found transition
 * to the verified pane's chat (or invoke [onSend] once with the latched selection and verified
 * tab/pane IDs) and reset the state so a future open works; if the pane is not yet in inventory
 * they stay visible and Open pane retries read-only. The sheet never invents a result.
 */
@Composable
internal fun NewTmpPaneDialog(
    vm: AppViewModel,
    serverId: String,
    serverLabel: String,
    sendPreview: String? = null,
    onSend: ((TmpSendTarget) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(serverId) { if (vm.tmpProbeFor(serverId) !is TmpProbeResult.Supported) vm.refreshTmpProbe(serverId) }
    val probe = vm.tmpProbeFor(serverId)
    val agents = (probe as? TmpProbeResult.Supported)?.probe?.approvedAgents().orEmpty()
    val state = vm.tmpOpenStateFor(serverId)
    val sendMode = onSend != null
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
    var pendingSend by remember(serverId) { mutableStateOf<PendingTmpSend?>(null) }
    var sendDelivered by remember(serverId) { mutableStateOf(false) }
    // A model override only applies to the agent it was typed for: clear it on any agent change.
    LaunchedEffect(agent) { model = "" }
    // Clear a refused send-mode attempt so the user can adjust fields and retry.
    LaunchedEffect(state) { if (state is TmpOpenState.Refused) pendingSend = null }
    val modelFlag = agents.firstOrNull { it.name == agent }?.modelFlag == true
    val approved = agent != null && agents.any { it.name == agent }
    val busy = state is TmpOpenState.Opening
    val writable = state is TmpOpenState.Idle || state is TmpOpenState.Refused
    val canCreate = probe is TmpProbeResult.Supported && (probe.probe.launcher) && approved && !busy && writable && vm.sessionBusy == null
    val canOpenAndSend = canCreate && pendingSend == null && !sendDelivered
    val sessionsForSend = if (sendMode && pendingSend != null) vm.sessions() else null
    var navTick by remember(serverId) { mutableIntStateOf(0) }
    // Ready/Found: go to the chat (or hand off to onSend in send mode) only for a pane verified on
    // the pinned target server (tab IDs are reused across servers, and Ready also pins the exact
    // pane ID). If no such pane is in the target server's inventory yet, stay on the visible result:
    // nothing resets, nothing dismisses, and Open pane retries (send mode also retries automatically
    // when vm.sessions() updates).
    LaunchedEffect(state, navTick, sessionsForSend) {
        val tab = when (state) {
            is TmpOpenState.Ready -> state.tab
            is TmpOpenState.Found -> state.tab
            else -> null
        } ?: return@LaunchedEffect
        val paneId = (state as? TmpOpenState.Ready)?.pane
        val sessions = sessionsForSend ?: vm.sessions()
        val target = com.billmongan.herdrdroid.herdr.tmpNavigationTarget(sessions, serverId, tab, paneId)
        if (target != null) {
            if (onSend != null) {
                val pending = pendingSend ?: return@LaunchedEffect
                if (sendDelivered) return@LaunchedEffect
                sendDelivered = true
                onSend(TmpSendTarget(pending.agent, pending.model, pending.card, tab, target.pane.id))
                vm.clearTmpOpenState(serverId)
                onDismiss()
            } else {
                vm.switchTo(serverId, target.pane.id)
                vm.clearTmpOpenState(serverId)
                onDismiss()
            }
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
                (probe as? TmpProbeResult.Supported)?.probe?.warning?.let { Text(it, color = Palette.OrangeInk, fontSize = 12.sp) }
                if (sendMode) {
                    val locked = pendingSend
                    val shownAgent = locked?.agent ?: agent.orEmpty()
                    val shownModel = if (locked != null) locked.model else if (modelFlag) model.trim().ifBlank { null } else null
                    val shownCard = locked?.card ?: card.trim().ifBlank { "-" }
                    Column(
                        modifier = Modifier.fillMaxWidth()
                            .background(Palette.Ground, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .testTag("tmp-send-preview"),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        val previewText = sendPreview?.trim().orEmpty()
                        if (previewText.isNotEmpty()) {
                            Text(
                                previewText.lineSequence().take(3).joinToString("\n"),
                                color = Palette.Ink,
                                fontSize = 12.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("tmp-send-message"),
                            )
                        }
                        Text("Agent: $shownAgent", color = Palette.Muted, fontSize = 12.sp, maxLines = 1)
                        Text("Model: ${shownModel ?: "Default"}", color = Palette.Muted, fontSize = 12.sp, maxLines = 1)
                        Text("Card: $shownCard", color = Palette.Muted, fontSize = 12.sp, maxLines = 1)
                    }
                }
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
                                        .clickable(enabled = pendingSend == null) { pickedAgent = a.name }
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
                                enabled = pendingSend == null,
                                label = { Text("Model") },
                                placeholder = { Text("Default (the launcher's model)") },
                                modifier = Modifier.fillMaxWidth().testTag("tmp-model"),
                            )
                        }
                        OutlinedTextField(
                            card, { card = it }, singleLine = true,
                            enabled = pendingSend == null,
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
            if (sendMode) {
                Button(
                    enabled = canOpenAndSend,
                    onClick = {
                        // Semantics activation bypasses `enabled`; re-verify the writable state
                        // at click time so Ready/Found/Unknown never latch or open from here.
                        if (!canOpenAndSend || pendingSend != null || sendDelivered) return@Button
                        val chosenAgent = agent ?: return@Button
                        val normalizedModel = if (modelFlag) model.trim().ifBlank { null } else null
                        val normalizedCard = card.trim().ifBlank { "-" }
                        pendingSend = PendingTmpSend(chosenAgent, normalizedModel, normalizedCard)
                        vm.openTmpPane(serverId, chosenAgent, normalizedModel, "bill", normalizedCard)
                    },
                    modifier = Modifier.testTag("tmp-send-button"),
                ) { Text(if (busy || pendingSend != null) "Opening…" else "Open and send") }
            } else {
                Button(
                    enabled = canCreate,
                    onClick = { if (canCreate) vm.openTmpPane(serverId, agent!!, model.trim().ifBlank { null }, "bill", card.trim().ifBlank { "-" }) },
                    modifier = Modifier.testTag("tmp-create"),
                ) { Text(if (busy) "Opening…" else "Create") }
            }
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
