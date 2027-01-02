package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.cogload.coordinatorTab
import com.billmongan.herdrdroid.submittingCard
import com.billmongan.herdrdroid.herdr.reminderQuestion

import com.billmongan.herdrdroid.TickDisplay
import com.billmongan.herdrdroid.tickDisplay
import com.billmongan.herdrdroid.wholeQuestionFor
import com.billmongan.herdrdroid.cardLineKey
import com.billmongan.herdrdroid.scanTallClaudeAskForQuestion
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.withQuestionWords
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginAct
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.questionAdvice
import com.billmongan.herdrdroid.questions.HermesPromptActivity
import com.billmongan.herdrdroid.AnswerAct
import com.billmongan.herdrdroid.AnswerPhase
import com.billmongan.herdrdroid.HeldAnswer
import com.billmongan.herdrdroid.HeldCard
import com.billmongan.herdrdroid.giveAnswer
import com.billmongan.herdrdroid.canWaitForLink
import com.billmongan.herdrdroid.heldCard
import com.billmongan.herdrdroid.questions.HermesPromptCard
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.waitingOrder
import com.billmongan.herdrdroid.questions.CardApproval
import com.billmongan.herdrdroid.fileCardApprovals
import com.billmongan.herdrdroid.questions.AskRow
import com.billmongan.herdrdroid.questions.StuckMessage
import com.billmongan.herdrdroid.questions.Waiting
import com.billmongan.herdrdroid.questions.WaitingPlace
import com.billmongan.herdrdroid.questions.bangCardsForWaiting
import com.billmongan.herdrdroid.questions.PolicyProposer
import com.billmongan.herdrdroid.questions.namesPane
import com.billmongan.herdrdroid.questions.policyPaneLabel
import com.billmongan.herdrdroid.questions.proposalFor
import com.billmongan.herdrdroid.questions.recommendations
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

/*
 * 2.2.8 (the user, 2026-11-24): the Questions view, opened from the drawer's Questions item. Every open
 * question or approval on the servers the app can see, oldest waiting first, grouped by server, each
 * with the answers its pane's own card shows ([PromptCard]), sent through the same checks.
 *
 * 2.2.33: it is the "Waiting on you" list now, over all servers: what stops an agent first, then the approval queues, the
 * messages that need a tap and the commands to run, the longest wait on top in each part ([waitingOrder]). An answered
 * row goes, and the next one takes its place. 2.3.0: each request of a queue is a row of its own, so everything is there at once.
 */

/** The drawer's "Waiting on you" item and its waiting count. */
@Composable
internal fun QuestionsDrawerItem(count: Int, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(if (selected) Palette.BlueSoft else Palette.Ground)
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp)
            .testTag("drawer-questions")
            .semantics { contentDescription = if (count == 0) "Waiting on you, nothing" else "Waiting on you, $count" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Waiting on you", color = Palette.Ink, fontSize = 15.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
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
    // 2.2.15 (the user: answer every question on every server here): any connected server answers in place.
    e.target == null && e.source.connection == null -> "${e.source.serverLabel} isn't connected right now, so this can't be answered yet. Reconnect to answer it here."
    e.target == null && e.prompt?.terminalReview == true -> READ_ONLY_WHY
    e.target == null && e.readAt == 0L -> "Checking the next step…"
    e.target == null -> "The app couldn't verify which agent is in this pane, so it won't type into it. Open the pane to answer it."
    else -> null
}

/** 2.2.15: why a card shown for reading has no answer buttons (its dialog can't be checked from here). */
internal const val READ_ONLY_WHY = "The app can read this dialog but can't check its options before pressing them, so it won't answer for you. Open the pane and answer it there."

/** Whether the entry's reason is a disconnected server, whose fix is Reconnect. */
internal fun needsReconnect(e: QuestionEntry): Boolean = e.state == EntryState.READY && e.target == null && e.source.connection == null

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun QuestionsScreen(vm: AppViewModel) {
    val feed = vm.questionsFeed
    var history by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (history) return AnswerHistoryPage { history = false }
    BackHandler(enabled = !vm.drawerOpen) { vm.goHome() }
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding().imePadding()) {
        val largeText = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.3f
        val historyButton: @Composable () -> Unit = {
            TextButton(onClick = { history = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("answer-history-open")) { Text("History") }
        }
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = if (largeText) 0.dp else 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.drawerOpen = true }) { Icon(Icons.Filled.Menu, contentDescription = "All agents", tint = Palette.Ink) }
            BarTitle("Waiting on you", color = Palette.Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f).padding(start = 10.dp))
            if (!largeText) historyButton()
            IconButton(onClick = { vm.openPart(SettingsPart.TIMED) }, modifier = Modifier.testTag("waiting-settings")) {
                Icon(Icons.Filled.Settings, contentDescription = "Settings of Waiting on you", tint = Palette.Ink)
            }
            IconButton(onClick = { feed.poke(); vm.waiting.poke() }) { Icon(Icons.Filled.Refresh, contentDescription = "Refresh the list", tint = Palette.Ink) }
        }
        // Large text leaves the title no room beside it.
        if (largeText) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) { historyButton() }
        Text("Questions, approvals and approval queue requests", color = Palette.Muted, fontSize = 12.sp,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp).testTag("waiting-subtitle"))
        PluginSettingsButton(vm, AppPlugin.APPROVAL_QUEUE, "Approval queue settings")
        WaitingList(vm, "list", null, vm.waiting.place)
    }
}

/**
 * The list with its cards and dialogs, on the page and in the sheet over a chat ([WaitingSheet]). [place] is the approval
 * answers'; [own], of the sheet, is left out.
 */
