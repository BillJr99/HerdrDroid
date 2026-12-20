package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.AgentExit
import com.billmongan.herdrdroid.herdr.codexFooterWarningText
import com.billmongan.herdrdroid.herdr.resumeLaunch

@Composable
internal fun PaneWarningCards(
    review: AppViewModel.PaneWarningReview,
    onClose: () -> Unit,
    onTerminal: () -> Unit,
    onCopy: (String) -> Unit,
    onDismiss: (String) -> Unit,
    onDiagnose: () -> Unit,
    onRestart: (String) -> Unit,
    onGuidance: (String) -> Unit = {},
    onAction: (String) -> Unit = {},
    onCancelQueued: () -> Unit = {},
    /** 2.2.20: Hide warnings; hides the badge and the card at once, even while a read waits. */
    onHide: (() -> Unit)? = null,
    /** 2.2.20: Try again after a bounded wait gave up. */
    onRetry: (() -> Unit)? = null,
) {
    val height = LocalConfiguration.current.screenHeightDp.dp
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).heightIn(max = height * 0.42f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Warnings", Modifier.weight(1f), color = Palette.Ink, fontWeight = FontWeight.SemiBold)
            TextButton(onClick = onHide ?: onClose, enabled = !review.dispatchingAction) {
                Text(if (onHide != null) "Hide warnings" else "Close warnings")
            }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // 2.2.13: what the footer says shows at once, even while the full text waits for the pane to be idle.
            if (review.temporary) Text("Startup warnings from a temporary Codex pane. The busy session may have different warnings.",
                color = Palette.Muted, modifier = Modifier.testTag("warning-temporary"))
            review.summary?.takeIf { review.loading || review.retry }?.let { Text(it, fontSize = 14.sp, color = Palette.Ink, modifier = Modifier.testTag("warning-summary")) }
            if (review.loading) Text(if (review.waitingForIdle) "The pane is working. The warning details open when it is idle."
                else "Reading warnings…", color = Palette.Muted, modifier = Modifier.testTag("warning-loading"))
            review.queuedAction?.let {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Queued: sends when the pane is idle.", Modifier.weight(1f).testTag("warning-queued"), color = Palette.Muted)
                    TextButton(onClick = onCancelQueued) { Text("Cancel") }
                }
            }
            if (review.dispatchingAction) Text("Sending warning action…", color = Palette.Muted)
            review.issue?.let { issue ->
                Text(issue, color = Palette.OrangeInk)
                TextButton(onClick = onTerminal) { Text("Show in terminal") }
            }
            // 2.2.20: a wait that gave up offers a retry, so Show warnings is never a dead end.
            if (review.retry && onRetry != null) {
                TextButton(onClick = onRetry) { Text("Try again") }
            }
            if (!review.loading && review.issue == null && review.warnings.isEmpty()) {
                Text("No new warnings", color = Palette.Muted)
            }
            review.warnings.forEach { warning ->
                // 2.2.20: its own slot, so a press held while a warning goes never acts on the next one.
                key(warning.text) {
                    Surface(shape = RoundedCornerShape(12.dp), color = Palette.Card,
                        border = BorderStroke(1.dp, Palette.OrangeEdge)) {
                        Column(Modifier.fillMaxWidth().padding(10.dp)) {
                            Text(warning.text, fontSize = 14.sp, color = Palette.Ink)
                            if (!warning.canSubmitAction && !review.temporary)
                                TextButton(onClick = onTerminal) { Text("Show in terminal") }
                            Row {
                                TextButton(onClick = { onCopy(warning.text) }) { Text("Copy text") }
                                TextButton(onClick = { onDismiss(warning.text) },
                                    enabled = !review.dispatchingAction && review.queuedAction == null) { Text("Dismiss") }
                            }
                            if (warning.actionLabel != null && warning.actionGuidance != null) {
                                TextButton(enabled = !review.dispatchingAction && review.queuedAction == null, onClick = {
                                    if (warning.canSubmitAction) onAction(warning.text) else onGuidance(warning.actionGuidance)
                                }) { Text(warning.actionLabel) }
                            }
                            if (warning.canDiagnose) {
                                TextButton(onClick = onDiagnose) { Text("Run codex doctor") }
                                TextButton(onClick = { onRestart(warning.text) }) { Text("Restart pane") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PaneWarningSummaryCard(
    count: Int,
    onViewWarnings: () -> Unit,
    onTerminal: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Palette.Card,
        border = BorderStroke(1.dp, Palette.OrangeEdge),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("pane-warning-summary-card"),
    ) {
        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(codexFooterWarningText(count), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Palette.Ink)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onViewWarnings) { Text("View warnings") }
                TextButton(onClick = onTerminal) { Text("Show in terminal") }
            }
        }
    }
}

/**
 * 2.2.17: an agent that quit and left a shell in its pane. One tap sends that agent's own resume launch at the
 * shell prompt (never the user's words); where the app has no resume launch for the agent, it says so instead.
 */
@Composable
internal fun AgentExitCard(exit: AgentExit, note: String?, paneId: String? = null, onRestart: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Palette.Card,
        border = BorderStroke(1.dp, Palette.OrangeEdge),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("agent-not-running"),
    ) {
        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("agent not running", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Palette.OrangeInk)
            Text("${exit.agentName} quit to a shell.", fontSize = 14.sp, color = Palette.Ink)
            if (note != null) Text(note, fontSize = 13.sp, color = Palette.OrangeInk)
            if (resumeLaunch(exit.agent, exit.sessionId) != null) {
                // Latch the tap: once tapped, stay disabled until this card leaves (the agent returns
                // or the pane changes). Re-enabling on the note flip let a second tap send a second launch.
                var tapped by remember(paneId, exit.agent, exit.sessionId) { mutableStateOf(false) }
                TextButton(
                    onClick = { tapped = true; onRestart() },
                    enabled = !tapped && (note == null || !note.startsWith("Restarting")),
                ) { Text("Restart") }
            }
        }
    }
}

@Composable
internal fun WarningRestartDialog(onConfirm: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Restart pane?") },
        text = { Text("This opens Terminal so you can restart the session when ready.") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Continue in terminal") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
