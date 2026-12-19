package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.hermes.HermesNativePromptKind
import com.billmongan.herdrdroid.hermes.HermesNativePromptStatus
import com.billmongan.herdrdroid.questions.HermesPromptActivity
import com.billmongan.herdrdroid.questions.HermesPromptCard

/**
 * 2.2.12: a Hermes messaging prompt in the Questions view. A summary names only the source and the
 * kind, with Show question (the app's Hermes chat attaches to that conversation and reads it). Once
 * attached, the whole prompt shows with the same answer controls as the conversation's own view
 * ([ExternalHermesApproval], [ExternalHermesClarify]), and [answer] is the chat's reviewed answer path.
 */
@Composable
internal fun HermesQuestionCard(
    card: HermesPromptCard,
    now: Long,
    status: HermesNativePromptStatus?,
    actionsAvailable: Boolean,
    onShow: () -> Unit,
    onOpen: () -> Unit,
    /** Its number in the list, for [rememberReady]. */
    place: Int = 0,
    answer: (String, Boolean) -> Unit,
) {
    val id = card.native?.target ?: card.summary
    val ready = rememberReady(id, place)
    Surface(
        shape = RoundedCornerShape(16.dp), color = Palette.Card,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).pressGuarded(id, ready = ready).testTag("hermes-question-entry"),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AgentTile("H", Status.NEEDS_YOU, size = 30)
                Column(Modifier.weight(1f)) {
                    Text("Hermes · ${card.sourceLabel}", color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(waitedText(card.since, now), color = Palette.Muted, fontSize = 12.sp, maxLines = 1)
                }
            }
            val p = card.native
            if (p == null) {
                Text(card.summary, color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.testTag("hermes-question-summary"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onShow, modifier = Modifier.testTag("hermes-question-show")) { Text("Show question") }
                    TextButton(onClick = onOpen) { Text("Open conversation") }
                }
            } else {
                val enabled = status == null || status == HermesNativePromptStatus.REFUSED
                when (p.kind) {
                    HermesNativePromptKind.APPROVAL -> ExternalHermesApproval(
                        p.title, p.command, p.description, p.choices, enabled, status?.displayText(),
                        actionsAvailable = actionsAvailable,
                    ) { choice, confirmed -> if (ready()) answer(choice, confirmed) }
                    HermesNativePromptKind.CLARIFY -> ExternalHermesClarify(
                        p.title, p.description, p.choices, p.multiSelect, enabled, status?.displayText(),
                        actionsAvailable = actionsAvailable,
                    ) { response -> if (ready()) answer(response, false) }
                }
                TextButton(onClick = onOpen) { Text("Open conversation") }
            }
        }
    }
}

/** 2.2.12: what this phone answered in Hermes conversations, newest first; no response text. */
@Composable
internal fun HermesPromptActivityList(rows: List<HermesPromptActivity>, now: Long) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("hermes-prompt-activity"),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("ANSWERED FROM THIS PHONE", color = Palette.Muted, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
        rows.forEach { row ->
            Text("${row.text} · ${com.billmongan.herdrdroid.herdr.ago(row.at, now)}", color = Palette.Muted, fontSize = 13.sp)
        }
    }
}