@Composable
internal fun ColumnScope.WaitingList(vm: AppViewModel, place: String, own: ChatOwn?, listPlace: com.billmongan.herdrdroid.questions.WaitingPlace) {
    val feed = vm.questionsFeed
    val front = vm.inFront
    DisposableEffect(front) {
        if (front) vm.questionsShown() else vm.questionsHidden()
        onDispose { vm.questionsHidden() }
    }
    // Live: any change in the lists the app keeps (the status push, the watcher) is a round now.
    val sessions = vm.sessions()
    // The occupant's whole identity too, so another agent or session in a pane shows at once.
    val signature = remember(sessions) {
        sessions.joinToString("\n") { s -> with(s.pane) {
            "${s.server.id}|$id|${s.status}|$agent|$terminalId|$sessionId|$tabId|$workspaceId|$cwd|$isProbe"
        } }
    }
    val links = sessions.map { it.server.id }.distinct().map { if (vm.serverLive(it)) vm.clientFor(it)?.connectionIdentity else null }
    LaunchedEffect(signature, links) { feed.poke() }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(15_000) } }
    var typing by remember { mutableStateOf<TypedAnswer?>(null) }
    // Hidden (the app went behind): the list, its targets and holds are forgotten, so the typed-answer box goes too.
    LaunchedEffect(front) { if (!front) typing = null }
    CommandOutput(vm)
    OverChat(vm.notice, onDismiss = { vm.notice = null })
    ScreenToast()
    fun mine(server: String, pane: String) = own?.pane(server, pane) == true
    val listed = vm.waiting.listed(inbox = true).filter { !vm.pluginChecks.off(it.serverId, AppPlugin.APPROVAL_QUEUE) }
    val open = listed.filter { vm.waiting.fresh(it.serverId) }
    val openKeys = open.mapTo(HashSet()) { it.noteKey }
    val held = vm.waiting.chat.allHeld().map { it.row }.filter { h -> h.noteKey !in openKeys }
    // Also those that are gone, for as long as the page says what came of them.
    val asks = (listed.filterNot { r -> held.any { it.noteKey == r.noteKey } } + held).let { it + vm.waiting.batch.leftOver(place, it) }
    // hd-async-questions-1231 part 7: the Waiting page files its requests into the same lines a pane's chat
    // uses, so a card open here is the one open there and the same Next and Skip move both.
    LaunchedEffect(asks) {
        asks.groupBy { it.serverId to it.item.pane }.forEach { (where, rows) ->
            vm.fileCardApprovals(where.first, where.second, rows.map {
                CardApproval("ask|${it.item.id}|${it.item.digest}", it.since, blocks = false, title = it.item.summary)
            })
        }
    }
    DisposableEffect(Unit) { vm.waiting.batch.enter(place); onDispose { vm.waiting.batch.exit(place) } }
    // What the chat shows itself is left to the chat.
    val leftOut: ((String, String, String?) -> Boolean)? = own?.let { o -> { server, pane, ask -> ask?.let { it in o.asks } ?: o.pane(server, pane) } }
    val recommended = vm.recommendations(leftOut)
    // 2.3.6 fix round 3 (M2): with the queue plugin off, its requests are hidden. Say so here,
    // where the user looks for them, and give the way back.
    val offQueue = vm.servers.filter {
        vm.serverLive(it.id) && (vm.pluginChecks.state(it.id, AppPlugin.APPROVAL_QUEUE) as? PluginState.Installed)?.enabled == false
    }
    if (offQueue.isNotEmpty()) {
        Surface(color = Palette.OrangeSoft, shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("queue-off")) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Approval requests are hidden on ${offQueue.joinToString(", ") { it.label }}: the Approval queue plugin is turned off.",
                    color = Palette.OrangeInk, fontSize = 13.sp)
                Button(onClick = { offQueue.forEach { vm.pluginChecks.run(it.id, AppPlugin.APPROVAL_QUEUE, PluginAct.ENABLE) } },
                    modifier = Modifier.testTag("queue-turn-on")) { Text("Turn on") }
            }
        }
    }
    val boards by vm.boardStore.state.collectAsState()
    // hd-async-questions-1231 part 4: the queue's own cards, above the approval list.
    QuestionDeck(vm)
    Box(Modifier.weight(1f)) { QuestionsList(
        vm = vm,
        onStepNote = { e, msg -> feed.note(e.key, msg) },
        boards = boards,
        top = if (recommended.shows || vm.recommendedRun.line != null) { -> RecommendedBar(vm, recommended, place, leftOut, vm.recommendedRun.line) } else null,
        resultLine = vm.recommendedRun.line,
        sendsRecommended = { e ->
            val p = e.prompt
            p != null && recommendedOption(p.forCard(), vm.questionAdvice(e.source.serverId, e.source.pane.id, p)) != null
        },
        entries = vm.visibleInboxQuestions().filterNot { vm.submittingCard(it.source.serverId, it.source.pane, it.prompt) }, now = now,
        policyProposer = { sid -> vm.policyProposerFor(sid) },
        policyCard = { sid, paneLabel -> vm.activeCardForPane(sid, paneLabel) },
        sending = { vm.answerInFlight(it.source.serverId, it.source.pane.id) },
        ticks = { e, p -> vm.tickDisplay(e.source.serverId, e.source.pane.id, p) },
        held = { vm.heldCard(it.source.serverId, it.source.pane.id) },
        canWait = { e, p -> vm.canWaitForLink(e.source.serverId, e.source.pane.id, p) },
        onReconnect = { vm.reconnectServer(it) },
        carriedAnswer = { vm.carriedAnswerFor(it) }, carriedChange = { vm.carriedChange },
        cachedCard = { e -> vm.cardCache.get(e.source.serverId, e.source.pane.id, e.source.pane) },
        whole = { e -> vm.wholeQuestionFor(e.source.serverId, e.source.pane.id, null, e.prompt) },
        scanningTallAsk = { vm.isScanningTallAsk(it.source.serverId, it.source.pane.id) },
        onScanTallAsk = { vm.scanTallClaudeAskForQuestion(it) },
        onOpen = { e -> vm.openFromWaiting(e.source.serverId, e.source.pane.id) },
        onPress = { e, down -> if (down) feed.holdPress(e.key) else feed.releasePress(e.key) },
        timedRemainingMs = { e -> vm.timedDefaultRemainingMs(e) },
        autoCountdown = { vm.pluginChecks.recommendations.countdown(it) },
        onKeepWaiting = { e ->
            vm.vetoTimedDefault(e.key, e.generation)
            vm.pluginChecks.recommendations.keepWaiting(e)
        },
        onChoice = { e, p, c ->
            val t = e.target as? AppViewModel.CardTarget
            vm.giveAnswer(HeldAnswer(e.source.serverId, e.source.pane, p, AnswerAct.Pick(c), c.label, fromQuestions = true,
                feedback = { feed.note(e.key, vm.questionsRefusal(t, it)) }))
            feed.poke()
        },
        onKey = { e, p, k ->
            val label = "Pressed " + when (k) { "esc" -> "Esc"; "tab" -> "Tab"; "shift+tab" -> "Shift+Tab"; "ctrl+c" -> "Ctrl+C"; else -> k }
            val t = e.target as? AppViewModel.CardTarget
            // Final review of 2.2.15 (agy finding 4): a card shown for reading takes its keys as the pane's own
            // chat does (to the very dialog it shows, as Terminal's keys go); on another server, open its pane.
            when (questionsKeyRoute(p, k)) {
                // A card shown for reading has no verified answer: the reason shows on the entry, never a silent switch.
                QuestionsKeyRoute.OPEN_PANE -> feed.note(e.key, READ_ONLY_WHY)
                QuestionsKeyRoute.ANSWER ->
                    if (k == "ctrl+f" && p.clipped) vm.answerCardKey(t, p, k, label, feedback = { feed.note(e.key, vm.questionsRefusal(t, it)) })
                    else vm.giveAnswer(HeldAnswer(e.source.serverId, e.source.pane, p, AnswerAct.Key(k), label, fromQuestions = true,
                        feedback = { feed.note(e.key, vm.questionsRefusal(t, it)) }))
            }
            feed.poke()
        },
        onType = { e, p, c -> typing = TypedAnswer(e, p, c) },
        noteChoice = { e, p -> p.choices.firstOrNull { it.keys == p.selected } ?: p.choices.firstOrNull() },
        noteDraft = { e, p, c -> vm.cardNoteDraft(com.billmongan.herdrdroid.cardNoteKey(e.source.serverId, e.source.pane.id, p, c)) },
        onNoteDraft = { e, p, c, v -> vm.setCardNoteDraft(com.billmongan.herdrdroid.cardNoteKey(e.source.serverId, e.source.pane.id, p, c), v) },
        onSendNote = { e, p, c ->
            val t = e.target as? AppViewModel.CardTarget
            vm.answerNote(t, p, c, vm.cardNoteDraft(com.billmongan.herdrdroid.cardNoteKey(e.source.serverId, e.source.pane.id, p, c)),
                { feed.note(e.key, vm.questionsRefusal(t, it)) }) {
                vm.setCardNoteDraft(com.billmongan.herdrdroid.cardNoteKey(e.source.serverId, e.source.pane.id, p, c), "")
                feed.poke()
            }
        },
        onStep = { e, i, t ->
            val target = e.target as? AppViewModel.CardTarget
            val prompt = e.prompt
            if (target != null && prompt != null && !vm.answerInFlight(e.source.serverId, e.source.pane.id)) {
                vm.moveToQuestion(target, prompt, i, t.title,
                    feedback = { feed.note(e.key, vm.questionsRefusal(target, it)) })
            }
        },
        onBack = { e ->
            val target = e.target as? AppViewModel.CardTarget
            val prompt = e.prompt
            if (target != null && prompt != null && !vm.answerInFlight(e.source.serverId, e.source.pane.id)) {
                vm.stepBackFromClippedSubmit(target, prompt,
                    feedback = { feed.note(e.key, vm.questionsRefusal(target, it)) })
            }
        },
        gatewayServer = vm.current?.id,
        gateway = vm.additionalGatewayPrompts.filter { own?.draws(it.sessionId, it.promptId) != true }, gatewaySending = vm.hermesGatewayAnswering,
        onGateway = { g, choice, answer, confirmed -> vm.answerHermesGatewayPrompt(g, choice, answer, confirmed) },
        hermes = vm.hermesPromptCards.filter { own?.draws(it.key.sessionId, it.key.promptId) != true },
        hermesActivity = vm.hermesPromptActivity,
        hermesCard = { card ->
            // Answers go only through the app's chat attached to this conversation (bridge check, mark tokens, confirms).
            val chat = card.native?.let { vm.existingHermesChat() }?.takeIf { it.externalSession?.id == card.session.id }
            ReportScope(vm, vm.current?.id, vm.panes.firstOrNull { it.agent.equals("hermes", true) }?.id) { HermesQuestionCard(
                card.takeIf { chat != null } ?: card.copy(native = null), now,
                status = card.native?.let { p -> chat?.nativePromptStatus(p.target) },
                actionsAvailable = chat?.nativePromptActionsAvailable == true,
                onShow = { vm.loadHermesPrompt(card) },
                onOpen = { vm.waitingSheet = false; vm.openHermesConversation(card.session) },
            ) { value, confirmed -> card.native?.let { p -> chat?.nativePromptAnswer(p.target, value, confirmed) } } }
        },
        bang = vm.bangCardsForWaiting().filterNot { mine(it.serverId, it.paneId) },
        entryScope = { server, pane, card -> ReportScope(vm, server, pane) { WithQuestionAdvice(vm, server, pane, card) } },
        bangCard = { card -> ReportScope(vm, card.serverId, card.paneId) {
            Column(Modifier.padding(horizontal = 12.dp)) {
                BangCommandCardFor(vm, card)
                TextButton(onClick = { vm.openFromWaiting(card.serverId, card.paneId) },
                    modifier = Modifier.testTag("bang-open")) { Text("Open ${card.agentName}'s chat") }
            }
        } },
        gatewaySince = vm.waiting::gatewaySince,
        asks = asks,
        askCard = { row ->
            val pane = vm.waiting.chat.paneFor(row)
            vm.waiting.cardLine.tick
            Box(Modifier.padding(horizontal = 12.dp)) {
                Column(Modifier.fillMaxWidth()) {
                    // hd-async-questions-1231 part 7: the bar sits on the one row the line shows, so the
                    // Waiting page and the pane's chat show the same card and the same Next and Skip.
                    if (vm.waiting.cardLine.line(cardLineKey(row.serverId, row.item.pane)).shown()?.identity ==
                        "ask|${row.item.id}|${row.item.digest}") {
                        CardLineBar(vm, row.serverId, row.item.pane)
                    }
                    AskCard(vm, place, row, open = row in open, now = now,
                        onOpen = pane?.let { p -> { vm.openFromWaiting(row.serverId, p.id) } })
                }
            }
        },
        askOffer = {
            vm.waiting.chat.stalled().filterNot { own != null && it.serverId == own.serverId && it.item.namesPane(own.of) }
                .forEach { r -> androidx.compose.runtime.key(r.key) { AskNudge(vm.waiting.chat, r) } }
            ApprovalsOffer(vm)
        },
        messages = vm.waiting.messages().filterNot { mine(it.serverId, it.paneId) },
        onMessageSend = { m -> m.queued?.let(vm::sendQueuedImmediately) },
        onMessageOpen = { m -> vm.openFromWaiting(m.serverId, m.paneId) },
        prose = vm.prose.open().filterNot { mine(it.serverId, it.pane.id) },
        onProseOpen = { w -> vm.openFromWaiting(w.serverId, w.pane.id) }, onProseDismiss = vm.prose::dismiss,
        onProseSend = { w, text -> vm.prose.answer(w, text) }, onProsePick = { w, c -> vm.prose.answer(w, c.send, c) }, proseFailed = { vm.prose.failed(it) },
        remind = { w ->
            when (w) {
                is Waiting.Question -> w.entry.takeIf { it.state != EntryState.ANSWERED }?.let { e ->
                    val pane = e.source.pane
                    RemindRow(e.source.serverId, pane.id, pane.tabName, e.source.serverLabel,
                        e.prompt?.let { it.logDisplay?.question ?: it.reminderQuestion() }.orEmpty(),
                        vm.paneOn(e.source.serverId, pane.id)?.status ?: pane.status,
                        com.billmongan.herdrdroid.herdr.RemindLater.closesByItself(
                            vm.cardCache.get(e.source.serverId, pane.id, pane)?.screen.orEmpty() + "\n" + e.prompt?.parts?.blocks.orEmpty().joinToString("\n") { it.text }))
                }
                is Waiting.Prose -> w.wait.let { p ->
                    RemindRow(p.serverId, p.pane.id, p.pane.tabName, p.serverLabel, p.question.words,
                        vm.paneOn(p.serverId, p.pane.id)?.status ?: p.pane.status, closes = false)
                }
                else -> Unit
            }
        },
        place = listPlace,
        nothingText = if (own == null) NOTHING_WAITS else "Nothing else waits for you",
        statuses = vm.waiting.unchecked(),
        expired = vm.waiting.expiredRows(),
        onDismissExpired = vm.waiting::dismissRanOut,
        alsoChat = { s, p, k -> own?.pane(s, p) == true || k.isNotEmpty() && k in own?.asks.orEmpty() },
        queueRetry = { vm.waiting.poke() },
        freshServer = { vm.waiting.fresh(it) },
    ) }
    // Under the list, where it is in view whichever answer was tapped and moves no card.
    ApprovalControls(vm, place, open, formRoom())
    // Over a chat too: PaneAskCards leaves it to the sheet.
    AskTerminalHost(vm)
    vm.approveAllPending?.takeIf {
        front && it.inQuestions && it.serverId == (it.answer?.server ?: it.target?.server)
    }?.let { ApproveAllDialog(vm, it, (it.answer?.pane ?: it.target?.pane)?.tabName) }
    val typingProbe = typing?.entry?.source?.let { vm.probePane(it.serverId, it.pane.id) } == true
    LaunchedEffect(typingProbe) { if (typingProbe) typing = null }
    typing?.takeUnless { typingProbe }?.let { t ->
        // Held while the box is on screen, and released however it leaves (sent, cancelled, or the view closed).
        DisposableEffect(t) {
            feed.holdTyping(t.entry.key)
            onDispose { feed.releaseTyping(t.entry.key) }
        }
        var problem by remember(t) { mutableStateOf<String?>(null) }
        // 2.2.20: an answer that has to wait shows on the entry; the box is done.
        var given by remember(t) { mutableStateOf<HeldAnswer?>(null) }
        val waiting = given?.phase == AnswerPhase.HELD
        LaunchedEffect(waiting) { if (waiting && typing === t) typing = null }
        TypedAnswerDialog(
            t, submitted = given?.phase == AnswerPhase.SENDING && problem == null, sending = vm.answerInFlight(t.entry.source.serverId, t.entry.source.pane.id), problem = problem,
            onDismiss = { typing = null },
            onSend = { text ->
                problem = null
                val target = t.entry.target as? AppViewModel.CardTarget
                val a = HeldAnswer(t.entry.source.serverId, t.entry.source.pane, t.prompt, AnswerAct.Typed(t.choice, text), text,
                    fromQuestions = true, feedback = {
                        // Why it wasn't sent (or that it may have been) shows in the box and on the entry.
                        val why = vm.questionsRefusal(target, it)
                        problem = why
                        feed.note(t.entry.key, why)
                    }, delivered = { if (typing === t) typing = null })
                given = a
                vm.giveAnswer(a)
            },
        )
    }
}

