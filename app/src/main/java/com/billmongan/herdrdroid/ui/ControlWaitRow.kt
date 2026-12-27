package com.billmongan.herdrdroid.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.PaneControlState
import com.billmongan.herdrdroid.askControlNow
import com.billmongan.herdrdroid.canStopFor
import com.billmongan.herdrdroid.cancelControlWait
import com.billmongan.herdrdroid.confirmControlNow
import com.billmongan.herdrdroid.confirmGoOn
import com.billmongan.herdrdroid.controlRowNote
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneControl
import com.billmongan.herdrdroid.herdr.PaneControls
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.takesWhileWorking
import com.billmongan.herdrdroid.stopAskText

/** 2.2.33: what a dialog says about a choice made now while [pane] is busy; null when it is idle. */
internal fun controlBusyNote(pane: Pane, status: Status, control: PaneControl, command: String? = null): String? = when {
    status == Status.IDLE || status == Status.DONE -> null
    status == Status.NEEDS_YOU -> "${pane.agentName} is waiting for an answer. What you pick is applied after that."
    takesWhileWorking(pane.agent, control, command) -> "${pane.agentName} is working. What you pick is applied now, and its turn goes on." +
        // A mode whose way can pass Claude's Bypass or Vibe's Auto approve waits for the turn instead.
        if (control == PaneControl.MODE && PaneControls.modes(pane.agent)?.let { s -> s.crossesApproveAll || s.cycle?.contains("bypass") == true } == true)
            " A mode it can only reach past one that approves everything waits until it is done." else ""
    else -> "${pane.agentName} is working. What you pick waits until it is done, or use Send now on the waiting row."
}

/** 2.2.33: a mode, thinking, model or session change that waits for its pane, with Send now while a turn is in its way. */
@Composable
internal fun ControlWaitRow(vm: AppViewModel, paneId: String, row: PaneControlState.ControlRow) {
    val stops = vm.canStopFor(row, paneId)
    PendingMessageRow(
        title = if (vm.linkDown) WAITING_TO_CONNECT else "Waiting", text = row.what, note = vm.controlRowNote(row),
        onRemove = { vm.cancelControlWait(row.key) },
        sendLabel = "Send now".takeIf { stops }, onSend = { vm.askControlNow(row, paneId) }.takeIf { stops },
        forceSendMenu = true, menuSendLabel = "Send now",
    )
}

/** 2.2.33: the question before a turn is ended for a waiting change, and the offer to go on after it. */
@Composable
internal fun ControlStopDialogs(vm: AppViewModel, paneId: String) {
    vm.controls.stopAsk?.takeIf { it.pane.id == paneId && it.server == vm.current?.id }?.let { ask ->
        AlertDialog(
            onDismissRequest = { vm.controls.stopAsk = null },
            title = { Text("Stop ${ask.pane.agentName} now?") },
            text = { Text(stopAskText(ask.pane.agentName), color = Palette.Ink) },
            confirmButton = { TextButton(onClick = { vm.confirmControlNow() }) { Text("Stop and change") } },
            dismissButton = { TextButton(onClick = { vm.controls.stopAsk = null }) { Text("Keep waiting") } },
        )
    }
    vm.controls.goOn?.takeIf { it.pane.id == paneId && it.server == vm.current?.id }?.let { g ->
        AlertDialog(
            onDismissRequest = { vm.controls.goOn = null },
            title = { Text("Tell ${g.pane.agentName} to go on?") },
            text = { Text("${g.pane.agentName} was stopped for \"${g.what}\". It does nothing until you write to it.", color = Palette.Ink) },
            confirmButton = { TextButton(onClick = { vm.confirmGoOn() }) { Text("Go on") } },
            dismissButton = { TextButton(onClick = { vm.controls.goOn = null }) { Text("Not now") } },
        )
    }
}
