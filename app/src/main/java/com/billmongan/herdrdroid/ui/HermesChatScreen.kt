package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.hermes.Ask
import com.billmongan.herdrdroid.hermes.HermesNativePromptKind
import com.billmongan.herdrdroid.hermes.HermesNativePromptStatus
import com.billmongan.herdrdroid.hermes.HermesChat
import com.billmongan.herdrdroid.hermes.HermesPhase
import com.billmongan.herdrdroid.hermes.HermesSession
import com.billmongan.herdrdroid.hermes.SubmissionState
import com.billmongan.herdrdroid.hermes.hermesSessionSourceLabel
import kotlinx.coroutines.delay
import com.billmongan.herdrdroid.transcript.rowsOf

/**
 * The live chat with Hermes through its gateway, shown inside the Hermes pane's screen when its
 * "Live chat" switch is on. It brings its own message box; the pane's keys are not used here.
 */
@Composable
fun HermesLiveChat(vm: AppViewModel, modifier: Modifier = Modifier, onReturnToPane: () -> Unit) {
    val chat = vm.hermesChat() ?: return
    DisposableEffect(chat) {
        chat.resumeExternalPolling()
        onDispose { chat.pauseExternalPolling() }
    }
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val (dot, label) = when (chat.phase) {
                HermesPhase.CONNECTING -> Palette.Muted to "Connecting to Hermes…"
                HermesPhase.OFFLINE -> Palette.OrangeInk to "Not connected"
                HermesPhase.PICKER -> Palette.Green to "Choose a conversation"
                HermesPhase.CHAT -> (if (chat.running) Palette.Blue else Palette.Green) to chat.title
            }
            Box(Modifier.size(7.dp).background(dot, CircleShape))
            Text(
                "  $label", color = Palette.Muted, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onReturnToPane) { Text("This pane") }
            if (chat.phase == HermesPhase.CHAT) {
                IconButton(onClick = { chat.showPicker() }) { Icon(Icons.Filled.Menu, contentDescription = "Conversations", tint = Palette.Ink) }
            }
            if (chat.phase == HermesPhase.CHAT || chat.phase == HermesPhase.PICKER) {
                IconButton(onClick = { chat.newChat() }) { Icon(Icons.Filled.Add, contentDescription = "New chat", tint = Palette.Ink) }
            }
        }
        chat.problem?.let { p ->
            Surface(color = Palette.OrangeSoft, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(p, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    if (chat.phase == HermesPhase.OFFLINE) TextButton(onClick = { chat.reconnect() }) { Text("Reconnect") }
                }
            }
        }
        when (chat.phase) {
            HermesPhase.CONNECTING -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Palette.Blue)
            }
            HermesPhase.OFFLINE -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Button(onClick = { chat.reconnect() }) { Text("Reconnect") }
            }
            HermesPhase.PICKER -> SessionPicker(chat, Modifier.weight(1f))
            HermesPhase.CHAT -> HermesConversation(vm, chat, Modifier.weight(1f), onReturnToPane)
        }
    }
}

@Composable
private fun SessionPicker(chat: HermesChat, modifier: Modifier) {
    LaunchedEffect(chat) {
        while (true) {
            chat.refreshSessions()
            delay(5_000)
        }
    }
    LazyColumn(
        modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { chat.newChat() },
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Palette.Blue, contentColor = Palette.OnBlue),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text("New chat with Hermes", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
            Text(
                "Recent conversations",
                color = Palette.Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 16.dp, bottom = 2.dp),
            )
        }
        if (chat.loadingSessions && chat.sessions.isEmpty()) {
            item { CircularProgressIndicator(color = Palette.Blue, modifier = Modifier.padding(24.dp)) }
        }
        items(chat.sessions, key = { it.id }) { s -> SessionCard(s) { chat.open(s) } }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