internal data class TypedAnswer(val entry: QuestionEntry, val prompt: Prompt, val choice: Choice?)

@Composable
internal fun TypedAnswerDialog(t: TypedAnswer, submitted: Boolean, sending: Boolean, problem: String?, onDismiss: () -> Unit, onSend: (String) -> Unit) {
    var text by remember(t) { mutableStateOf(t.prompt.claudeWriteIn.orEmpty()) }
    if (submitted) return
    FieldDialog(
        onDismissRequest = onDismiss,
        title = { Text("Answer ${t.entry.source.pane.tabName} on ${t.entry.source.serverLabel}") },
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

/** Bind a Claude preview to this visit only if the same pane and occupant are still connected. */
private fun QuestionEntry.forNavigation(vm: AppViewModel?): QuestionEntry {
    val p = prompt ?: return this
    if (vm == null || target != null || state != EntryState.READY || source.pane.agent != "claude" ||
        !p.claudeAsk || p.readingQuestion || !com.billmongan.herdrdroid.herdr.QuestionPills.tappable(source.pane.agent, p) ||
        !com.billmongan.herdrdroid.herdr.hasStableOccupant(source.pane)) return this
    val live = vm.questionTargetFor(source) ?: return this
    if (source.connection != null && source.connection !== live.connection) return this
    return copy(target = live)
}

/** The list itself, grouped by server; stateless, for the tests. */
@Composable
internal fun QuestionsList(
    entries: List<QuestionEntry>,
    now: Long,
    sending: (QuestionEntry) -> Boolean,
    /** 2.2.20: the entry's answer on its way ([HeldAnswer]). */
    held: (QuestionEntry) -> HeldCard? = { null },
    /** Whether an answer given now can wait for the entry's computer. */
    canWait: (QuestionEntry, Prompt) -> Boolean = { _, _ -> true },
    scanningTallAsk: (QuestionEntry) -> Boolean = { false },
    onScanTallAsk: ((QuestionEntry) -> Unit)? = null,
    onOpen: (QuestionEntry) -> Unit,
    onPress: (QuestionEntry, Boolean) -> Unit,
    onChoice: (QuestionEntry, Prompt, Choice) -> Unit,
    onKey: (QuestionEntry, Prompt, String) -> Unit,
    onType: (QuestionEntry, Prompt, Choice?) -> Unit,
    noteChoice: (QuestionEntry, Prompt) -> Choice? = { _, _ -> null },
    noteDraft: (QuestionEntry, Prompt, Choice) -> String = { _, _, _ -> "" },
    onNoteDraft: (QuestionEntry, Prompt, Choice, String) -> Unit = { _, _, _, _ -> },
    onSendNote: (QuestionEntry, Prompt, Choice) -> Unit = { _, _, _ -> },
    onStep: ((QuestionEntry, Int, com.billmongan.herdrdroid.herdr.QTab) -> Unit)? = null,
    onBack: ((QuestionEntry) -> Unit)? = null,
    /**
     * 2.2.12 (the user: every agent's questions here too): the prompts Hermes's messaging conversations wait
     * on, one card each, answered as on the Hermes pane ([HermesGatewayCard]); gone once the gateway
     * settles them.
     */
    gatewayServer: String? = null,
    gateway: List<com.billmongan.herdrdroid.hermes.GatewayPrompt> = emptyList(),
    gatewaySending: String? = null,
    onGateway: (com.billmongan.herdrdroid.hermes.GatewayPrompt, String, String?, String?) -> Unit = { _, _, _, _ -> },
    /** 2.2.12: Hermes messaging prompts on the open server, each drawn by [hermesCard]. */
    hermes: List<HermesPromptCard> = emptyList(),
    hermesActivity: List<HermesPromptActivity> = emptyList(),
    hermesCard: @Composable (HermesPromptCard) -> Unit = {},
    carriedAnswer: (QuestionEntry) -> String? = { null },
    carriedChange: () -> String? = { null },
    cachedCard: (QuestionEntry) -> com.billmongan.herdrdroid.CachedCard? = { null },
    whole: (QuestionEntry) -> com.billmongan.herdrdroid.herdr.LoggedQuestion? = { null },
    /** hd-question-twice-0101: the last tap's result line, kept when the single waiting card already sends it. */
    resultLine: String? = null,
    /** hd-question-twice-0101: whether this entry's own card draws the "Send recommended" button. */
    sendsRecommended: (QuestionEntry) -> Boolean = { false },
    /** 2.2.15: the Reconnect action on the card of an entry whose own server dropped. */
    onReconnect: (String) -> Unit = {},
    /** 2.2.15: "!" commands agents asked you to run on the open server, each drawn by [bangCard]. */
    bang: List<com.billmongan.herdrdroid.questions.BangCard> = emptyList(),
    bangCard: @Composable (com.billmongan.herdrdroid.questions.BangCard) -> Unit = {},
    /** Report this and coordinator advice both use this entry's server and pane. */
    entryScope: @Composable (String, String, @Composable () -> Unit) -> Unit = { _, _, card -> card() },
    /** 2.2.17 timed default: ms until [entry] is due (null when never), for the countdown line. */
    autoCountdown: (QuestionEntry) -> String? = { null },
    timedRemainingMs: (QuestionEntry) -> Long? = { null },
    /** Vetoes [entry] from the timed default ("Keep waiting"). */
    onKeepWaiting: (QuestionEntry) -> Unit = {},
    /** hd2217-always-allow: plugin proposer for the Always allow button; stays hidden until installed. */
    policyProposer: (String) -> PolicyProposer? = { null },
    /** Active board card id for (serverId, paneLabel), included in proposals when present. */
    policyCard: (String, String) -> String = { _, _ -> "" },
    /** 2.2.33: when each Hermes gateway prompt was first seen; it has no time of its own. */
    gatewaySince: (com.billmongan.herdrdroid.hermes.GatewayPrompt) -> Long = { 0L },
    /** 2.2.33: requests in the servers' approval queues. */
    asks: List<AskRow> = emptyList(),
    /** The card of one of [asks]. */
    askCard: @Composable (AskRow) -> Unit = {},
    /** Under the list: the Approvals plugin, for a server that has a queue and no plugin. */
    askOffer: (@Composable () -> Unit)? = null,
    /** 2.2.33: messages that nothing sends without you. */
    messages: List<StuckMessage> = emptyList(),
    onMessageSend: (StuckMessage) -> Unit = {},
    onMessageOpen: (StuckMessage) -> Unit = {},
    /** 2.2.33: finished agents whose message ends with a question. */
    prose: List<com.billmongan.herdrdroid.ProseWait> = emptyList(),
    onProseOpen: (com.billmongan.herdrdroid.ProseWait) -> Unit = {},
    onProseDismiss: (com.billmongan.herdrdroid.ProseWait) -> Unit = {},
    onProseSend: (com.billmongan.herdrdroid.ProseWait, String) -> Unit = { _, _ -> },
    onProsePick: (com.billmongan.herdrdroid.ProseWait, TextQuestion.Choice) -> Unit = { w, c -> onProseSend(w, c.send) },
    proseFailed: (com.billmongan.herdrdroid.ProseWait) -> String? = { null },
    place: WaitingPlace = remember { WaitingPlace() },
    /** 2.3.0: over the list, or under a request that waits alone, what one tap answers ([RecommendedBar]). */
    top: (@Composable () -> Unit)? = null,
    nothingText: String = NOTHING_WAITS,
    /** hd238-waiting-has-queue: connected servers whose queue could not be read on this connection. */
    statuses: List<com.billmongan.herdrdroid.questions.WaitingOnYou.QueueStatus> = emptyList(),
    expired: List<com.billmongan.herdrdroid.questions.AskRow> = emptyList(),
    onDismissExpired: (String) -> Unit = {},
    alsoChat: (String, String, String) -> Boolean = { _, _, _ -> false },
    /** hd238-waiting-has-queue: Try again on an unread server's line. */
    queueRetry: () -> Unit = {},
    /** Whether a request's server was read on this connection; a stale row is greyed. */
    freshServer: (String) -> Boolean = { true },
    /** 2.3.1: under a row's card, "Remind me later" ([RemindRow]). */
    remind: @Composable (Waiting) -> Unit = {},
    boards: Map<String, com.billmongan.herdrdroid.board.BoardServer> = emptyMap(),
    ticks: (QuestionEntry, Prompt) -> TickDisplay? = { _, _ -> null },
    vm: AppViewModel? = null,
    onStepNote: (QuestionEntry, String) -> Unit = { _, _ -> },
) {
    val nothing = entries.isEmpty() && hermes.isEmpty() && gateway.isEmpty() && bang.isEmpty() && asks.isEmpty() && messages.isEmpty() && prose.isEmpty() &&
        statuses.isEmpty() && expired.isEmpty()
    if (nothing) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            NothingWaits(nothingText)
            if (hermesActivity.isNotEmpty()) HermesPromptActivityList(hermesActivity, now)
        }
        return
    }
    // Keep rows already shown in their places. A late read from another server can have an older timestamp.
    val impact = remember(entries, boards, now) { questionImpact(entries, boards, now) }
    val positions = remember { HashMap<String, Int>() }
    val rows = waitingOrder(buildList<Waiting> {
        entries.mapTo(this) { Waiting.Question(it) }
        gateway.mapTo(this) { Waiting.Gateway(it, gatewaySince(it)) }
        hermes.mapTo(this) { Waiting.Hermes(it) }
        prose.mapTo(this) { Waiting.Prose(it) }
        asks.mapTo(this) { Waiting.Approval(it) }
        messages.mapTo(this) { Waiting.Message(it) }
        bang.mapTo(this) { Waiting.Command(it) }
    }, gatewayServer).sortedWith(compareBy<Waiting> { positions[it.key] ?: Int.MAX_VALUE }
        .thenByDescending { (it as? Waiting.Question)?.let { q -> impact[q.entry.key]?.second } ?: 0 })
    SideEffect {
        positions.clear()
        rows.forEachIndexed { index, row -> positions[row.key] = index }
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val cards = rememberCardPlace(listState)
    // hd-question-twice-0101: one waiting question whose own card shows "Send recommended": the bar would repeat the
    // question and its answer under the card, so no bar; the last tap's result line stays.
    val aloneSends = (rows.singleOrNull() as? Waiting.Question)?.let { w -> sendsRecommended(w.entry) } == true
    val topFirst = remember { top != null && rows.singleOrNull() !is Waiting.Approval }
    val fresh = buildList<Slot> {
        // 2.3.4: a request that waits alone comes first, so that its three answers are in view on a short phone too.
        if (top != null && topFirst) add(Slot("recommended") { if (aloneSends) RecommendedResult(resultLine) else top() })
        // hd238-waiting-has-queue: what the page holds before anything is listed, and why a server is not counted.
        statuses.forEach { s -> add(Slot("queue-status:" + s.serverId) { QueueStatusLine(s, queueRetry) }) }
        var lastHeader: String? = null
        rows.forEachIndexed { index, w ->
            val header = when (w) {
                is Waiting.Question -> w.entry.source.serverLabel.uppercase()
                is Waiting.Gateway, is Waiting.Hermes -> "HERMES CONVERSATIONS"
                is Waiting.Prose -> w.wait.serverLabel.uppercase()
                is Waiting.Approval -> "APPROVAL QUEUE"
                is Waiting.Message -> "MESSAGES THAT NEED A TAP"
                is Waiting.Command -> "COMMANDS TO RUN"
            }
            if (header != lastHeader) {
                lastHeader = header
                add(Slot("h:$header:$index") {
                    Text(header, color = Palette.Muted, fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 16.dp, top = 8.dp).semantics { heading() })
                })
            }
            add(Slot(w.key) { when (w) {
                is Waiting.Question -> Column {
                    impact[w.entry.key]?.let { (id, count) ->
                        Text("$count agents waiting on $id", color = Palette.Ink, fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 16.dp))
                    }
                    if (w.entry.state == EntryState.READING && w.entry.prompt != null &&
                        vm.checkingAsk(w.entry.source.serverId, w.entry.source.pane) == null) {
                    // Plain text only. A saved command cannot offer actions, hints or reminders.
                    Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp), shape = RoundedCornerShape(14.dp), color = Palette.Card) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(w.entry.source.pane.tabName, color = Palette.Ink, fontWeight = FontWeight.SemiBold)
                            val preview = w.entry.prompt
                            Text(if (preview.codexQueued) preview.logDisplay?.question ?: preview.question else preview.reminderQuestion(), color = Palette.Ink)
                            if (preview.codexQueued && !preview.terminalReview && !preview.clipped) {
                                val marked = com.billmongan.herdrdroid.questions.batchChoice(preview, null)
                                preview.choices.filter { it.keys.all(Char::isDigit) }.forEach { choice ->
                                    Text(choice.label, color = if (choice == marked) Palette.Green else Palette.Muted)
                                }
                            }
                            Text("Checking this question…", color = Palette.Muted, fontSize = 13.sp)
                        }
                    }
                } else KeepGuard { w.entry.forNavigation(vm).let { e -> entryScope(e.source.serverId, e.source.pane.id) {
                    QuestionEntryCard(e, now, sending(e), ticks = e.prompt?.let { ticks(e, it) },
                        cardScreen = cachedCard(e)?.takeIf { it.prompt == e.prompt }?.screen,
                        whole = remember(e.prompt, e.state, e.readAt, now) { whole(e) }, policyProposer = policyProposer, policyCard = policyCard, scanningTallAsk = scanningTallAsk(e),
                        carried = carriedAnswer(e), carriedChange = carriedChange(),
                        onScanTallAsk = if (onScanTallAsk != null) ({ onScanTallAsk(e) }) else null,
                        onReconnect = if (needsReconnect(e)) ({ onReconnect(e.source.serverId) }) else null,
                        onOpen = { onOpen(e) }, onPress = { onPress(e, it) },
                        onChoice = { p, c -> onChoice(e, p, c) }, onKey = { p, k -> onKey(e, p, k) }, onType = { p, c -> onType(e, p, c) },
                        noteChoice = e.prompt?.let { p -> noteChoice(e, p) },
                        noteDraft = { c -> e.prompt?.let { p -> noteDraft(e, p, c) }.orEmpty() },
                        onNoteDraft = { c, v -> e.prompt?.let { p -> onNoteDraft(e, p, c, v) } },
                        onSendNote = { c -> e.prompt?.let { p -> onSendNote(e, p, c) } },
                        autoCountdown = autoCountdown(e),
                        timedRemainingMs = timedRemainingMs(e),
                        onKeepWaiting = { onKeepWaiting(e) },
                        onStep = onStep?.let { step -> { i, t -> step(e, i, t) } },
                        onBack = onBack?.let { back -> { back(e) } },
                        vm = vm, onStepNote = { msg -> onStepNote(e, msg) }, held = held(e), canWait = { canWait(e, it) })
                } } }
                    if (alsoChat(w.entry.source.serverId, w.entry.source.pane.id, ""))
                        Text("Also in this chat", color = Palette.Muted, fontSize = 12.sp)
                }
                is Waiting.Gateway -> Box(Modifier.padding(horizontal = 12.dp)) {
                    HermesGatewayCard(w.prompt, sending = gatewaySending != null, submitted = gatewaySending == w.prompt.promptId) { choice, answer, confirmed -> onGateway(w.prompt, choice, answer, confirmed) }
                }
                is Waiting.Hermes -> hermesCard(w.card)
                is Waiting.Prose -> entryScope(w.wait.serverId, w.wait.pane.id) {
                    ProseCard(w.wait, now, onOpen = { onProseOpen(w.wait) }, onDismiss = { onProseDismiss(w.wait) },
                        onSend = { onProseSend(w.wait, it) }, onPick = { onProsePick(w.wait, it) }, failed = proseFailed(w.wait))
                }
                is Waiting.Approval -> Box(Modifier.fillMaxWidth().then(
                    if (freshServer(w.row.serverId)) Modifier else Modifier.alpha(0.6f))) {
                    Column {
                        askCard(w.row)
                        if (alsoChat(w.row.serverId, w.row.item.pane, w.row.noteKey))
                            Text("Also in this chat", color = Palette.Muted, fontSize = 12.sp)
                    }
                }
                is Waiting.Message -> StuckMessageCard(w.message, now, onSend = if (w.message.queued != null) ({ onMessageSend(w.message) }) else null,
                    onOpen = { onMessageOpen(w.message) })
                is Waiting.Command -> bangCard(w.card)
            }
                if (w !is Waiting.Question || w.entry.state != EntryState.READING) remind(w)
            })
        }
        if (top != null && !topFirst) add(Slot("recommended") { if (aloneSends) RecommendedResult(resultLine) else top() })
        expired.forEach { r -> add(Slot("ran-out:" + r.noteKey) { RanOutRow(r, onDismissExpired) }) }
        if (hermesActivity.isNotEmpty()) add(Slot("hermes-activity") { HermesPromptActivityList(hermesActivity, now) })
        if (askOffer != null) add(Slot("ask-offer") { askOffer() })
    }
    // If a row above the finger disappears, defer the layout change until lift. Keep live controls and identity checks.
    val pressed = cards.pressed
    val before = remember(pressed) { if (pressed) listState.layoutInfo.visibleItemsInfo.associate { it.key to it.size } else emptyMap() }
    val oldKeys = remember(pressed) { fresh.map { it.key } }
    val slots = if (!pressed) fresh else {
        val byKey = fresh.associateBy { it.key }
        oldKeys.mapNotNull { key -> byKey[key] ?: before[key]?.let { Slot(key) {} } }
    }
    // 2.3.0: a question that waits alone opens at its end, as in the chat; of several, the list shows the first.
    // Item 10 (2.3.2): when the user has scrolled (a place is stored), a changed question identity no longer
    // pulls the list down; the place restore below brings it back instead.
    val openedAlone = remember { (rows.singleOrNull() as? Waiting.Question)?.key }
    val alone = (rows.singleOrNull() as? Waiting.Question)?.takeIf { it.key == openedAlone }?.entry?.prompt?.let(::chatFooterKey)
    LaunchedEffect(alone) { if (alone != null && place.key == null && !listState.isScrollInProgress) listState.scrollToItem(slots.lastIndex, TO_ITS_END) }
    KeepWaitingPlace(place, listState, slots.map { it.key })
    // The first card in view keeps its place. PressGuard checks the question again on lift.
    HeldInPlace(cards) { LazyColumn(Modifier.fillMaxSize().cardView(cards).watchAdvicePress(cards).testTag("questions-list"), state = listState, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(slots, key = { it.key }) { slot ->
            val height = before[slot.key]
            Column(if (height == null) Modifier else Modifier.height(with(androidx.compose.ui.platform.LocalDensity.current) { height.toDp() }).clipToBounds()) {
                slot.content()
                // In the last item itself: an item of its own below the view would never be drawn.
                if (slot === slots.last() && cards.room > 0) CardRoom(cards)
            }
        }
    } }
}

