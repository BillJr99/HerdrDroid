package com.billmongan.herdrdroid.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.HermesPromptActivity
import com.billmongan.herdrdroid.questions.HermesPromptCard
import com.billmongan.herdrdroid.questions.QuestionEntry
import kotlinx.coroutines.delay

/*
 * 2.2.8 (Bill, 2026-11-24): the Questions view, opened from the drawer's Questions item. Every open
 * question or approval on the servers the app can see, oldest waiting first, grouped by server, each
 * with the answers its pane's own card shows ([PromptCard]), sent through the same checks.
 */

/** The drawer's Questions item and its waiting count. */
@Composable
internal fun QuestionsDrawerItem(count: Int, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(if (selected) Palette.BlueSoft else Palette.Ground)
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp)
            .testTag("drawer-questions")
            .semantics { contentDescription = if (count == 0) "Questions, none open" else "Questions, $count open" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Questions", color = Palette.Ink, fontSize = 15.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.weight(1f))
        if (count > 0) Text(
            count.toString(), color = Palette.OnBlue, fontSize = 12.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.testTag("drawer-questions-badge").background(Palette.OrangeInk, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

/** "first seen 4m ago", "first seen just now": since the app first saw the question waiting. */
internal fun waitedText(since: Long, now: Long): String = "first seen " + com.billmongan.herdrdroid.herdr.ago(since, now)

/** Why an entry with a question can't be answered from here, or null when it can. */
internal fun cannotAnswerWhy(e: QuestionEntry): String? = when {
    e.state != EntryState.READY -> null
    !e.source.current -> "On ${e.source.serverLabel}, which isn't the server open now. Open the pane to answer it there."
    e.target == null -> "The app couldn't bind this question to its pane. Open the pane to answer it."
    else -> null
}

@Composable
fun QuestionsScreen(vm: AppViewModel) {
    val feed = vm.questionsFeed
    val front = vm.inFront
    DisposableEffect(front) {
        if (front) vm.questionsShown() else vm.questionsHidden()
        onDispose { vm.questionsHidden() }
    }
    // Live: any change in the lists the app keeps (the status push, the watcher) is a round now.
    val sessions = vm.sessions()
    // The occupant's whole identity too, so another agent or session in a pane shows at once.
    val signature = sessions.joinToString("\n") { s -> with(s.pane) {
        "${s.server.id}|$id|${s.status}|$agent|$terminalId|$sessionId|$tabId|$workspaceId|$cwd|$isProbe"
    } }
    LaunchedEffect(signature) { feed.poke() }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(15_000) } }
    BackHandler(enabled = !vm.drawerOpen) { vm.goHome() }
    var typing by remember { mutableStateOf<TypedAnswer?>(null) }
    // Hidden (the app went behind): the list, its targets and holds are forgotten, so the typed-answer box goes too.
    LaunchedEffect(front) { if (!front) typing = null }
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.drawerOpen = true }) { Icon(Icons.Filled.Menu, contentDescription = "All agents", tint = Palette.Ink) }
            Text("Questions", color = Palette.Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 10.dp).weight(1f))
            IconButton(onClick = { feed.poke() }) { Icon(Icons.Filled.Refresh, contentDescription = "Refresh questions", tint = Palette.Ink) }
        }
        vm.notice?.let { ErrorBanner(it) { vm.notice = null } }
        QuestionsList(
            entries = vm.visibleQuestions(), now = now,
            sending = { it.source.current && vm.answerInFlight(it.source.pane.id) },
            scanningTallAsk = { vm.isScanningTallAsk(it.source.serverId, it.source.pane.id) },
            onScanTallAsk = { vm.scanTallClaudeAskForQuestion(it) },
            onOpen = { e -> vm.drawerOpen = false; vm.switchTo(e.source.serverId, e.source.pane.id) },
            onPress = { e, down -> if (down) feed.holdPress(e.key) else feed.releasePress(e.key) },
            onChoice = { e, p, c ->
                val t = e.target as? AppViewModel.CardTarget
                vm.answerChoice(e.source.pane.id, p, c, target = t, feedback = { feed.note(e.key, vm.questionsRefusal(t, it)) })
                feed.poke()
            },
            onKey = { e, p, k ->
                val label = "Pressed " + when (k) { "esc" -> "Esc"; "tab" -> "Tab"; "shift+tab" -> "Shift+Tab"; "ctrl+c" -> "Ctrl+C"; else -> k }
                val t = e.target as? AppViewModel.CardTarget
                vm.answerCardKey(t, p, k, label, feedback = { feed.note(e.key, vm.questionsRefusal(t, it)) })
                feed.poke()
            },
            onType = { e, p, c -> typing = TypedAnswer(e, p, c) },
            gateway = vm.additionalGatewayPrompts, gatewaySending = vm.hermesGatewayAnswering != null,
            onGateway = { g, choice, answer, confirmed -> vm.answerHermesGatewayPrompt(g, choice, answer, confirmed) },
            hermes = vm.hermesPromptCards,
            hermesActivity = vm.hermesPromptActivity,
            hermesCard = { card ->
                // Answers go only through the app's chat attached to this conversation (bridge check, mark tokens, confirms).
                val chat = card.native?.let { vm.existingHermesChat() }?.takeIf { it.externalSession?.id == card.session.id }
                HermesQuestionCard(
                    card.takeIf { chat != null } ?: card.copy(native = null), now,
                    status = card.native?.let { p -> chat?.nativePromptStatus(p.target) },
                    actionsAvailable = chat?.nativePromptActionsAvailable == true,
                    onShow = { vm.loadHermesPrompt(card) },
                    onOpen = { vm.openHermesConversation(card.session) },
                ) { value, confirmed -> card.native?.let { p -> chat?.nativePromptAnswer(p.target, value, confirmed) } }
            },
        )
    }
    vm.approveAllPending?.takeIf {
        front && it.serverId == vm.current?.id && it.target?.questionsVisit?.let { visit -> visit >= 0 } == true
    }?.let { ApproveAllDialog(vm, it, it.target?.pane?.agentName) }
    val typingProbe = typing?.entry?.source?.let { vm.probePane(it.serverId, it.pane.id) } == true
    LaunchedEffect(typingProbe) { if (typingProbe) typing = null }
    typing?.takeUnless { typingProbe }?.let { t ->
        // Held while the box is on screen, and released however it leaves (sent, cancelled, or the view closed).
        DisposableEffect(t) {
            feed.holdTyping(t.entry.key)
            onDispose { feed.releaseTyping(t.entry.key) }
        }
        var problem by remember(t) { mutableStateOf<String?>(null) }
        TypedAnswerDialog(
            t, sending = vm.answerInFlight(t.entry.source.pane.id), problem = problem,
            onDismiss = { typing = null },
            onSend = { text ->
                problem = null
                val target = t.entry.target as? AppViewModel.CardTarget
                vm.answerTyped(target, t.prompt, t.choice, text, feedback = {
                    // Why it wasn't sent (or that it may have been) shows in the box and on the entry.
                    val why = vm.questionsRefusal(target, it)
                    problem = why
                    feed.note(t.entry.key, why)
                }) {
                    if (typing === t) typing = null
                }
            },
        )
    }
}

