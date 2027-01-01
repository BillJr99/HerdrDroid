package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.hermes.GatewayPrompt
import com.billmongan.herdrdroid.hermes.confirmPhraseFor
import com.billmongan.herdrdroid.hermes.gatewayClarifyAnswer
import com.billmongan.herdrdroid.hermes.gatewayTypedAnswer
import com.billmongan.herdrdroid.hermes.gatewayChoiceLabel
import com.billmongan.herdrdroid.hermes.gatewayChoiceWarning
import com.billmongan.herdrdroid.questions.recommendedOf

/** The card's heading for a messaging conversation's prompt (2.2.12). */
internal fun gatewayPromptHeading(p: GatewayPrompt): String =
    if (p.isApproval) "HERMES (${p.sourceLabel.uppercase()}) WANTS TO RUN" else "HERMES (${p.sourceLabel.uppercase()}) IS ASKING"

/** Why the card can't answer [p] itself, or null when it can. */
internal fun gatewayPromptNote(p: GatewayPrompt): String? = when {
    p.generation <= 0 -> "This question can only be answered in ${p.sourceLabel}."
    p.isApproval && !p.commandWhole -> "The whole command can't be shown, so the card offers Deny only."
    !p.isApproval && p.multiSelect -> "Pick one or more, then Answer."
    else -> null
}

/**
 * 2.2.12: a prompt one of Hermes's messaging conversations (Telegram and the like) waits on, shown on
 * the Hermes pane's chat. Every approval choice Hermes offers is a button;
 * "Approve for this session" and "Always approve" open a confirmation that sends only once its phrase is
 * typed. [onAnswer] gets the choice, the typed answer (a question) and the typed phrase.
 */
@Composable
internal fun HermesGatewayCard(p: GatewayPrompt, sending: Boolean, submitted: Boolean = false, onAnswer: (choice: String, answer: String?, confirmed: String?) -> Unit) {
    var confirming by remember(p.promptId) { mutableStateOf<String?>(null) }
    var typedAnswer by rememberSaveable(p.promptId) { mutableStateOf("") }
    var kept by rememberSaveable(p.promptId) { mutableStateOf(ArrayList(listOfNotNull(recommendedOf(p.choices.filter(p::clarifyChoiceSendable))))) }
    if (submitted) return
    val picked = kept.toSet()
    val canAnswer = !p.checking && p.generation > 0 && !sending
    Surface(Modifier.pressGuarded(p.promptId, held = true), shape = RoundedCornerShape(18.dp), color = Palette.Card, border = BorderStroke(2.dp, Palette.Orange)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.Warning, contentDescription = null, tint = Palette.OrangeInk, modifier = Modifier.size(18.dp))
                Text(gatewayPromptHeading(p), color = Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            if (p.checking) Text("Checking… Waiting for a fresh read before you can answer.", color = Palette.OrangeInk, fontSize = 13.sp)
            Text("A ${p.sourceLabel} conversation of Hermes is waiting for this, not the Hermes pane.", color = Palette.Muted, fontSize = 13.sp)
            if (p.isApproval) {
                if (p.description.isNotBlank()) Text(p.description, color = Palette.Ink, fontSize = 15.sp)
                if (p.command.isNotBlank()) CodeBlock(p.command, "sh", 13f, offersRun = false)
            } else {
                Text(p.question, color = Palette.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            gatewayPromptNote(p)?.let { Text(it, color = Palette.Muted, fontSize = 13.sp) }
            if (p.isApproval) {
                p.allowedChoices.forEachIndexed { i, c ->
                    val tap: () -> Unit = { if (confirmPhraseFor(c) != null) { confirming = c } else { onAnswer(c, null, null) } }
                    if (i == 0 && c != "deny") {
                        Button(onClick = tap, enabled = canAnswer, shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Palette.Blue, contentColor = Palette.OnBlue),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text(gatewayChoiceLabel(c), textAlign = TextAlign.Center) }
                    } else {
                        OutlinedButton(onClick = tap, enabled = canAnswer, shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(gatewayChoiceLabel(c), color = if (c == "deny") Palette.OrangeInk else Palette.Ink, textAlign = TextAlign.Center)
                        }
                    }
                }
            } else {
                val offered = p.choices.filter { p.clarifyChoiceSendable(it) }
                if (p.multiSelect) {
                    offered.forEach { c ->
                        val on = c in picked
                        OutlinedButton(onClick = { kept = ArrayList(if (on) picked - c else picked + c) }, enabled = canAnswer,
                            shape = RoundedCornerShape(14.dp), border = BorderStroke(if (on) 2.dp else 1.dp, if (on) Palette.Blue else Palette.Line),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(c, color = if (on) Palette.Blue else Palette.Ink, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                                textAlign = TextAlign.Center)
                        }
                    }
                    val answer = gatewayClarifyAnswer(p, offered.filter { it in picked })
                    Button(onClick = { answer?.let { onAnswer("answer", it, null) } }, enabled = canAnswer && answer != null) { Text("Answer") }
                } else {
                    offered.forEach { c ->
                        OutlinedButton(onClick = { onAnswer("answer", c, null) }, enabled = canAnswer, shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(c, color = Palette.Ink, textAlign = TextAlign.Center) }
                    }
                }
                OutlinedTextField(value = typedAnswer, onValueChange = { typedAnswer = it },
                    placeholder = { Text("Type an answer") }, modifier = Modifier.fillMaxWidth().testTag("gateway-typed-answer"))
                val typed = gatewayTypedAnswer(p, typedAnswer)
                TextButton(onClick = { typed?.let { onAnswer("answer", it, null) } }, enabled = canAnswer && typed != null) { Text("Send typed answer") }
            }
            // The confirmation for a standing approval sits in the card itself (no dialog window), and
            // sends only once its phrase is typed.
            confirming?.let { c ->
                ApprovalConfirmation(c, p.promptId, gatewayChoiceWarning(c, p.source), canAnswer,
                    onCancel = { confirming = null }) { typed ->
                    confirming = null
                    onAnswer(c, null, typed)
                }
            }
        }
    }
}

@Composable
internal fun ApprovalConfirmation(
    c: String, request: Any?, warning: String?, canAnswer: Boolean,
    onCancel: () -> Unit, onConfirm: (String) -> Unit,
) {
    val phrase = confirmPhraseFor(c) ?: return
    var typed by remember(c, request) { mutableStateOf("") }
    Surface(shape = RoundedCornerShape(14.dp), color = Palette.OrangeSoft, border = BorderStroke(1.dp, Palette.Orange)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${gatewayChoiceLabel(c)}?", color = Palette.Ink, fontWeight = FontWeight.Bold)
            warning?.let { Text(it, color = Palette.Ink, fontSize = 14.sp) }
            Text("Type \"$phrase\" to confirm.", color = Palette.Ink, fontSize = 14.sp)
            OutlinedTextField(value = typed, onValueChange = { typed = it }, singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("gateway-confirm-phrase"))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onCancel) { Text("Cancel") }
                Button(enabled = typed.trim().lowercase() == phrase && canAnswer, onClick = {
                    onConfirm(typed)
                }) { Text("Confirm") }
            }
        }
    }
}