/** One item of the list. */
private class Slot(val key: String, val content: @Composable () -> Unit)

private const val NOTHING_WAITS = "Nothing is waiting"

@Composable
private fun NothingWaits(text: String) = Text(text, color = Palette.Muted, fontSize = 16.sp, modifier = Modifier.testTag("questions-empty"))

/** hd238-waiting-has-queue: one connected server whose queue the page cannot count yet. */
@Composable
private fun QueueStatusLine(s: com.billmongan.herdrdroid.questions.WaitingOnYou.QueueStatus, onRetry: () -> Unit) {
    Surface(color = Palette.OrangeSoft, shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("queue-status-" + s.serverId)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (s.failed) "Could not read the approval queue on ${s.label}" else "Not checked yet: ${s.label}",
                color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRetry, modifier = Modifier.testTag("queue-retry")) { Text("Try again") }
        }
    }
}

/** hd238-waiting-has-queue: one quiet line for a request that ran out of time, until dismissed. */
@Composable
private fun RanOutRow(row: com.billmongan.herdrdroid.questions.AskRow, onDismiss: (String) -> Unit) {
    Surface(color = Palette.Card, shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp).testTag("ran-out")) {
        Row(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Ran out: ${com.billmongan.herdrdroid.questions.inertLine(row.item.summary)}", color = Palette.Muted,
                fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text("✕", color = Palette.Muted, modifier = Modifier.clickable(role = Role.Button, onClickLabel = "Dismiss") { onDismiss(row.noteKey) }
                .padding(10.dp).testTag("ran-out-dismiss-" + row.noteKey))
        }
    }
}