internal data class TypedAnswer(val entry: QuestionEntry, val prompt: Prompt, val choice: Choice?)

@Composable
private fun TypedAnswerDialog(t: TypedAnswer, sending: Boolean, problem: String?, onDismiss: () -> Unit, onSend: (String) -> Unit) {
    var text by remember(t) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Answer ${sessionName(t.entry.source.pane)}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                t.choice?.let { Text("Through “${it.label}”", color = Palette.Muted, fontSize = 13.sp) }
                OutlinedTextField(text, { text = it }, modifier = Modifier.fillMaxWidth().testTag("questions-typed"), minLines = 2)
                problem?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("questions-typed-problem")) }
            }
        },
        confirmButton = { TextButton(enabled = !sending && text.isNotBlank(), onClick = { onSend(text.trim()) }) { Text(if (sending) "Sending…" else "Send") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The list itself, grouped by server; stateless, for the tests. */
@Composable
internal fun QuestionsList(
    entries: List<QuestionEntry>,
    now: Long,
    sending: (QuestionEntry) -> Boolean,
    scanningTallAsk: (QuestionEntry) -> Boolean = { false },
    onScanTallAsk: ((QuestionEntry) -> Unit)? = null,
    onOpen: (QuestionEntry) -> Unit,
    onPress: (QuestionEntry, Boolean) -> Unit,
    onChoice: (QuestionEntry, Prompt, Choice) -> Unit,
    onKey: (QuestionEntry, Prompt, String) -> Unit,
    onType: (QuestionEntry, Prompt, Choice?) -> Unit,
    /**
     * 2.2.12 (Bill: every agent's questions here too): the prompts Hermes's messaging conversations wait
     * on, one card each, answered as on the Hermes pane ([HermesGatewayCard]); gone once the gateway
     * settles them.
     */
    gateway: List<com.billmongan.herdrdroid.hermes.GatewayPrompt> = emptyList(),
    gatewaySending: Boolean = false,
    onGateway: (com.billmongan.herdrdroid.hermes.GatewayPrompt, String, String?, String?) -> Unit = { _, _, _, _ -> },
    /** 2.2.12: Hermes messaging prompts on the open server, each drawn by [hermesCard]. */
    hermes: List<HermesPromptCard> = emptyList(),
    hermesActivity: List<HermesPromptActivity> = emptyList(),
    hermesCard: @Composable (HermesPromptCard) -> Unit = {},
) {
    if (entries.isEmpty() && hermes.isEmpty() && gateway.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("No open questions", color = Palette.Muted, fontSize = 16.sp, modifier = Modifier.testTag("questions-empty"))
            if (hermesActivity.isNotEmpty()) HermesPromptActivityList(hermesActivity, now)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize().testTag("questions-list"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (gateway.isNotEmpty()) {
            if (hermes.isEmpty()) item(key = "h:hermes-gateway") {
                Text("HERMES CONVERSATIONS", color = Palette.Muted, fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 16.dp, top = 8.dp))
            }
            items(gateway, key = { "g:${it.sessionId}:${it.promptId}" }) { g ->
                Box(Modifier.padding(horizontal = 12.dp)) {
                    HermesGatewayCard(g, sending = gatewaySending) { choice, answer, confirmed -> onGateway(g, choice, answer, confirmed) }
                }
            }
        }
        if (hermes.isNotEmpty()) {
            item(key = "hermes-header") {
                Text("HERMES CONVERSATIONS", color = Palette.Muted, fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 16.dp, top = 8.dp))
            }
            items(hermes, key = { "hermes:" + it.id }) { hermesCard(it) }
        }
        if (hermesActivity.isNotEmpty()) item(key = "hermes-activity") { HermesPromptActivityList(hermesActivity, now) }
        val groups = entries.groupBy { it.source.serverId }
        for ((serverId, rows) in groups) {
            item(key = "h:$serverId") {
                Text(rows.first().source.serverLabel.uppercase(), color = Palette.Muted, fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 16.dp, top = 8.dp))
            }
            items(rows, key = { it.key }) { e ->
                QuestionEntryCard(e, now, sending(e), scanningTallAsk = scanningTallAsk(e),
                    onScanTallAsk = if (onScanTallAsk != null) ({ onScanTallAsk(e) }) else null,
                    onOpen = { onOpen(e) }, onPress = { onPress(e, it) },
                    onChoice = { p, c -> onChoice(e, p, c) }, onKey = { p, k -> onKey(e, p, k) }, onType = { p, c -> onType(e, p, c) })
            }
        }
    }
}

