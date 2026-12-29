package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.TmpModelCandidate
import com.billmongan.herdrdroid.herdr.TmpOpenState
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.approvedAgents
import com.billmongan.herdrdroid.herdr.heldQuotaGroups
import com.billmongan.herdrdroid.herdr.isTmpAgentHeld
import com.billmongan.herdrdroid.herdr.pickTmpFallback
import com.billmongan.herdrdroid.herdr.tmpFallbackPool
import com.billmongan.herdrdroid.herdr.tmpHeldTargets
import java.time.Instant

/** Latched selection handed once to the S5 send-mode caller so it owns the single open and send. */
internal data class TmpSendSelection(
    val agent: String,
    val model: String?,
    val card: String,
)

/**
 * S3 New temporary pane sheet (PLAN 3.1, picker selection) and S5 send-mode sheet (PLAN 3.4):
 * the approved agents from the pinned probe (excluded ones never appear), a model override only
 * where the agent takes a launch model, an optional card, and Create (or Open and send when
 * [onOpenAndSend] is provided). In create mode, Create starts one open through the VM and
 * Ready/Found transition to the verified pane's chat (or stay visible for read-only Open pane
 * retry). In send mode, Open and send latches locally and invokes [onOpenAndSend] once with the
 * normalized [TmpSendSelection] without calling `vm.openTmpPane`, and Ready/Found or cached
 * inventory never trigger [onOpenAndSend] or auto-dismiss; the caller owns the flow, outcome, and
 * dismissal while read-only Open pane / Check status recovery remains available.
 */
