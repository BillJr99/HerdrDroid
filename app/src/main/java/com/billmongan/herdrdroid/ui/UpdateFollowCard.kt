package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.UpdatePhase
import com.billmongan.herdrdroid.herdr.UpdateRun

/** 2.2.15: the card's heading for a followed update. */
internal fun updateCardTitle(run: UpdateRun): String {
    val versions = when {
        run.from != null && run.to != null -> " ${run.from} to ${run.to}"
        run.to != null -> " to ${run.to}"
        else -> ""
    }
    return when (run.phase) {
        UpdatePhase.UPDATING -> "Updating ${run.agentName}$versions"
        UpdatePhase.NEEDS_RESTART, UpdatePhase.RESTARTING -> "Restarting ${run.agentName}"
        UpdatePhase.BACK -> "${run.agentName} updated and back"
        UpdatePhase.FAILED -> "${run.agentName} update failed"
        UpdatePhase.STALLED -> "No result from the ${run.agentName} update"
        UpdatePhase.RESTART_FAILED -> "${run.agentName} did not restart"
    }
}

/**
 * 2.2.15: a followed agent update. While it runs the card says so; once it worked the app restarts the agent on its
 * own session and says when it is back. A failure, a stall or a restart that did not come back shows the exact lines
 * the pane printed, with Retry (the resume launch, so the agent offers its update again) and Open Terminal.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UpdateFollowCard(
    run: UpdateRun,
    onRetry: () -> Unit,
    onOpenTerminal: () -> Unit,
    onDismiss: () -> Unit,
) {
    val bad = run.needsYou
    Surface(shape = RoundedCornerShape(14.dp), color = Palette.Card,
        border = BorderStroke(1.5.dp, if (bad) Palette.Orange else Palette.Blue),
        modifier = Modifier.fillMaxWidth().testTag("update-follow-card")) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(updateCardTitle(run), color = if (bad) Palette.OrangeInk else Palette.Ink, fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("update-title"))
            run.note?.let { Text(it, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("update-note")) }
            if (run.phase == UpdatePhase.NEEDS_RESTART || run.phase == UpdatePhase.RESTARTING)
                Text(run.restartCommand, color = Palette.Ink, fontSize = 12.sp, fontFamily = Fonts.Mono,
                    modifier = Modifier.testTag("update-restart-command"))
            if (run.lines.isNotEmpty() && (bad || run.phase == UpdatePhase.BACK || run.phase == UpdatePhase.NEEDS_RESTART)) {
                Surface(shape = RoundedCornerShape(8.dp), color = Palette.Code, modifier = Modifier.fillMaxWidth()) {
                    Text(run.lines.joinToString("\n"), color = Palette.Ink, fontSize = 12.sp, fontFamily = Fonts.Mono,
                        softWrap = false,
                        modifier = Modifier.padding(8.dp).horizontalScroll(rememberScrollState()).testTag("update-lines"))
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (bad) {
                    Button(onClick = onRetry, modifier = Modifier.testTag("update-retry")) { Text("Retry") }
                    OutlinedButton(onClick = onOpenTerminal, modifier = Modifier.testTag("update-terminal")) { Text("Open Terminal") }
                } else if (run.phase != UpdatePhase.BACK) {
                    OutlinedButton(onClick = onOpenTerminal, modifier = Modifier.testTag("update-terminal")) { Text("Open Terminal") }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("update-dismiss")) {
                    Text(if (bad || run.phase == UpdatePhase.BACK) "Dismiss" else "Stop following")
                }
            }
        }
    }
}

/**
 * 2.2.15: an update notice in a harness's status rows. A restart-to-apply notice (the update is already installed)
 * offers Restart to update, which quits the agent with its own command and resumes its session; a notice whose update
 * runs in a shell names that command and offers Open Terminal. Not now hides this notice.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UpdateNoticeCard(
    notice: com.billmongan.herdrdroid.herdr.AgentUpdates.Notice,
    agentName: String,
    onRestart: () -> Unit,
    onOpenTerminal: () -> Unit,
    onNotNow: () -> Unit,
) {
    Surface(shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.5.dp, Palette.Orange),
        modifier = Modifier.fillMaxWidth().testTag("update-notice-card")) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (notice.restartToApply) "$agentName update ready" + (notice.to?.let { " ($it)" } ?: "")
                else "$agentName update available" + (notice.to?.let { " ($it)" } ?: ""),
                color = Palette.OrangeInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("update-notice-title"))
            Text(notice.row, color = Palette.Ink, fontSize = 12.sp, fontFamily = Fonts.Mono)
            Text(if (notice.restartToApply)
                    "Restart to update quits $agentName with its own command and starts it again on the same session."
                else "$agentName updates from a shell (${notice.shellCommand}). Open Terminal to run it when you are ready.",
                color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("update-notice-note"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (notice.restartToApply)
                    Button(onClick = onRestart, modifier = Modifier.testTag("update-notice-restart")) { Text("Restart to update") }
                else OutlinedButton(onClick = onOpenTerminal, modifier = Modifier.testTag("update-terminal")) { Text("Open Terminal") }
                TextButton(onClick = onNotNow, modifier = Modifier.testTag("update-notice-not-now")) { Text("Not now") }
            }
        }
    }
}

/** 2.2.15: the followed update of the open pane, if any; otherwise an update notice on its screen. */
@Composable
internal fun PaneUpdateCard(vm: AppViewModel, paneId: String, agent: String?, agentName: String, screenText: String,
    status: com.billmongan.herdrdroid.herdr.Status, onOpenTerminal: () -> Unit) {
    val run = vm.updateRunFor(paneId)
    if (run == null) {
        val readable = vm.paneReadProblem == null && (status == com.billmongan.herdrdroid.herdr.Status.IDLE ||
            status == com.billmongan.herdrdroid.herdr.Status.DONE)
        val notice = androidx.compose.runtime.remember(screenText, agent, readable) {
            if (readable) com.billmongan.herdrdroid.herdr.AgentUpdates.notice(agent, screenText) else null
        } ?: return
        if (vm.updateNoticeDismissed(paneId, notice)) return
        UpdateNoticeCard(notice, agentName,
            onRestart = { vm.approveUpdateNotice(paneId, notice) },
            onOpenTerminal = onOpenTerminal,
            onNotNow = { vm.dismissUpdateNotice(paneId, notice) })
        return
    }
    UpdateFollowCard(run,
        onRetry = { if (!vm.retryUpdate(paneId)) vm.flashNote("Retry needs a connected pane. Open Terminal to check it.") },
        onOpenTerminal = onOpenTerminal,
        onDismiss = { vm.dismissUpdate(paneId) })
}