@Composable
private fun QuestionEntryCard(
    e: QuestionEntry, now: Long, sending: Boolean,
    scanningTallAsk: Boolean = false,
    onScanTallAsk: (() -> Unit)? = null,
    onOpen: () -> Unit, onPress: (Boolean) -> Unit,
    onChoice: (Prompt, Choice) -> Unit, onKey: (Prompt, String) -> Unit, onType: (Prompt, Choice?) -> Unit,
) {
    val pane = e.source.pane
    var expanded by remember(e.key, e.since) { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(16.dp), color = Palette.Card,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("question-entry")
            // Held still while a finger is on it: the list doesn't re-read, reorder or remove it.
            .pointerInput(e.key) {
                awaitPointerEventScope {
                    while (true) {
                        val down = awaitPointerEvent(PointerEventPass.Initial)
                        if (down.changes.none { it.pressed }) continue
                        onPress(true)
                        // Released when the press ends, and also when the gesture is cancelled or the entry leaves.
                        try {
                            do { val ev = awaitPointerEvent(PointerEventPass.Initial) } while (ev.changes.any { it.pressed })
                        } finally {
                            onPress(false)
                        }
                    }
                }
            },
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AgentTile(pane.initial, if (e.state == EntryState.ANSWERED) Status.IDLE else Status.NEEDS_YOU, size = 30)
                Column(Modifier.weight(1f).clickable(onClick = onOpen).semantics { contentDescription = "Open ${sessionName(pane)} on ${e.source.serverLabel}" }) {
                    Text(sessionName(pane), color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${e.source.serverLabel} · ${waitedText(e.since, now)}", color = Palette.Muted, fontSize = 12.sp, maxLines = 1)
                }
                if (e.state == EntryState.ANSWERED) Text("Answered", color = Palette.Green, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag("question-answered"))
            }
            e.note?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("question-note")) }
            val p = e.prompt
            when {
                e.state == EntryState.ANSWERED -> Unit
                e.state == EntryState.READING -> Text("Reading the question…", color = Palette.Muted, fontSize = 13.sp)
                e.state == EntryState.UNREAD || p == null -> {
                    Text("The app couldn't read a question on this pane's screen.", color = Palette.Muted, fontSize = 13.sp)
                    onScanTallAsk?.let { rescan ->
                        OutlinedButton(
                            enabled = !sending && !scanningTallAsk,
                            onClick = rescan,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth().testTag("card-scan-tall"),
                        ) {
                            Text(if (scanningTallAsk) "Reading the whole question…" else "Read the whole question")
                        }
                    }
                    OutlinedButton(onClick = onOpen) { Text("Open pane") }
                }
                else -> {
                    if (expanded) PromptQuestion(p, pane.agentName)
                    else Text(QuestionText.prose(p.question).ifBlank { "${pane.agentName} is waiting for you." }, color = Palette.Ink, fontSize = 14.sp,
                        maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("question-text"))
                    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Show less" else "Show all") }
                    val why = cannotAnswerWhy(e)
                    val isTallClaudeReview = e.source.current && pane.agent.equals("claude", true) &&
                        p.terminalReview && p.topOffScreen && !p.unreadQuestion && !p.readingQuestion
                    val canRescan = onScanTallAsk != null && !p.readingQuestion
                    if (why != null) {
                        if (isTallClaudeReview && canRescan) {
                            Text(
                                if (scanningTallAsk) "Reading the whole question (temporarily moving terminal focus)…"
                                else "This Claude question is taller than the terminal window. Tapping Read the whole question temporarily moves focus inside the dialog to scan it.",
                                color = Palette.Muted, fontSize = 13.sp,
                            )
                            Button(
                                enabled = !sending && !scanningTallAsk,
                                onClick = onScanTallAsk!!,
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Palette.Blue, contentColor = Palette.OnBlue),
                                modifier = Modifier.fillMaxWidth().testTag("card-scan-tall"),
                            ) {
                                Text(if (scanningTallAsk) "Reading the whole question…" else "Read the whole question")
                            }
                        } else {
                            Text(why, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("question-why"))
                            if (canRescan) {
                                OutlinedButton(
                                    enabled = !sending && !scanningTallAsk,
                                    onClick = onScanTallAsk!!,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth().testTag("card-scan-tall"),
                                ) {
                                    Text(if (scanningTallAsk) "Reading the whole question…" else "Read the whole question")
                                }
                            }
                        }
                        OutlinedButton(onClick = onOpen) { Text("Open pane") }
                    } else PromptCard(
                        p, agent = pane.agentName, sending = sending,
                        scanningTallAsk = scanningTallAsk,
                        onScanTallAsk = if (canRescan) onScanTallAsk else null,
                        onChoice = { c -> onChoice(p, c) },
                        onKey = { k -> onKey(p, k) },
                        onTypeAnswer = { onType(p, null) },
                        onTypedChoice = { c -> onType(p, c) },
                        // The terminal is the pane's own: open it there.
                        onShowTerminal = onOpen,
                    )
                }
            }
        }
    }
}