/** Leaves the list's place in [place], and goes back to it once that row is listed again; a scroll by hand, or a few seconds, end the wait. */
@Composable
private fun KeepWaitingPlace(place: WaitingPlace, state: androidx.compose.foundation.lazy.LazyListState, keys: List<String>) {
    LaunchedEffect(keys) {
        val at = place.key ?: return@LaunchedEffect
        if (state.isScrollInProgress) { place.key = null; return@LaunchedEffect }
        val index = keys.indexOf(at)
        if (index >= 0) { place.key = null; state.scrollToItem(index, place.offset) }
    }
    LaunchedEffect(Unit) { delay(5_000); place.key = null }
    DisposableEffect(state) { onDispose {
        place.key = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == state.firstVisibleItemIndex }?.key as? String
        place.offset = state.firstVisibleItemScrollOffset
    } }
}

/**
 * hd2217-always-allow: propose an always-allow rule for this approval.
 * Hidden until the server probe confirms `herdrdroid.policy` is installed and enabled.
 * The confirm dialog shows the exact pattern and redacted sample; on success the text
 * reads "Sent to Telegram for approval". The app only proposes; it never writes policy.
 */
@Composable
internal fun AlwaysAllowButton(
    proposer: PolicyProposer?,
    prompt: Prompt,
    pane: com.billmongan.herdrdroid.herdr.Pane,
    card: String = "",
) {
    if (proposer == null) return
    var visible by remember(proposer) { mutableStateOf(!proposer.hidden()) }
    LaunchedEffect(proposer) { visible = proposer.probe() }
    if (!visible) return
    val proposal = proposalFor(prompt, agent = pane.agentName, paneLabel = policyPaneLabel(pane), card = card) ?: return
    var confirm by remember(proposal) { mutableStateOf(false) }
    var sending by remember(proposal) { mutableStateOf(false) }
    var sent by remember(proposal) { mutableStateOf(false) }
    var failed by remember(proposal) { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    OutlinedButton(
        onClick = { confirm = true },
        enabled = !sending && !sent,
        modifier = Modifier.testTag("always-allow-button"),
    ) { Text("Always allow this") }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Always allow this?") },
            text = {
                Column {
                    Text("Pattern: ${proposal.pattern}", fontSize = 13.sp)
                    Spacer(Modifier.padding(vertical = 2.dp))
                    Text("Scope: this pane", fontSize = 13.sp)
                    Text(
                        "Sample: ${proposal.sample}",
                        fontSize = 13.sp,
                        color = Palette.Muted,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (sending || sent) return@TextButton
                    confirm = false
                    sending = true
                    failed = false
                    scope.launch {
                        try {
                            val r = proposer.propose(proposal)
                            if (r.isSuccess) sent = true else failed = true
                        } finally {
                            sending = false
                        }
                    }
                }, modifier = Modifier.testTag("always-allow-confirm")) { Text("Send proposal") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
    if (sent) Text("Sent to Telegram for approval", color = Palette.Green, fontSize = 13.sp, modifier = Modifier.testTag("always-allow-sent"))
    if (failed) Text("Could not send the proposal. Nothing was changed.", color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("always-allow-failed"))
}

/** Board evidence affects presentation only. Never infer a dependency from the question text. */
internal fun questionImpact(
    entries: List<QuestionEntry>,
    boards: Map<String, com.billmongan.herdrdroid.board.BoardServer>,
    now: Long,
): Map<String, Pair<String, Int>> = buildMap {
    for ((server, questions) in entries.groupBy { it.source.serverId }) {
        val board = boards[server] ?: continue
        if (!board.loaded || board.replaced || !board.available || board.edits.isNotEmpty()) continue
        if (now - (board.lastSync ?: continue) !in 0L..300_000L) continue
        val cards = board.cards.values.toList()
        for ((owner, matches) in questions.groupBy { it.source.pane.coordinatorTab.trim().lowercase() }) {
            val entry = matches.singleOrNull() ?: continue
            if (owner.isBlank() || entry.state != EntryState.READY || entry.prompt == null) continue
            val blocker = cards.singleOrNull { it.status == "waiting-on-user" && it.owner.trim().lowercase() == owner } ?: continue
            val count = com.billmongan.herdrdroid.board.dependentsOf(blocker, cards)
                .filter { it.status == "waiting" }
                .map { it.owner.trim().lowercase() }.filter { it.isNotBlank() && it != owner }.distinct().size
            if (count >= 2) put(entry.key, blocker.id to count)
        }
    }
}

@Composable
internal fun ReplyDestination(tab: String, server: String, replying: Boolean = true) {
    val action = if (replying) "Reply to" else "Send to"
    Text("$action $tab on $server", color = Palette.Muted, fontSize = 13.sp,
        modifier = Modifier.testTag("reply-destination"))
}

@Composable
internal fun QuestionEntryCard(
    e: QuestionEntry, now: Long, sending: Boolean,
    vm: AppViewModel? = null,
    carried: String?,
    carriedChange: String? = null,
    policyProposer: (String) -> PolicyProposer? = { null },
    policyCard: (String, String) -> String = { _, _ -> "" },
    cardScreen: String? = null,
    whole: com.billmongan.herdrdroid.herdr.LoggedQuestion? = null,
    scanningTallAsk: Boolean = false,
    onScanTallAsk: (() -> Unit)? = null,
    onReconnect: (() -> Unit)? = null,
    onOpen: () -> Unit, onPress: (Boolean) -> Unit,
    onChoice: (Prompt, Choice) -> Unit, onKey: (Prompt, String) -> Unit, onType: (Prompt, Choice?) -> Unit,
    noteChoice: Choice? = null, noteDraft: (Choice) -> String = { "" },
    onNoteDraft: (Choice, String) -> Unit = { _, _ -> }, onSendNote: (Choice) -> Unit = {},
    onStep: ((Int, com.billmongan.herdrdroid.herdr.QTab) -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    onStepNote: (String) -> Unit = {},
    autoCountdown: String? = null,
    timedRemainingMs: Long? = null,
    onKeepWaiting: (() -> Unit)? = null,
    held: HeldCard? = null,
    canWait: (Prompt) -> Boolean = { true },
    ticks: TickDisplay? = null,
    logged: com.billmongan.herdrdroid.herdr.StructuredQuestion? = null,
) {
    val pane = e.source.pane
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
                Column(Modifier.weight(1f).clickable(onClick = onOpen).semantics { contentDescription = "Open ${pane.tabName} on ${e.source.serverLabel}" }) {
                    Text(pane.tabName, color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${e.source.serverLabel} · ${waitedText(e.since, now)}", color = Palette.Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (e.state == EntryState.ANSWERED) Text("Answered", color = Palette.Green, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag("question-answered"))
            }
            val p = e.prompt
            val checking = if (e.state == EntryState.READING || p?.readingQuestion == true)
                logged ?: vm.checkingAsk(e.source.serverId, pane) else null
            when {
                checking != null && e.state != EntryState.ANSWERED -> CheckingAsk(checking)
                e.state == EntryState.ANSWERED -> Unit
                e.state == EntryState.READING -> Text("Reading the question…", color = Palette.Muted, fontSize = 13.sp)
                e.state == EntryState.UNREAD || p == null -> {
                    Text("The app couldn't read a question on this pane's screen.", color = Palette.Muted, fontSize = 13.sp)
                    ReportButton(com.billmongan.herdrdroid.NO_CARD, known = true, mark = "${e.key}|${e.since}")
                    OutlinedButton(onClick = onOpen) { Text("Open pane") }
                }
                else -> {
                    // 2.2.13: always the whole question; a long one scrolls inside the card (CardBody).
                    val stepHandler = onStep?.takeIf {
                        (pane.agent != "claude" || e.target != null) &&
                            com.billmongan.herdrdroid.herdr.QuestionPills.tappable(pane.agent, p)
                    }
                    QuestionNavigation(vm, e.source.serverId, pane, p,
                        sending || !ticks?.sending.isNullOrEmpty() || ticks?.submit != null,
                        stepHandler, e.target as? AppViewModel.CardTarget, logged) { stepHandler ->
                        val shown = if (whole == null) p else p.withQuestionWords(whole)
                        if (shown == null) {
                            Text("The options on the pane no longer match the full question. Open the pane to check them.")
                            OutlinedButton(onClick = onOpen) { Text("Open pane") }
                            return@QuestionNavigation
                        }
                        PromptQuestion(shown, pane.agentName, onStep = stepHandler)
                        val why = cannotAnswerWhy(e)
                        val canRescan = onScanTallAsk != null && !p.readingQuestion
                        // 2.2.20: with no link the answers stay: one tapped now waits and goes by itself.
                        val offline = needsReconnect(e) && !p.terminalReview && !p.clipped && !p.readingQuestion
                        if (why == null || offline) ReplyDestination(pane.tabName, e.source.serverLabel)
                        if (why == null || offline) PromptCard(
                            shown, agent = pane.agentName, agentId = pane.agent, sending = sending, sendingLabel = "Sending…",
                            optionNotes = remember(cardScreen, p) { CardFormat.optionNotes(cardScreen, p.choices) },
                            autoExpand = !p.terminalReview && pane.agent.equals("grok", true) && p.clipped,
                            carried = carried, carriedChange = carriedChange,
                            held = held, ticks = ticks,
                            scanningTallAsk = scanningTallAsk,
                            onScanTallAsk = if (canRescan) onScanTallAsk else null,
                            onChoice = { c -> onChoice(p, c) },
                            onKey = { k -> onKey(p, k) },
                            onTypeAnswer = { onType(p, null) },
                            onTypedChoice = { c -> onType(p, c) },
                            noteChoice = noteChoice,
                            noteDraft = noteDraft,
                            onNoteDraft = onNoteDraft,
                            onSendNote = onSendNote,
                            onStep = stepHandler,
                            onBack = if (pane.agent.equals("claude", true) && com.billmongan.herdrdroid.herdr.hasUnansweredSubmitQuestions(p)) onBack else null,
                            // The terminal is the pane's own: open it there.
                            onShowTerminal = onOpen,
                        )
                        if (vm != null) StructuredStepDrafts(vm, e.source.serverId, pane.id, p, e.target as? AppViewModel.CardTarget, onStepNote)
                        if (why != null) {
                            Text(if (!offline) why else if (!canWait(p)) "${e.source.serverLabel} isn't connected right now. The app will check the question when it reconnects. You may need to tap again."
                                else "${e.source.serverLabel} isn't connected right now. An answer you give waits here and goes when it is.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("question-why"))
                            if (onReconnect != null) OutlinedButton(onClick = onReconnect, modifier = Modifier.testTag("question-reconnect")) { Text("Reconnect") }
                            OutlinedButton(onClick = onOpen) { Text("Open pane") }
                        }
                        AlwaysAllowButton(policyProposer(e.source.serverId), p, pane, card = policyCard(e.source.serverId, policyPaneLabel(pane)))
                    }
                }
            }
            e.note?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("question-note")); ReportButton(it) }
            if (autoCountdown != null) {
                Text(autoCountdown, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("auto-countdown"))
                if (onKeepWaiting != null && timedRemainingMs == null)
                    TextButton(onClick = onKeepWaiting, modifier = Modifier.testTag("auto-keep-waiting")) { Text("Keep waiting") }
            }
            timedRemainingMs?.let { remaining ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (remaining <= 0L) "Timed default picks the recommended option now."
                        else "Timed default picks the recommended option in ${remaining / 60_000 + if (remaining % 60_000L > 0) 1 else 0}m.",
                        color = Palette.Muted, fontSize = 12.sp,
                        modifier = Modifier.weight(1f).testTag("timed-default-countdown"),
                    )
                    if (onKeepWaiting != null) TextButton(onClick = onKeepWaiting, modifier = Modifier.testTag("timed-default-keep-waiting")) { Text("Keep waiting") }
                }
            }
        }
    }
}

/** A Questions card shown for reading: its keys are pressed in its pane (final review of 2.2.15, agy finding 4). */
internal const val REVIEW_KEYS_OPEN_PANE = "Opened this pane: press the dialog's keys on its card here; they go to the terminal."

internal enum class QuestionsKeyRoute { OPEN_PANE, ANSWER }

/**
 * Where a Questions card's key button goes. A card shown for reading takes its keys as Terminal does, checked against a
 * fresh terminal read of the open pane, which the Questions view does not have: it opens the pane (never the answer
 * path's false "could not be verified"). Any other key goes the answer path.
 */
internal fun questionsKeyRoute(p: com.billmongan.herdrdroid.herdr.Prompt, key: String): QuestionsKeyRoute =
    if (com.billmongan.herdrdroid.herdr.cardKeysGoToTerminal(p, key)) QuestionsKeyRoute.OPEN_PANE else QuestionsKeyRoute.ANSWER