private fun ago(t: Double): String {
    if (t <= 0) return ""
    val s = (System.currentTimeMillis() / 1000.0 - t).toLong()
    return when {
        s < 60 -> "just now"
        s < 3600 -> "${s / 60}m ago"
        s < 86_400 -> "${s / 3600}h ago"
        else -> "${s / 86_400}d ago"
    }
}

@Composable
private fun SessionCard(s: HermesSession, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Palette.Card,
        border = BorderStroke(1.dp, Palette.Line),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (s.running) Box(Modifier.size(8.dp).background(Palette.Blue, CircleShape))
                Text(
                    (if (s.running) "  " else "") + s.title,
                    color = Palette.Ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                Text(ago(s.lastActive), color = Palette.Muted, fontSize = 12.sp)
            }
            if (s.preview.isNotBlank()) {
                Text(s.preview.replace('\n', ' '), color = Palette.Preview, fontSize = 13.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(listOfNotNull(hermesSessionSourceLabel(s.source), s.model).joinToString(" · "), color = Palette.Muted, fontSize = 11.5.sp)
        }
    }
}

@Composable
private fun HermesConversation(vm: AppViewModel, chat: HermesChat, modifier: Modifier, onReturnToPane: () -> Unit) {
    var message by rememberSaveable(chat.openId) { mutableStateOf("") }
    val state = rememberLazyListState()
    val rows = remember(chat.items) { rowsOf(chat.items) }
    val readOnly = chat.readOnlyReason
    val external = chat.externalSourceLabel
    val target = chat.replyTarget
    val submission = chat.currentSubmission
    val waitingToRetry = submission?.state == SubmissionState.UNCONFIRMED
    val submitting = submission?.state == SubmissionState.SENDING
    Column(modifier) {
        Box(Modifier.weight(1f).fillMaxWidth()) { ProvideAttachments(vm::attachmentBytes, vm.transfers::destination) { TranscriptChat(
            itemTimes = chat.itemTimes,
            rows = rows,
            working = chat.running,
            workingLabel = chat.status,
            agentName = "Hermes",
            pending = emptyList(),
            more = false,
            size = vm.current?.textSize ?: 13.5f,
            family = vm.readingFont.family,
            actions = if (external != null) ChatActions(onQuote = {}) else ChatActions(
                onQuote = { q -> chat.clearSendBlocked(); message = q.lines().joinToString("\n") { "> $it" } + "\n\n" },
            ),
            state = state,
            mark = vm.readMark("hermes|${vm.current?.id}|${chat.openId}", null, settled = rows.isNotEmpty(),
                cardUp = if (external == null) chat.asks.isNotEmpty() else chat.externalPrompts.isNotEmpty()),
            chatQueue = vm.hermesReceipts(chat.openId).takeIf { it.isNotEmpty() }?.let { receipts ->
                @Composable { Column { receipts.forEach { SecretReceiptRow(it) } } }
            },
            footer = {
                if (external == null) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        chat.asks.forEach { a ->
                            // 2.2.20: its own slot, so a press held while it goes never answers the next question.
                            key(a.id) {
                                when (a) {
                                    is Ask.Approval -> ApprovalCard(a, onChoice = { chat.approve(a, it) })
                                    is Ask.Clarify -> ClarifyCard(a, onSubmit = { chat.answer(a, it) }, onCancel = { chat.cancelAsk(a) })
                                }
                            }
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        chat.externalPrompts.forEach { prompt ->
                            key(prompt.target) {
                                val status = chat.nativePromptStatus(prompt.target)
                                val draft = androidx.compose.runtime.remember(prompt) { ClarifyDraft(prompt.choices) }
                                if (!status.dismissesCard()) {
                                    val enabled = status == null || status == HermesNativePromptStatus.REFUSED
                                    when (prompt.kind) {
                                        HermesNativePromptKind.APPROVAL -> ExternalHermesApproval(
                                            prompt.title, prompt.command, prompt.description, prompt.choices, enabled, status?.displayText(),
                                            actionsAvailable = chat.nativePromptActionsAvailable,
                                        ) { choice, confirmed -> chat.nativePromptAnswer(prompt.target, choice, confirmed) }
                                        HermesNativePromptKind.CLARIFY -> ExternalHermesClarify(
                                            prompt.title, prompt.description, prompt.choices, prompt.multiSelect, enabled, status?.displayText(),
                                            draft = draft, actionsAvailable = chat.nativePromptActionsAvailable,
                                        ) { response -> chat.nativePromptAnswer(prompt.target, response) }
                                    }
                                }
                            }
                        }
                        if (chat.externalPrompts.isEmpty()) {
                            chat.latestNativePromptStatus?.let { Text(it.displayText(), color = Palette.Muted); ReportButton(it.displayText()) }
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) } }
        submission?.let { pending ->
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(pending.state.label, modifier = Modifier.weight(1f), color = Palette.Muted, fontSize = 12.5.sp)
                if (waitingToRetry && target != null && chat.canRetrySubmission(target, pending.id))
                    TextButton(onClick = { chat.retrySubmission(target, pending.id) }) { Text("Retry") }
                if (!submitting && target != null)
                    TextButton(onClick = { chat.dismissSubmission(target, pending.id) }) { Text("Dismiss") }
            }
            if (pending.state in setOf(SubmissionState.UNCONFIRMED, SubmissionState.REFUSED, SubmissionState.FAILED)) {
                Text(pending.text, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    color = Palette.Muted, fontSize = 12.5.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        if (readOnly != null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                if (chat.externalStale && chat.items.isNotEmpty()) {
                    Text("Showing last seen messages (not live).", color = Palette.OrangeInk, fontSize = 12.5.sp)
                }
                Text(readOnly, color = Palette.Muted, fontSize = 13.sp)
            }
        } else if (external != null && target != null) {
            Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                Text("Replies stay with this conversation. If the original service moved on, Hermes may only reply here.",
                    color = Palette.Muted, fontSize = 12.sp)
                SendBlockedNotice(chat, message, onReturnToPane, submitting) { message = "" }
                ChatComposer(value = message, onValueChange = { message = it; chat.clearSendBlocked() },
                    placeholder = "Reply on $external", canSend = !submitting && !waitingToRetry,
                    onSend = { if (chat.send(message.trim())) message = "" })
            }
        } else Column(Modifier.padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 10.dp)) {
            SendBlockedNotice(chat, message, onReturnToPane, submitting) { message = "" }
            ChatComposer(
                value = message,
                onValueChange = { message = it; chat.clearSendBlocked() },
                placeholder = if (chat.running) "Steer Hermes while it works…" else "Message Hermes",
                canSend = !submitting && !waitingToRetry,
                onSend = { if (chat.send(message.trim())) message = "" },
                working = chat.running,
                onStop = { chat.interrupt() },
                steerLabel = "Steer",
                onAttach = { uri -> vm.attach(uri) { path -> chat.clearSendBlocked(); message = (message.trimEnd() + " " + path).trim() + " " } },
                attachBusy = vm.uploading,
                commands = chat.commands,
            )
        }
    }
}

/**
 * hd2218-chat-send-silent: a chat-view Send that did not go out must leave its reason on screen,
 * with a way forward, in both composers (this pane's conversation and an external one).
 */
@Composable
private fun SendBlockedNotice(chat: HermesChat, message: String, onReturnToPane: () -> Unit, submitting: Boolean = false, onSent: () -> Unit) {
    chat.sendBlocked?.let { reason ->
        Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text(reason, color = Palette.OrangeInk, fontSize = 13.sp)
            ReportButton(reason, known = true)
            Row {
                TextButton(onClick = { if (chat.send(message.trim())) onSent() }, enabled = !submitting) { Text("Try again") }
                TextButton(onClick = onReturnToPane) { Text("Open terminal") }
            }
        }
    }
}

internal fun HermesNativePromptStatus?.dismissesCard() = this == HermesNativePromptStatus.SENDING ||
    this == HermesNativePromptStatus.ANSWERED || this == HermesNativePromptStatus.ANSWERED_ELSEWHERE

internal fun HermesNativePromptStatus.displayText() = when (this) {
    HermesNativePromptStatus.SENDING -> "Sending answer…"
    HermesNativePromptStatus.ANSWERED -> "Answer confirmed"
    HermesNativePromptStatus.ANSWERED_ELSEWHERE -> "Answered elsewhere"
    HermesNativePromptStatus.NOT_CONFIRMED -> "Answer not confirmed. Check the original conversation."
    HermesNativePromptStatus.REFUSED -> "Hermes refused the answer."
}

private fun approvalLabel(c: String) = when (c) {
    "once" -> "Allow once"
    "session" -> "Allow for this session"
    "always" -> "Always allow"
    "deny" -> "Deny"
    else -> c.replaceFirstChar { it.uppercase() }
}

@Composable
internal fun ApprovalCard(a: Ask.Approval, onChoice: (String) -> Unit) {
    var confirming by remember(a) { mutableStateOf(false) }
    fun choose(choice: String) {
        confirming = choice == "always"
        if (!confirming) onChoice(choice)
    }
    Surface(shape = RoundedCornerShape(18.dp), color = Palette.Card, border = BorderStroke(2.dp, Palette.Orange)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.Warning, contentDescription = null, tint = Palette.OrangeInk, modifier = Modifier.size(18.dp))
                Text("HERMES WANTS TO RUN", color = Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            if (a.description.isNotBlank()) Text(a.description, color = Palette.Ink, fontSize = 15.sp)
            if (a.command.isNotBlank()) CodeBlock(a.command, "sh", 13f, offersRun = false)
            val choices = a.choices.filter { it != "deny" }
            choices.forEachIndexed { i, c ->
                if (i == 0) {
                    Button(
                        onClick = { choose(c) }, shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.Blue, contentColor = Palette.OnBlue),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text(approvalLabel(c), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
                } else {
                    OutlinedButton(onClick = { choose(c) }, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(approvalLabel(c), color = Palette.Ink, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
            TextButton(onClick = { choose("deny") }, modifier = Modifier.fillMaxWidth()) { Text("Deny", color = Palette.OrangeInk) }
            if (confirming) {
                ApprovalConfirmation("always", a, com.billmongan.herdrdroid.hermes.gatewayChoiceWarning("always", ""),
                    canAnswer = true, onCancel = { confirming = false }) {
                    confirming = false
                    onChoice("always")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClarifyCard(c: Ask.Clarify, onSubmit: (Map<String, String?>) -> Unit, onCancel: () -> Unit) {
    val answers = remember { mutableStateMapOf<String, String>() }
    Surface(shape = RoundedCornerShape(18.dp), color = Palette.Card, border = BorderStroke(2.dp, Palette.Blue)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("HERMES IS ASKING", color = Palette.Blue, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            c.questions.forEach { q ->
                Text(q.text, color = Palette.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                if (q.choices.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        q.choices.forEach { choice ->
                            ComposerChip(choice, answers[q.qid] == choice) { answers[q.qid] = choice }
                        }
                    }
                }
                OutlinedTextField(
                    value = answers[q.qid].orEmpty(),
                    onValueChange = { answers[q.qid] = it },
                    placeholder = { Text(if (q.choices.isEmpty()) "Your answer" else "Or type an answer") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            AnimatedVisibility(true) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onSubmit(c.questions.associate { it.qid to answers[it.qid] }) }) { Text("Answer") }
                    TextButton(onClick = onCancel) { Text("Skip") }
                }
            }
        }
    }
}

@Composable
internal fun SecretReceiptRow(receipt: AppViewModel.SecretReceipt) {
    Text(receipt.message, color = Palette.Ink, fontSize = 13.sp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp))
}
