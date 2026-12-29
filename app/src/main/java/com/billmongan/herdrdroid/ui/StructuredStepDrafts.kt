package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.StructuredStepDraftRow
import com.billmongan.herdrdroid.saveStructuredStepDraft
import com.billmongan.herdrdroid.sendStructuredStepDraft
import com.billmongan.herdrdroid.pruneStructuredStepDrafts
import com.billmongan.herdrdroid.structuredStepDraftRows
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt

/**
 * 2.3.10: the later steps of this pane's structured call, drawn under its live card. A choice tapped
 * here is kept locally; it goes only when the live dialog reaches that step and the user taps
 * "Send drafted answer". Nothing is typed or sent from this section by itself.
 */
@Composable
internal fun StructuredStepDrafts(
    vm: AppViewModel,
    serverId: String?,
    paneId: String,
    prompt: Prompt?,
    target: AppViewModel.CardTarget?,
    onNote: (String) -> Unit,
) {
    val rows = vm.structuredStepDraftRows(serverId, paneId, prompt).filter { !it.live || it.draft != null }
    LaunchedEffect(serverId, paneId, prompt) { vm.pruneStructuredStepDrafts(serverId, paneId) }
    StructuredStepDraftList(
        rows,
        onSave = { row, choice -> vm.saveStructuredStepDraft(row.identity, choice) },
        onSend = { row -> vm.sendStructuredStepDraft(serverId, paneId, row.identity, prompt, target) { onNote(it) } },
    )
}

/** The list itself, separate from the view model so a screen test can supply its rows. */
@Composable
internal fun StructuredStepDraftList(
    rows: List<StructuredStepDraftRow>,
    onSave: (StructuredStepDraftRow, Choice) -> Unit,
    onSend: (StructuredStepDraftRow) -> Unit,
) {
    if (rows.isEmpty()) return
    Column(Modifier.fillMaxWidth().testTag("structured-step-drafts"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Later in this question", color = Palette.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        rows.forEach { row -> key(row.identity) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Palette.Card,
                modifier = Modifier.fillMaxWidth().testTag("step-draft-${row.identity.step}"),
            ) {
                Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(row.question, color = Palette.Ink, fontSize = 14.sp)
                    if (row.live) {
                        Text("This step is on screen now.", color = Palette.Blue, fontSize = 12.sp)
                        TextButton(
                            onClick = { onSend(row) },
                            modifier = Modifier.testTag("send-step-draft-${row.identity.step}"),
                        ) { Text("Send drafted answer") }
                    } else {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.options.forEach { choice -> key(choice) {
                                OutlinedButton(
                                    onClick = { onSave(row, choice) },
                                    modifier = Modifier.testTag("draft-step-${row.identity.step}-${choice.label}"),
                                ) { Text(choice.label, fontSize = 13.sp, maxLines = 1) }
                            }}
                        }
                        row.draft?.let { Text("Draft saved: ${it.choice.label}", color = Palette.Green, fontSize = 12.sp) }
                    }
                }
            }
        }}
    }
}