@Composable
internal fun NewTmpPaneDialog(
    vm: AppViewModel,
    serverId: String,
    serverLabel: String,
    sendPreview: String? = null,
    onOpenAndSend: ((TmpSendSelection) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(serverId) { if (vm.tmpProbeFor(serverId) !is TmpProbeResult.Supported) vm.refreshTmpProbe(serverId) }
    val probe = vm.tmpProbeFor(serverId)
    val agents = (probe as? TmpProbeResult.Supported)?.probe?.approvedAgents().orEmpty()
    val state = vm.tmpOpenStateFor(serverId)
    val sendMode = onOpenAndSend != null
    val currentAgent = (vm.screen as? Screen.Agent)?.paneId?.let { vm.pane(it)?.agent }
    // 2.2.20: chosen once, when the agents are known; a later reading never changes it behind the user's back.
    val defaultAgent = remember(serverId, agents.isNotEmpty()) {
        listOfNotNull(
            currentAgent?.takeIf { n -> agents.any { it.name == n } },
            "pi".takeIf { n -> agents.any { it.name == n } },
            agents.firstOrNull()?.name,
        ).firstOrNull()
    }
    var pickedAgent by remember(serverId) { mutableStateOf<String?>(null) }
    val agent = pickedAgent ?: defaultAgent
    var model by remember(serverId) { mutableStateOf("") }
    var card by remember(serverId) { mutableStateOf("") }
    var latchedSend by remember(serverId) { mutableStateOf<TmpSendSelection?>(null) }
    // dispatch-recovery-1229: opt-in ordered fallback. Off by default, so the sheet behaves exactly as
    // before. When on, a held chosen agent is never opened; the first eligible backup is offered for an
    // explicit confirmation, and only that confirmation selects it. No automatic switch and no retry.
    var fallbackOptIn by remember(serverId) { mutableStateOf(false) }
    var pendingFallback by remember(serverId) { mutableStateOf<TmpModelCandidate?>(null) }
    var fallbackNote by remember(serverId) { mutableStateOf<String?>(null) }
    var keepModelOnAgentChange by remember(serverId) { mutableStateOf(false) }
    // A model override only applies to the agent it was typed for: clear it on any agent change, except
    // the one change that carries a confirmed fallback's own model.
    LaunchedEffect(agent) {
        if (keepModelOnAgentChange) keepModelOnAgentChange = false else model = ""
        pendingFallback = null
        fallbackNote = null
    }
    // Clear a refused send-mode attempt so the user can adjust fields and retry.
    LaunchedEffect(state) { if (state is TmpOpenState.Refused) latchedSend = null }
    val modelFlag = agents.firstOrNull { it.name == agent }?.modelFlag == true
    val approved = agent != null && agents.any { it.name == agent }
    val busy = state is TmpOpenState.Opening
    val writable = state is TmpOpenState.Idle || state is TmpOpenState.Refused
    val canCreate = probe is TmpProbeResult.Supported && (probe.probe.launcher) && approved && !busy && writable && vm.sessionBusy == null
    val canOpenAndSend = canCreate && latchedSend == null
    // Use and Create can run before Compose observes a new hold or a changed probe.
    fun validateSelection(chosen: String, offer: TmpModelCandidate? = null): Boolean {
        val latest = (vm.tmpProbeFor(serverId) as? TmpProbeResult.Supported)?.probe
        val panes = if (serverId == vm.current?.id) vm.panes else vm.serverPanes[serverId]
        val approvedNow = latest?.approvedAgents().orEmpty()
        val selected = approvedNow.singleOrNull { it.name == chosen && !it.unknown }
        pendingFallback = null
        if (!vm.serverLive(serverId) || panes == null || latest?.launcher != true ||
            approvedNow != agents || selected == null || (model.isNotBlank() && selected.modelFlag != true)) {
            fallbackNote = "Server or agent details changed. Check the selection again."
            return false
        }
        val now = Instant.now()
        val targets = tmpHeldTargets(panes, now)
        val held = isTmpAgentHeld(chosen, targets)
        if (!held && offer == null) return true
        val backup = if (held) pickTmpFallback(
            tmpFallbackPool(approvedNow, chosen), approvedNow, heldQuotaGroups(panes, now), targets,
        )?.candidate else null
        if (offer != null && offer == backup) return true
        pendingFallback = backup
        fallbackNote = if (backup == null) "No eligible backup. Check the selection again." else null
        return false
    }
    var navTick by remember(serverId) { mutableIntStateOf(0) }
    // Create mode auto-navigates on verified Ready/Found; send mode never calls onOpenAndSend or
    // auto-dismisses from Ready/Found or cached inventory, while an explicit Open pane tap (navTick > 0)
    // still performs read-only navigation recovery in either mode.
    LaunchedEffect(state, navTick) {
        if (sendMode && navTick == 0) return@LaunchedEffect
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
    FieldDialog(
        onDismissRequest = onDismiss,
        title = { Text("New temporary pane") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("On $serverLabel", color = Palette.Muted, fontSize = 12.sp)
                (probe as? TmpProbeResult.Supported)?.probe?.warning?.let { Text(it, color = Palette.OrangeInk, fontSize = 12.sp) }
                if (sendMode) {
                    val locked = latchedSend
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
                            for ((a, here) in rememberSteadyRows(agents, id = { it.name })) key(a.name) {
                                val on = a.name == agent
                                Row(
                                    Modifier.fillMaxWidth()
                                        .background(if (on) Palette.BlueSoft else Palette.Ground, RoundedCornerShape(10.dp))
                                        .clickable(enabled = here && latchedSend == null) { pickedAgent = a.name; pendingFallback = null; fallbackNote = null }
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                        .testTag("tmpagent-${a.name}"),
                                ) {
                                    Text(if (here) a.name else "${a.name} (no longer available)", color = if (here) Palette.Ink else Palette.Muted, fontSize = 14.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                                }
                            }
                        }
                        // dispatch-recovery-1229: opt-in only, and create mode only. Send mode keeps its
                        // own single-open contract and never falls back.
                        if (!sendMode) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "Use an eligible backup when the chosen agent is held",
                                    color = Palette.Muted,
                                    fontSize = 12.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                Switch(
                                    checked = fallbackOptIn,
                                    onCheckedChange = {
                                        fallbackOptIn = it
                                        if (!it) { pendingFallback = null; fallbackNote = null }
                                    },
                                    modifier = Modifier.testTag("tmp-fallback-optin"),
                                )
                            }
                        }
                        if (modelFlag) {
                            OutlinedTextField(
                                model, { model = it }, singleLine = true,
                                enabled = latchedSend == null,
                                label = { Text("Model") },
                                placeholder = { Text("Default (the launcher's model)") },
                                modifier = Modifier.fillMaxWidth().testTag("tmp-model"),
                            )
                        }
                        OutlinedTextField(
                            card, { card = it }, singleLine = true,
                            enabled = latchedSend == null,
                            label = { Text("Card (optional)") },
                            modifier = Modifier.fillMaxWidth().testTag("tmp-card"),
                        )
                        // 2.2.20: the way on from an opened or unsure pane is beside the status, in room kept for it, so
                        // Cancel and Create stay where they are.
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(statusLine(state), color = Palette.Muted, fontSize = 12.sp, minLines = 3, modifier = Modifier.weight(1f).testTag("tmp-status"))
                            if (state is TmpOpenState.Ready || state is TmpOpenState.Found) {
                                TextButton(onClick = { navTick += 1 }, modifier = Modifier.testTag("tmp-open-pane")) { Text("Open pane") }
                            }
                            if (state is TmpOpenState.Unknown) {
                                TextButton(onClick = { vm.reconcileTmpPane(serverId) }, modifier = Modifier.testTag("tmp-reconcile")) { Text("Check status") }
                            }
                        }
                        // dispatch-recovery-1229: the explicit confirmation. Nothing is opened here; Use
                        // only selects the backup, and the next Create opens it once.
                        pendingFallback?.let { backup ->
                            Row(
                                Modifier.fillMaxWidth().testTag("tmp-fallback"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "${agent.orEmpty()} is held. Use ${backup.agent}${backup.model?.let { " ($it)" } ?: ""} instead?",
                                    color = Palette.OrangeInk,
                                    fontSize = 12.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = {
                                        if (pendingFallback != backup || !fallbackOptIn ||
                                            !validateSelection(agent ?: return@TextButton, backup)) return@TextButton
                                        keepModelOnAgentChange = true
                                        pickedAgent = backup.agent
                                        model = backup.model.orEmpty()
                                        pendingFallback = null
                                    },
                                    modifier = Modifier.testTag("tmp-use-fallback"),
                                ) { Text("Use ${backup.agent}") }
                                TextButton(
                                    onClick = { pendingFallback = null },
                                    modifier = Modifier.testTag("tmp-cancel-fallback"),
                                ) { Text("Cancel") }
                            }
                        }
                        fallbackNote?.let {
                            Text(it, color = Palette.OrangeInk, fontSize = 12.sp, modifier = Modifier.testTag("tmp-fallback-note"))
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (sendMode) {
                Button(
                    enabled = canOpenAndSend,
                    onClick = {
                        // Semantics activation bypasses `enabled`; re-verify the writable state and
                        // local latch at click time so Ready/Found/Unknown or rapid duplicate clicks
                        // never invoke onOpenAndSend or call vm.openTmpPane.
                        if (!canOpenAndSend || latchedSend != null) return@Button
                        val chosenAgent = agent ?: return@Button
                        val normalizedModel = if (modelFlag) model.trim().ifBlank { null } else null
                        val normalizedCard = card.trim().ifBlank { "-" }
                        val selection = TmpSendSelection(chosenAgent, normalizedModel, normalizedCard)
                        latchedSend = selection
                        onOpenAndSend?.invoke(selection)
                    },
                    modifier = Modifier.testTag("tmp-send-button"),
                ) { Text(if (busy || latchedSend != null) "Opening…" else "Open and send") }
            } else {
                Button(
                    enabled = canCreate && pendingFallback == null,
                    onClick = {
                        if (!canCreate || pendingFallback != null) return@Button
                        val chosenAgent = agent ?: return@Button
                        val currentState = vm.tmpOpenStateFor(serverId)
                        if (vm.sessionBusy != null || (currentState !is TmpOpenState.Idle && currentState !is TmpOpenState.Refused)) return@Button
                        if (fallbackOptIn && !validateSelection(chosenAgent)) return@Button
                        vm.openTmpPane(serverId, chosenAgent, model.trim().ifBlank { null }, "user", card.trim().ifBlank { "-" })
                    },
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
