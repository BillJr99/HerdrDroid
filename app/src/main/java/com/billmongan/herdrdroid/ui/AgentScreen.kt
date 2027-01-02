package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.submittingCard
import com.billmongan.herdrdroid.questions.hermesApprovalText
import com.billmongan.herdrdroid.questions.sameHermesCommand
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import com.billmongan.herdrdroid.scanTallClaudeAskForPane
import com.billmongan.herdrdroid.budgetBlocked
import com.billmongan.herdrdroid.taskBudget
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.billmongan.herdrdroid.quotaOffline
import com.billmongan.herdrdroid.queueFromMenu
import com.billmongan.herdrdroid.steerClaude
import com.billmongan.herdrdroid.steersNow
import com.billmongan.herdrdroid.AnswerAct
import com.billmongan.herdrdroid.AnswerPhase
import com.billmongan.herdrdroid.HeldAnswer
import com.billmongan.herdrdroid.heldAnswer
import com.billmongan.herdrdroid.HeldCard
import com.billmongan.herdrdroid.cachedPaneRows
import com.billmongan.herdrdroid.TickDisplay
import com.billmongan.herdrdroid.tickDisplay
import com.billmongan.herdrdroid.giveCardAnswer
import com.billmongan.herdrdroid.giveTypedAnswer
import com.billmongan.herdrdroid.heldCard
import com.billmongan.herdrdroid.dismissHeldKey
import com.billmongan.herdrdroid.dismissHeldText
import com.billmongan.herdrdroid.heldKeyFor
import com.billmongan.herdrdroid.heldRowsAreOld
import com.billmongan.herdrdroid.heldTextFor
import com.billmongan.herdrdroid.heldRowsMark
import com.billmongan.herdrdroid.instantCard
import com.billmongan.herdrdroid.herdr.displayChoiceLabel
import com.billmongan.herdrdroid.herdr.displayChoiceNote
import com.billmongan.herdrdroid.herdr.displayParts
import com.billmongan.herdrdroid.deliveryHistoryShown
import com.billmongan.herdrdroid.structuredCheckingCard
import com.billmongan.herdrdroid.questionState
import com.billmongan.herdrdroid.rowsSeenAbove
import com.billmongan.herdrdroid.sentNoteFor
import com.billmongan.herdrdroid.pasteTextOnceLive
import com.billmongan.herdrdroid.sendHeldKeyOnce
import com.billmongan.herdrdroid.sendHeldTextOnce
import com.billmongan.herdrdroid.sendKeyOnceLive
import com.billmongan.herdrdroid.herdr.Checkpoints
import com.billmongan.herdrdroid.herdr.isTypedAnswerChoice
import com.billmongan.herdrdroid.herdr.screenLinks
import com.billmongan.herdrdroid.herdr.approvedAgents
import com.billmongan.herdrdroid.herdr.openCodeBackgroundDrawer
import com.billmongan.herdrdroid.herdr.backgroundSupport
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.sendAllImmediately
import com.billmongan.herdrdroid.sendAllMenuEntry
import com.billmongan.herdrdroid.sendAllProgressText
import com.billmongan.herdrdroid.stopSendAll
import com.billmongan.herdrdroid.PaneKept
import com.billmongan.herdrdroid.grokOtherSession
import com.billmongan.herdrdroid.showGrokQuestion
import com.billmongan.herdrdroid.cancelPaneDraft
import com.billmongan.herdrdroid.closeAgentMenu
import com.billmongan.herdrdroid.controlRows
import com.billmongan.herdrdroid.resumeHermesWhenReady
import com.billmongan.herdrdroid.runCommand
import com.billmongan.herdrdroid.setThinking
import com.billmongan.herdrdroid.switchMode
import com.billmongan.herdrdroid.herdr.PaneControl
import com.billmongan.herdrdroid.liveItems
import com.billmongan.herdrdroid.pickTerminal
import com.billmongan.herdrdroid.terminalPicked
import com.billmongan.herdrdroid.TranscriptMode
import com.billmongan.herdrdroid.transcript.rowsOf
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.openCardText
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Reflow
import com.billmongan.herdrdroid.herdr.Seg
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.canonicalAgent
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.questions.bangCardsInPane
import com.billmongan.herdrdroid.questions.bangRun
import com.billmongan.herdrdroid.questions.recommendedChoice
import com.billmongan.herdrdroid.cardIdentity
import com.billmongan.herdrdroid.cardLineKey
import com.billmongan.herdrdroid.confirmCardTap
import com.billmongan.herdrdroid.fileCardChat
import com.billmongan.herdrdroid.fileCardChats
import com.billmongan.herdrdroid.fileCardDialog
import com.billmongan.herdrdroid.cardLineNext
import com.billmongan.herdrdroid.cardLineSkip
import com.billmongan.herdrdroid.cardLineDismiss
import com.billmongan.herdrdroid.questions.CardItem

/** A modifier key: off, on for the next key only (tap), or held until tapped again (long-press). */
enum class Hold { OFF, ONCE, LOCKED }

/** Builds herdr's key name, such as "ctrl+r", "ctrl+alt+up" or "shift+left" (selection). */
internal fun chord(ctrl: Hold, alt: Hold, shift: Hold, key: String): String =
    buildString {
        if (ctrl != Hold.OFF) append("ctrl+")
        if (alt != Hold.OFF) append("alt+")
        if (shift != Hold.OFF) append("shift+")
        append(key)
    }

/** herdr's name for a typed character, or null when herdr has no name for it. */
private fun keyName(c: Char): String? = when {
    c == ' ' -> "space"
    c.isLetter() && c.code < 128 -> c.lowercaseChar().toString()
    c.isDigit() -> c.toString()
    c in "[]\\/;',.-=`" -> c.toString()
    else -> null
}

@Composable
private fun ChatSendDialogs(vm: AppViewModel, paneId: String) {
    val pane = vm.pane(paneId)
    vm.sendNowConfirm?.takeIf { it.paneId == paneId && it.serverId == vm.current?.id }?.let {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { vm.cancelSendNow() },
            modifier = Modifier.semantics { contentDescription = "Force send queued message" },
            title = { Text("Force send?") },
            text = { Text(if (pane?.agent == "codex") "Send this message into Codex's current turn?"
                else forceDialogText(pane?.agentName ?: "Claude", vm.current?.name ?: "this server"), color = Palette.Ink) },
            confirmButton = { TextButton(onClick = { vm.confirmSendNow() }) { Text("Send anyway") } },
            dismissButton = { TextButton(onClick = { vm.cancelSendNow() }) { Text("Cancel") } },
        )
    }
    // 2.2.13 (the user, 2026-12-01): Background found no task, but Claude holds queued messages: Send now (interrupt)?
    ForcePasteLossHost(vm, paneId, pane?.agentName ?: "The agent")
    ClaudeSendNowDialog(vm, paneId, pane?.agentName ?: "Claude")
    ClaudeRemoveDialog(vm, paneId, pane?.agentName ?: "Claude")

    // The user (2026-11-25): an approve-from-now-on option is confirmed here first, with its full label;
    // one the app can't show whole or reach only says why, and has no Confirm.
    vm.approveAllPending?.takeIf {
        it.paneId == paneId && it.serverId == vm.current?.id && !it.inQuestions
    }?.let { ApproveAllDialog(vm, it, pane?.agentName) }}

@Composable
private fun TrackChatCards(vm: AppViewModel, paneId: String, question: String?, settled: Boolean) {
    val draftServer = vm.current?.id
    val cardKey = cardLineKey(draftServer, paneId)
    val cardLineTick = vm.waiting.cardLine.tick
    // A half-drawn dialog and a complete composer can both have no question.
    val exitRead = if (settled && question == null && vm.waiting.cardLine.awaitingDialogExit(cardKey)) vm.paneTextAt else 0L
    LaunchedEffect(cardKey, settled, question, exitRead) {
        if (settled || question != null) vm.fileCardDialog(paneId, question, System.currentTimeMillis())
    }
    val heldCards = com.billmongan.herdrdroid.proseCards(paneId,
        vm.prose.paneCards(draftServer.orEmpty(), paneId).sortedBy { it.since })
    LaunchedEffect(cardKey, settled, heldCards.map { (id, w) -> Triple(id, w.draft, w.pick?.send) }) {
        if (settled || heldCards.isNotEmpty()) vm.fileCardChats(paneId, heldCards.map { (id, w) ->
            com.billmongan.herdrdroid.questions.CardLineFeed.CardChat(id, w.question.words, w.since, w.draft, w.pick?.send) })
    }
    val feed = vm.waiting.cardLine
    val withdrawn = remember(cardKey, cardLineTick) { feed.line(cardKey).order().filter { it.gone } }
    val emptyBox = vm.composerDraft(paneId).isEmpty() && vm.chatAnswerDraft(draftServer, paneId) == null
    LaunchedEffect(cardKey, settled, withdrawn, emptyBox) {
        if (!settled || withdrawn.isEmpty()) return@LaunchedEffect
        kotlinx.coroutines.delay(1500)
        if (draftServer != vm.current?.id || vm.paneTextPane != paneId) return@LaunchedEffect
        for (card in withdrawn) {
            feed.retire(cardKey, card, vm.composerDraft(paneId).isEmpty() && vm.chatAnswerDraft(draftServer, paneId) == null)
                ?.let { vm.setComposerDraft(paneId, it) }
        }
    }
}

@Composable
private fun WithdrawnAnswers(vm: AppViewModel, paneId: String) {
    val server = vm.current?.id
    val feed = vm.waiting.cardLine
    val key = cardLineKey(server, paneId)
    val withdrawn = remember(key, feed.tick) { feed.line(key).order().filter { it.gone } }
    if (vm.composerDraft(paneId).isNotEmpty() || vm.chatAnswerDraft(server, paneId) != null) {
        withdrawn.forEach { card ->
            val words = feed.unsent(card)
            if (words.isNotEmpty()) androidx.compose.foundation.text.selection.SelectionContainer { Text(words) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentScreen(vm: AppViewModel, paneId: String, readScreen: suspend (String) -> Unit = vm::readPane) {
    val pane = vm.pane(paneId)
    // 2.2.7: the unsent text lives in the view model by server and pane, so it survives leaving
    // this screen and coming back (Settings, the server list, another pane, a brief app switch).
    val draftBox = remember(vm, vm.current?.id, paneId) { ComposerDraftBox(vm, paneId) }
    androidx.compose.runtime.LaunchedEffect(draftBox) { vm.takePrefill(paneId)?.let { vm.setComposerDraft(paneId, it) } }
    var normalMessage by draftBox
    val draftServer = vm.current?.id
    // Keep answers out of the ordinary (saveable) composer. A restored message must never
    // silently become an unbound answer or be sent as chat after losing its target.
    val answerDraft = vm.chatAnswerDraft(draftServer, paneId)
    fun setAnswerDraft(draft: AppViewModel.ChatAnswerDraft?) = vm.setChatAnswerDraft(draftServer, paneId, draft)
    var fullTerminal by rememberSaveable(vm.current?.id, paneId) { mutableStateOf(vm.terminalPicked(paneId)) }
    // Terminal view shows the strip by default; Hide keys sets this so it stays hidden there. It is
    // reset on entering Terminal view, so each visit starts with the keys a key-driven screen needs.
    var keysHidden by rememberSaveable(paneId) { mutableStateOf(false) }
    var terminalDraft by rememberSaveable(draftServer, paneId) { mutableStateOf("") }
    var pastingTerminal by remember(draftServer, paneId) { mutableStateOf(false) }
    val typingAnswer = !fullTerminal && answerDraft != null
    // 2.3.2: an answer typed before Android ended the app goes back once this pane has been read.
    LaunchedEffect(vm.paneText, vm.pane(paneId)?.status, vm.link, vm.locked) {
        if (draftServer != null) vm.restoreKeptAnswer(draftServer, paneId)
    }
    val message = if (fullTerminal) terminalDraft else answerDraft?.text ?: normalMessage
    fun editMessage(text: String) {
        val draft = answerDraft
        when {
            fullTerminal -> terminalDraft = text
            draft != null -> setAnswerDraft(draft.withText(text))
            else -> normalMessage = text
        }
    }
    androidx.compose.runtime.SideEffect {
        if (draftServer != null) vm.noteVoiceComposerDraft(draftServer, paneId,
            normalMessage.isNotBlank() || answerDraft?.text?.isNotBlank() == true || terminalDraft.isNotBlank())
    }
    var warningGuidance by remember(draftServer, paneId) { mutableStateOf<String?>(null) }
    var confirmCtrlC by remember { mutableStateOf(false) }

    var ctrl by remember { mutableStateOf(Hold.OFF) }
    var alt by remember { mutableStateOf(Hold.OFF) }
    var shift by remember { mutableStateOf(Hold.OFF) }
    /** The slash command whose screen is showing, until you go back to the chat. */
    var commandScreen by rememberSaveable(paneId) { mutableStateOf<String?>(null) }
    LaunchedEffect(fullTerminal) {
        if (fullTerminal) keysHidden = false
        else {
            commandScreen = null
            warningGuidance = null
        }
    }
    // 2.1.4: while the terminal shows a usage dialog the app opened, it stays open; going back to the
    // chat, to another pane or out of the app closes it, and the app checks that it closed.
    LaunchedEffect(paneId, commandScreen) {
        vm.usageViewShown(paneId, commandScreen?.let { com.billmongan.herdrdroid.herdr.opensUsageDialog(vm.pane(paneId)?.agent, it) } == true)
    }
    androidx.compose.runtime.DisposableEffect(paneId) { onDispose { vm.usageViewShown(paneId, false) } }
    var menu by remember { mutableStateOf(false) }
    var closingTmp by remember { mutableStateOf<AppViewModel.Session?>(null) }
    var budgeting by remember(paneId) { mutableStateOf<String?>(null) }
    var choosingModel by remember { mutableStateOf(false) }
    var showSaved by remember { mutableStateOf(false) }
    var showDoneWhen by remember { mutableStateOf(false) }
    var showCommand by remember(vm.current?.id, paneId) { mutableStateOf(false) }
    val kept = vm.keptPane.at(vm.current?.id, paneId)
    var tmpSendOrigin by remember(draftServer, paneId) { mutableStateOf<TmpSendOrigin?>(null) }
    // Cold start on this server: the menu needs the pinned probe, so refresh it once for this
    // server/pane while this screen is live (no polling; the sheet/drawer refresh paths remain).
    LaunchedEffect(draftServer, paneId) {
        if (draftServer != null && vm.tmpProbeFor(draftServer) !is com.billmongan.herdrdroid.herdr.TmpProbeResult.Supported) vm.refreshTmpProbe(draftServer)
    }
    var hermesMenu by remember { mutableStateOf(false) }
    /** 2.2.0: the mode, thinking and sessions dialogs. */
    var choosingMode by remember { mutableStateOf<String?>(null) }
    var choosingThinking by remember { mutableStateOf(false) }
    var choosingSession by remember { mutableStateOf(false) }
    /** Find in chat: what to look for, and which match is showing. */
    var finding by rememberSaveable(paneId) { mutableStateOf(false) }
    var findText by rememberSaveable(paneId) { mutableStateOf("") }
    var findAt by remember(paneId) { mutableStateOf(0) }
    val keyboardUp = androidx.compose.foundation.layout.WindowInsets.isImeVisible
    // 2.3.24: the Send tap puts the held card up and takes the keyboard down in the same frame.
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val textSize = vm.current?.textSize ?: 12.5f
    var pinch by remember { mutableFloatStateOf(1f) }
    val liveSize = (textSize * pinch).coerceIn(8f, 24f)
    val isHermes = pane?.agent?.lowercase() == "hermes"
    val showGateway = isHermes || pane?.let(com.billmongan.herdrdroid.herdr.HermesTelegramScreen::identified) == true
    // 2.2.7: until the pane is in the server's list its agent is unknown: the title bar says
    // "Loading…" (no "?" tile, no raw pane id), then after a short wait the pane's last known label.
    var identityWaitedOut by remember(vm.current?.id, paneId) { mutableStateOf(false) }
    val paneUnknown = pane == null
    LaunchedEffect(vm.current?.id, paneId, paneUnknown) {
        if (paneUnknown && !identityWaitedOut) {
            kotlinx.coroutines.delay(PANE_IDENTITY_WAIT_MS)
            identityWaitedOut = true
        }
    }
    val identity = paneIdentity(pane, paneId, identityWaitedOut, if (paneUnknown) vm.paneLabelGuess(paneId) else null, ::paneTitleName)
    var hermesLive by rememberSaveable(paneId) { mutableStateOf(false) }
    val hermesChat = if (isHermes && (hermesLive || hermesMenu)) vm.hermesChat() else null
    fun returnToHermesPane() {
        hermesChat?.returnToPane()
        hermesLive = false
    }
    // 2.2.12: a Hermes prompt opened from the Questions view or an alert shows in the live chat.
    val hermesOpen = vm.pendingHermesOpen
    LaunchedEffect(isHermes, hermesOpen) {
        if (isHermes && hermesOpen != null) {
            vm.pendingHermesOpen = null
            hermesLive = true
            vm.hermesChat(externalFirst = true)?.let { if (it.externalSession?.id != hermesOpen.id) it.open(hermesOpen) }
        }
    }
    LaunchedEffect(hermesMenu, hermesChat) {
        if (hermesMenu && hermesChat != null) while (true) {
            hermesChat.refreshSessions()
            kotlinx.coroutines.delay(5_000)
        }
    }
    val live = isHermes && hermesLive
    val liveNow by rememberUpdatedState(live)
    val structured = vm.transcriptState == TranscriptMode.ON && !fullTerminal
    // 2.2.20: the chat and the terminal of each pane stay where they were left, across panes and views.
    val place = vm.viewPlaces.of(vm.current?.id, paneId, pane)
    val listState = place.chat

    // The agent's own session log, every 1.5 seconds, where there is one to read. When there
    // isn't, the screen view below is used and the log is looked for again every 15 seconds.
    // After an app /resume, follow that session until herdr reports another, the pane changes, or the
    // wait ends. The wait ending clears this chat and blocks sends until herdr's session is read back.
    val hermesFollow = if (isHermes) vm.hermesPendingSession(paneId) ?: pane?.sessionId else null
    LaunchedEffect(paneId, hermesFollow) {
        vm.resetTranscript(paneId)
        var tick = 0
        var streamFailures = 0
        while (kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive != false) {
            val followStarted = vm.transcriptClock()
            var followed = false
            if (!liveNow && vm.inFront && vm.hasTranscriptReader(paneId)) {
                // Once the log is found, stream it (replies show within about a third of a
                // second); if streaming doesn't work here, poll every 1.5 seconds instead.
                // A follow that returns at once waits out the same gap, so a dead stream cannot spin.
                // 2.2.32: a kept copy is confirmed by one read first: a stream may say nothing until the log grows.
                if (vm.transcriptState == TranscriptMode.ON && !vm.transcriptSaved && streamFailures < 3) {
                    followed = vm.followTranscript(paneId)
                    if (followed) streamFailures = 0 else streamFailures++
                }
                // 2.2.2: and at once while the view waits for this visit's answer (an agent that started mid-visit).
                if (!followed && (vm.transcriptState != TranscriptMode.OFF || tick % 10 == 0 || !vm.screenViewReady(paneId)))
                    vm.readTranscript(paneId)
            }
            tick++
            val ran = vm.transcriptClock() - followStarted
            kotlinx.coroutines.delay(if (followed && ran >= 1_500L) 0 else 1_500L)
        }
    }
    LaunchedEffect(pane?.sessionId, vm.liveSession(paneId)?.sid) {
        if (isHermes) vm.noteHermesResumeReported(paneId)
    }
    // Questions can arrive in a working pane before its status flips to Needs you. Use the same
    // ordered screen read (and its independent SSH channel), not a second probe or the chat log.
    fun canReadScreen() = vm.inFront && !vm.locked && vm.link == Link.CONNECTED &&
        (vm.screen as? Screen.Agent)?.paneId == paneId
    val screenReadable = canReadScreen()
    // 2.2.19: set below from the card: the raw-key answer panel is up ([ChatRawAnswer]) and a question is still being read.
    var rawAnswerOn by remember(paneId) { mutableStateOf(false) }
    var questionPending by remember(paneId) { mutableStateOf(false) }
    val cadence = remember(paneId) { ChatCadence() }
    LaunchedEffect(vm, paneId, structured, fullTerminal, screenReadable, pane?.status == Status.NEEDS_YOU) {
        // 2.2.20: in Terminal view too, where the card stands under the terminal and must go or change with the question.
        while (screenReadable && canReadScreen()) {
            // 2.2.19: a status change or a new log entry ends the wait early ([ChatCadence.pause]).
            fun signs() = vm.pane(paneId)?.status to if (vm.transcriptPane == paneId) vm.transcriptItems.lastOrNull() else null
            val seen = signs()
            // 2.2.12 crash fix: a failed read is shown and the loop goes on; it never kills the app.
            vm.guardScreenRead(paneId) { readScreen(paneId) }
            // 2.2.19: fast while a question on screen is not yet a confirmed card ([ChatCadence]).
            cadence.pause(cadence.gapMs(vm.pane(paneId)?.status, liveNow || fullTerminal, vm.paneReadProblem != null, structured, questionPending), seen, ::signs)
        }
    }
    // The list every 4 s, every 2 s while the drawer and its badges are out (2.1.4); herdr's own
    // wait reads it at once on a change in between.
    LaunchedEffect(paneId, vm.drawerOpen) {
        while (true) {
            kotlinx.coroutines.delay(com.billmongan.herdrdroid.herdr.NeedsYouCadence.listGapMs(vm.drawerOpen))
            if (vm.inFront) vm.refreshPanes()
        }
    }
    // What runs under this agent (subagents, background tasks, processes), every 5 seconds.
    LaunchedEffect(paneId) {
        if (vm.link == Link.CONNECTED) vm.refreshContextIfNeeded()
        if (vm.link == Link.CONNECTED) vm.refreshQuotasOnReturn(paneId)
        while (true) {
            if (vm.inFront) {
                vm.refreshWork(paneId)
                // 2.2.18: Claude's screen too, so Send immediately on a queued message is judged on a fresh read in Chat.
                vm.refreshWorkScreen(paneId)
            }
            kotlinx.coroutines.delay(5_000)
        }
    }

    // Terminal text and its key target come from the same occupant-checked read.
    val screenView = !structured && !live
    // 2.2.15: Background and Ctrl+Enter left this menu for the running pill's view, so an open menu no longer reads the pane.
    val terminalControls = screenView || (rawAnswerOn && !fullTerminal) || vm.showKeys || ctrl != Hold.OFF || alt != Hold.OFF || shift != Hold.OFF ||
        commandScreen != null || paneId in vm.backgroundingPanes
    val terminalChat = screenView && !fullTerminal
    LaunchedEffect(vm, paneId, draftServer, terminalControls, screenReadable, terminalChat) {
        if (terminalControls) while (screenReadable && canReadScreen()) {
            vm.guardScreenRead(paneId) { vm.readTerminalPane(paneId, chatView = terminalChat) }
            kotlinx.coroutines.delay(if (vm.pane(paneId)?.status == Status.NEEDS_YOU) 750 else 1_500)
        }
    }
    androidx.compose.runtime.DisposableEffect(vm, paneId, draftServer, terminalControls) {
        onDispose { vm.clearTerminalFrame(keepHistory = !place.terminalFollow.following) }
    }
    val terminalFrame = vm.terminalFrame(paneId)
    val follow = place.terminalFollow
    // 2.2.20: until the first live frame, the rows the app already holds. To look at only.
    val heldRows = if (terminalFrame == null && screenView) remember(paneId, vm.heldRowsMark(paneId)) { vm.cachedPaneRows(paneId) } else null
    LaunchedEffect(paneId, fullTerminal, terminalFrame == null) { if (fullTerminal && terminalFrame != null) vm.endOpeningPreview(paneId) }

    /** Sends one key with whatever modifiers are on, then lets go of the one-shot ones. */
    fun press(key: String) {
        val chorded = chord(ctrl, alt, shift, key)
        // An accepted key clears an earlier refused-input note (never a held send's notice).
        fun clearArrowRefusal() = vm.clearInputRefusal(paneId)
        if (terminalFrame != null) {
            clearArrowRefusal()
            vm.sendTerminalKeys(paneId, terminalFrame, chorded)
        } else if (heldRows != null) {
            // What is drawn may be old: the key waits for the live screen and goes only if that is the same one.
            vm.sendKeyOnceLive(paneId, heldRows, chorded)
        } else {
            // 2.2.18: a tall-Ask scan clears the painted frame while a dialog shows, so the key bar
            // must not die with it. With no card open, the frame-less send verifies a fresh read of
            // the pane itself. With a card open, the key goes only through the card's checked path
            // (a fresh read must show the same dialog and the occupant the card was read for, as the
            // card's own keys do), and only when the card and that occupant come from one verified
            // read: the card's text is the read's text and the read has a target. Otherwise the tap
            // is refused and nothing is sent, never sent against whoever holds the pane id now.
            val text = vm.openCardText(paneId)
            val card = text?.let { vm.cardParse(paneId, it) }
            // openCardText falls back to the opening preview before any read has landed. Preview text has
            // no read target behind it, so the card counts as read only when its text is the read's own.
            val readText = vm.paneText.takeIf { vm.paneTextPane == paneId }
            val cardIsFromRead = text != null && text == readText
            val target = vm.paneTextTarget?.takeIf { vm.paneTextPane == paneId && vm.paneReadProblem == null && it.pane.id == paneId }
            // Order matters: "no card" is tested first, so it also covers the case with no target, and
            // only a card with a verified read reaches the card path. Anything else is refused.
            when {
                card == null -> { clearArrowRefusal(); vm.sendTerminalKeys(paneId, null, chorded) }
                target != null && cardIsFromRead -> { clearArrowRefusal(); vm.sendCardReviewKey(paneId, card, chorded, target.pane) }
                // Shown on this screen as a send notice (vm.error renders only on Servers and Settings).
                else -> vm.current?.id?.let { sid ->
                    vm.noteInputRefusal(
                        sid, paneId,
                        if (vm.paneReadProblem != null) com.billmongan.herdrdroid.ARROW_FAILED_READ_REFUSAL
                        else com.billmongan.herdrdroid.ARROW_UNVERIFIED_CARD_REFUSAL,
                    )
                }
            }
        }
        if (fullTerminal) follow.reopen() // an answer shows what the pane did next
        if (ctrl == Hold.ONCE) ctrl = Hold.OFF
        if (alt == Hold.ONCE) alt = Hold.OFF
        if (shift == Hold.ONCE) shift = Hold.OFF
    }
    val modifiersOn = ctrl != Hold.OFF || alt != Hold.OFF || shift != Hold.OFF
    // Entering Terminal view shows the keys once. A slash command stays open when the user hides them.
    val keysVisible = (fullTerminal && !keysHidden) || vm.showKeys || modifiersOn
    /** 2.2.20: Edit on a waiting message: its text goes back under what is in the message box, never into an answer. */
    fun backToBox(text: String) {
        fun under(box: String) = if (box.isBlank()) text else box.trimEnd() + "\n" + text
        if (fullTerminal) terminalDraft = under(terminalDraft) else normalMessage = under(normalMessage)
    }
    val quote: (String) -> Unit = { q -> editMessage(q.lines().joinToString("\n") { "> $it" } + "\n\n") }

    // As the list shows it: Done becomes Idle once you have opened it here.
    val status = pane?.let {
        val reported = vm.shownStatus(it)
        if (reported == Status.NEEDS_YOU && vm.openCodeComposerIsCurrent(it)) Status.IDLE else reported
    } ?: Status.UNKNOWN
    // Only this agent's screen: never one read from the agent you just left.
    val liveScreenText = if (vm.paneTextPane == paneId) vm.paneText else ""
    // 2.2.20: the question kept in memory, drawn until this visit's read has settled; an answer reads the live one first.
    val instant = vm.instantCard(paneId)
    // 2.2.20: the raw prefetch gates the raw-key panel even when the instant card hides the preview below.
    val rawPreview = vm.prefetchedPaneText(paneId)
    val openingPreview = if (instant != null) null else rawPreview
    val screenText = openingPreview ?: liveScreenText
    val backgroundDrawer = vm.paneReadProblem == null && openCodeBackgroundDrawer(pane?.agent, screenText)
    val shownTarget = vm.paneTextTarget?.takeIf { vm.paneTextPane == paneId && vm.paneReadProblem == null }
    // Never an empty card (1.4.2): one with no options always shows the screen region or a note.
    // While the latest read failed, no card is built from the last screen: its buttons would answer
    // whatever the pane shows now (1.4.2, from review). If the agent waits, the card says the screen
    // couldn't be read and offers the keys and Show terminal.
    val usageOverlay = vm.usageOverlayFor(paneId)
    val dismissingUsage = vm.usageDismissInFlight(paneId)
    val usageBlocksInput = usageOverlay != null || dismissingUsage
    // 2.2.1: an informational panel read off the last screen (status, session info, help...), for its card.
    val shownPanel = remember(screenText, pane?.agent) {
        if (vm.paneReadProblem == null) com.billmongan.herdrdroid.herdr.infoPanelOn(pane?.agent, screenText) else null
    }
    val waitingForHermes = vm.waitingForHermesComposer(paneId)
    val parsedPrompt: Prompt? = if (usageOverlay != null) null
        else if (instant != null) instant.prompt
        else if (vm.paneReadProblem != null) {
            vm.structuredCheckingCard(paneId)
                ?: if (status == Status.NEEDS_YOU)
                    com.billmongan.herdrdroid.herdr.unreadQuestionCard(pane?.agentName ?: "The agent")
                else null
        }
        // 2.2.2: a question card shows once the reads confirmed it (a complete dialog, read the same
        // twice), parsed exactly as the read path parses it (pi's live question included); until then a
        // neutral card with no options or keys, never chat text as the question.
        else vm.questionCardFor(paneId, vm.cardParse(paneId, screenText)
            ?.takeIf { !it.codexQuestion || shownTarget != null }, pane?.agentName ?: "The agent",
            liveScreenText.takeIf { openingPreview == null && shownTarget != null })
            ?: vm.structuredCheckingCard(paneId, screenVisible = screenText.isNotBlank()).takeIf { openingPreview == null }
    // An agent's error on screen (1.4.2): shown as a banner when there is no question.
    // Not from the last screen while the latest read failed (1.4.2, from review).
    // 2.2.0: as its own card, with OpenCode's failed turn read whole; acknowledged ones are hidden.
    val errorNotice = remember(screenText, pane?.agent) {
        pane?.let { com.billmongan.herdrdroid.herdr.agentErrorNotice(screenText, it.agent, it.agentName) }
    }.takeIf { parsedPrompt == null && vm.paneReadProblem == null }
    val agentError: String? = errorNotice?.summary
    val shownError = errorNotice?.takeUnless { pane != null && vm.errorAcknowledged(vm.current?.id, pane, it) }
    // 2.1.4 (the user: "it showed the orange ... waiting on you icon but didn't actually render the
    // question in chat"): while the pane shows as needing you, a card is always there, the parsed
    // one or a card that says the question couldn't be read and offers a fresh read in Chat.
    val visibleDraft = vm.paneDraft?.takeIf { vm.paneTextPane == paneId && it.target.pane.id == paneId }
    val stuckDraftOnScreen = vm.paneReadProblem == null && !com.billmongan.herdrdroid.herdr.hasRealDialogSignal(screenText, pane?.agent) &&
        ((visibleDraft != null && !visibleDraft.heldByQuestion) ||
            com.billmongan.herdrdroid.herdr.isStuckComposerDraft(screenText, pane?.agent))
    val readPrompt: Prompt? = com.billmongan.herdrdroid.herdr.withNeedsYouCard(status, parsedPrompt,
        suppressed = usageBlocksInput || backgroundDrawer || agentError != null || stuckDraftOnScreen,
        agent = pane?.agentName ?: "The agent", codexActivityViewport = vm.codexActivityViewport(paneId),
        visibleScreen = screenText.takeIf { vm.paneReadProblem == null }, agentId = pane?.agent)
    // 2.2.19 (the user: "Terminal view often works when chat view doesn't"): with no confident card, or after a refused
    // send, Chat offers the live terminal's keys and a text field ([ChatRawAnswer]), Terminal's own send path.
    val promptOnScreen = remember(screenText, pane?.agent) {
        vm.paneReadProblem == null && ChatFallback.promptLike(screenText, pane?.agent)
    }
    // A question dialog the log says is open is never left as chat text only, whatever the screen read gave.
    val logItems = if (vm.transcriptPane == paneId) vm.liveItems else emptyList()
    val promptLike = promptOnScreen || remember(logItems, status) { TextQuestion.dialogOpenInLog(logItems, status) }
    val rawArmed = vm.rawAnswerNote(paneId) != null
    // 2.2.20 (the user: the fallback "comes up when not needed just the card hasn't finished rendering yet"): only once
    // the question is proven unreadable; until then the card's place says that it is being read ([QuestionState]).
    // Kept rows say nothing about a question that can't be read: the panel waits for this visit's own read.
    val fallbackInUse = remember(paneId) { FallbackInUse() }
    val questionView = vm.questionState(paneId, status == Status.NEEDS_YOU, readPrompt, promptLike).let { state ->
        fallbackInUse.view(QuestionView(state, com.billmongan.herdrdroid.herdr.cardFor(state, readPrompt,
            pane?.agentName ?: "The agent", screenText),
            pane != null && !usageBlocksInput && !backgroundDrawer && (rawPreview == null || rawArmed) &&
            ChatFallback.offered(state, rawArmed)))
    }
    val prompt = questionView.prompt
    val rawAnswerWanted = questionView.fallback
    // The question a parser read; the unread-question card leaves the chat's open questions in place.
    val questionCard: Prompt? = prompt?.takeUnless { it.unreadQuestion || it.readingQuestion }
    val questionOpen = vm.confirmedComposerQuestion(questionCard, openingPreview != null) != null
    // hd-async-questions-1231 part 7: this pane's one question line. The dialog and the question in the chat
    // file into it; a newer question waits behind the open card instead of covering it, and the bar above the
    // card says where the open card is and offers Next and Skip.
    val cardLineTick = vm.waiting.cardLine.tick
    val cardKey = cardLineKey(vm.current?.id, paneId)
    val drawnCard: CardItem? = remember(cardKey, cardLineTick, questionCard?.question) {
        questionCard?.let { vm.waiting.cardLine.line(cardKey).item(cardIdentity(paneId, it.question)) }
    }
    val drawnIdentity = drawnCard?.identity
    val drawnGeneration = drawnCard?.generation ?: -1L
    // The card the line shows: its open one, or the next waiting one once that card is gone. A question
    // behind a live open card waits; a question whose predecessor left the screen takes the display.
    val cardShownIdentity = remember(cardKey, cardLineTick) { vm.waiting.cardLine.line(cardKey).shown()?.identity }
    // 2.3.24: every question this pane waits with is a card in its line; a newer one waits behind the open card.
    val proseCards = pane?.let { com.billmongan.herdrdroid.proseCards(paneId, vm.prose.cardsOf(vm.current?.id.orEmpty(), it)) }.orEmpty()
    val cardTapConfirmed = {
        drawnIdentity != null && vm.confirmCardTap(vm.current?.id, paneId, drawnIdentity, drawnGeneration)
    }
    TrackChatCards(vm, paneId, questionCard?.question,
        !vm.locked && vm.inFront && shownTarget != null && openingPreview == null && pane != null && vm.link == Link.CONNECTED &&
        (questionView.state == com.billmongan.herdrdroid.herdr.QuestionState.NONE || questionCard != null))
    androidx.compose.runtime.SideEffect {
        rawAnswerOn = rawAnswerWanted
        questionPending = questionView.state == com.billmongan.herdrdroid.herdr.QuestionState.READING || ChatFallback.pending(prompt, promptLike)
    }
    LaunchedEffect(paneId, rawArmed, status, prompt == null, promptLike) {
        if (rawArmed && status != Status.NEEDS_YOU && prompt == null && !promptLike) vm.disarmRawAnswer(paneId)
    }
    // A question, or any other card, waits in Chat, also one that could be read only after the way here.
    fun chatHasCard() = commandScreen != null || prompt != null || rawAnswerWanted || promptLike ||
        showGateway && vm.hermesGatewayPrompts.isNotEmpty() || pane != null && (vm.bangCardsInPane(pane).isNotEmpty() || vm.waiting.chat.rows(vm.current?.id.orEmpty(), pane).isNotEmpty())
    // Even a single digit without Enter can select an answer.
    fun mayPaste(text: String) = directTerminalText(text, questionOpen || status == Status.NEEDS_YOU ||
        vm.pane(paneId)?.status == Status.NEEDS_YOU || vm.terminalReadProblem != null || chatHasCard())
    fun send(steer: Boolean = false, pasteOnly: Boolean = false) {
        if (draftServer != vm.current?.id) return
        if (!fullTerminal && answerDraft == null && message != normalMessage) return
        if (fullTerminal) {
            val text = terminalDraft
            if (text.isBlank() || pane == null || pastingTerminal) return
            // 2.2.15 (the user: "I seem to have to hit enter myself on the virtual keyboard after hitting the blue
            // send button which just queues into the window"): Send in the Terminal view submits the message
            // through the Chat view's own route ([AppViewModel.sendComposerText]: the agent's typing, Enter and
            // read-back, held for a dialog on its fresh read). Only a usage panel or OpenCode's background
            // drawer, which take raw keys, still get the text pasted as at the keyboard.
            if (pasteOnly && (terminalFrame == null || !mayPaste(text))) return
            if (pasteOnly || !questionOpen && (usageBlocksInput || backgroundDrawer)) {
                // A paste waits for the live frame like a key (never refused at once); the draft stays until it goes.
                if (heldRows != null) {
                    vm.pasteTextOnceLive(paneId, heldRows, text, direct = pasteOnly,
                        started = { pastingTerminal = true },
                        finished = { pastingTerminal = false }) {
                        if (terminalDraft == text) terminalDraft = ""
                    }
                    follow.reopen()
                    return
                }
                pastingTerminal = true
                vm.pasteTerminalText(paneId, terminalFrame, text, direct = pasteOnly, finished = { pastingTerminal = false }) {
                    if (terminalDraft == text) terminalDraft = ""
                }
                follow.reopen()
                return
            }
            val route = vm.sendComposerText(pane, text, questionCard, shownTarget, terminalView = true,
                holdForAgent = waitingForHermes, displayedServer = draftServer, terminal = terminalFrame,
                preview = openingPreview != null, steer = steer)
            if (route != AppViewModel.ComposerRoute.NONE && terminalDraft == text) terminalDraft = ""
            follow.reopen()
            return
        }
        if (usageBlocksInput || backgroundDrawer) {
            // 2.2.20: a panel over the agent's input box: the message waits here until the panel is closed.
            // Not a "! command", which only Execute may type.
            if (answerDraft == null && pane != null && composerBangSendLabel(false, false, questionCard, pane.agent, normalMessage) == null) vm.queueComposerWhenIdle(pane, normalMessage, questionCard,
                preview = openingPreview != null, displayedServer = draftServer)
            return
        }
        val draft = answerDraft
        if (draft != null) {
            // 2.3.24: the held card (with this text) is on screen the moment Send is tapped; the keyboard and
            // the composer bar go in the same frame, and the button is off before any remote call.
            if (!vm.giveTypedAnswer(draftServer, pane, questionCard, draft)) {
                vm.sendChatAnswerDraft(shownTarget ?: vm.cardTarget(paneId), questionCard, draft) {
                    if (vm.chatAnswerDraft(draftServer, paneId) == draft) setAnswerDraft(null)
                }
            } else if (vm.chatAnswerDraft(draftServer, paneId) == draft &&
                vm.heldAnswer(draftServer, paneId)?.phase == AnswerPhase.SENDING) {
                keyboard?.hide()
                setAnswerDraft(null)
            }
            return
        }
        if (normalMessage.isNotBlank() && pane != null) {
            val text = normalMessage.trim()
            if (pane.agent == "claude" && questionCard == null && !vm.goesBehind(pane) && (steer || !vm.sendWaits(pane)) && (openingPreview != null || vm.hasPendingQuestion(pane))) {
                val snapshot = normalMessage
                vm.sendToFreshClaudeComposer(vm.cardTarget(paneId), text) {
                    if (draftServer == vm.current?.id && vm.composerDraft(paneId) == snapshot) vm.clearComposerDraft(paneId)
                    if (steer) vm.steerClaude(pane, text)
                }
                return
            }
            if (composerBangSendLabel(fullTerminal, false, questionCard, pane.agent, normalMessage) != null) {
                if (!com.billmongan.herdrdroid.herdr.isTypedBangCommand(pane.agent, normalMessage)) return
                val snapshot = normalMessage
                if (vm.composerDraft(paneId) != snapshot) return // A second tap: the first one took it.
                com.billmongan.herdrdroid.questions.runTypedBangCommand(vm, pane, text) {
                    if (draftServer == vm.current?.id && vm.composerDraft(paneId) == snapshot) vm.clearComposerDraft(paneId)
                }
                return
            }
            val route = vm.sendComposerText(pane, text, questionCard, shownTarget, terminalView = fullTerminal,
                holdForAgent = waitingForHermes, displayedServer = draftServer, terminal = terminalFrame,
                preview = openingPreview != null, steer = steer)
            if (route != AppViewModel.ComposerRoute.SENT) return
            // A slash command answers on the screen (a menu, a sign-in code), not in the agent's log,
            // so show the screen and the keys to move through it.
            // 2.1.4: not for /btw, whose answer the app reads into the chat and then closes.
            // 2.2.7: a slash command only ("/model"), never a path such as an attachment's ("/home/…").
            if (com.billmongan.herdrdroid.herdr.isSlashCommand(text) && !live && com.billmongan.herdrdroid.herdr.btwQuestion(pane.agent, text) == null) { fullTerminal = true; commandScreen = text.substringBefore(' ') }
        }
    }
    // The terminal (and screen) view follows new output only while you are at the bottom; once you
    // scroll up it stays where you put it, through updates and view switches (1.2.7; before, every
    // update jumped to the bottom). "Latest" below brings it back.
    val scroll = place.terminal
    val termScope = androidx.compose.runtime.rememberCoroutineScope() // outlives the Latest chip, so its scroll finishes
    var termFollow by follow::following
    // 2.2.15: Show terminal on a Send anyway dialog for this pane.
    androidx.compose.runtime.LaunchedEffect(com.billmongan.herdrdroid.herdr.SendAnyway.terminalFor, paneId) {
        if (com.billmongan.herdrdroid.herdr.SendAnyway.terminalFor == paneId) {
            com.billmongan.herdrdroid.herdr.SendAnyway.terminalFor = null
            fullTerminal = true; termFollow = true
        }
    }
    val chatFollow = place.chatFollow
    val scrollingScreenText = if (screenView) {
        (terminalFrame?.unwrappedChatText.takeIf { terminalChat } ?: terminalFrame?.text ?: heldRows).orEmpty()
    } else screenText
    // 2.2.12: the terminal view always opens at the live bottom, and a new question or approval
    // dialog appearing brings it back there even when it directly replaces another dialog.
    // Focus following uses only the active verified dialog on the full Terminal path.
    val version = vm.versionOf(paneId)
    val dialogState = remember(fullTerminal, terminalFrame?.text, pane?.agent, version, prompt, status) {
        if (!fullTerminal) TerminalDialogState(identity = null, focusedLine = null)
        else terminalDialogState(terminalFrame?.text, pane?.agent, version, prompt, status)
    }
    val terminalFocusedLine = if (fullTerminal) dialogState.focusedLine else null
    // Following stops the moment your finger starts dragging (not when it lifts, which let new
    // output pull the view down mid-drag) and resumes only if you let go at the bottom (1.2.8).
    val cardPlace = rememberCardPlace(scroll)
    TerminalFollowEffects(scroll, follow, scrollingScreenText, enabled = !structured, focusedLine = terminalFocusedLine, place = cardPlace,
        readQuestionFirst = !fullTerminal && prompt?.codexQueued == true)
    TerminalDialogFollowEffect(fullTerminal, dialogState.identity, follow)
    // 2.2.19 (the user: "Make sure I can scroll up in terminal view as far as I want"): reaching the top of
    // the Terminal view reads the next older page of herdr's scrollback, and the view keeps its place.
    val terminalHistory = if (fullTerminal) vm.terminalHistory(paneId) else null
    val readingText = place.terminalText((terminalFrame?.text ?: heldRows).orEmpty(), dialogState.identity)
    val seenAbove = if (fullTerminal) remember(paneId, readingText) { vm.rowsSeenAbove(paneId, readingText) } else emptyList()
    var placedSeq by remember(place) { androidx.compose.runtime.mutableIntStateOf(terminalHistory?.seq ?: 0) }
    var rowsAdded: () -> Unit = {}
    if (fullTerminal) {
        // 2.2.20: the next page is read a screen before the top, so scrolling does not stop there.
        LaunchedEffect(vm, paneId, scroll) {
            androidx.compose.runtime.snapshotFlow {
                val h = vm.terminalHistory(paneId)
                // Page numbers that moved at the computer start it over: only a new scroll to the top reads again then.
                val startedOver = h != null && h.seq > 0 && !h.scrollback.loaded
                val nearTop = scroll.maxValue > 0 && scroll.value < scroll.viewportSize && !follow.following
                // 2.3.2: a full-screen agent's few rows can fit whole, with nothing to scroll: what is above them is read at once.
                val fits = scroll.maxValue == 0 && scroll.viewportSize > 0 && h?.scrollback?.loaded != true && h?.problem == null
                ((nearTop || fits) && !startedOver && vm.terminalFrame(paneId) != null) to (h?.seq ?: 0)
            }.collect { (nearTop, _) -> if (nearTop) vm.loadTerminalHistory(paneId, older = true) }
        }
        val rowPx = with(androidx.compose.ui.platform.LocalDensity.current) { (liveSize * 0.88f * 1.35f).sp.toPx() }
        val historySeq = terminalHistory?.seq ?: 0
        // Once the taller text is placed and before it is drawn, so the rows being read never move, finger down or not.
        rowsAdded = {
            if (historySeq != placedSeq) {
                placedSeq = historySeq
                val h = terminalHistory
                val added = if (h == null) 0 else if (h.prepended >= 0) h.prepended
                    else h.scrollback.display(readingText).rows.size.let { if (it == 0 && h.scrollback.noScrollback) seenAbove.size else it }
                if (added > 0 && !follow.following) scroll.dispatchRawDelta(added * rowPx)
            }
        }
    }
    val onZoom by rememberUpdatedState<(Float) -> Unit> { z -> pinch = (pinch * z) }
    val onZoomEnd by rememberUpdatedState<() -> Unit> {
        if (pinch != 1f) {
            vm.setTextSize(liveSize)
            pinch = 1f
        }
    }
    val pinchToZoom = Modifier.pointerInput(Unit) {
        // Two fingers change the text size; one finger still scrolls.
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var zoomed = false
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } >= 2) {
                    val z = event.calculateZoom()
                    if (z != 1f) {
                        onZoom(z)
                        zoomed = true
                        event.changes.forEach { it.consume() }
                    }
                }
            } while (event.changes.any { it.pressed })
            if (zoomed) onZoomEnd()
        }
    }
    // 1.2.8 (the user: "show the question and text in the chat area ... so I can scroll to read it,
    // and just the answer buttons in the card"): the question, and what the agent said before it,
    // sit in the chat or terminal as the agent's message; the orange card below holds the answers.
    val sendNotice = vm.sendNoticeFor(paneId)
    val idleQueue = vm.queued.filter { it.paneId == paneId && it.serverId == vm.current?.id }
    val unsent = vm.removableSendsFor(paneId)
    val heldForDraft = vm.isPaneDraftHold(sendNotice) || unsent.any { vm.isPaneDraftHold(it.held) }
    val queuedForDraft = idleQueue.any { vm.isPaneDraftHold(it.note) }
    val showChatDraft = !fullTerminal && !live
    val bangScrolledUp by rememberUpdatedState { if (structured) !chatFollow.stick.value else !termFollow }
    val bangPlaces = remember(paneId) { BangPlaces { bangScrolledUp() } }
    // 2.2.33 (asked for: "don't show question cards in terminal view"): no card of any kind stands in Terminal view.
    val cardState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val promptCard: @Composable () -> Unit = { CardsInChat(fullTerminal, paneId, cardState) { WithQuestionAdvice(vm, vm.current?.id, paneId) {
        WithdrawnAnswers(vm, paneId)
        CardLineBar(vm, vm.current?.id, paneId)
        // 2.2.12: a prompt one of Hermes's messaging conversations (Telegram and the like) waits on is on no
        // pane's screen, so the Hermes pane's chat shows it as its own card.
        if (showGateway) vm.hermesGatewayPrompts.forEach { g ->
            if (g.isApproval && g.commandWhole && sameHermesCommand(g.command, prompt?.hermesApprovalText())) return@forEach
            androidx.compose.runtime.key(g.sessionId, g.promptId) {
                HermesGatewayCard(g, sending = vm.hermesGatewayAnswering != null, submitted = vm.hermesGatewayAnswering == g.promptId) { choice, answer, confirmed ->
                    vm.answerHermesGatewayPrompt(g, choice, answer, confirmed)
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        val checking = if (status == Status.NEEDS_YOU && (prompt == null || prompt.readingQuestion) &&
            cardShownIdentity == null && shownError == null && vm.heldCard(vm.current?.id, paneId) == null)
            vm.checkingAsk(vm.current?.id, pane) else null
        if (checking != null) CheckingAsk(checking)
        else if (!vm.submittingCard(vm.current?.id, pane, prompt)) prompt?.let { p ->
          // hd-async-questions-1231 part 7: only the line's shown card is drawn. A dialog waiting behind an
          // open chat question stays in Waiting for you until Next opens it.
          if (cardShownIdentity == null || cardShownIdentity == drawnIdentity) QuestionPlace(reading = p.readingQuestion) {
              QuestionCardBlock(vm, paneId, pane, p, instant, shownTarget,
                  preview = openingPreview != null || (instant != null && p.claudeAsk &&
                      vm.paneTextPane == paneId && liveScreenText.isBlank()), screenText,
                  answerDraft?.text, { setAnswerDraft(it) },
                  onShowTerminal = { hermesLive = false; fullTerminal = true; termFollow = true },
                  confirmTap = cardTapConfirmed)
          }
        } ?: vm.heldCard(vm.current?.id, paneId)?.let { HeldAnswerRow(it) } ?: if (backgroundDrawer) {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                Text("OpenCode's background drawer is open. Close it in Terminal to resume chat.", color = Palette.Muted)
                TextButton(onClick = { hermesLive = false; fullTerminal = true; termFollow = true }) { Text("Show terminal") }
            }
        } else pane?.let { pn -> shownError?.let { notice ->
            // An agent's error (1.4.2; its own card since 2.2.0): never a question card, no answer keys.
            AgentErrorCardView(
                title = notice.title, summary = notice.summary, message = notice.message,
                onAcknowledge = { vm.acknowledgeError(pn, notice) },
                onRetry = vm.retryTextFor(pn, notice)?.let { { vm.retryAfterError(pn, notice) } },
                // 2.2.15: offered while the agent works too; the change waits for it and then goes by itself.
                onSwitchModel = if (notice.switchModel) ({ choosingModel = true }) else null,
                onShowTerminal = { hermesLive = false; fullTerminal = true; termFollow = true },
            )
        } }
        GrokBackRow(vm, paneId, shownTarget)
        // 2.2.15: commands the agent asked you to run, each a card with Run (BangCommandCard);
        // above the cards below, so that a new one does not move their buttons (2.2.20).
        PaneBangCards(vm, paneId, pane, questionOpen = prompt != null, bangPlaces)
        PaneAskCards(vm, paneId, pane, questionOpen = prompt != null)
        // 2.2.19: a question asked in the agent's message, with no dialog on the pane (its own composable, as below).
        if (!live && TextQuestion.allowed(questionCard, promptLike, rawAnswerWanted) && !usageBlocksInput &&
            !backgroundDrawer && openingPreview == null && !waitingForHermes &&
            // hd-async-questions-1231 part 7: the chat question's card shows only while it is the line's shown
            // card; behind a dialog it waits in Waiting for you.
            (cardShownIdentity == null || cardShownIdentity in proseCards) &&
            // 2.2.33: a done pane has no dialog, so one failed screen read says nothing against a question in its log.
            (vm.paneReadProblem == null || structured && (status == Status.DONE || status == Status.IDLE)))
            PaneTextQuestion(vm, paneId, status, if (structured) logItems else null, screenText, proseCards[cardShownIdentity]) { readScreen(paneId) }
        if (rawAnswerWanted)
            ChatRawAnswer(vm, paneId, prompt, fallbackInUse) { hermesLive = false; fullTerminal = true; termFollow = true }
        // 2.2.20: below the card and the keys, so nothing to tap moves when it comes.
        if (!live && vm.paneReadProblem == null) PaneWholeQuestion(vm, paneId, screenText, prompt)
        // 2.2.13: a harness's sign-in or connect flow (its own composable, so this function stays within the dex limit).
        PaneLoginCard(vm, paneId, pane?.agent, pane?.agentName ?: "the agent", liveScreenText, status)
        // 2.2.15: an approved agent update, followed to the end and the agent's restart on its session.
        PaneUpdateCard(vm, paneId, pane?.agent, pane?.agentName ?: "the agent", liveScreenText, status,
            onOpenTerminal = { hermesLive = false; fullTerminal = true; termFollow = true })
        // 2.3.6: only a real question, approval, picker or code prompt on the screen holds the card's tap; a panel left
        // open, a read that failed and a status the server left stale are waits the app takes at once, so they are notes.
        val questionCoversDraft = prompt != null || (status == Status.NEEDS_YOU && !stuckDraftOnScreen) || visibleDraft?.heldByQuestion == true
        val checked = visibleDraft.takeIf { !questionCoversDraft }
        val blockedDraft = when {
            questionCoversDraft -> "Answer the open question before sending or clearing the draft."
            checked != null && (backgroundDrawer || usageOverlay != null) -> "Close the open panel before sending or clearing the draft."
            checked != null && vm.paneReadProblem != null -> "The pane couldn't be read. Wait for a fresh view of the draft."
            else -> null
        }
        val questionBehindDraft = checked != null && pane?.agent == "claude" &&
            com.billmongan.herdrdroid.herdr.claudeQuestionBehindDraft(screenText)
        // 2.3.6 A: the watch's own line shows even once the box has emptied, so "Sending" and the honest
        // unconfirmed verdict are not lost with the card.
        val watching = vm.draftWatches[vm.current?.id to paneId]?.text
        if (showChatDraft && (checked != null || heldForDraft || queuedForDraft || watching != null)) {
            val reason = when {
                questionBehindDraft -> "Claude has a question waiting behind this draft. Send or clear the draft to see it."
                heldForDraft && queuedForDraft -> "Held and queued messages are waiting for this draft."
                heldForDraft -> "A held message is waiting for this draft."
                queuedForDraft -> "A queued message is waiting for this draft."
                else -> null
            }
            val lastVerifiedText = visibleDraft?.text?.takeIf { questionCoversDraft && vm.paneReadProblem == null }
            PaneDraftCard(
                agent = pane?.agentName ?: "The agent",
                draft = checked,
                text = checked?.text ?: lastVerifiedText,
                lastVerified = lastVerifiedText != null,
                canAct = checked?.actionable == true,
                canClear = checked?.clearable == true,
                busy = vm.paneDraftBusy(paneId),
                sendNote = checked?.sendNote,
                onSend = vm::sendPaneDraft,
                sameTarget = { a, b -> sameDraftPane(a.target.server, a.target.pane, b.target.server, b.target.pane) },
                onClear = vm::clearPaneDraft,
                onCancel = { vm.cancelPaneDraft(paneId) },
                onShowTerminal = { hermesLive = false; fullTerminal = true; termFollow = true },
                holdNote = reason,
                blockedNote = blockedDraft,
                literalLabel = checked?.literalLabel == true,
                automaticNotice = checked?.automaticNotice == true,
                partial = checked?.partial == true,
                watching = watching,
            )
        }
        PaneBangCards(vm, paneId, pane, questionOpen = prompt != null, bangPlaces, below = true)
    } } }

    ChatSendDialogs(vm, paneId)

    // 2.2.7 (pre-review L8): an attachment's path goes into this pane's message box as it is now,
    // once the computer has the whole file, even after a Retry from another screen.
    vm.attachedPath?.takeIf { it.serverId == vm.current?.id && it.paneId == paneId }?.let { a ->
        LaunchedEffect(a) {
            editMessage(com.billmongan.herdrdroid.herdr.withAttachment(message, a.path))
            vm.attachedPathTaken(a)
        }
    }
    // 2.2.7 (pre-review L3): a queued message that may already have reached the agent is sent again only after this.
    if (vm.resendConfirm?.let { it.paneId == paneId && it.serverId == vm.current?.id } == true ||
        vm.pendingResend?.isFor(vm.current?.id, paneId) == true) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { vm.cancelResend() },
            modifier = Modifier.semantics { contentDescription = "Send the message again" },
            title = { Text("Send it again?") },
            text = { Text("This message may already have reached ${pane?.agentName ?: "the agent"}. Check its chat first; sending again could give it twice.", color = Palette.Ink) },
            confirmButton = { TextButton(onClick = { vm.confirmResend() }) { Text("Send again") } },
            dismissButton = { TextButton(onClick = { vm.cancelResend() }) { Text("Cancel") } },
        )
    }

    // 2.2.12 crash fix: the screen's body and its dialogs are composed in lambdas of their own
    // (AgentScreenColumn, AgentScreenPart) rather than inline, so no single dex method needs more than
    // 255 registers (tools/dex-register-check.sh; ART rejected the 2.2.12 AgentScreen at 261).
    // 2.3.0: the sheet of what waits elsewhere lies over the chat, which stays as it is underneath.
    val liveSession = if (live) hermesChat?.externalSession?.id else null
    AgentScreenColumn(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding().imePadding()
        .then(if (vm.waitingSheet) Modifier.clearAndSetSemantics {} else Modifier), over = { WaitingSheet(vm, pane, liveSession) }) {
        // ---- Header: the agent, what it's doing, and its model -----------------------------
        // Tap the agent's name to switch to another agent on this server (no swipe: a sideways
        // drag on the header switched agents by accident).
        Row(
            Modifier.fillMaxWidth().testTag("pane-title-bar").padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The drawer holds every agent on every server (or swipe in from the left edge).
            // 2.2.20: no letter tile here, so the name has the room; and the loading ring is drawn
            // round the menu button, so nothing moves when the pane is known.
            Box(contentAlignment = Alignment.Center) {
                IconButton(onClick = { vm.drawerOpen = true }) {
                    Icon(Icons.Filled.Menu, contentDescription = "All agents", tint = Palette.Ink)
                }
                if (identity.loading) androidx.compose.material3.CircularProgressIndicator(
                    Modifier.size(38.dp).semantics { contentDescription = "Loading the pane" },
                    color = Palette.Muted, strokeWidth = 2.dp)
            }
            // 2.1.4: three lines (the user, 2026-11-21): the pane's name, the server in a smaller style,
            // and the model in use smaller still (left off when it is unknown). Tap the name to switch
            // agents (or, on Hermes, for the Hermes menu); tap the model to choose another one.
            val headerModelText = com.billmongan.herdrdroid.herdr.headerModel(
                pane?.agent, vm.modelLine(paneId),
                screen = if (vm.paneTextPane == paneId) vm.paneText else "",
                terminalTitle = pane?.title.orEmpty(),
            )
            // Derive the view chip's labels and owner from a single verified read so labels from one
            // session can never be paired with another session's occupant (refuses unowned previews).
            val chips = paneTitleChips(vm, paneId, pane, terminalFrame, when {
                terminalFrame != null -> terminalFrame.text to terminalFrame.live
                openingPreview == null && shownTarget != null -> liveScreenText to shownTarget.pane
                else -> null
            })
            val held = pane?.takeIf { identity.known }?.let {
                liveHold(vm.quotaFor(it), vm.modelLine(it.id), vm.holdFor(vm.current?.id.orEmpty(), it))
            }
            // The reset has no room here, but how old the hold is does (2.2.32).
            val heldShort = held?.let { "Held" + it.substringAfter(" · ", "").let { age -> if (age.isEmpty()) "" else " · $age" } }
            PaneTitleLines(
                name = if (isHermes) (if (live) hermesChat?.title?.takeIf { hermesChat?.externalSourceLabel != null } ?: "Hermes · live chat"
                    else "Hermes · this pane") + "  ▾"
                else identity.title,
                server = vm.current?.name,
                model = if (!live && identity.known) headerModelText else null,
                modifier = Modifier.weight(1f).padding(start = 6.dp),
                // 2.2.19: no "Needs you" over the terminal that shows the question.
                status = if (vm.link == Link.CONNECTED && identity.known &&
                    !(fullTerminal && status == Status.NEEDS_YOU && pane?.updatePrompt != true)) {
                    val label = look(status, pane?.backgroundBusy == true, pane?.updatePrompt == true).label
                    if (held != null) "$label · $heldShort" else label
                } else heldShort,
                statusInk = look(status).ink,
                quota = pane?.let { com.billmongan.herdrdroid.herdr.shownPaneQuota(vm.quotaFor(it), it, vm.modelLine(it.id), vm.quotaOffline(vm.current?.id.orEmpty())) },
                quotaNote = pane?.takeIf { vm.showQuotas && identity.known && it.agent != null }?.let { p ->
                    val reading = vm.quotaFor(p)
                    if (reading?.plan == null) quotaMissing(reading, p.agent) else null
                 },
                onName = { if (isHermes) { hermesMenu = true; vm.hermesChat()?.refreshSessions() } else vm.drawerOpen = true },
                onModel = if (!live && pane?.agent != null) ({ choosingModel = true }) else null,
                nameAnchor = {
                    // On Hermes the name opens the Hermes menu: this pane or live chat, your Telegram
                    // conversation, all conversations, a new chat, model and usage.
                    if (isHermes) DropdownMenu(expanded = hermesMenu, onDismissRequest = { hermesMenu = false }) {
                        DropdownMenuItem(text = { Text((if (!live) "✓ " else "    ") + "This pane (the Hermes CLI)") }, onClick = { hermesMenu = false; returnToHermesPane() })
                        DropdownMenuItem(text = { Text((if (live) "✓ " else "    ") + "Live chat (streaming, approvals as buttons)") }, onClick = { hermesMenu = false; hermesLive = true })
                        HorizontalDivider(color = Palette.Line)
                        // Your Hermes conversations by name, newest first (Telegram, the CLI, earlier
                        // chats); tap one to switch to it in live chat.
                        val chat = hermesChat
                        DropdownMenuItem(text = { Text("＋ New chat", fontWeight = FontWeight.SemiBold) }, onClick = { hermesMenu = false; hermesLive = true; chat?.newChat() })
                        val all = chat?.sessions.orEmpty()
                        val latestTelegram = all.firstOrNull { it.source.equals("telegram", true) }
                        val list = (listOfNotNull(latestTelegram) + all).distinctBy { it.id }.take(10)
                        if (list.isEmpty()) {
                            DropdownMenuItem(text = { Text(if (chat?.loadingSessions == true) "Loading conversations…" else "No other conversations yet", color = Palette.Muted) }, onClick = {}, enabled = false)
                        }
                        list.forEach { sess ->
                            androidx.compose.runtime.key(sess.id) {
                                val on = live && chat?.openId == sess.id
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text((if (on) "✓ " else "") + sess.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                                            Text(listOfNotNull(com.billmongan.herdrdroid.hermes.hermesSessionSourceLabel(sess.source), sess.model, if (sess.running) "working" else null).joinToString(" · "),
                                                color = Palette.Muted, fontSize = 12.sp, maxLines = 1)
                                        }
                                    },
                                    onClick = { hermesMenu = false; hermesLive = true; chat?.open(sess) },
                                )
                            }
                        }
                        DropdownMenuItem(text = { Text("All conversations…") }, onClick = { hermesMenu = false; hermesLive = true; chat?.showPicker() })
                        HorizontalDivider(color = Palette.Line)
                        DropdownMenuItem(text = { Text("All agents…") }, onClick = { hermesMenu = false; vm.drawerOpen = true })
                    }
                },
                statusLine = if (vm.link == Link.CONNECTED) null else ({ LinkLabel(vm, "") }),
                chipTexts = chips.texts,
                stale = chips.stale,
                chips = { fit -> PaneTitleChips(vm, paneId, pane, terminalFrame, chips, fit) },
            )
            // 2.2.7: the agent is still unknown after the wait: the terminal is the honest view.
            if (identity.kind == PaneIdentity.Kind.FALLBACK && !fullTerminal)
                TextButton(onClick = { hermesLive = false; fullTerminal = true; termFollow = true }) { Text("Show terminal") }
            // Everything else lives in one menu, so the header stays readable on a phone. 2.2.15 (the user, 2026-12-04):
            // short and grouped (ChatOverflowMenu.kt); the debug tools are in Diagnostics (left menu), Background and
            // Ctrl+Enter in the running pill's view, and Close session on the session's long-press menu in the drawer.
            Box {
                ChatMoreButton { menu = true }
                // S2: a fresh pinned status match decides whether the temporary close is offered
                // here; the guarded route re-checks the registry again before its write.
                var registeredTmp by remember { mutableStateOf<TmpCloseOffer?>(null) }
                val offerServerId = vm.current?.id
                val offerPane = pane
                val offerOccupant = offerPane?.let { com.billmongan.herdrdroid.herdr.Occupant.of(it) }
                LaunchedEffect(menu, offerServerId, offerPane?.id, offerPane?.tabId, offerPane?.tabLabel, offerOccupant) {
                    // A verified offer is stored with the exact identity it was verified for.
                    // Any change of server, pane, tab, label, or occupant keys a fresh read, and
                    // the render below only honors an offer that still matches the session up.
                    registeredTmp = null
                    val serverId = offerServerId
                    val target = offerPane
                    if (menu && serverId != null && target != null &&
                        com.billmongan.herdrdroid.herdr.Occupant.of(target) == offerOccupant &&
                        vm.refreshTmpClose(serverId, target)
                    ) {
                        registeredTmp = TmpCloseOffer(
                            serverId = serverId,
                            paneId = target.id,
                            tabId = target.tabId,
                            tabLabel = target.tabLabel,
                            occupant = com.billmongan.herdrdroid.herdr.Occupant.of(target),
                        )
                    }
                }
                // Only an offer verified for the session currently on screen is shown or clickable;
                // a stale offer from a previous server or pane never renders for the new one.
                val offerNow = registeredTmp?.takeIf { it.matches(offerServerId, offerPane) }
                val menuItems = chatMenuItems(ChatMenuState(
                    live = live, fullTerminal = fullTerminal, hasPane = pane != null, hasAgent = pane?.agent != null,
                    canFind = structured && vm.transcriptItems.isNotEmpty(),
                    hasHistory = pane?.agent != null && vm.hasTranscriptReader(paneId),
                    headerShowsModel = identity.known && !headerModelText.isNullOrBlank() && vm.link == Link.CONNECTED,
                    sessions = com.billmongan.herdrdroid.herdr.SessionControls.forAgent(pane?.agent) != null,
                    thinking = com.billmongan.herdrdroid.herdr.PaneControls.thinking(pane?.agent) != null,
                    modeInfo = chatMenuModeInfo(pane?.agent, liveScreenText),
                    modeMenus = chatMenuModeMenus(pane?.agent, liveScreenText),
                    warningDetails = pane != null && vm.rawWarningFor(pane) != null && vm.warningFor(pane) == null,
                    warningsHidden = pane != null && vm.warningsHidden(pane),
                    registeredTmp = offerNow,
                    noModelChange = pane?.takeIf { com.billmongan.herdrdroid.herdr.ModelSwitch.support(it.agent) == null }?.let { it.agent },
                    quotaLimit = pane?.agent != null,
                    // With a limit set the dialog stays reachable, to take it off.
                    quotaLimitBlocked = pane?.takeIf { it.agent != null && vm.taskBudget(it.id) == null }?.let { vm.budgetBlocked(it) },
                ))
                ChatOverflowMenu(menu, menuItems, onDismiss = { menu = false }) { item ->
                    menu = false
                    when (item.key) {
                        ChatMenuKeys.VIEW -> { fullTerminal = !fullTerminal; vm.pickTerminal(paneId, fullTerminal); if (fullTerminal) follow.reopen() }
                        ChatMenuKeys.FIND, ChatMenuKeys.ASK_TWO, ChatMenuKeys.SUMMARY -> vm.openChatTool(item.key)
                        ChatMenuKeys.HISTORY -> vm.screen = Screen.History(paneId)
                        ChatMenuKeys.FILES -> pane?.let { vm.openFiles(it.cwd.ifBlank { "~" }) }
                        ChatMenuKeys.CHANGES -> vm.screen = Screen.Changes(paneId)
                        ChatMenuKeys.CHALLENGE -> vm.screen = Screen.Challenge(paneId, ask = true)
                        ChatMenuKeys.MODEL -> choosingModel = true
                        ChatMenuKeys.SESSIONS -> choosingSession = true
                        ChatMenuKeys.THINKING -> choosingThinking = true
                        ChatMenuKeys.EXPORT_MARKDOWN -> vm.exportMarkdown(paneId, vm.transcriptTitle ?: "${pane?.agentName ?: "Agent"} in ${pane?.folder ?: ""}", pane?.agentName ?: "Agent",
                            com.billmongan.herdrdroid.transcript.QuestionLog.withQuestions(vm.transcriptItems, vm.questionsFor(paneId), vm.transcriptTimes, vm.hostOffsetMs(), vm.transcriptSeen))
                        ChatMenuKeys.WARNINGS ->
                            if (pane?.let { vm.warningsHidden(it) } == true) vm.showPaneWarnings(paneId) else vm.openPaneWarnings(paneId)
                        ChatMenuKeys.USAGE -> vm.screen = Screen.Usage
                        ChatMenuKeys.QUOTA_LIMIT -> budgeting = paneId
                        ChatMenuKeys.TMP_CLOSE -> {
                            // Reuse the captured verified session, and only while it still matches
                            // the session on screen: a click on a stale offer captures nothing.
                            val verified = offerNow
                            val server = vm.current
                            val target = pane
                            if (verified != null && server != null && target != null && verified.matches(server.id, target)) {
                                closingTmp = AppViewModel.Session(server, target, status, pinned = false, current = true)
                            }
                        }
                        else -> if (item.key.startsWith(ChatMenuKeys.MODE_PREFIX)) choosingMode = item.key.removePrefix(ChatMenuKeys.MODE_PREFIX)
                    }
                }
            }
        }
        HorizontalDivider(color = Palette.Line)
        if (!vm.waitingSheet) ScreenToast()
        WhatsNewLine(vm, com.billmongan.herdrdroid.BuildConfig.VERSION_NAME)
        OthersLine(vm, pane, liveSession)
        ServerBanners(vm)
        pane?.let { p -> TaskBudgetCard(vm, p) { budgeting = p.id } }
        pane?.takeIf { it.id == budgeting }?.let { TaskBudgetDialog(vm, it) { budgeting = null } }
        // 2.2.17: an agent that quit to a shell gets one-tap Restart at the top of its chat.
        vm.agentExitFor(paneId)?.let { exit ->
            AgentExitCard(exit, note = vm.agentExitNote(paneId), paneId = paneId, onRestart = { vm.restartExitedAgent(paneId) })
        }
        val warningReview = vm.paneWarningReview?.takeIf { it.paneId == paneId }
        val warningCount = pane?.takeIf { it.agent == "codex" && warningReview == null }?.let { vm.warningFor(it) }
        if (warningCount != null) {
            PaneWarningSummaryCard(
                count = warningCount,
                onViewWarnings = { vm.openPaneWarnings(paneId) },
                onTerminal = {
                    hermesLive = false
                    fullTerminal = true
                    termFollow = true
                },
            )
        }
        warningReview?.let { review ->
            fun openWarningTerminal() {
                vm.closePaneWarnings()
                hermesLive = false
                fullTerminal = true
                termFollow = true
            }
            PaneWarningCards(
                review,
                onClose = vm::closePaneWarnings,
                onTerminal = ::openWarningTerminal,
                onCopy = { text ->
                    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                    runCatching { clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Pane warning", text)) }
                },
                onDismiss = { text -> vm.dismissPaneWarning(paneId, text) },
                onDiagnose = {
                    warningGuidance = "Run codex doctor in a separate shell to keep this session open."
                    openWarningTerminal()
                },
                onRestart = { text -> vm.requestWarningRestart(paneId, text) },
                onAction = { warning -> vm.runPaneWarningAction(paneId, warning, ::openWarningTerminal) },
                onCancelQueued = vm::cancelQueuedWarningAction,
                onHide = { vm.hidePaneWarnings(paneId) },
                onRetry = { vm.openPaneWarnings(paneId) },
                onGuidance = { guidance ->
                    warningGuidance = guidance
                    openWarningTerminal()
                },
            )
            if (vm.warningRestartConfirmation != null) {
                WarningRestartDialog(onConfirm = {
                    if (vm.confirmWarningRestart()) {
                        warningGuidance = "Restart this pane only when its session is ready to close."
                        openWarningTerminal()
                    }
                }, onCancel = vm::cancelWarningRestart)
            }
        }
        if (fullTerminal) warningGuidance?.let { guidance ->
            Text(guidance, color = Palette.Muted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        // A held send's problem shows only in its own pane's chat, on its own server (2.1.2).
        sendNotice?.takeUnless { pane?.isProbe == true || (showChatDraft && vm.isPaneDraftHold(it)) }
            ?.let { notice ->
                ErrorBanner(notice) { vm.closeSendNotice(paneId) }
            }
        // A key held back because the live screen changed under it: the line names it and offers it to the frame now.
        vm.heldKeyFor(paneId)?.takeUnless { pane?.isProbe == true }?.let { held ->
            ErrorBanner(
                "The ${held.key} key was held back: the screen changed. It has not been sent.",
                secondLabel = "Send ${held.key}",
                onSecond = { vm.sendHeldKeyOnce(paneId) },
                onAction = { vm.dismissHeldKey(paneId) },
            )
        }
        vm.heldTextFor(paneId)?.takeUnless { pane?.isProbe == true }?.let { held ->
            ErrorBanner(
                "The text was held back: the screen changed. It has not been sent.",
                secondLabel = "Paste",
                onSecond = { vm.sendHeldTextOnce(paneId) },
                onAction = { vm.dismissHeldText(paneId) },
            )
        }
        val saved = remember(paneId, vm.current?.id, vm.savedDraftRevision) { vm.savedPaneDraft(paneId) }
        if (saved != null) {
            val clipboard = LocalClipboardManager.current
            var copied by remember(paneId, vm.current?.id, vm.savedDraftRevision) { mutableStateOf(false) }
            Row {
                TextButton(onClick = {
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(saved))
                    copied = true
                }) { Text("Copy saved draft") }
                if (copied) TextButton(onClick = { vm.clearSavedPaneDraft(paneId, saved) }) {
                    Text("Clear saved copy")
                }
            }
        }
        // 2.1.5: cross-server cards from frames the agent rendered in this chat (2.2.0: kept to a
        // share of the window, so the message box below always fits).
        if (!live) CrossServerPanel(vm, paneId)
        if (!live) PaneReadPanel(vm, paneId)
        // 2.2.0: herdr's session record is behind the terminal; the chat follows the terminal anyway.
        if (!live && vm.herdrOutOfDate(paneId)) HerdrOutOfDate()
        vm.paneControlBusy(paneId)?.let { Text(it, color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)) }
        if (!live && (usageBlocksInput || shownPanel != null)) {
            UsageOverlayBanner(dismissingUsage, btw = usageOverlay?.overlay?.visible?.let { com.billmongan.herdrdroid.herdr.claudeBtwOverlay(it) } != null,
                panel = usageOverlay?.let { com.billmongan.herdrdroid.herdr.infoPanelOn(it.agent, it.overlay.visible) } ?: shownPanel,
                agentName = pane?.agentName ?: "The agent", problem = vm.panelCloseProblem(paneId), canClose = usageOverlay != null,
                onShowTerminal = if (!fullTerminal) ({ fullTerminal = true; termFollow = true }) else null) {
                usageOverlay?.let(vm::dismissUsage)
            }
        }
        if (waitingForHermes && !fullTerminal && !live) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Waiting for Hermes to return to its composer after Usage.", Modifier.weight(1f), color = Palette.Muted)
                TextButton(onClick = { fullTerminal = true; termFollow = true }) { Text("Show terminal") }
            }
        }
        // The chat with its question history in place (1.3.0). A question still open is left out
        // while its card is showing, so it isn't on screen twice.
        val questionsNow = vm.questionsFor(paneId)
        // Claude's sessions-list card (2.1.1) is not the question itself: the question stays in the chat.
        // 2.2.19: nor while the raw-key panel shows that question's own rows.
        val cardUp = questionCard != null && !questionCard.claudeBackground || rawAnswerWanted && promptOnScreen
        // Placed again when item times or the clock offset change, not only the items (1.4.3, from review).
        val offsetMs = vm.hostOffsetMs()
        val merged = remember(vm.transcriptItems, questionsNow, vm.transcriptTimes, vm.transcriptSeen, offsetMs) {
            com.billmongan.herdrdroid.transcript.QuestionLog.withQuestions(vm.transcriptItems, questionsNow, vm.transcriptTimes, offsetMs, vm.transcriptSeen)
        }
        val chatItems = remember(merged, cardUp, questionCard, questionsNow.lastOrNull()) {
            if (!cardUp) merged else merged.filterNot {
                com.billmongan.herdrdroid.transcript.QuestionLog.coveredByCard(it, questionCard, questionsNow.lastOrNull())
            }
        }
        val undoMarks = remember(vm.undoHere.marks, chatItems, vm.transcriptLogTimes, vm.transcriptShown) {
            Checkpoints.match(vm.undoHere.of(vm.current?.id, paneId), chatItems, vm.chatTimes)
        }
        val rowsNow = remember(chatItems) { rowsOf(chatItems) }
        val matches = remember(rowsNow, findText, finding) {
            if (!finding || findText.trim().length < 2) emptyList() else rowsNow.withIndex().filter { (_, r) ->
                r.findable()?.contains(findText.trim(), ignoreCase = true) == true
            }.map { it.index to it.value.key }
        }
        // 2.3.1: the message a search result opened stays the one shown when the matches change, until the words do.
        var foundKey by rememberSaveable(paneId, findText, finding) { mutableStateOf<String?>(null) }
        LaunchedEffect(matches, foundKey) { findAt = matches.indexOfFirst { it.second == foundKey }.takeIf { it >= 0 } ?: (matches.size - 1).coerceAtLeast(0) }
        GoToFound(vm, paneId, matches, structured, find = { fullTerminal = false; hermesLive = false; findText = it; finding = true }) { foundKey = it }
        LaunchedEffect(findAt, matches) { matches.getOrNull(findAt)?.let { (i, _) -> listState.showMatch(i + 1, rowsNow.getOrNull(i)?.findable().orEmpty(), findText.trim()) } }
        if (finding && structured) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                TextField(
                    findText, { findText = it }, singleLine = true,
                    placeholder = { Text("Find in this chat", color = Palette.Muted) },
                    colors = TextFieldDefaults.colors(focusedContainerColor = Palette.Card, unfocusedContainerColor = Palette.Card),
                    modifier = Modifier.weight(1f).height(52.dp),
                )
                Text(
                    if (findText.trim().length < 2) "" else if (matches.isEmpty()) "None" else "${findAt + 1} of ${matches.size}",
                    color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 8.dp),
                )
                IconButton(onClick = { if (matches.isNotEmpty()) { findAt = (findAt - 1 + matches.size) % matches.size; foundKey = matches[findAt].second } }, enabled = matches.isNotEmpty()) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Earlier match", tint = Palette.Ink)
                }
                IconButton(onClick = { if (matches.isNotEmpty()) { findAt = (findAt + 1) % matches.size; foundKey = matches[findAt].second } }, enabled = matches.isNotEmpty()) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Later match", tint = Palette.Ink, modifier = Modifier.graphicsLayer(rotationZ = 180f))
                }
                TextButton(onClick = { finding = false; findText = "" }) { Text("Done") }
            }
        }

        // Every message shows a time (2.1.4, the user: "make sure all panes do in chat"): its own, Grok's on
        // its screen, or when the app first saw it.
        val chatTimes = remember(vm.transcriptLogTimes, vm.transcriptShown) { vm.chatTimes }
        val chatAgentName = canonicalAgent(pane?.agent.orEmpty())
        LaunchedEffect(screenText, vm.transcriptItems, structured) {
            if (structured && chatAgentName == "grok" && openingPreview == null && screenText.isNotBlank()) vm.noteScreenClocks(paneId, screenText)
        }

        // 2.2.15: what the app is recovering by itself (a lost Enter, a held message waiting on): one quiet line.
        if (pane?.isProbe != true) vm.recoveryNoteFor(paneId)?.let {
            Text(it, color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
        }

        val inChat = !fullTerminal && !live
        val (connecting, heldSends) = unsent.partition { inChat && it.reconnecting() }
        var removed by remember(draftServer, paneId, pane?.terminalId, pane?.sessionId, vm.locked) {
            mutableStateOf<String?>(null)
        }
        val pendingRow: @Composable (AppViewModel.PendingSend) -> Unit = { p ->
            androidx.compose.runtime.key(p.id) {
                // Keep the action enabled. A fresh pane read on tap can clear a stale question.
                val forceWhy = when {
                    usageBlocksInput -> "Close the usage panel before sending."
                    waitingForHermes -> "Waiting for Hermes to return to its composer after Usage."
                    typingAnswer -> "Finish or clear your answer before sending."
                    else -> null
                }
                val recovering = p.reconnecting()
                val overdue = recovering && recoveryOverdue(p.at)
                val editable = !p.canResend && p.bound?.restoreDraft != false &&
                    !com.billmongan.herdrdroid.herdr.SecretDrop.isSecretPath(p.text)
                PendingMessageRow(
                    title = when {
                        recovering -> "Sending"
                        p.waiting && vm.linkDown -> WAITING_TO_CONNECT
                        p.waiting -> com.billmongan.herdrdroid.WAITING_TO_SEND
                        else -> "Delivery not confirmed"
                    },
                    text = p.text,
                    chatBubble = inChat,
                    report = com.billmongan.herdrdroid.rowFailure(p),
                    note = if (overdue) "Still waiting for the connection." else p.said ?: com.billmongan.herdrdroid.shownHold(p.held, p.at)?.takeUnless { showChatDraft && vm.isPaneDraftHold(it) },
                    onRemove = {
                        if (vm.removeHeld(p.id)) removed = p.text.takeIf { editable }
                    },
                    onEdit = if (editable) ({ vm.editHeld(p.id)?.let(::backToBox) }) else null,
                    sendLabel = when {
                        overdue -> "Send now"
                        p.canResend -> "Resend"
                        p.awaitingLink -> "Send immediately"
                        p.waiting -> "Force send immediately"
                        else -> null
                    },
                    onSend = when {
                        overdue && vm.linkDown -> ({ vm.retryNow() })
                        p.canResend -> ({ forceWhy?.let { vm.flashNote(it) } ?: vm.askPendingResend(p.id) })
                        else -> ({ forceWhy?.let { vm.sayOnRow(p.id, it) } ?: vm.forceSendPending(p.id) })
                    },
                    questionHint = questionOpen,
                )
            }
        }
        val queuedMessages: @Composable () -> Unit = {
            idleQueue.forEachIndexed { i, q ->
                val card = if (q.command) vm.bangCards.ofRow(q.id) else null
                if (card != null && pane != null && card.sameOccupant(pane)) {
                    val run = vm.bangRun(card)
                    if (run.hidesQueueRow(inChat &&
                        (prompt == null || card.key in bangPlaces.below) &&
                        vm.bangCardsInPane(pane, includeReceipts = true).any { it.key == card.key })) return@forEachIndexed
                    if (run.pending) {
                        if (run.rowId == q.id) androidx.compose.runtime.key(card.key) { BangCommandCardFor(vm, card) }
                        return@forEachIndexed
                    }
                }
                androidx.compose.runtime.key(q.id) {
                    // Chat and Terminal view use the same guards and explain a blocked send on the row.
                    val blockedWhy = when {
                        q.inFlight() -> "Already sending this message."
                        usageBlocksInput -> "Close the usage panel before sending."
                        waitingForHermes -> "Waiting for Hermes to return to its composer after Usage."
                        typingAnswer -> "Finish or clear your answer before sending."
                        else -> null
                    }
                    val steerNow = pane != null && vm.canRequestSteering(q, pane)
                    val immediate = steerNow || vm.queuedSendAvailable(pane, status, liveScreenText)
                    val wait = !questionOpen && !steerNow && inChat && pane?.agent == "codex" && !q.command && !q.mayHaveSent &&
                        (q.steerWhenReady || !immediate || status == Status.WORKING &&
                            !com.billmongan.herdrdroid.herdr.codexSteeringText(q.text))
                    val recovering = !q.stuck && (vm.linkDown || q.recovering)
                    val overdue = recovering && recoveryOverdue(q.sendingSince.takeIf { it > 0L }
                        ?: (System.currentTimeMillis() - (android.os.SystemClock.elapsedRealtime() - q.askedAt)))
                    val hideSend = !inChat && status == Status.WORKING && !immediate && !overdue && !q.stuck
                    val label = if (overdue) "Send now" else if (wait) "Send when ready" else "Send immediately"
                    val editable = !q.inFlight() && !q.mayHaveSent && q.report == null &&
                        !com.billmongan.herdrdroid.herdr.SecretDrop.isSecretPath(q.text)
                    val sendRow: () -> Unit = {
                        when {
                            overdue && vm.linkDown -> vm.retryNow()
                            blockedWhy != null -> vm.sayOnRow(q.id, blockedWhy)
                            wait -> vm.sendWhenReady(q)
                            else -> vm.sendQueuedNow(q)
                        }
                    }
                    PendingMessageRow(
                        title = when {
                            recovering -> "Sending"
                            q.showsSending -> "Sending now"
                            q.mayHaveSent -> "Delivery not confirmed"
                            q.needsTap -> "Not sent"
                            else -> if (inChat && !vm.linkDown) "Waiting" else queuedTitle(vm.linkDown)
                        },
                        text = q.text,
                        chatBubble = inChat,
                        needsTap = q.stuck,
                        report = com.billmongan.herdrdroid.rowFailure(q),
                        note = if (overdue) "Still waiting for the connection."
                            else if (!q.stuck && !q.inFlight() && (idleQueue.take(i).any { it.stuck } || vm.heldNeedsTap(q.paneId))) QUEUED_BEHIND
                            else if (questionOpen && !q.stuck && !q.inFlight()) q.note ?: QUEUED_FOR_QUESTION
                            else q.note.takeUnless { showChatDraft && vm.isPaneDraftHold(it) },
                        onEdit = if (editable) ({ vm.editQueued(q)?.let(::backToBox) }) else null,
                        onRemove = { if (vm.cancelQueued(q)) removed = q.text.takeIf { editable } },
                        sendLabel = if (!overdue && !pane?.agent.equals("claude", true) && backgroundSupport(pane?.agent, pane?.agentName ?: "") == null)
                            "Send immediately (background running tasks)" else label,
                        onSend = if (hideSend) null else sendRow,
                        questionHint = questionOpen,
                    )
                }
            }
        }
        val lastQueuedId = listOfNotNull(idleQueue.lastOrNull()?.id, connecting.lastOrNull()?.id).maxOrNull()
        val receipts = if (inChat && pane != null) vm.paneReceipts(pane) else emptyList()
        val chatQueue: (@Composable () -> Unit)? = if (inChat && (lastQueuedId != null || receipts.isNotEmpty())) ({
            Column(Modifier.fillMaxWidth().testTag("chat-queue"), horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                receipts.forEach { SecretReceiptRow(it) }
                connecting.forEach { pendingRow(it) }
                queuedMessages()
            }
        }) else null

        // ---- The conversation ---------------------------------------------------------------
        if (live) {
            HermesLiveChat(vm, Modifier.weight(1f).fillMaxWidth(), onReturnToPane = ::returnToHermesPane)
        } else if (structured) {
            val rows = rowsNow
            val family: FontFamily = vm.readingFont.family
            val over = status == Status.IDLE || status == Status.DONE
            val proofs by androidx.compose.runtime.produceState(emptyMap<String, com.billmongan.herdrdroid.herdr.Turn>(), rows, vm.transcriptLogTimes, over) {
                val (items, times) = vm.transcriptItems to vm.transcriptLogTimes
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    turnsByRow(rows, com.billmongan.herdrdroid.herdr.TurnProof.turns(items, times, over))
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) { ProvideAttachments(vm::attachmentBytes, vm.transfers::destination) { androidx.compose.runtime.CompositionLocalProvider(LocalChatZoom provides liveSize / 12.5f) { TranscriptChat(
                rows = rows,
                working = status == Status.WORKING,
                workingLabel = "",
                agentName = pane?.agentName ?: "The agent",
                pending = vm.pendingFor(paneId),
                chatQueue = chatQueue,
                lastQueuedId = lastQueuedId,
                under = { key -> proofs[key]?.let { UnderTurn(vm, paneId, it, newest = key == proofs.keys.last()) } },
                itemTimes = chatTimes,
                more = vm.transcriptMore,
                size = liveSize,
                family = family,
                actions = ChatActions(
                    relayReceipts = { RelayReceipts(vm, paneId, it) },
                    onQuote = quote,
                    onLoadEarlier = if (vm.canLoadEarlier) ({ vm.loadEarlier(paneId) }) else null, loadingEarlier = vm.loadingEarlier,
                    queuedNote = vm.sentNoteFor(paneId),
                    heldNote = vm.heldNoteFor(paneId),
                    pendingNote = { t, at -> vm.greyedNote(paneId, t, at) },
                    onOpen = { t -> kept.opened = t },
                    focusKey = matches.getOrNull(findAt)?.second,
                    focusText = findText.trim(),
                    // 2.2.8: long-press a greyed message for Send immediately (Ctrl+B until it goes).
                    // 2.2.18: hidden for agents with no key that sends a queued message sooner.
                    onSendPendingNow = if (com.billmongan.herdrdroid.herdr.sendImmediatelyOffered(pane?.agent) && !vm.sendImmediatelyHidden(paneId)) ({ t, at -> vm.sendPendingImmediately(t, at) }) else null,
                    questionOpen = questionOpen,
                    sendPendingNowOff = vm.sendImmediatelyBlock(paneId),
                    sendPendingNowBusy = vm::resendUnderWay,
                    // 2.2.18: long-press a greyed message for Remove (out of the agent's own queue, after a confirm).
                    onRemovePending = { t, at -> vm.removePendingInAgent(t, at) },
                    removePendingOff = vm.removePendingOff(paneId),
                    sendPendingNowNote = com.billmongan.herdrdroid.herdr.sendImmediatelyNote(pane?.agent),
                    undo = pane?.let { p -> { key -> undoOffer(vm.undoHere, p, undoMarks[key]) } },
                ),
                header = {},
                footer = promptCard,
                footerKey = chatFooterKey(prompt),
                readQuestionFirst = prompt?.codexQueued == true,
                state = listState,
                modifier = Modifier.fillMaxSize().then(pinchToZoom),
                follow = chatFollow,
                mark = vm.readMark("${vm.current?.id}|$paneId", pane?.namedSession, settled = !vm.paneUpdating(paneId), cardUp = cardUp,
                    found = foundKey != null || vm.chatSearch.target?.let { t -> t.paneId == paneId && matches.any { it.second == t.key } } == true),
            ) } }
                if (vm.paneUpdating(paneId)) UpdatingChip(Modifier.align(Alignment.TopCenter).padding(top = 4.dp))
                else if (openingPreview != null) UpdatingChip(Modifier.align(Alignment.TopCenter).padding(top = 4.dp), CHECKING_PANE)
            }
        } else Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .cardView(cardPlace)
                    .then(pinchToZoom)
                    .cardScroll(cardPlace, scroll)
                    .onGloballyPositioned { rowsAdded() }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Screen chat and the keypad use the same verified frame. While waiting for the first one, the rows
                // kept for this same program show (2.2.20); nothing can be sent on them.
                val text = (terminalFrame?.text ?: heldRows).orEmpty()
                if (fullTerminal) {
                    // The terminal view (1.4.8: before, a pane with no good read yet showed the same note as
                    // the card, so Show terminal looked like it did nothing).
                    TerminalView(readingText, vm.terminalReadProblem, liveSize, history = terminalHistory,
                        seenAbove = seenAbove,
                        onOlder = { vm.loadTerminalHistory(paneId, older = true) },
                        onNewer = { vm.loadTerminalHistory(paneId, older = false) })
                } else if (identity.loading && vm.paneReadProblem == null) {
                    // 2.2.7: the agent is not known yet, so neither its chat nor a guessed screen view
                    // shows; the real view draws once the pane list says which agent this is.
                    Text(LOADING_TITLE, color = Palette.Muted, fontSize = 15.sp)
                } else if (!vm.screenViewReady(paneId) && vm.paneReadProblem == null) {
                    // 2.2.0: an agent with a chat log shows that log; the terminal parsed into a chat showed
                    // here for a moment first, then jumped to the chat. The card below still shows at once.
                    // 2.2.32: never the terminal here first; "Terminal view" in the menu shows it.
                    Text("Loading the chat…", color = Palette.Muted, fontSize = 15.sp)
                } else if (text.isBlank()) {
                    // Say why the screen isn't there, rather than "Loading…" for ever (1.4.2).
                    Text(vm.terminalReadProblem?.let { "The app couldn't read this pane's screen yet ($it). It keeps trying." } ?: "Loading…",
                        color = Palette.Muted, fontSize = 15.sp)
                } else {
                    // Agents without a readable log (Antigravity, Kiro) keep their question history here (1.3.0).
                    val chatAgent = canonicalAgent(pane?.agent.orEmpty())
                    val antigravity = chatAgent == "agy"
                    val grok = chatAgent == "grok"
                    val telegram = terminalFrame?.live?.let(com.billmongan.herdrdroid.herdr.HermesTelegramScreen::identified) == true
                    // The pane's history (1.4.3, the user): each earlier screen, then the question asked under
                    // it, oldest first, so anything newer is below a question; the live screen comes last.
                    val history = questionsNow.filterNot {
                        cardUp && com.billmongan.herdrdroid.transcript.QuestionLog.coveredByCard(it, questionCard, questionsNow.lastOrNull())
                    }
                    com.billmongan.herdrdroid.transcript.QuestionLog.screenHistory(
                        history,
                    ).forEach { entry ->
                        when (entry) {
                            is com.billmongan.herdrdroid.transcript.ScreenSnapshot -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Earlier screen", color = Palette.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                ChatTimestamp(entry.at)
                                RelayReceipts(vm, paneId, entry.text)
                                ChatView(remember(entry.text) { com.billmongan.herdrdroid.herdr.relayDisplay(entry.text).text }, null, liveSize, vm.readingFont, antigravity = antigravity, grok = grok, agent = chatAgent,
                                    hermesTelegramPane = telegram, times = vm.screenTimesFor(paneId), hostOffsetMs = vm.hostOffsetMs(), hostTz = vm.hostTzMinutes())
                            }
                            is com.billmongan.herdrdroid.transcript.QuestionItem -> QuestionView(entry, liveSize)
                        }
                    }
                    val pending = vm.lastSent?.takeIf { (id, text) ->
                        id == paneId && vm.removableSendsFor(paneId).none { it.text == text }
                    }?.second
                    // Under a saved history, only the part of the screen not already shown above (1.4.3, from review).
                    // The same questions the history shows (from review): an open one's screen stays live.
                    val visibleTail = com.billmongan.herdrdroid.transcript.QuestionLog.liveTail(text, history)
                    // Saved card snapshots are physical rows. If they overlap the raw frame but
                    // cannot be matched against logical rows, keep the correctly cut raw tail.
                    val displayTail = terminalFrame?.unwrappedChatText?.let { logical ->
                        com.billmongan.herdrdroid.transcript.QuestionLog.liveTail(logical, history)
                            .takeIf { it != logical || visibleTail == text }
                    } ?: visibleTail
                    RelayReceipts(vm, paneId, displayTail)
                    ChatView(remember(displayTail) { com.billmongan.herdrdroid.herdr.relayDisplay(displayTail).text }, pending, liveSize, vm.readingFont, pendingAt = vm.lastSentAt,
                        antigravity = antigravity, grok = grok, agent = chatAgent, hermesTelegramPane = telegram,
                        times = vm.screenTimesFor(paneId), onSeen = { if (terminalFrame != null) vm.noteScreenSeen(paneId, it) },
                        hostOffsetMs = vm.hostOffsetMs(), hostTz = vm.hostTzMinutes())
                }
                vm.pendingSendsShown(paneId).filter { it.observedIdentity != null }.forEach { row ->
                    androidx.compose.runtime.key(row.id) {
                        UserBubble(row.text, liveSize, sending = true, onQuote = quote,
                            onSendNow = if (vm.sendImmediatelyHidden(paneId)) null else ({
                                vm.sendPendingImmediately(row.text, row.at)
                            }), sendNowOff = vm.sendImmediatelyBlock(paneId), questionOpen = questionOpen,
                            onRemove = { vm.removePendingInAgent(row.text, row.at) },
                            removeOff = vm.removePendingOff(paneId))
                    }
                }
                chatQueue?.invoke()
                }
                CardAtEnd(cardPlace, 12.dp, promptCard)
            }
            // Over the view, so nothing moves when the live screen lands.
            if (heldRows != null) UpdatingChip(Modifier.align(Alignment.TopCenter).padding(top = 4.dp),
                if (vm.heldRowsAreOld(paneId)) OLD_ROWS else CHECKING_PANE)
            else if (vm.paneUpdating(paneId) && !fullTerminal) UpdatingChip(Modifier.align(Alignment.TopCenter).padding(top = 4.dp))
            if (!cardPlace.fills && (!termFollow || cardPlace.owner != null && !cardPlace.whole) && scrollingScreenText.isNotBlank()) {
                TerminalJumpToBottom(scroll, follow, termScope, Modifier.align(if (cardPlace.atBottom) Alignment.TopCenter else Alignment.BottomCenter).padding(vertical = 12.dp),
                    target = terminalFollowTarget(scroll, scrollingScreenText, terminalFocusedLine))
            }
        }

        val maximized = remember(draftServer, paneId, fullTerminal) { mutableStateOf(false) }
        if (!live && fullTerminal) TerminalSizeButton(maximized.value) { maximized.value = it }
        if (!live && !maximized.value) Column(
            Modifier.testTag("terminal-entry").fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = if (keyboardUp) 2.dp else 6.dp, bottom = if (keyboardUp) 4.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (modifiersOn) {
                val names = listOfNotNull("Ctrl".takeIf { ctrl != Hold.OFF }, "Alt".takeIf { alt != Hold.OFF }, "Shift".takeIf { shift != Hold.OFF }).joinToString("+")
                val held = ctrl == Hold.LOCKED || alt == Hold.LOCKED || shift == Hold.LOCKED
                Text(
                    if (held) "$names is held for every key and letter. Tap it to let go."
                    else "$names goes with the next key or letter you type.",
                    color = Palette.Blue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            if (idleQueue.isNotEmpty() || unsent.isNotEmpty()) QueueHint()
            removed?.let { text ->
                LaunchedEffect(text) {
                    kotlinx.coroutines.delay(10_000)
                    removed = null
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Message removed", color = Palette.Muted, fontSize = 12.sp)
                    TextButton(onClick = {
                        if (removed == text && draftServer == vm.current?.id && !vm.locked) backToBox(text)
                        removed = null
                    }) { Text("Undo") }
                }
            }
            val controlRows = vm.controlRows(paneId)
            if ((!inChat && (idleQueue.isNotEmpty() || vm.deliveryHistoryShown(vm.current?.id, paneId).isNotEmpty())) ||
                heldSends.isNotEmpty() || controlRows.isNotEmpty()) {
                val rows = rememberScrollState()
                Column(
                    Modifier.heightIn(max = 160.dp).scrollMark(rows).verticalScroll(rows),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (!inChat) queuedMessages()
                    if (!inChat) DeliveryHistoryList(vm, paneId) {
                        fullTerminal = false
                        vm.pickTerminal(paneId, false)
                    }
                    heldSends.forEach { pendingRow(it) }
                    // 2.2.20: a menu action (a model change, a new session) that waits for its pane.
                    controlRows.forEach { androidx.compose.runtime.key(it.key, it.what) { ControlWaitRow(vm, paneId, it) } }
                }
            }
            // 2.2.20: an answer that waits, or was dropped, is said here in one line whatever the terminal shows.
            // 2.2.33: no question card here: "Back to chat" below leads to it.
            if (fullTerminal) vm.heldCard(vm.current?.id, paneId)?.let { HeldAnswerRow(it) }
            val signIn = if (fullTerminal && terminalFrame != null && vm.terminalReadProblem == null &&
                !usageBlocksInput && !backgroundDrawer) {
                remember(terminalFrame.text, terminalFrame.live.agent, status) {
                    terminalLogin(terminalFrame.live.agent, terminalFrame.text, status == Status.WORKING)
                }
            } else null
            if (fullTerminal && signIn == null) {
                val found = remember(terminalFrame?.text) { screenLinks(terminalFrame?.text.orEmpty()) }
                val chatWaits = chatHasCard()
                val offerPaste = terminalFrame != null && !pastingTerminal && mayPaste(terminalDraft)
                if (offerPaste || chatWaits || found.urls.isNotEmpty() || found.codes.isNotEmpty()) {
                    val clipboard = LocalClipboardManager.current
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (offerPaste) ComposerChip("Paste into Terminal", false) { send(pasteOnly = true) }
                        // With a question open, its card is one tap away.
                        if (chatWaits) ComposerChip("Back to chat", false) { fullTerminal = false; vm.pickTerminal(paneId, false) }
                        commandScreen?.let { c ->
                            Text(if (c == "/usage" && pane?.agent == "hermes") "$c: usage report" else "$c: use the keys to choose",
                                color = Palette.Muted, fontSize = 12.5.sp, maxLines = 1, softWrap = false)
                        }
                        found.urls.forEach { u ->
                            androidx.compose.runtime.key(u) {
                                ComposerChip("Open " + u.substringAfter("://").take(40), false) {
                                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u))) }
                                }
                            }
                        }
                        found.codes.forEach { c ->
                            androidx.compose.runtime.key(c) {
                                ComposerChip("Copy $c", false) { clipboard.setText(androidx.compose.ui.text.AnnotatedString(c)) }
                            }
                        }
                    }
                }
            }
            // Shown whenever you ask for them, keyboard up or not. Terminal view obeys the same
            // choice: it no longer pins the strip on, so Hide keys hides it there too.
            if (keysVisible) {
                KeyPad(
                    ctrl = ctrl, alt = alt, shift = shift,
                    onCtrl = { ctrl = it }, onAlt = { alt = it }, onShift = { shift = it },
                    onKey = ::press,
                    onCtrlC = { confirmCtrlC = true },
                    background = com.billmongan.herdrdroid.herdr.Backgrounding.supported(pane?.agent),
                )
            }
            vm.chatDraftMismatch?.takeIf { it.server == draftServer && it.paneId == paneId }?.let { m ->
                Row(Modifier.fillMaxWidth().testTag("draft-mismatch"), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(if (m.offered != null) "Another agent or session is in this pane now." else "This pane is not an agent now (a shell or a probe).", color = Palette.OrangeInk, fontSize = 12.5.sp,
                        modifier = Modifier.weight(1f))
                    if (m.offered != null) TextButton(onClick = { vm.sendChatDraftAnyway(questionCard) { } }, modifier = Modifier.testTag("draft-send-anyway")) { Text("Send to ${m.agent} anyway") }
                    TextButton(onClick = { vm.keepChatDraft() }, modifier = Modifier.testTag("draft-keep")) { Text("Keep draft") }
                }
            }
            if (pane != null && (typingAnswer || message.isNotBlank())) {
                vm.current?.let { server -> ReplyDestination(pane.tabName, server.label, replying = typingAnswer) }
            }
            if (signIn != null) {
                Column(Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                    PaneLoginForm(vm, paneId, pane?.agentName ?: "the agent", signIn)
                }
            } else if (typingAnswer && answerDraft != null) {
                ChatTypedAnswerBar(
                    draft = answerDraft,
                    // 2.3.24: the held card is on screen now, so the bar says Sending this same frame.
                    sending = vm.answerInFlight(paneId) ||
                        vm.heldAnswer(draftServer, paneId)?.phase == AnswerPhase.SENDING,
                    canSend = answerDraft.text.isNotBlank() && pane != null && !usageBlocksInput &&
                        !backgroundDrawer && !vm.answerInFlight(paneId) &&
                        vm.heldAnswer(draftServer, paneId)?.phase != AnswerPhase.SENDING,
                    onTextChange = { editMessage(it) },
                    onSend = { send() },
                    onCancel = { setAnswerDraft(null) },
                )
            } else {
            // 2.2.32: in Chat the blue button sends into a working agent's turn, and Queue is in the arrow's menu. A message
            // that can't steer (see [steersNow]) waits in the app as before, and the button says Queue. Terminal view keeps
            // Send when ready on the button and Steer in the menu.
            val waits = pane?.agent != null && !vm.linkDown && vm.sendWaits(pane) && !typingAnswer && prompt == null && !usageBlocksInput && !backgroundDrawer
            val steers = waits && !fullTerminal && pane != null && vm.steersNow(pane, message)
            // 2.3.5: the send-all run shows "Sending all, 2 of 5" with Stop above the box.
            vm.sendAllProgressText(paneId)?.let { SendAllProgressRow(text = it, onStop = { vm.stopSendAll(paneId) }) }
            ChatComposer(
                value = message,
                onValueChange = { new ->
                    // With Ctrl or Alt on, a typed character becomes a key chord instead of text.
                    if (modifiersOn && new.length == message.length + 1 && new.startsWith(message)) {
                        keyName(new.last())?.let { press(it) }
                    } else {
                        editMessage(new)
                    }
                },
                placeholder = if (modifiersOn) "Type a letter to send it with ${listOfNotNull("Ctrl".takeIf { ctrl != Hold.OFF }, "Alt".takeIf { alt != Hold.OFF }, "Shift".takeIf { shift != Hold.OFF }).joinToString("+")}"
                else if (questionOpen) "Send after the question"
                else if (fullTerminal && (usageBlocksInput || backgroundDrawer)) "Paste into Terminal. Use Enter to submit."
                else if (fullTerminal) "Message ${pane?.agentName ?: "this pane"}"
                else if (backgroundDrawer || usageBlocksInput) "Send when the panel is closed"
                else if (waitingForHermes) "Send when Hermes is ready"
                else if (vm.link != Link.CONNECTED) "Send when connected again"
                else if (pane != null && vm.sendWaits(pane) && !steers) "Send when ${pane.agentName} is ready"
                else "Message ${pane?.agentName ?: "this pane"}",
                // 2.2.8 (the user: "I can't send a message while a question card is open ... let me send it
                // from the app at least"): Send stays on while a question is open; the message waits in
                // the app's queue (see [send]) and goes once the question is answered or gone.
                canSend = if (fullTerminal) message.isNotBlank() && pane != null && !pastingTerminal
                else message.isNotBlank() && pane != null &&
                    (composerBangSendLabel(false, typingAnswer, questionCard, pane.agent, normalMessage) == null ||
                        (!usageBlocksInput && !backgroundDrawer && com.billmongan.herdrdroid.herdr.isTypedBangCommand(pane.agent, normalMessage))),
                onSend = { send(steer = steers && vm.steersNow(pane, message)) },
                working = status == Status.WORKING,
                onStop = pane?.let { p -> { vm.stopPane(p) } },
                onSteer = if (waits && !steers) ({ send(steer = true) }) else null,
                onQueue = if (steers) ({ vm.queueFromMenu(pane, message, draftServer) }) else null,
                onAttach = { uri -> vm.attach(uri, paneId) },
                attachBusy = vm.uploading,
                commands = SlashCommands.forAgent(pane?.agent),
                // One row: Keys and Saved messages live in the "⋯" menu with attach and dictate.
                compact = true,
                sendLabel = composerBangSendLabel(fullTerminal, typingAnswer, questionCard, pane?.agent, normalMessage),
                menuItems = buildList {
                    // 2.3.5: "Send all immediately (N)" while this chat has greyed messages and send
                    // immediately can run now; the ⋯ menu opens with only this entry in it.
                    if (!questionOpen) vm.sendAllMenuEntry(paneId)?.let { add(it to { vm.sendAllImmediately(paneId) }) }
                    add((if (keysVisible) "Hide keys" else "Show keys") to {
                        if (keysVisible) {
                            // Hiding lets go of a held modifier, so the strip really goes and no modifier
                            // stays latched where its own key can no longer be seen.
                            ctrl = Hold.OFF; alt = Hold.OFF; shift = Hold.OFF
                            keysHidden = true
                            vm.setKeysShown(false)
                        } else {
                            keysHidden = false
                            vm.setKeysShown(true)
                        }
                    })
                    add(SAVED_MESSAGES_ITEM to { showSaved = true })
                    if (!typingAnswer && pane?.agent != null && !message.startsWith("/") && !message.startsWith("!")) add("Done when…" to { showDoneWhen = true })
                    if (vm.link == Link.CONNECTED && !typingAnswer && !fullTerminal && !usageBlocksInput && !backgroundDrawer && pane != null &&
                        draftServer != null && normalMessage.isNotBlank() && !vm.uploading &&
                        vm.attachedPath?.let { it.serverId == draftServer && it.paneId == paneId } != true &&
                        (vm.tmpProbeFor(draftServer) as? com.billmongan.herdrdroid.herdr.TmpProbeResult.Supported)?.probe?.let { it.launcher && it.approvedAgents().isNotEmpty() } == true &&
                        !vm.answerInFlight(paneId)
                    ) add("Send to new pane..." to {
                        tmpSendOrigin = TmpSendOrigin(
                            serverId = draftServer,
                            serverLabel = vm.current?.label ?: "this computer",
                            paneId = paneId,
                            ownerLabel = pane.tabLabel.ifBlank { "user" },
                            text = normalMessage,
                        )
                    })
                    add(SEND_SECRET_ITEM to { kept.secret = SecretDraft() })
                    add("Run a command…" to { showCommand = true })
                    // 2.2.17: the typed message wrapped for one subagent, through guarded agent dispatch (no draft pre-mutation).
                    if (!typingAnswer && !pane?.agent.isNullOrBlank()) add(SEND_AS_SUBAGENT_ITEM to {
                        val route = vm.sendAsSubagent(
                            pane = pane,
                            rawText = message,
                            liveQuestion = questionCard,
                            terminalView = fullTerminal,
                            holdForAgent = waitingForHermes,
                            displayedServer = draftServer,
                            preview = openingPreview != null,
                            overlayBlocking = usageBlocksInput || backgroundDrawer || (fullTerminal && pastingTerminal),
                            clearTerminalDraft = if (fullTerminal) ({ if (terminalDraft == message) terminalDraft = "" }) else null,
                        )
                        if (fullTerminal && route != AppViewModel.ComposerRoute.NONE) follow.reopen()
                    })
                },
            )
            }
        }
    }

    AgentScreenPart {
        if (showCommand) RunCommandDialog(vm, paneId) { showCommand = false }
        UndoSheetHost(vm, paneId)
        SecretHost(vm, paneId, kept)
        tmpSendOrigin?.let { origin ->
            AgentTmpSendHost(
                vm = vm,
                origin = origin,
                onSend = { o, sel -> vm.sendToNewTmpPane(com.billmongan.herdrdroid.TmpSendRequest(
                    serverId = o.serverId,
                    originPaneId = o.paneId,
                    text = o.text,
                    agent = sel.agent,
                    model = sel.model,
                    owner = o.ownerLabel,
                    card = sel.card,
                )) },
                onDismiss = { tmpSendOrigin = null },
                onRefused = { vm.flashNote(it) },
            )
        }

        if (showSaved) {
            SavedMessagesDialog(vm, pane, message, onInsert = { editMessage(it) }, onSend = if (typingAnswer) null else ({ send() }), onDismiss = { showSaved = false })
        }

        if (showDoneWhen) DoneWhenForMessage(message, onClose = { showDoneWhen = false }) { editMessage(it) }

        kept.opened?.let { t ->
            FullMessage(t, liveSize, vm.readingFont.family, onQuote = { quote(t); kept.opened = null }, onClose = { kept.opened = null })
        }


        // 2.2.12 crash fix: dialogs live in their own composables so AgentScreen stays small enough for the
        // phone's dex verifier (tools/dex-register-check.sh); 2.2.12's single method needed 261 registers.
        closingTmp?.let { captured ->
            // S2: the temporary confirmation, reused from the drawer, for the exact session
            // captured at the menu tap. Navigation or a reused pane id cannot retarget it: the
            // guarded route re-checks the registry and occupant for this server, pane, and tab.
            CloseSessionDialog(captured, temporary = true, onDismiss = { closingTmp = null }) {
                closingTmp = null
                vm.closeTmpSession(captured.server.id, captured.pane)
            }
        }

        ControlStopDialogs(vm, paneId)
        if (choosingModel && pane != null) AgentModelDialog(vm, paneId, pane, status,
            onClose = { choosingModel = false }, onPicker = { kept.what = "model"; kept.reading = true })

        if (choosingMode != null && pane != null) com.billmongan.herdrdroid.herdr.PaneControls.modeMenus(pane.agent).firstOrNull { it.title == choosingMode }?.let { spec ->
            ModeDialog(pane.agentName, spec, spec.read(liveScreenText),
                busyNote = controlBusyNote(pane, status, if (spec.title == "Mode") PaneControl.MODE else PaneControl.APPROVALS), onPick = { vm.switchMode(paneId, it, spec.title) }, onDismiss = { choosingMode = null })
        }
        if (choosingThinking && pane != null) com.billmongan.herdrdroid.herdr.PaneControls.thinking(pane.agent)?.let { spec ->
            ThinkingDialog(pane.agentName, spec, spec.shown(liveScreenText) ?: vm.efforts[paneId],
                busyNote = controlBusyNote(pane, status, PaneControl.THINKING), onPick = { vm.setThinking(paneId, it) }, onDismiss = { choosingThinking = false })
        }
        if (choosingSession && pane != null) com.billmongan.herdrdroid.herdr.SessionControls.forAgent(pane.agent)?.let { spec ->
            AgentSessionsDialog(vm, paneId, pane, spec, status, onClose = { choosingSession = false },
                onPickerRead = { kept.what = "session"; kept.reading = true }, onGatewayLive = { hermesLive = true })
        }

        // After "Open the picker": read the agent's menu off its screen for a few seconds and list it.
        // If no menu can be read, fall back to the terminal view and the keys.
        LaunchedEffect(kept.reading) {
            if (!kept.reading) return@LaunchedEffect
            val after = kept.step
            val found = readPickerMenu({ kotlinx.coroutines.delay(500) }) {
                vm.guardScreenRead(paneId) { vm.readPane(paneId) }
                nextPickerMenu(vm.paneText, after, pane?.agent)
            }
            kept.reading = false
            kept.step = null
            // 2.2.15: after a step of a picker with more than one (Hermes: provider, then model), the next menu
            // is listed the same way; when none follows, the choice was the last step and nothing else opens.
            if (found != null) kept.menu = found else if (after == null) { fullTerminal = true; vm.setKeysShown(true) }
        }
        kept.menu?.let { menuNow ->
            AlertDialog(
                // 2.2.33: left without a choice, the agent's own list is closed in the pane too.
                onDismissRequest = { kept.menu = null; vm.closeAgentMenu(paneId) },
                title = { Text(menuNow.question.lines().firstOrNull()?.take(80)?.ifBlank { null } ?: if (kept.what == "session") "Choose a session" else "Choose a model") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        menuNow.choices.forEach { c ->
                            androidx.compose.runtime.key(paneId, menuNow.question, c.keys, c.label) {
                                val now = menuNow.selected == c.keys
                                Surface(
                                    shape = RoundedCornerShape(12.dp), color = if (now) Palette.BlueSoft else Palette.Card,
                                    border = BorderStroke(1.dp, if (now) Palette.Blue else Palette.Line),
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        kept.menu = null
                                        vm.answerChoice(paneId, menuNow, c)
                                        if (kept.what == "model" && pickerHasNextStep(menuNow)) { kept.step = menuNow.question; kept.reading = true }
                                    },
                                ) {
                                    Text(c.label, color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp))
                                }
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { kept.menu = null; fullTerminal = true; vm.setKeysShown(true) }) { Text("Show terminal") } },
            )
        }
        if (kept.reading) ReadingPicker(vm, paneId, kept, pane?.agent)


        if (confirmCtrlC) {
            AlertDialog(
                onDismissRequest = { confirmCtrlC = false },
                title = { Text("Send Ctrl+C?") },
                text = { Text("This interrupts whatever ${pane?.agentName ?: "the pane"} is doing right now.") },
                confirmButton = {
                    Button(onClick = { confirmCtrlC = false; if (heldRows != null) vm.sendKeyOnceLive(paneId, heldRows, "ctrl+c") else vm.sendTerminalKeys(paneId, terminalFrame, "ctrl+c"); if (fullTerminal) follow.reopen() }) { Text("Interrupt") }
                },
                dismissButton = { TextButton(onClick = { confirmCtrlC = false }) { Text("Cancel") } },
            )
        }
    }
}

/** 2.3.2: in functions of their own, as the other dialogs: AgentScreen is near what Android's verifier takes. */
@Composable
private fun SecretHost(vm: AppViewModel, paneId: String, kept: PaneKept) {
    kept.secret?.let { SendSecretDialog(vm, paneId, it) { kept.secret = null } }
}

/** 2.3.2: Cancel and Back stop the wait and close the list the command opened in the pane. */
@Composable
private fun ReadingPicker(vm: AppViewModel, paneId: String, kept: PaneKept, agent: String?) {
    val cancel = { kept.reading = false; kept.step = null; vm.closeAgentMenu(paneId) }
    val session = kept.what == "session"
    AlertDialog(onDismissRequest = cancel, properties = androidx.compose.ui.window.DialogProperties(dismissOnClickOutside = false),
        title = { Text(if (session) "Reading the session picker…" else "Reading the model menu…") },
        text = { Text(if (session) "Sent ${com.billmongan.herdrdroid.herdr.SessionControls.forAgent(agent)?.picker}." else "Sent ${ModelPresets.pickerCommand(agent)}.") },
        confirmButton = {}, dismissButton = { TextButton(onClick = cancel) { Text("Cancel") } })
}

// ---- Keys -------------------------------------------------------------------------------------

private val KEY_HEIGHT = 42.dp

@Composable
private fun TerminalSizeButton(maximized: Boolean, resize: (Boolean) -> Unit) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    androidx.activity.compose.BackHandler(enabled = maximized) { resize(false) }
    TextButton(onClick = {
        if (!maximized) {
            focus.clearFocus(force = true)
            keyboard?.hide()
        }
        resize(!maximized)
    }) { Text(if (maximized) "Key entry" else "Maximize") }
}

/** 2.2.12: [Column] with its content in a lambda of its own, not inlined into the caller's dex method. */
@Composable
private fun AgentScreenColumn(modifier: Modifier, over: @Composable () -> Unit, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Box {
        Column(modifier, content = content)
        over()
    }
}

/** 2.2.12: composes [content] in a lambda of its own, not inlined into the caller's dex method. */
@Composable
private fun AgentScreenPart(content: @Composable () -> Unit) {
    content()
}

/** The model menu of [AgentScreen] (2.2.12: its own function, see tools/dex-register-check.sh). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentModelDialog(vm: AppViewModel, paneId: String, pane: com.billmongan.herdrdroid.herdr.Pane, status: Status,
    onClose: () -> Unit, onPicker: () -> Unit) {
    val presets = ModelPresets.forAgent(pane.agent)
    val seen = if (ModelPresets.takesName(pane.agent)) vm.knownModels(pane.agent) else emptyList()
    val efforts = ModelPresets.efforts(pane.agent)
    val now = vm.models[paneId]
    // 2.2.15 (the user: "no refusals allowed"): a Claude pane with only a background task running is idle here,
    // and a choice made while the agent works waits for it and goes by itself (AppViewModel.runCommand).
    val idle = status == Status.IDLE || status == Status.DONE || com.billmongan.herdrdroid.herdr.idleForInput(pane)
    FieldDialog(
        onDismissRequest = { vm.closeOpenCodeModels(paneId); onClose() },
        title = { Text("Change model for ${pane.agentName}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Now: " + (vm.modelLine(paneId) ?: "not known yet"), color = Palette.Muted, fontSize = 13.sp)
                controlBusyNote(pane, if (idle) Status.IDLE else status, PaneControl.MODEL, "/model name")?.let { Text(it, color = Palette.OrangeInk, fontSize = 14.sp) }
                val choice: @Composable (String, String, Boolean) -> Unit = { label, cmd, current ->
                    Surface(
                        shape = RoundedCornerShape(12.dp), color = if (current) Palette.BlueSoft else Palette.Card,
                        border = BorderStroke(1.dp, if (current) Palette.Blue else Palette.Line),
                        modifier = Modifier.fillMaxWidth().clickable {
                            onClose()
                            vm.runCommand(paneId, cmd)
                        },
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                            Text(label + if (current) "  (now)" else "", color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            Text(cmd, color = Palette.Muted, fontFamily = Fonts.Mono, fontSize = 12.sp)
                        }
                    }
                }
                presets.forEach { (label, cmd) -> choice(label, cmd, now?.contains(label, ignoreCase = true) == true) }
                val extra = seen.filter { m -> presets.none { m.equals(it.first, ignoreCase = true) } }
                if (extra.isNotEmpty()) {
                    Text("Used before", color = Palette.Muted, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
                    extra.forEach { m -> choice(m, "/model $m", m == now) }
                }
                if (efforts.isNotEmpty()) {
                    Text("Reasoning effort", color = Palette.Muted, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        efforts.forEach { (label, cmd) ->
                            ComposerChip(label, vm.efforts[paneId].equals(label, ignoreCase = true)) {
                                onClose(); vm.runCommand(paneId, cmd)
                            }
                        }
                    }
                }
                ModelChangeExtras(vm, paneId, pane, onClose)
                val note = ModelPresets.pickerNote(pane.agent)
                Text(
                    note ?: ModelPresets.pickerHint(pane.agent),
                    color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.testTag("model-picker-note"),
                )
            }
        },
        confirmButton = {
            if (ModelPresets.pickerNote(pane.agent) == null &&
                com.billmongan.herdrdroid.herdr.ModelSwitch.support(pane.agent)?.kind != com.billmongan.herdrdroid.herdr.ModelSwitch.Kind.GUIDED) TextButton(onClick = {
                onClose()
                vm.runCommand(paneId, ModelPresets.pickerCommand(pane.agent)) { onPicker() }
            }) { Text("Open the picker") }
        },
        dismissButton = { TextButton(onClick = { vm.closeOpenCodeModels(paneId); onClose() }) { Text("Cancel") } },
    )
}

/**
 * 2.2.17: the part of the model dialog every agent shares: a typed model name where the agent's /model takes one,
 * OpenCode's live list with a filter, and what the read-back found (never "changed" unless the pane's footer says so).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelChangeExtras(vm: AppViewModel, paneId: String, pane: com.billmongan.herdrdroid.herdr.Pane, onClose: () -> Unit) {
    val support = com.billmongan.herdrdroid.herdr.ModelSwitch.support(pane.agent)
    var typed by remember(paneId) { mutableStateOf("") }
    vm.modelResult[paneId]?.let { Text(it, color = Palette.Ink, fontSize = 13.5.sp, modifier = Modifier.testTag("model-result")) }
    if (support == null) {
        Text(com.billmongan.herdrdroid.herdr.ModelSwitch.unavailableReason(pane.agent) + ". Its model command isn't known to the app; change it in Terminal.",
            color = Palette.OrangeInk, fontSize = 13.5.sp, modifier = Modifier.testTag("model-unavailable"))
        return
    }
    val rows = vm.modelChoices[paneId]
    val guided = support.kind == com.billmongan.herdrdroid.herdr.ModelSwitch.Kind.GUIDED
    if (guided && rows == null) {
        TextButton(onClick = { vm.loadOpenCodeModels(paneId) }, modifier = Modifier.testTag("model-load-list")) { Text("Load the model list from ${pane.agentName}") }
    }
    if (rows != null) {
        Text("Models in ${pane.agentName}'s list", color = Palette.Muted, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
    }
    if (support.freeText && (!guided || rows != null)) {
        TextField(typed, { typed = it }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("model-text"),
            placeholder = { Text(if (guided) "Filter, or type a model name" else "Other model name", color = Palette.Muted) })
    }
    if (rows != null) {
        val shown = rows.filter { typed.isBlank() || it.contains(typed.trim(), ignoreCase = true) }
        shown.forEach { m ->
            Surface(shape = RoundedCornerShape(12.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line),
                modifier = Modifier.fillMaxWidth().clickable { onClose(); vm.chooseOpenCodeModel(paneId, m) }) {
                Text(m, color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp))
            }
        }
        if (typed.isNotBlank() && shown.none { it.equals(typed.trim(), ignoreCase = true) }) {
            TextButton(onClick = { onClose(); vm.chooseOpenCodeModel(paneId, typed) }, modifier = Modifier.testTag("model-use-text")) { Text("Search for \"${typed.trim()}\" and pick the first match") }
        }
    } else if (support.freeText && !guided) {
        TextButton(onClick = { onClose(); vm.changeModelByName(paneId, typed) }, enabled = typed.isNotBlank(),
            modifier = Modifier.testTag("model-send-text")) { Text("Send ${support.command} ${typed.trim()}".trim()) }
    } else if (!guided) {
        Text("${pane.agentName}'s ${support.command} opens a list, so there is no typed name. Use \"Open the picker\".", color = Palette.Muted, fontSize = 12.5.sp)
    }
}

/** The sessions menu of [AgentScreen] (2.2.12: its own function, see tools/dex-register-check.sh). */
@Composable
private fun AgentSessionsDialog(vm: AppViewModel, paneId: String, pane: com.billmongan.herdrdroid.herdr.Pane,
    spec: com.billmongan.herdrdroid.herdr.SessionControls.Spec, status: Status,
    onClose: () -> Unit, onPickerRead: () -> Unit, onGatewayLive: () -> Unit) {
    val identity = SessionMenuIdentity(vm.current?.id, paneId, pane.terminalId, pane.cwd, spec.agent)
    val menu = rememberSessionMenu(identity)
    val sessionScope = androidx.compose.runtime.rememberCoroutineScope()
    val hermesMenu = identity.agent == "hermes"
    LaunchedEffect(identity, vm.inFront, vm.link) {
        if (!vm.inFront || vm.link != Link.CONNECTED) {
            menu.sessions = null
            return@LaunchedEffect
        }
        pollSessionList(keepPolling = hermesMenu, picking = { menu.picking }) {
            menu.refresh { vm.resumableSessions(paneId) }
        }
    }
    val liveNow = vm.liveSession(paneId)
    val pendingNow = if (hermesMenu) vm.hermesPendingSession(paneId) else null
    val byId = spec.resumeById != null
    SessionsDialog(
        pane.agentName, menu.sessions, menu.pickProblem ?: menu.problem,
        isCurrent = { s ->
            if (pendingNow != null) s.ref == pendingNow
            else liveNow?.isSession(s.ref, s.db) ?: if (hermesMenu) s.ref == pane.sessionId else s == menu.sessions?.firstOrNull()
        },
        canSwitch = byId || spec.picker != null,
        switchNote = if (byId) "Tap a session to switch with ${spec.resumeById} <id>."
            else if (spec.picker != null) "Tapping a session opens ${pane.agentName}'s own picker (${spec.picker}); choose it there."
            else "${pane.agentName} switches sessions only at the computer.",
        herdrOutOfDate = vm.herdrOutOfDate(paneId),
        idle = !menu.picking && (status == Status.IDLE || status == Status.DONE),
        checking = menu.picking,
        onNew = { vm.newSession(paneId) },
        onPick = { s ->
            if (hermesMenu && !menu.picking && status != Status.IDLE && status != Status.DONE) {
                onClose()
                vm.resumeHermesWhenReady(paneId, s)
            } else if (hermesMenu && !menu.picking) {
                menu.beginPick()
                sessionScope.launch {
                    try {
                        vm.resumeHermesSession(paneId, s).onSuccess { onClose() }.onFailure { err ->
                            if (!menu.takeFailure(err)) menu.refresh(clearPick = false) { vm.resumableSessions(paneId) }
                        }
                    } finally {
                        menu.endPick()
                    }
                }
            } else if (!hermesMenu) vm.resumeSession(paneId, s) { onPickerRead() }
        },
        onPicker = spec.picker?.takeIf { byId }?.let { { vm.openSessionPicker(paneId) { onPickerRead() } } },
        dismissOnPick = !hermesMenu,
        onGateway = if (hermesMenu) ({
            onClose()
            onGatewayLive()
            vm.hermesChat()?.showPicker()
        }) else null,
        onDismiss = { onClose() },
    )
}

@Composable
internal fun UsageOverlayBanner(
    dismissing: Boolean,
    btw: Boolean = false,
    /** 2.2.1: an informational panel read off the screen; null keeps the 2.1.4 usage banner. */
    panel: com.billmongan.herdrdroid.herdr.InfoPanel? = null,
    agentName: String = "The agent",
    /** Why the last close didn't finish, if it didn't. */
    problem: String? = null,
    /** The panel is positively identified on the live screen, so Close panel may press Esc. */
    canClose: Boolean = true,
    onShowTerminal: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    if (panel != null && !btw) {
        PanelBanner(dismissing, panel, agentName, problem, canClose, onShowTerminal, onDismiss)
        return
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        // 2.1.4: Claude's /btw panel too; its exchange is in the chat, and Close shuts the panel.
        Text(if (btw) "Side question (/btw) is open; its answer is in the chat" else "Usage panel is open", Modifier.weight(1f), color = Palette.Ink)
        TextButton(onClick = onDismiss, enabled = !dismissing) {
            Text(if (dismissing) (if (btw) "Closing…" else "Dismissing…") else if (btw) "Close" else "Dismiss usage")
        }
    }
}

/**
 * 2.2.1: an agent's informational panel (status, usage, session info, help...) over its composer.
 * Positively identified: "<agent>'s <panel> is open" with Close panel (one checked Esc, at most two).
 * Otherwise, or when a close didn't finish: "<agent> has a <panel> open; close it at the computer".
 */
@Composable
internal fun PanelBanner(
    closing: Boolean,
    panel: com.billmongan.herdrdroid.herdr.InfoPanel,
    agentName: String,
    problem: String?,
    canClose: Boolean,
    onShowTerminal: (() -> Unit)?,
    onClose: () -> Unit,
) {
    val closable = canClose && panel.known
    val label = panel.kind.label
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Text(
            if (closable && problem == null) "$agentName's $label is open" else "$agentName has a $label open; close it at the computer",
            color = Palette.Ink,
        )
        (problem ?: panel.why?.takeIf { !closable })?.let { Text(it.replaceFirstChar(Char::uppercase), color = Palette.Muted, fontSize = 12.5.sp) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (closable) TextButton(onClick = onClose, enabled = !closing) { Text(if (closing) "Closing…" else "Close panel") }
            onShowTerminal?.let { TextButton(onClick = it) { Text("Show terminal") } }
        }
    }
}

/** A bar at the right edge while there is more than fits (2.2.20): waiting rows are taller than their area with large text. */
internal fun Modifier.scrollMark(state: androidx.compose.foundation.ScrollState): Modifier = drawWithContent {
    drawContent()
    if (state.maxValue <= 0) return@drawWithContent
    val bar = size.height * size.height / (size.height + state.maxValue)
    drawRoundRect(
        Palette.Muted, androidx.compose.ui.geometry.Offset(size.width - 3.dp.toPx(), (size.height - bar) * state.value / state.maxValue),
        androidx.compose.ui.geometry.Size(3.dp.toPx(), bar), androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),
    )
}

@Composable
private fun QueueHint() {
    val prefs = LocalContext.current.getSharedPreferences("queue-hints", android.content.Context.MODE_PRIVATE)
    if (remember { !prefs.getBoolean("longPress", false) }) {
        Text("Long-press a waiting message for options.", fontSize = 12.sp, color = Palette.Muted)
        LaunchedEffect(Unit) { prefs.edit().putBoolean("longPress", true).apply() }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PendingMessageRow(
    title: String,
    text: String,
    onRemove: () -> Unit,
    onSend: (() -> Unit)?,
    sendLabel: String? = "Force send immediately",
    note: String? = null,
    onEdit: (() -> Unit)? = null,
    needsTap: Boolean = false,
    chatBubble: Boolean = false,
    report: String? = null,
    questionHint: Boolean = false,
) {
    var menu by remember { mutableStateOf(false) }
    // Keep items in place while the menu is open. Disable actions that no longer apply.
    var menuSend by remember { mutableStateOf<String?>(null) }
    var menuEdit by remember { mutableStateOf(false) }
    val shape = if (chatBubble) RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp) else RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth(if (chatBubble) 0.88f else 1f)
            .then(when {
                needsTap -> Modifier.background(Palette.OrangeSoft, shape).border(1.dp, Palette.OrangeEdge, shape)
                    .semantics { stateDescription = "Needs your tap" }
                chatBubble -> Modifier.background(Palette.Bubble, shape)
                else -> Modifier
            }),
    ) {
        Box(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .messageActions(sendLabel, onSend, onEdit, onRemove)
                .combinedClickable(onClick = {}, onLongClickLabel = "Message options", onLongClick = {
                    menuSend = sendLabel.takeIf { onSend != null }
                    menuEdit = onEdit != null
                    menu = true
                }).padding(horizontal = 12.dp, vertical = 6.dp)) {
                Text(title, color = if (needsTap) Palette.OrangeInk else Palette.Muted, fontSize = 12.sp)
                Text(text, color = if (chatBubble && !needsTap) Palette.Muted else Palette.Ink,
                    fontSize = 13.sp, maxLines = if (chatBubble) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                note?.let { Text(it, color = Palette.Muted, fontSize = 12.sp) }
                if (questionHint) Text(ANSWER_FIRST, color = Palette.Muted, fontSize = 12.sp)
            }
            if (menu) MessageMenu(true, text, onDismiss = { menu = false }, onQuote = null,
                sendLabel = menuSend, sendNow = onSend.takeIf { menuSend == sendLabel },
                showEdit = menuEdit, edit = onEdit, remove = onRemove)
        }
        ReportButton(report ?: note, known = report != null)
    }
}

/**
 * 2.3.5: a send-all run's progress above the message box ("Sending all, 2 of 5"), with Stop.
 */
@Composable
internal fun SendAllProgressRow(text: String, onStop: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = Palette.Blue, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        TextButton(onClick = onStop) { Text("Stop", fontSize = 12.sp) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KeyPad(
    ctrl: Hold,
    alt: Hold,
    shift: Hold,
    onCtrl: (Hold) -> Unit,
    onAlt: (Hold) -> Unit,
    onShift: (Hold) -> Unit,
    onKey: (String) -> Unit,
    onCtrlC: () -> Unit,
    /** The agent backgrounds a running command with Ctrl+B: show that key as its own button. */
    background: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ModifierKey("Ctrl", ctrl, onCtrl, Modifier.weight(1.2f))
            ModifierKey("Alt", alt, onAlt, Modifier.weight(1.2f))
            ModifierKey("Shift", shift, onShift, Modifier.weight(1.2f), testTag = "key-shift")
            ArrowKeys(onKey, Modifier.weight(3.4f))
        }
        // On a narrow phone or with large letters the last keys go to a second line. No label is cut.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // A key's share of the line goes by its label: with equal shares "Space" was cut at larger letters.
            val key = LocalTextStyle.current.merge(TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold))
            @Composable fun wide(label: String) = Modifier.weight(labelShare(label, key, 8.dp, 40.dp)).width(IntrinsicSize.Max)
            KeyButton("Esc", wide("Esc"), tight = true) { onKey("esc") }
            KeyButton("Tab", wide("Tab"), tight = true) { onKey("tab") }
            KeyButton("Space", wide("Space").testTag("key-space"), tight = true) { onKey("space") }
            KeyButton("⌫", wide("⌫"), tight = true) { onKey("backspace") }
            KeyButton("Enter", wide("Enter"), tight = true) { onKey("enter") }
            if (background) KeyButton("Ctrl+B", wide("Ctrl+B"), tight = true) { onKey("ctrl+b") }
            KeyButton("Ctrl+C", wide("Ctrl+C"), tight = true, danger = true) { onCtrlC() }
        }
    }
}

/** The width that [label] needs, as its weight in a row: when all of them fit, each gets at least that. */
@Composable
internal fun labelShare(label: String, style: TextStyle, edges: Dp, least: Dp = 0.dp): Float =
    with(LocalDensity.current) { maxOf(least, rememberTextMeasurer().measure(label, style, softWrap = false).size.width.toDp() + edges).value }

/** The four arrows side by side in one rounded strip, like a keyboard's arrow cluster. */
@Composable
private fun ArrowKeys(onKey: (String) -> Unit, modifier: Modifier) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Palette.Key,
        border = BorderStroke(1.dp, Palette.KeyEdge),
        modifier = modifier.height(KEY_HEIGHT),
    ) {
        Row {
            ChatFallback.ARROWS.forEachIndexed { i, (label, key) ->
                androidx.compose.runtime.key(key) {
                    if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(Palette.KeyEdge))
                    Box(
                        Modifier.weight(1f).fillMaxHeight().clickable { onKey(key) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, color = Palette.Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun KeyButton(label: String, modifier: Modifier = Modifier, danger: Boolean = false, selected: Boolean = false, tight: Boolean = false, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (danger) Palette.OrangeSoft else if (selected) Palette.BlueSoft else Palette.Key,
        border = BorderStroke(1.dp, if (danger) Palette.OrangeEdge else if (selected) Palette.Blue else Palette.KeyEdge),
        modifier = modifier.height(KEY_HEIGHT).widthIn(min = if (tight) 40.dp else 44.dp).clickable(onClick = onClick),
    ) {
        Box(Modifier.padding(horizontal = if (tight) 3.dp else 6.dp), contentAlignment = Alignment.Center) {
            Text(
                label,
                color = if (danger) Palette.OrangeInk else Palette.Ink,
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            )
        }
    }
}

/** Tap: on for the next key. Long-press: held until tapped again. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ModifierKey(label: String, state: Hold, onChange: (Hold) -> Unit, modifier: Modifier, testTag: String? = null) {
    val on = state != Hold.OFF
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (on) Palette.Blue else Palette.Key,
        border = BorderStroke(if (state == Hold.LOCKED) 2.dp else 1.dp, if (on) Palette.Blue else Palette.KeyEdge),
        modifier = modifier
            .height(KEY_HEIGHT)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .combinedClickable(
                onClick = { onChange(if (state == Hold.OFF) Hold.ONCE else Hold.OFF) },
                onLongClick = { onChange(if (state == Hold.LOCKED) Hold.OFF else Hold.LOCKED) },
            ),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                if (state == Hold.LOCKED) "$label ●" else label,
                color = if (on) Palette.OnBlue else Palette.Ink,
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            )
        }
    }
}

// ---- The prompt card --------------------------------------------------------------------------

/**
 * The open question of a pane's chat: its text, and the card with its answers. 2.3.0: a function of its own, because
 * AgentScreen has no dex register to spare (tools/dex-register-check.sh); keep new state of the card in here.
 */
@Composable
private fun QuestionCardBlock(
    vm: AppViewModel, paneId: String, pane: com.billmongan.herdrdroid.herdr.Pane?, p: Prompt,
    instant: com.billmongan.herdrdroid.CachedCard?, shownTarget: AppViewModel.CardTarget?,
    /** Drawn from the preview the pane opened with, before its first live read. */
    preview: Boolean,
    screenText: String,
    /** What is typed in the answer field so far. */
    typed: String?, setAnswerDraft: (AppViewModel.ChatAnswerDraft?) -> Unit,
    onShowTerminal: () -> Unit,
    /**
     * hd-async-questions-1231 part 7: the identity and generation of the card this one was drawn for, carried
     * by [confirmTap]. It is false once the line changed under the finger, so the tap lands on nothing.
     */
    confirmTap: () -> Boolean = { true },
) {
    val questionScope = androidx.compose.runtime.rememberCoroutineScope()
    // The transcript already shows prose and attachments. The parsed question has no
    // transcript tool-call ID, so a running tool's plan or diff may belong to another turn.
    // The screen the card was read from, for its layout only (2.1.1); never while a read failed.
    // 2.2.2: none for the card that is still reading its question, so no screen text shows in it.
    val cardScreen = if (instant != null) instant.screen else screenText.takeIf { vm.paneReadProblem == null && !p.readingQuestion }
    val stepHandler: ((Int, com.billmongan.herdrdroid.herdr.QTab) -> Unit)? =
        if (shownTarget != null && !preview &&
            com.billmongan.herdrdroid.herdr.QuestionPills.tappable(pane?.agent, p)) { i, t ->
            if (!vm.answerInFlight(paneId)) vm.moveToQuestion(shownTarget, p, i, t.title)
        } else null
    val ticksNow = vm.tickDisplay(vm.current?.id, paneId, p)
    QuestionNavigation(vm, vm.current?.id, pane, p,
        vm.answerInFlight(paneId) || !ticksNow?.sending.isNullOrEmpty() || ticksNow?.submit != null,
        stepHandler, shownTarget, confirmed = confirmTap) { stepHandler ->
        // 2.2.0: a question pill moves Claude's dialog to that question (QuestionPills), never answers.
        PromptQuestion(p, agent = pane?.agentName ?: "The agent", screen = cardScreen, onStep = stepHandler)
        Spacer(Modifier.height(10.dp))
        val canRescan = pane != null && !preview
        // 2.2.15 (the user: "No need to prompt me to see the entire question or to refresh a question just do it"):
        // a card that is not yet the whole, answerable question (a review card, "Reading it...", the couldn't-read
        // card) is read again by itself, a fresh live read with no keys, on a bounded backoff ([QuestionAutoRead]:
        // 1, 2, 4, 8, 15, 30, 30, 30 s). A read that confirms the question changes the card, which ends the reads.
        // Refresh question shows only after the first reads, as a secondary fallback; after the last read the
        // card says the app stopped reading by itself.
        val autoReadWanted = QuestionAutoRead.wanted(p)
        val autoReads = rememberQuestionAutoReads(p, paneId, enabled = pane != null && !preview) {
            vm.readPane(paneId, forceLive = true)
        }
        val noteChoice = p.choices.firstOrNull { it.keys == p.selected } ?: p.choices.firstOrNull()
        val noteKeyOf = { c: Choice -> com.billmongan.herdrdroid.cardNoteKey(shownTarget?.server ?: vm.current?.id, paneId, p, c) }
        val destination = shownTarget?.server ?: vm.current?.id
        val recipient = shownTarget?.pane ?: pane
        val server = vm.servers.firstOrNull { it.id == destination } ?: vm.current?.takeIf { it.id == destination }
        if (recipient != null && server != null) ReplyDestination(recipient.tabName, server.label)
        androidx.compose.runtime.key(paneId) { PromptCard(
            p,
            agent = pane?.agentName ?: "The agent",
            agentId = pane?.agent,
            optionNotes = remember(cardScreen, p) { CardFormat.optionNotes(cardScreen, p.choices) },
            updated = vm.cardUpdatedAt == (vm.current?.id to paneId),
            carried = vm.carriedAnswerFor(paneId, p), carriedChange = vm.carriedChange,
            sending = vm.answerInFlight(paneId),
            held = vm.heldCard(vm.current?.id, paneId),
            ticks = vm.tickDisplay(vm.current?.id, paneId, p),
            checking = instant != null || p.logChecking,
            scanningTallAsk = vm.isScanningTallAsk(vm.current?.id, paneId),
            scanNote = vm.questionRescanNote(vm.current?.id, paneId),
            autoReads = if (autoReadWanted && !preview) autoReads else null,
            onRefreshQuestion = if (canRescan && QuestionAutoRead.refreshOffered(autoReads)) ({
                if (p.topOffScreen && pane?.agent == "claude") vm.scanTallClaudeAskForPane(paneId)
                else questionScope.launch { vm.readPane(paneId, forceLive = true) }
            }) else null,
            readOnlyPreview = preview || (p.logChecking && pane?.agent == "codex") ||
                ((com.billmongan.herdrdroid.herdr.isOpenCode(pane?.agent) || p.hermesClarify) && shownTarget == null && instant == null && !p.terminalReview),
            // Only a verified clipped Grok card asks to auto-expand; other clipped cards would hit refusals.
            autoExpand = shownTarget != null && !preview &&
                pane?.agent.equals("grok", true) && p.clipped,
            onChoice = { c -> if (confirmTap()) vm.giveCardAnswer(paneId, instant?.pane ?: shownTarget?.pane, p, AnswerAct.Pick(c), c.label) },
            onKey = { k ->
                if (confirmTap()) {
                    val label = "Pressed " + when (k) { "esc" -> "Esc"; "tab" -> "Tab"; "shift+tab" -> "Shift+Tab"; "ctrl+c" -> "Ctrl+C"; else -> k }
                    // 2.2.15: a card shown for reading takes its keys as Terminal does (to the dialog it shows).
                    if (com.billmongan.herdrdroid.herdr.cardKeysGoToTerminal(p, k)) vm.sendCardReviewKey(paneId, p, k, shownTarget?.pane)
                    else if (k == "ctrl+f" && p.clipped) vm.answerCardKey(shownTarget, p, k, label)
                    else vm.giveCardAnswer(paneId, instant?.pane ?: shownTarget?.pane, p, AnswerAct.Key(k), label)
                }
            },
            onTypeAnswer = { setAnswerDraft(AppViewModel.ChatAnswerDraft(shownTarget, p, null, typed.orEmpty())) },
            // 2.2.12: an Oh My Pi form field's draft starts from its current value, to edit it.
            onTypedChoice = { c -> setAnswerDraft(AppViewModel.ChatAnswerDraft(shownTarget, p, c,
                typed ?: if (c.keys == com.billmongan.herdrdroid.herdr.OmpAsk.FORM_EDIT)
                    p.ompForm?.value.orEmpty() else p.claudeWriteIn.orEmpty())) },
            noteChoice = noteChoice,
            noteDraft = { c -> vm.cardNoteDraft(noteKeyOf(c)) },
            onNoteDraft = { c, value -> vm.setCardNoteDraft(noteKeyOf(c), value) },
            onSendNote = { nc ->
                val key = noteKeyOf(nc)
                vm.answerNote(shownTarget, p, nc, vm.cardNoteDraft(key), { vm.flash(it) }) {
                    vm.setCardNoteDraft(key, "")
                }
            },
            onStep = stepHandler,
            onBack = if (shownTarget != null && !preview &&
                pane?.agent.equals("claude", true) && com.billmongan.herdrdroid.herdr.hasUnansweredSubmitQuestions(p)) ({
                if (!vm.answerInFlight(paneId)) vm.stepBackFromClippedSubmit(shownTarget, p)
            }) else null,
            // Terminal navigation is explicit and separate from the answer controls.
            onShowTerminal = onShowTerminal,
            onShowOther = shownTarget?.takeIf { p.grokElsewhere }?.let { t -> { vm.showGrokQuestion(t) } },
        ) }
    }
}

/**
 * The agent's question as part of the conversation (1.2.8): what it said just before (an edit's
 * diff, a plan, its last words) and the question itself, selectable and scrolling with the chat or
 * terminal. The orange [PromptCard] below it holds only the answers.
 */
@Composable
internal fun PromptQuestion(p: Prompt, agent: String, screen: String? = null,
    /** 2.2.0: a tap on a question pill, when the agent's dialog can move there ([QuestionPills]); null shows them for display only. */
    onStep: ((Int, com.billmongan.herdrdroid.herdr.QTab) -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth().pressGuarded(pressIdentity(p)), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("$agent asks", color = Palette.OrangeInk, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)

        val parts = p.displayParts()
        if (parts.tabs.isNotEmpty()) QuestionSteps(parts, onStep)
        // The question first, then paragraphs, lists, commands and diffs laid out for the phone
        // (2.1.1); Show raw gives the parser's text as before (1.2.9).
        // 2.2.19: on Claude's review step the parser already joined each answer's wrapped rows; matching them
        // back to the screen split an answer at its wrap ("Tooling: ... Start" over "protect-tooling phase 1").
        val review = p.claudeAsk && parts.tabs.lastOrNull()?.let { it.submit && it.current } == true
        CardBody(parts, screen.takeUnless { review || p.logDisplay != null || p.codexQueued })
        p.preview?.takeIf { it.isNotBlank() }?.let { preview ->
            val focusedLabel = p.choices.firstOrNull { it.keys == p.selected }?.let { p.displayChoiceLabel(it) }
            Column(Modifier.fillMaxWidth().testTag("card-preview"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    focusedLabel?.let { "Preview · $it" } ?: "Preview",
                    color = Palette.Muted, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                )
                CardCode(CardBlock.Code(preview.lines(), exact = true))
            }
        }
    }
}

/**
 * Claude's multi-question dialog as steps: "Question 1 of 4", then a chip for each question and
 * Submit. With [onStep] (2.2.0) each chip but the current one is a button that moves the dialog there.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuestionSteps(parts: com.billmongan.herdrdroid.herdr.QuestionParts,
    onStep: ((Int, com.billmongan.herdrdroid.herdr.QTab) -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        parts.step?.let { Text(it, color = Palette.Muted, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            parts.tabs.forEachIndexed { i, t ->
                val (bg, edge, ink) = when {
                    t.current -> Triple(Palette.OrangeSoft, Palette.Orange, Palette.OrangeInk)
                    t.done -> Triple(Palette.GreenSoft, Palette.GreenSoft, Palette.Ink)
                    else -> Triple(Palette.Card, Palette.Line, Palette.Muted)
                }
                val tap = onStep?.takeIf { !t.current }
                Surface(shape = RoundedCornerShape(50), color = bg, border = BorderStroke(1.dp, edge),
                    modifier = Modifier.testTag(if (tap != null) "question-pill-tappable" else "question-pill")
                        .then(if (tap != null) Modifier.clip(RoundedCornerShape(50)).clickable(
                            onClickLabel = if (t.submit) "Go to the review step" else "Go to this question",
                            role = androidx.compose.ui.semantics.Role.Button) { tap(i, t) } else Modifier)) {
                    Text((if (t.done) "✓ " else "") + QuestionText.title(t.title), color = ink, fontSize = 12.5.sp,
                        fontWeight = if (t.current) FontWeight.Bold else FontWeight.Medium, maxLines = 1,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                }
            }
        }
    }
}

/**
 * The pane's terminal (1.4.8): the last screen read, in its own font, with a note when the latest
 * read failed; with nothing read yet, a heading that says it is the terminal view and why it is empty.
 * 2.2.19: above it, [history] read from herdr's scrollback as the user scrolls up ([onOlder]), with a
 * button to read the rows between when newer output or the page bound left a gap ([onNewer]).
 */
@Composable
internal fun TerminalView(
    text: String,
    readProblem: String?,
    size: Float,
    history: AppViewModel.TerminalHistory? = null,
    /** 2.2.20: rows the app itself saw scroll off, for a program whose terminal keeps none. */
    seenAbove: List<String> = emptyList(),
    onOlder: (() -> Unit)? = null,
    onNewer: (() -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Terminal", color = Palette.Muted, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
        if (text.isBlank()) {
            Text(readProblem?.let { "Nothing has been read from this pane yet ($it). The app keeps trying." }
                ?: "Reading this pane's screen…", color = Palette.Muted, fontSize = 15.sp)
            return@Column
        }
        val sb = history?.scrollback
        val shown = remember(sb, text) { sb?.display(text) }
        if (onOlder != null) TerminalHistoryTop(sb, history?.loading == true, history?.problem, onOlder, seen = seenAbove.isNotEmpty())
        // The last screen that was read, saying so when the latest read failed (1.4.2, from review).
        readProblem?.let { Text("The latest read failed ($it); this is the last screen the app read.", color = Palette.OrangeInk, fontSize = 12.5.sp) }
        val horizontal = rememberScrollState()
        @Composable
        fun TerminalText(body: String) = TerminalSelection(body) { press, onLayout ->
            Text(
                body,
                color = Palette.TerminalInk,
                fontFamily = Fonts.Mono,
                fontSize = (size * 0.88f).sp,
                lineHeight = (size * 0.88f * 1.35f).sp,
                softWrap = false,
                onTextLayout = onLayout,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Palette.Terminal, RoundedCornerShape(12.dp))
                    .horizontalScroll(horizontal)
                    .padding(12.dp)
                    .then(press),
            )
        }
        val read = remember(shown) { shown?.rows?.ifEmpty { null }?.let { com.billmongan.herdrdroid.herdr.redactSecrets(it.joinToString("\n")).lines() } }
        val above = read ?: if (sb?.noScrollback == true) seenAbove else emptyList()
        when {
            above.isEmpty() -> TerminalText(text)
            shown?.gap == true -> {
                TerminalText(above.joinToString("\n"))
                TextButton(onClick = { onNewer?.invoke() }, enabled = history?.loading != true && onNewer != null) {
                    Text("Newer lines aren't loaded here · Load newer lines")
                }
                TerminalText(text)
            }
            else -> TerminalText(above.joinToString("\n") + "\n" + text)
        }
    }
}

/** 2.2.19: the line above the Terminal view's text: load earlier lines, the start of what herdr holds, or why there is none. */
@Composable
private fun TerminalHistoryTop(sb: com.billmongan.herdrdroid.herdr.TerminalScrollback?, loading: Boolean, problem: String?, onOlder: () -> Unit, seen: Boolean = false) {
    val note = when {
        sb?.noScrollback == true && seen ->
            "The terminal keeps no earlier rows of this program. The app saw the rows below itself; rows from before those are not available here. All of its earlier output is in the chat view."
        sb?.noScrollback == true ->
            "Earlier rows are not available: the terminal keeps none for a full-screen program (alternate screen), and the app has seen none yet. An agent's earlier output is in the chat view."
        sb != null && !sb.olderAvailable -> "Start of this pane's history (herdr keeps ${sb.total} lines)"
        else -> null
    }
    if (note != null) {
        Text(note, color = Palette.Muted, fontSize = 12.5.sp)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onOlder, enabled = !loading) {
            Text(if (loading) "Loading earlier lines…" else "Load earlier lines")
        }
        val where = sb?.takeIf { it.loaded }?.let { "${it.first} earlier lines in herdr" }
        (problem ?: where)?.let {
            Text(it, color = if (problem != null) Palette.OrangeInk else Palette.Muted, fontSize = 12.5.sp)
        }
    }
}

/** 2.2.0: a small marker that herdr hasn't heard of the session the terminal is in yet. */
@Composable
internal fun HerdrOutOfDate() {
    Text("herdr out of date · the chat follows the terminal's session", color = Palette.OrangeInk, fontSize = 12.sp,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp).semantics { contentDescription = "herdr out of date" })
}

/** The screen card's rows (2.2.0): the focused row bold and blue, marked as the card's choice instead of the terminal's "❯". */
internal fun regionText(view: CardFormat.RegionView): androidx.compose.ui.text.AnnotatedString = androidx.compose.ui.text.buildAnnotatedString {
    view.rows.forEachIndexed { i, row ->
        if (i > 0) append("\n")
        if (i == view.focused) withStyle(androidx.compose.ui.text.SpanStyle(color = Palette.Blue, background = Palette.BlueSoft, fontWeight = FontWeight.Bold)) { append(row) }
        else append(row)
    }
}

/**
 * Every card of the pane: in the chat, never in Terminal view (2.2.33), which shows only the terminal and its keys.
 * What is picked or typed in a card is kept in [state] while Terminal shows. 2.2.19 (asked for: "don't say xxx is
 * waiting for your question when I'm in that agents terminal view"): "Back to chat" leads back.
 */
@Composable
internal fun CardsInChat(showingTerminal: Boolean, paneId: String, state: androidx.compose.runtime.saveable.SaveableStateHolder,
    cards: @Composable () -> Unit) {
    if (!showingTerminal) state.SaveableStateProvider("cards-$paneId") {
        Column(Modifier.fillMaxWidth()) { cards() }
    }
}

/**
 * Show Next and Skip only for two or more answerable cards. A withdrawn question leaves no bar.
 * AgentScreen recovers unsent words after the pane has settled.
 */
@Composable
internal fun CardLineBar(vm: AppViewModel, serverId: String?, paneId: String) {
    vm.waiting.cardLine.tick
    val line = vm.waiting.cardLine.line(cardLineKey(serverId, paneId))
    val shown = line.shown() ?: return
    val count = line.openableCount()
    if (count < 2) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("${line.place(shown.identity)} of $count",
            color = Palette.OrangeInk, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.testTag("card-line-place"))
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { vm.cardLineNext(serverId, paneId) }, enabled = count > 1,
            modifier = Modifier.heightIn(min = 44.dp).testTag("card-line-next")) { Text("Next") }
        TextButton(onClick = { vm.cardLineSkip(serverId, paneId) }, enabled = count > 0,
            modifier = Modifier.heightIn(min = 44.dp).testTag("card-line-skip")) { Text("Skip") }
    }
}

/** 2.2.15: automatic live reads of a card that is not yet the whole question, before Refresh question is offered. */
internal const val AUTO_QUESTION_READS = QuestionAutoRead.BEFORE_REFRESH

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuestionBacktrackRow(
    p: Prompt,
    sending: Boolean,
    onStep: ((Int, com.billmongan.herdrdroid.herdr.QTab) -> Unit)?,
    onBack: (() -> Unit)?,
) {
    val tabs = p.shownParts().tabs
    val cur = tabs.indexOfFirst { it.current }
    if (onStep != null && tabs.size >= 2 && cur >= 0) {
        val firstUnanswered = tabs.indexOfFirst { !it.submit && !it.done }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (tabs[cur].submit && firstUnanswered >= 0) {
                Button(
                    enabled = !sending,
                    onClick = { onStep(firstUnanswered, tabs[firstUnanswered]) },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Blue, contentColor = Palette.OnBlue),
                    modifier = Modifier.heightIn(min = 44.dp).testTag("card-goto-unanswered"),
                ) { Text("Go to ${QuestionText.title(tabs[firstUnanswered].title)}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
            }
            if (cur > 0) {
                OutlinedButton(
                    enabled = !sending,
                    onClick = { onStep(cur - 1, tabs[cur - 1]) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.heightIn(min = 44.dp).testTag("card-step-back"),
                ) { Text("Back", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
            }
            if (!tabs[cur].submit && cur + 1 < tabs.size) {
                OutlinedButton(
                    enabled = !sending,
                    onClick = { onStep(cur + 1, tabs[cur + 1]) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.heightIn(min = 44.dp).testTag("card-step-next"),
                ) { Text("Next", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
        return
    }
    if (onBack != null && com.billmongan.herdrdroid.herdr.hasUnansweredSubmitQuestions(p)) {
        OutlinedButton(
            enabled = !sending,
            onClick = onBack,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).testTag("card-step-back"),
        ) { Text("Previous question", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
    }
}

/** 2.2.17: composer send button label when a typed "! command" routes through [runTypedBangCommand]. */
internal fun composerBangSendLabel(
    fullTerminal: Boolean,
    typingAnswer: Boolean,
    questionCard: Prompt?,
    agent: String?,
    message: String,
): String? = if (!fullTerminal && !typingAnswer && questionCard == null &&
    com.billmongan.herdrdroid.herdr.BangCommands.runsInComposer(agent) && message.trimStart(' ').startsWith("!")
) "Execute" else null

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PromptCard(
    p: Prompt,
    agent: String,
    /** The pane's stable agent id, for the typed-fallback check; [agent] is its display name. */
    agentId: String? = null,
    onChoice: (Choice) -> Unit,
    onKey: (String) -> Unit,
    onTypeAnswer: () -> Unit,
    /** A choice that means "I'll type it" ("Type something.", "Other"): move there, then type (1.4.0). */
    onTypedChoice: (Choice) -> Unit = { onTypeAnswer() },
    /** 2.3.8: the option the note belongs to; the highlighted one when the field opens. */
    noteChoice: Choice? = null,
    /** The draft note for each option of this question. */
    noteDraft: (Choice) -> String = { "" },
    onNoteDraft: (Choice, String) -> Unit = { _, _ -> },
    /** Sends the note beside the picked option through the dialog's own note field. */
    onSendNote: (Choice) -> Unit = {},
    /** Switches to the terminal view (1.4.2): always offered, so the screen itself is never out of reach. */
    onShowTerminal: (() -> Unit)? = null,
    /** 2.3.0: "Show it", on Grok's card for a question in another of its sessions. */
    onShowOther: (() -> Unit)? = null,
    sending: Boolean = false,
    readOnlyPreview: Boolean = false,
    autoExpand: Boolean = false,
    /** The line an agent draws under an option, by its keys (2.1.1): shown under the label, display only. */
    optionNotes: Map<String, String> = emptyMap(),
    /** 2.2.8: the card was just brought up to the question on screen at a tap (nothing was sent). */
    updated: Boolean = false,
    scanningTallAsk: Boolean = false,
    scanNote: String? = null,
    onScanTallAsk: (() -> Unit)? = null,
    onRefreshQuestion: (() -> Unit)? = null,
    /** 2.2.13: the label of the answer tapped before the question changed; that option is marked for one tap. */
    carried: String? = null,
    /** What is different in this question from the one [carried] was given to. */
    carriedChange: String? = null,
    /** 2.2.15: the automatic reads made of a card still being read ([QuestionAutoRead]); null when none run. */
    autoReads: Int? = null,
    /** 2.2.16 ADD10: multi-question step navigation and unanswered Submit backtracking. */
    onStep: ((Int, com.billmongan.herdrdroid.herdr.QTab) -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    /** 2.2.20: the answer given to this pane's question and still on its way, or why it was dropped ([HeldAnswer]). */
    held: HeldCard? = null,
    /** 2.2.20: drawn from memory while the live question is being read. */
    checking: Boolean = false,
    sendingLabel: String = "Checking",
    ticks: TickDisplay? = null,
) {
    // Queued rows remain tappable while a previous choice is being verified.
    @Suppress("NAME_SHADOWING") val p = p.forCard()
    val identity = pressIdentity(p)
    val guard = rememberPressGuard(identity, LocalKeptGuard.current)
    var showKeys by rememberSaveable { mutableStateOf(false) }
    val ownKey = onKey
    @Suppress("NAME_SHADOWING") val sending = (ticks == null && sending) || held?.answer?.phase == AnswerPhase.SENDING
    // 2.2.20: only a tap that began on this very card, standing still, does anything ([PressGuard]).
    @Suppress("NAME_SHADOWING") val onChoice = { c: Choice -> if (guard.allows()) onChoice(c) }
    @Suppress("NAME_SHADOWING") val onKey = { k: String -> if (guard.allows()) onKey(k) }
    @Suppress("NAME_SHADOWING") val onTypedChoice = { c: Choice -> if (guard.allows()) onTypedChoice(c) }
    @Suppress("NAME_SHADOWING") val onTypeAnswer = { if (guard.allows()) onTypeAnswer() }
    Surface(
        modifier = guard.watchFinger,
        shape = RoundedCornerShape(18.dp),
        color = Palette.Card,
        // 2.2.20: a question still being read is no warning.
        border = if (p.readingQuestion) BorderStroke(1.dp, Palette.Line) else BorderStroke(2.dp, Palette.Orange),
    ) { androidx.compose.runtime.key(identity) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!p.readingQuestion) Icon(Icons.Filled.Warning, contentDescription = null, tint = Palette.OrangeInk, modifier = Modifier.size(18.dp))
                // One line only; the question itself is just above the card, in the chat (1.2.8).
                // 2.2.13 (the user: show agents' update prompts as their own card type): an update prompt says so.
                Text(if (readOnlyPreview) "Preview" else if (sending) held?.title?.takeIf { held.answer.phase == AnswerPhase.SENDING } ?: sendingLabel else if (held?.title != null) held.title
                    else if (p.updateAvailable) "Update available"
                    else if (p.readingQuestion) "Reading the question"
                    else if (p.choices.isEmpty()) "$agent is waiting for you" else "Your answer",
                    color = if (p.readingQuestion) Palette.Muted else Palette.OrangeInk,
                    fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.testTag("card-title"))
                // 2.2.8: a quiet mark that the card now shows what is on screen, with fresh buttons.
                if (updated) Text("Updated", color = Palette.Blue, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    modifier = Modifier.testTag("card-updated"))
                if (checking && !sending && held?.title == null) Text("Checking", color = Palette.Muted, fontSize = 12.sp, maxLines = 1,
                    modifier = Modifier.testTag("card-checking"))
                if (!p.readingQuestion && !readOnlyPreview) {
                    Spacer(Modifier.weight(1f))
                    CardMenu(p, showKeys) { showKeys = !showKeys }
                }
            }
            ticks?.note?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp) }
            if (readOnlyPreview) {
                onShowTerminal?.let { show ->
                    TextButton(onClick = show, modifier = Modifier.fillMaxWidth()) { Text("Show terminal") }
                }
                return@Column
            }
            val advice = LocalQuestionAdvice.current?.menu(p)
            if (advice != null && com.billmongan.herdrdroid.asksPermission(p)) {
                Text("Coordinator recommends " + com.billmongan.herdrdroid.questions.inertLine(advice.answer),
                    color = Palette.Green, fontWeight = FontWeight.Bold, fontSize = 14.sp,
                    modifier = Modifier.testTag("permission-recommendation"))
            }
            // 2.2.20: a card without answers (below) still says what became of the one he gave.
            if (p.terminalReview || p.clipped || p.claudeBackground) held?.let { HeldAnswerLine(it) }
            // 2.2.13 (the user: no dead ends): the question changed under a tap; its answer is ready on this card for one tap.
            // 2.2.15: what Update now does, on the agent's own update card.
            if (p.updateAvailable && p.choices.any { it.label.startsWith("Update now") })
                Text("Update now runs $agent's update, follows it to the end and restarts $agent on its own session. Any other choice changes nothing.",
                    color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.testTag("card-update-note"))
            // 2.3.4: under the options, as the note of a dropped answer: at the top of the card it could be above the view.
            val carriedNote: @Composable () -> Unit = {
                if (carried != null && p.choices.count { it.label == carried } == 1)
                    Text(com.billmongan.herdrdroid.withChange(com.billmongan.herdrdroid.ANSWER_MARKED, carriedChange),
                        color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.comesIntoView().testTag("card-carried"))
            }
            val withoutAnswers = p.ompPart || p.terminalReview || p.clipped || p.claudeBackground
            if (withoutAnswers) carriedNote()
            // Each choice grows to fit its whole label; the page scrolls, the card has no scroll of its own.
            if (p.ompPart) { TallAskPart(p, scanningTallAsk, sending, onTypedChoice, onShowTerminal); return@Column }
            if (p.terminalReview) {
                Text(when {
                    p.grokElsewhere -> "Show it opens Grok's dashboard and the first session that waits. Nothing is approved by that."
                    p.unreadQuestion -> "The app couldn't read this question from the screen."
                    p.readingQuestion -> "Its answers show here once the question has finished drawing on the screen."
                    p.topOffScreen -> com.billmongan.herdrdroid.herdr.CLIPPED_TOP_UNAVAILABLE_NOTE
                    else -> "The app couldn't verify all the details needed to answer this question."
                },
                    color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.testTag("card-review-note"))
                if (p.grokElsewhere && onShowOther != null) Button(onClick = onShowOther, modifier = Modifier.testTag("grok-show-it")) { Text("Show it") }
                if (!p.readingQuestion) ReportButton(com.billmongan.herdrdroid.NO_CARD, known = true)
                val visibleReview = p.region?.filter { it.isNotBlank() }?.takeIf {
                    p.choices.isEmpty() && p.parts?.blocks.isNullOrEmpty() && it.isNotEmpty() &&
                        it != listOf(com.billmongan.herdrdroid.herdr.UNREAD_SCREEN)
                }
                if (visibleReview != null) {
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(
                            visibleReview.joinToString("\n"),
                            color = Palette.TerminalInk,
                            fontFamily = Fonts.Mono,
                            fontSize = 12.sp,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState())
                                .background(Palette.Terminal, RoundedCornerShape(10.dp))
                                .padding(10.dp)
                                .testTag("card-review-visible-text"),
                        )
                    }
                }
                autoReads?.let { QuestionAutoRead.note(p, it) }?.let { note ->
                    Text(note, color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.testTag("card-auto-read"))
                }
                onRefreshQuestion?.let { refresh ->
                    TextButton(onClick = refresh, enabled = !sending && !scanningTallAsk,
                        modifier = Modifier.fillMaxWidth().testTag("card-refresh-question")) {
                        Text(if (scanningTallAsk) "Refreshing question…" else "Refresh question")
                    }
                }
                onShowTerminal?.let { show ->
                    TextButton(onClick = show, modifier = Modifier.fillMaxWidth()) { Text("Show terminal") }
                }
                return@Column
            }
            if (p.clipped) {
                LaunchedEffect(p, autoExpand) {
                    if (autoExpand) ownKey("ctrl+f")
                }
                Text("The full command must be visible before you can answer.",
                    color = Palette.Muted, fontSize = 12.5.sp)
                onShowTerminal?.let { show ->
                    TextButton(onClick = show, modifier = Modifier.fillMaxWidth()) { Text("Show terminal") }
                }
                return@Column
            }
            // Claude's session behind its sessions list (2.1.1): its own hint says Esc returns to it,
            // and then its question dialog shows and becomes the usual card. Nothing is sent until tapped.
            if (p.claudeBackground) {
                Column(Modifier.fillMaxWidth().optionsPlace(guard)) {
                    Text("Its terminal shows Claude's sessions list instead of the session, so its question isn't on screen. " +
                        "Esc returns to the session.", color = Palette.Muted, fontSize = 12.5.sp)
                    Button(
                        enabled = !sending,
                        onClick = { onKey("esc") },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.Blue, contentColor = Palette.OnBlue),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).pressSpot(guard, "Esc"),
                    ) { Text("Return to the session (Esc)", fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
                    onShowTerminal?.let { show ->
                        TextButton(onClick = show, modifier = Modifier.fillMaxWidth()) { Text("Show terminal") }
                    }
                }
                return@Column
            }
            val hasAdviceSource = LocalQuestionAdvice.current != null
            val awaitingOpenCodeAnswers = p.openCodeForm && p.choices.isEmpty() && !p.terminalReview
            Column(Modifier.fillMaxWidth().optionsPlace(guard), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (awaitingOpenCodeAnswers) Text(
                    "Answer the remaining questions before submitting. Tap a question tab to go back to it.",
                    color = Palette.Muted, fontSize = 12.5.sp,
                )
                // The fallback card (1.4.0): the screen looked like a question no parser understood, so
                // the card shows that part of the screen and generic keys instead of choices.
                // A failed screen read provides no live answer keys.
                val unread = p.choices.isEmpty() && p.region == listOf(com.billmongan.herdrdroid.herdr.UNREAD_SCREEN)
                if (unread) {
                    Text("The app couldn't read this pane's screen yet.", color = Palette.Muted, fontSize = 12.5.sp)
                    autoReads?.let { QuestionAutoRead.note(p, it) }?.let { note ->
                        Text(note, color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.testTag("card-auto-read"))
                    }
                    onRefreshQuestion?.let { refresh ->
                        TextButton(onClick = refresh, enabled = !sending,
                            modifier = Modifier.fillMaxWidth().testTag("card-refresh-question")) { Text("Refresh question") }
                    }
                }
                p.region?.takeIf { p.choices.isEmpty() && !unread && !p.hermesTypedClarify && !p.openCodeForm }?.let { region ->
                    Text("The app couldn't read this question's options, so here is the screen and the keys to answer it:",
                        color = Palette.Muted, fontSize = 12.5.sp)
                    // 2.2.0: without the dialog's gutter and focus marker; the focused row is the card's own highlight.
                    val view = remember(region) { CardFormat.regionView(region) }
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(regionText(view), color = Palette.TerminalInk, fontFamily = Fonts.Mono, fontSize = 12.sp,
                            modifier = Modifier.fillMaxWidth().background(Palette.Terminal, RoundedCornerShape(10.dp)).padding(10.dp))
                    }
                    val numbers = region.mapNotNull { Regex("""^[❯›>▶➤\s]*(\d{1,2})[.)]\s""").find(it)?.groupValues?.get(1) }.distinct().take(9)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        numbers.forEach { n ->
                            androidx.compose.runtime.key(n) {
                                KeyButton(n, Modifier.pressSpot(guard, "key $n"), selected = n == view.focusedKey) { onKey(n) }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ChatFallback.ARROWS.forEach { (label, key) ->
                                androidx.compose.runtime.key(key) {
                                    KeyButton(label, Modifier.weight(1f).pressSpot(guard, label)) { onKey(key) }
                                }
                            }
                        }
                        KeyButton("Space", Modifier.pressSpot(guard, "Space")) { onKey("space") }
                        KeyButton("Enter", Modifier.pressSpot(guard, "Enter")) { onKey("enter") }
                    }
                }
                if (p.hermesClarify && !p.hermesTypedClarify) Text("Choose Other to open the answer field.",
                    color = Palette.Muted, fontSize = 12.5.sp)
                if (p.multi) Text("Several can be picked. Tapping a checkbox only turns that choice on or off." +
                    (if (p.compactAsk != null) " The pane is too short to show every tick; the Submit step lists all of them." else ""),
                    color = Palette.Muted, fontSize = 12.5.sp)
                // 2.1.4: "Type something." and "Chat about this" share a single button.
                val allRows = p.answerRows()
                val primary = com.billmongan.herdrdroid.herdr.cardPrimaryChoice(p, com.billmongan.herdrdroid.herdr.shownChoices(allRows, p.copilotAsk || p.codexQueued))
                // 2.2.15 (PR #31 re-review 3): merged only where the dialog has the native pair (never on Copilot).
                com.billmongan.herdrdroid.herdr.shownChoices(allRows, p.copilotAsk || p.codexQueued).forEach { c ->
                    // 2.2.8: shown, but never sent (cut off, or a row no key reaches), with the reason; a tap
                    // says why in the approve-everything dialog (the user, 2026-11-25).
                    // 2.2.15: also an option row while Copilot's or Grok's typed box holds the keys ([cardChoiceBlockedReason]).
                    val blocked = com.billmongan.herdrdroid.herdr.cardChoiceBlockedReason(p, c)
                    if (blocked != null) {
                        OutlinedButton(
                            enabled = !readOnlyPreview && !sending,
                            onClick = { onChoice(c) },
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            modifier = Modifier.optionHeight(guard, c.keys to c.label).fillMaxWidth().heightIn(min = 52.dp).testTag("choice-blocked"),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(p.displayChoiceLabel(c), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp, color = Palette.Muted)
                                Text(blocked, fontSize = 12.sp, color = Palette.Muted)
                            }
                        }
                        return@forEach
                    }
                    // Say what tapping really sends: arrows and Enter for a menu with a highlighted row,
                    // Esc for a "(esc)" option, otherwise the key itself (1.2.7; it always said "sends N").
                    // 2.2.15 (PR #31 review 4): on a Copilot ask only its own Other row (structural), the same rule
                    // the answer's dispatch uses; a row the model wrote ("None of the above") is tapped.
                    val typed = !p.hermesClarify && com.billmongan.herdrdroid.herdr.isCardTypedRow(p, c)
                    // 2.3.6: the row you tapped says at once that it is on its way, and stays blue while the others wait.
                    val going = held?.answer?.takeIf { it.phase == AnswerPhase.SENDING }?.choice
                    val onItsWay = going != null && going.keys == c.keys && going.label == c.label
                    val tapStatus = when {
                        onItsWay -> when {
                            held?.answer?.arrived == true -> "\u2713 Sent"
                            held?.answer?.mayHaveGone == true -> "may have been sent"
                            else -> "\u2713 Sending\u2026"
                        }
                        held != null && held.answer.choice?.let { it.keys == c.keys && it.label == c.label } == true ->
                            when {
                                held.answer.mayHaveGone -> "may have been sent"
                                held.answer.note == com.billmongan.herdrdroid.ANSWER_MARKED -> "your choice"
                                held.answer.phase == com.billmongan.herdrdroid.AnswerPhase.DROPPED -> "not sent"
                                else -> "your answer"
                            }
                        else -> null
                    }
                    val restWhat = when {
                        typed -> "opens an answer field in Chat"
                        p.codexQueued -> if (c.keys == com.billmongan.herdrdroid.herdr.CodexQueuedQuestion.SKIP_KEYS)
                            "opens the picker and skips the question" else "opens the picker and verifies this answer"
                        p.compactAsk != null -> "moves to it and checks the screen before " +
                            (if (p.multi && c != p.claudeCheckboxAction) "turning it on or off" else "pressing Enter")
                        p.openCodePermission && c.keys == "1" -> "checks the live selection before confirming"
                        else -> keysLabel(com.billmongan.herdrdroid.herdr.menuKeys(p, c), c).takeIf { showKeys }
                    }
                    // 2.3.8 (hd238-button-press-look): when the option had no second line at rest, keep tap
                    // status on the label's row so it never grows past PressGuard's held height.
                    val what = if (restWhat != null) tapStatus ?: restWhat else null
                    val inlineStatus = if (restWhat == null) tapStatus else null
                    val pick = { if (typed) onTypedChoice(c) else onChoice(c) }
                    val caution = when {
                        p.kiroStartupMigration && c.label == com.billmongan.herdrdroid.herdr.KIRO_SKIP_STARTUP_REMINDER ->
                            "Kiro will stop showing this startup reminder."
                        p.claudeExitControl && c.keys == "1" ->
                            "Caution: this stops the background work."
                        com.billmongan.herdrdroid.herdr.grantsStandingPermission(c.label) ->
                            "Caution: this lets the agent do it again without asking you."
                        else -> null
                    }
                    // The highlighted row (the one Enter picks) is the blue one, not always the first.
                    // Claude's exit dialog opens focused on "Exit and stop tasks": Stay is the safe, prominent one.
                    val carriedHere = carried != null && p.choices.count { it.label == carried } == 1
                    // 2.2.15: never a standing permission, even when the agent highlights it ([cardPrimaryChoice]).
                    val focused = if (going != null) onItsWay else if (carriedHere) c.label == carried else c == primary
                    val first = focused && (onItsWay || !advice.marks(c.label))
                    val displayLabel = p.displayChoiceLabel(c)
                    val displayRows = if (p.logDisplay == null) allRows else allRows.map { row -> row.copy(label = p.displayChoiceLabel(row)) }
                    val shownLabel = com.billmongan.herdrdroid.herdr.shownChoiceLabel(
                        displayRows,
                        if (displayLabel == c.label) c else c.copy(label = displayLabel),
                        p.copilotAsk || p.codexQueued,
                    )
                    val option = if (hasAdviceSource) shownLabel.withoutRecommendation() else shownLabel
                    val wanted = ticks?.wanted?.get(c.keys)
                    val nativeBox = (p.claudeCheckboxAction != null || wanted != null) &&
                        com.billmongan.herdrdroid.herdr.isCheckbox(shownLabel)
                    val selectedBox = wanted ?: if (nativeBox) {
                        val row = shownLabel.trimStart()
                        !row.startsWith("[ ]") && row.first() !in "☐◻□"
                    } else null
                    val pending = ticks?.sending?.contains(c.keys) == true
                    val label = when {
                        nativeBox -> option.trimStart().let { it.drop(if (it.startsWith("[")) 3 else 1).trimStart() }
                        else -> option
                    }
                    val body: @Composable () -> Unit = {
                        Column(Modifier.fillMaxWidth()) {
                            AdviceLabeled(advice.marks(c.label), option != shownLabel, first, advice?.fromPicker == true) {
                                val leadingControl: (@Composable () -> Unit)? = if (selectedBox != null || wanted != null || pending) {
                                    {
                                        if (selectedBox != null) {
                                            val ink = if (first) Palette.OnBlue else Palette.Ink
                                            Checkbox(checked = selectedBox, onCheckedChange = null,
                                                modifier = Modifier.testTag("claude-choice-checkbox"),
                                                colors = CheckboxDefaults.colors(checkedColor = ink, uncheckedColor = ink,
                                                    checkmarkColor = if (first) Palette.Blue else Palette.Terminal))
                                        }
                                        // Reserve the space so a pending mark never moves the next tap.
                                        if (wanted != null || pending) Text(if (pending) "…" else "",
                                            color = if (first) Palette.OnBlue else Palette.Ink,
                                            modifier = Modifier.width(16.dp).clearAndSetSemantics {})
                                    }
                                } else null
                                OptionLabelRow(
                                    label = optionLabel(label, if (first) Palette.OnBlue.copy(alpha = 0.8f) else Palette.Muted, c.keys),
                                    labelColor = if (first) Palette.OnBlue else Palette.Ink,
                                    statusColor = if (first) Palette.OnBlue.copy(alpha = 0.8f) else Palette.Muted,
                                    labelTag = if (focused) "choice-label-focused" else "choice-label",
                                    inlineStatus = inlineStatus,
                                    leading = leadingControl,
                                )
                                // The button under a row to type in is no description of it.
                                (p.displayChoiceNote(c) ?: optionNotes[c.keys])?.takeUnless { typed && it.trim() == p.claudeCheckboxAction?.label }?.let { note ->
                                    // 2.2.2: the description under its label, smaller and quieter, one paragraph.
                                    OptionNote(note, if (first) Palette.OnBlue.copy(alpha = 0.9f) else Palette.Muted)
                                }
                                if (what != null) Text(what, fontSize = 12.sp, color = if (first) Palette.OnBlue.copy(alpha = 0.8f) else Palette.Muted)
                                // Standing permission (1.4.0): say so before it is tapped.
                                if (caution != null) Text(caution, fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold, color = if (first) Palette.OnBlue else Palette.OrangeInk)
                            }
                        }
                    }
                    val pad = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                    val rowModifier = Modifier.optionHeight(guard, c.keys to c.label).fillMaxWidth().heightIn(min = 52.dp).adviceMark(advice, c.label).then(
                        if (selectedBox == null && !pending && inlineStatus == null) Modifier
                        else Modifier.semantics {
                            val checked = selectedBox?.let { if (it) "Checked" else "Unchecked" }
                            stateDescription = listOfNotNull(checked, "sending".takeIf { pending }, inlineStatus).joinToString(", ")
                        }
                    )
                    // Switching composables when the highlight moves cancels a press already on this choice.
                    Button(
                        enabled = !sending,
                        onClick = pick,
                        shape = RoundedCornerShape(14.dp),
                        colors = if (onItsWay) ButtonDefaults.buttonColors(containerColor = Palette.Blue, contentColor = Palette.OnBlue,
                                disabledContainerColor = Palette.Blue, disabledContentColor = Palette.OnBlue)
                            else if (first) ButtonDefaults.buttonColors(containerColor = Palette.Blue, contentColor = Palette.OnBlue)
                            else ButtonDefaults.outlinedButtonColors(),
                        border = if (first) null else ButtonDefaults.outlinedButtonBorder(enabled = !sending),
                        elevation = if (first) ButtonDefaults.buttonElevation() else null,
                        contentPadding = pad,
                        modifier = rowModifier,
                    ) { body() }
                }
            }
            // 2.3.8: only a dialog that draws its own note affordance on this screen gets the field.
            if (p.noteWithChoice && p.choices.isNotEmpty()) {
                val highlighted = p.choices.firstOrNull { it.keys == p.selected } ?: p.choices.first()
                var picked by remember(p.choices) { mutableStateOf(noteChoice ?: highlighted) }
                var noteOpen by remember(p.choices) { mutableStateOf(false) }
                if (!noteOpen) {
                    TextButton(onClick = { noteOpen = true }, enabled = !sending,
                        modifier = Modifier.fillMaxWidth().testTag("question-add-note")) {
                        Text("Add a note to \"${picked.label}\"", fontSize = 13.sp)
                    }
                } else {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Note for \"${picked.label}\"", color = Palette.Muted, fontSize = 13.sp)
                        // The note belongs to one option: pick which, the highlighted one first. One below the other, labels can be long.
                        p.choices.forEach { c ->
                            androidx.compose.runtime.key(c.keys) {
                                TextButton(
                                    onClick = { picked = c }, enabled = !sending,
                                    modifier = Modifier.fillMaxWidth().testTag("question-note-option-${c.keys}")
                                        .semantics { this.selected = c == picked },
                                ) {
                                    Text(c.label, fontSize = 12.sp,
                                        fontWeight = if (c == picked) FontWeight.SemiBold else FontWeight.Normal)
                                }
                            }
                        }
                        OutlinedTextField(noteDraft(picked), { onNoteDraft(picked, it) },
                            modifier = Modifier.fillMaxWidth().testTag("question-note"),
                            minLines = 1, singleLine = false, enabled = !sending)
                        Text("One line; line breaks become spaces.", color = Palette.Muted, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                enabled = !sending && noteDraft(picked).isNotBlank(),
                                onClick = { onSendNote(picked) },
                                modifier = Modifier.testTag("question-note-send"),
                            ) { Text("Send note") }
                            TextButton(onClick = { noteOpen = false }, enabled = !sending) { Text("Cancel") }
                        }
                    }
                }
            }
            // 2.1.2: OpenCode's question takes your own words too, on its last row: the card offers that row as well.
            p.openCodeCustom?.let { digit ->
                val custom = Choice("Type your own answer", digit, false)
                OutlinedButton(
                    enabled = !sending,
                    onClick = { onTypedChoice(custom) },
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(custom.label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp, color = Palette.Ink)
                        Text("opens its answer row, then you type your answer", fontSize = 12.sp, color = Palette.Muted)
                    }
                }
            }
            if (!withoutAnswers) carriedNote()
            held?.let { HeldAnswerLine(it) }
            QuestionBacktrackRow(p = p, sending = sending && agentId != "claude", onStep = onStep, onBack = onBack)
            if (!p.guardedShortcutApproval && !p.hermesClarify && !p.openCodePermission && !p.codexQueued && !sending && !(p.choices.isEmpty() && p.region == listOf(com.billmongan.herdrdroid.herdr.UNREAD_SCREEN))) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                KeyButton("Esc", Modifier.pressSpot(guard, "Esc")) { onKey("esc") }
                // OpenCode's question dialog takes Esc ("esc dismiss") and its digits, nothing else from here (2.1.2).
                if (p.openCodeQuestionFrame == null) {
                    if (CardKeys.tab(p)) KeyButton("Tab", Modifier.pressSpot(guard, "Tab")) { onKey("tab") }
                    if (CardKeys.shiftTab(p)) KeyButton("Shift+Tab", Modifier.pressSpot(guard, "Shift+Tab")) { onKey("shift+tab") }
                    KeyButton("Ctrl+C", Modifier.pressSpot(guard, "Ctrl+C"), danger = true) { onKey("ctrl+c") }
                }
            }
            if (p.hermesTypedClarify) {
                TextButton(onClick = onTypeAnswer, enabled = !sending, modifier = Modifier.fillMaxWidth()) { Text("Type your answer") }
                if (!sending) KeyButton("Ctrl+C", Modifier.pressSpot(guard, "Ctrl+C"), danger = true) { onKey("ctrl+c") }
            } else if (offersUnboundTypedAnswer(p) && p.choices.isEmpty()) {
                // 2.2.17 safe-answers: the unbound "Type a different answer" field only remains
                // on a prompt with no options (the ordinary composer path). A choice prompt is
                // answered by its options, never by free text into the dialog.
                TextButton(
                    onClick = onTypeAnswer,
                    enabled = !sending,
                    modifier = Modifier.fillMaxWidth().testTag("question-type-different"),
                ) {
                    Text("Type a different answer")
                }
            }
            onShowTerminal?.let { show -> TextButton(onClick = show, modifier = Modifier.fillMaxWidth()) { Text("Show terminal") } }
            val recommended = recommendedOption(p, advice)
            QuestionAdviceLines(advice, p.choices.map { it.label }, agentPick = recommendedChoice(p)?.label,
                note = { LocalQuestionAdvice.current?.note(p) }, card = p,
                onSend = recommended?.let { c -> { onChoice(c) } }, sending = sending)
        }
    } }
}

// ---- The chat view ----------------------------------------------------------------------------

private fun markGlyph(mark: String): String = when {
    mark == "-" || mark == "*" || mark == "·" -> "•"
    mark == "⎿" -> "↳"
    else -> mark
}

private fun markColor(mark: String): Color = when (mark) {
    "●", "⏺", "◆", "◈", "◇", "★" -> Palette.Blue
    "✓", "✔" -> Palette.Green
    "✗", "✘" -> Palette.OrangeInk
    else -> Palette.Muted
}

private fun norm(s: String) = s.filterNot { it.isWhitespace() }.take(40)

internal const val CHECKING_PANE = "Checking the live pane…"
internal const val OLD_ROWS = "Seen earlier. Reading the pane…"

/**
 * A quiet "Updating" chip over the chat (2.2.0) while a pane just opened shows its last good view and
 * its fresh one is still settling.
 */
@Composable
internal fun UpdatingChip(modifier: Modifier = Modifier, text: String = "Updating") {
    Surface(shape = RoundedCornerShape(12.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line),
        modifier = modifier.testTag("pane-updating")) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.CircularProgressIndicator(strokeWidth = 1.5.dp, color = Palette.Muted, modifier = Modifier.size(10.dp))
            Text(text, color = Palette.Muted, fontSize = 11.5.sp, modifier = Modifier.padding(start = 6.dp))
        }
    }
}

/**
 * The pane as a conversation: the agent's paragraphs rewrapped for the phone in the reading
 * font, your messages as bubbles on the right, tables and boxes in monospace strips that scroll
 * sideways, and the agent's own input box and status line as a quiet footer.
 */
@Composable
internal fun ChatView(
    text: String, pending: String?, size: Float, font: ReadingFont,
    pendingAt: Long? = null, antigravity: Boolean = false, grok: Boolean = false, agent: String? = null,
    /** First-seen times of the screen's messages (2.1.4, [com.billmongan.herdrdroid.herdr.ScreenTimes]). */
    times: Map<String, Long> = emptyMap(),
    /** Called with the messages on screen, so the ones not seen before are given a time; null for an earlier screen. */
    onSeen: ((List<com.billmongan.herdrdroid.herdr.ScreenTimes.Msg>) -> Unit)? = null,
    hostOffsetMs: Long = 0L,
    hostTz: Int? = null,
    hermesTelegramPane: Boolean = false,
) {
    val segs = remember(text, antigravity, grok, agent, hermesTelegramPane) {
        Reflow.parse(text, antigravity, grok, agent, hermesTelegramPane)
    }
    // Each message's time (2.1.4): Grok's own from its screen, else when the app first saw it.
    val msgs = remember(segs, text, grok) {
        com.billmongan.herdrdroid.herdr.ScreenTimes.messages(segs, if (grok) com.billmongan.herdrdroid.herdr.GrokClock.stamps(text) else emptyList())
    }
    val seenCb by androidx.compose.runtime.rememberUpdatedState(onSeen)
    LaunchedEffect(msgs) { seenCb?.invoke(msgs) }
    // 2.3.5: a message not seen before has its time in the frame it comes in. A frame later, its line moved what stands above and below it.
    val seen = remember(msgs, times) { if (onSeen == null) times else com.billmongan.herdrdroid.herdr.ScreenTimes.stamp(times, msgs, System.currentTimeMillis()) }
    val timeAfter = remember(msgs, seen, hostOffsetMs, hostTz) {
        val now = System.currentTimeMillis() - hostOffsetMs
        msgs.mapNotNull { m ->
            val at = m.clock?.let { com.billmongan.herdrdroid.herdr.GrokClock.toEpoch(it, now, hostTz) } ?: seen[m.key]
            at?.let { m.last to (it to (segs.getOrNull(m.first) is Seg.You)) }
        }.toMap()
    }
    val family: FontFamily = font.family
    val prose = if (font == ReadingFont.MONO) size else size * 1.2f
    val showPending = pending != null && segs.none { it is Seg.You && norm(it.text).startsWith(norm(pending).take(20)) }

    // 2.2.0: long-press a message for Copy, Copy for each box in it and Select text; long-press a box
    // to copy just it. Select text puts back the selection the screen view had before.
    var selecting by remember { mutableStateOf(false) }
    var menuAt by remember(text) { mutableStateOf<Int?>(null) }
    val copy = rememberCopier()
    val copies = remember(segs, msgs) { ScreenCopy(segs, msgs) }
    val runOffer = LocalRunOffer.current
    val content: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (selecting) Text("Done selecting", color = Palette.Blue, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(14.dp)).clickable { selecting = false }.padding(horizontal = 8.dp, vertical = 6.dp))
            segs.forEachIndexed { i, s ->
                val press = if (selecting || copies.whole(i) == null) Modifier
                    else if (s is Seg.Code && runOffer == null) Modifier.onLongPress("Copy this box") { copy(BoxCopy.clean(s.lines), "Copied box") }
                    else Modifier.onLongPress("Copy options") { menuAt = i }
                Box(press) {
                when (s) {
                    Seg.Gap -> Spacer(Modifier.height(6.dp))
                    Seg.Rule -> HorizontalDivider(color = Palette.Line, modifier = Modifier.padding(vertical = 6.dp))
                    is Seg.You -> YouBubble(s.text, prose)
                    is Seg.Activity -> ScreenActivity(s)
                    is Seg.Code -> Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Palette.Code,
                        border = BorderStroke(1.dp, Palette.Line),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    ) {
                        Text(
                            s.lines.joinToString("\n"),
                            fontFamily = Fonts.Mono,
                            fontSize = (size * 0.88f).sp,
                            lineHeight = (size * 0.88f * 1.4f).sp,
                            softWrap = false,
                            color = Palette.Ink,
                            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                    is Seg.Para -> {
                        val fs = if (s.detail) prose * 0.88f else prose
                        val ink = if (s.detail) Palette.Muted else Palette.Ink
                        Row(Modifier.fillMaxWidth().padding(start = (s.indent.coerceAtMost(16) * 6).dp)) {
                            if (s.mark != null) {
                                Text(
                                    markGlyph(s.mark),
                                    color = markColor(s.mark),
                                    fontFamily = family,
                                    fontSize = fs.sp,
                                    lineHeight = (fs * 1.5f).sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.widthIn(min = (fs * 1.3f).dp).padding(end = 6.dp),
                                )
                            }
                            Text(
                                s.text,
                                color = ink,
                                fontFamily = family,
                                fontSize = fs.sp,
                                lineHeight = (fs * 1.5f).sp,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    is Seg.Footer -> Column(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        HorizontalDivider(color = Palette.Line, modifier = Modifier.padding(bottom = 6.dp))
                        s.lines.forEach { l ->
                            Text(
                                l,
                                fontFamily = Fonts.Mono,
                                fontSize = (size * 0.8f).sp,
                                color = Palette.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (menuAt == i) copies.whole(i)?.let { whole ->
                    CopyMenu(true, if (s is Seg.Code) BoxCopy.clean(s.lines) else whole, if (s is Seg.Code) emptyList() else copies.boxes(i),
                        onDismiss = { menuAt = null }, onSelect = { selecting = true }, commands = copies.commands(i), certain = false)
                }
                }
                timeAfter[i]?.let { (at, mine) -> ChatTimestamp(at, end = mine) }
            }
            if (showPending) {
                YouBubble(pending!!, prose, sending = true)
                ChatTimestamp(pendingAt, end = true)
            }
        }
    }
    if (selecting) SelectionContainer { content() } else content()
}

/**
 * What a long press copies in the screen view (2.2.0): the message a piece belongs to (yours, or the
 * agent's reply from its first paragraph through its last box), and that message's boxes, each as
 * the text it shows ([BoxCopy.clean]).
 */
internal class ScreenCopy(private val segs: List<Seg>, msgs: List<com.billmongan.herdrdroid.herdr.ScreenTimes.Msg>) {
    private val owner: List<IntRange?> = segs.indices.map { i -> msgs.firstOrNull { i in it.first..it.last }?.let { it.first..it.last } }

    /** The commands a long press on the piece [i] may run, as the screen shows them (2.2.20). */
    fun commands(i: Int): List<com.billmongan.herdrdroid.herdr.BangRequest> = when (val s = segs[i]) {
        is Seg.Code -> listOfNotNull(com.billmongan.herdrdroid.herdr.BangCommands.fromCode(BoxCopy.clean(s.lines)))
        is Seg.Para -> com.billmongan.herdrdroid.herdr.BangCommands.offered(textOf(s).orEmpty())
        else -> emptyList()
    }

    private fun textOf(s: Seg): String? = when (s) {
        is Seg.You -> s.text
        is Seg.Para -> (s.mark?.takeIf { LIST_MARK.matches(it) }?.let { (if (it.first().isDigit()) it else "-") + " " } ?: "") + s.text
        is Seg.Code -> BoxCopy.clean(s.lines)
        else -> null
    }

    private fun range(i: Int): IntRange? = owner.getOrNull(i) ?: i.takeIf { segs.getOrNull(it)?.let(::textOf) != null }?.let { it..it }

    /** The whole message piece [i] is in, or null when it is not text (a rule, a gap, the footer). */
    fun whole(i: Int): String? = if (segs.getOrNull(i)?.let(::textOf) == null) null else range(i)?.mapNotNull { segs.getOrNull(it)?.let(::textOf) }?.filter { it.isNotBlank() }
        ?.joinToString("\n\n")?.takeIf { it.isNotBlank() }

    /** The boxes in the message piece [i] is in, each as it shows. */
    fun boxes(i: Int): List<String> = range(i)?.mapNotNull { (segs.getOrNull(it) as? Seg.Code)?.let { c -> BoxCopy.clean(c.lines) } }
        ?.filter { it.isNotBlank() }.orEmpty()

    private companion object {
        val LIST_MARK = Regex("""^([-*•·]|\d{1,3}[.)])$""")
    }
}

/**
 * Antigravity's thinking and tool-call lines, folded into one chip (2.1.1), like the activity row
 * the agents with a transcript get. Tap it for the steps, one per line, with their arguments.
 */
@Composable
private fun ScreenActivity(a: Seg.Activity) {
    var open by rememberSaveable(a.steps.firstOrNull()?.title, a.steps.size) { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Palette.Activity,
        border = BorderStroke(1.dp, Palette.Line),
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (a.running) {
                    androidx.compose.material3.CircularProgressIndicator(strokeWidth = 2.dp, color = Palette.Blue, modifier = Modifier.size(14.dp))
                } else {
                    Text(if (a.failed > 0) "!" else "✓", color = if (a.failed > 0) Palette.OrangeInk else Palette.Green,
                        fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(a.summary, color = Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val last = a.steps.lastOrNull { it.kind != com.billmongan.herdrdroid.herdr.AgyMeta.Kind.THINK } ?: a.steps.last()
                    Text(last.title + (last.detail?.let { " ($it)" } ?: ""), color = Palette.Muted, fontSize = 12.5.sp,
                        fontFamily = Fonts.Mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(if (open) "▾" else "▸", color = Palette.Muted, fontSize = 13.sp)
            }
            if (open) Column(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                a.steps.forEach { st ->
                    Column {
                        Text(st.title + if (st.failed > 0 && st.kind != com.billmongan.herdrdroid.herdr.AgyMeta.Kind.MORE) " · failed" else "",
                            color = if (st.failed > 0) Palette.OrangeInk else Palette.Ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        st.detail?.let { Text(it, color = Palette.Muted, fontSize = 12.sp, fontFamily = Fonts.Mono) }
                    }
                }
            }
        }
    }
}

@Composable
private fun YouBubble(text: String, size: Float, sending: Boolean = false) {
    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.CenterEnd) {
        Text(
            text,
            color = Palette.Ink.copy(alpha = if (sending) 0.6f else 1f),
            fontFamily = Fonts.Sans,
            fontSize = size.sp,
            lineHeight = (size * 1.45f).sp,
            modifier = Modifier
                .widthIn(max = 300.dp)
                .heightIn(min = 20.dp)
                .background(Palette.Bubble, RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }
}

/** The edit an agent asks to make: its diff, or its patch text, above the question. */
@Composable
private fun EditPreview(t: com.billmongan.herdrdroid.transcript.ToolItem, size: Float) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Proposed change" + (t.path?.let { " · " + it.substringAfterLast('/') } ?: ""), color = Palette.Muted, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
        val d = t.diff
        if (d != null) DiffCard(d, size)
        else SelectionContainer {
            Text(t.patch.orEmpty().take(20_000), fontFamily = Fonts.Mono, fontSize = 11.5.sp, color = Palette.Ink,
                modifier = Modifier.fillMaxWidth().background(Palette.Code, RoundedCornerShape(10.dp)).horizontalScroll(rememberScrollState()).padding(10.dp))
        }
    }
}

/** One message on the whole screen, to read in peace, with Copy, Quote and Share. */
@Composable
private fun FullMessage(text: String, size: Float, family: FontFamily, onQuote: () -> Unit, onClose: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(color = Palette.Ground, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close", tint = Palette.Ink) }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(text)) }) { Text("Copy") }
                    TextButton(onClick = onQuote) { Text("Quote") }
                    TextButton(onClick = {
                        val i = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text)
                        runCatching { context.startActivity(android.content.Intent.createChooser(i, "Share")) }
                    }) { Text("Share") }
                }
                HorizontalDivider(color = Palette.Line)
                SelectionContainer(Modifier.weight(1f)) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 14.dp)) {
                        MarkdownText(text, size * 1.2f, family)
                        Spacer(Modifier.height(40.dp))
                    }
                }
            }
        }
    }
}

/**
 * Whether the card offers "Type a different answer", text not bound to any of its rows. Never for Oh My
 * Pi's Ask (2.2.12, Codex's review): there text goes only into its Other row, which its own button opens.
 */
internal fun offersUnboundTypedAnswer(p: com.billmongan.herdrdroid.herdr.Prompt): Boolean =
    !p.guardedShortcutApproval && !p.hermesClarify && !p.openCodePermission && p.openCodeQuestionFrame == null && p.ompAsk == null && p.ompForm == null && !p.ompApproval

/**
 * The preview under a choice: what tapping it sends, like "Send: ↓ Enter -> Yes" (2.2.17
 * safe-answers; it read "sends ↓ Enter" before). The arrow glyphs stay; unboundTypedPreview
 * spells them out for the prose form.
 */
internal fun keysLabel(nav: List<String>?, c: com.billmongan.herdrdroid.herdr.Choice): String {
    if (c.keys.startsWith("grok-privacy:")) return "types /privacy in Grok and picks it there"
    val label = QuestionText.label(c.label, c.keys)
    if (nav == null) return if (c.pressEnter) "Send: ${c.keys} + Enter -> $label" else "Send: ${c.keys} -> $label"
    val names = nav.map { when (it) { "up" -> "↑"; "down" -> "↓"; "left" -> "←"; "right" -> "→"; "enter" -> "Enter"; "esc" -> "Esc"; else -> it } }
    return "Send: " + names.joinToString(" ") + " -> $label"
}

/** The header pill; a tap opens what runs under the pane. */
@Composable
internal fun RunningPillChip(vm: AppViewModel, paneId: String, pill: RunningPill, short: Boolean = false) {
    TitleChip(
        if (short) pill.short else pill.label, pill.description, if (pill.active) Palette.Blue else Palette.Muted,
        Modifier, if (pill.active) Palette.BlueSoft else Palette.Line, "Show what's running",
    ) { vm.screen = Screen.Work(paneId) }
}

/** The header pill for what runs under an agent: its text, its spoken description, and whether anything is active. */
internal data class RunningPill(val label: String, val description: String, val active: Boolean) {
    /** The counts alone, for a title bar with no room for the words: "2+1", or "3" when nothing runs. */
    val short: String get() = Regex("\\d+").findAll(label).joinToString("+") { it.value }
}

/**
 * Shells (processes the agent started, or its running background tasks when those are more) and
 * running subagents. With none, a muted count of finished work so its output stays reachable; null
 * when there is nothing to show.
 */
internal fun runningPill(w: com.billmongan.herdrdroid.herdr.WorkInfo, agent: String?, endedProcs: Int): RunningPill? {
    val subs = w.subagentCount(agent)
    val shells = w.shellCount(agent)
    val done = w.subagents.count { !it.active } + w.tasks.count { !it.running } + endedProcs
    fun n(k: Int, one: String) = "$k $one" + if (k == 1) "" else "s"
    val shellWords = n(shells, "shell")
    if (subs == null && shells > 0) {
        return RunningPill(shellWords, shellWords + " running; subagent count unavailable", true)
    }
    if (subs != null && (subs > 0 || shells > 0)) {
        val label = if (subs > 0) shellWords + ", " + n(subs, "subagent") else shellWords
        return RunningPill(label, n(shells, "shell") + " and " + n(subs, "subagent") + " running", true)
    }
    return if (done > 0) RunningPill("$done done", "Nothing running, $done finished", false) else null
}

internal fun directTerminalText(text: String, blocked: Boolean) =
    !blocked && text.isNotBlank() && text.none { it.isISOControl() || it == '\u2028' || it == '\u2029' }

/** 2.2.7: the message box's text as a property backed by the view model's draft for this pane. */
internal class ComposerDraftBox(private val vm: AppViewModel, private val paneId: String) {
    operator fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>): String = vm.composerDraft(paneId)
    operator fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: String) = vm.setComposerDraft(paneId, value)
}

/** 2.2.20: the title of every row that waits for the connection. */
const val WAITING_TO_CONNECT = "Queued, waiting to connect"

/** A queued row's title, for messages and for anything else that waits the same way. */
internal fun queuedTitle(linkDown: Boolean): String = if (linkDown) WAITING_TO_CONNECT else "Queued: sends when ready"

/** The note on a queued row behind one that waits for a tap (2.2.20). */
const val QUEUED_BEHIND = "The message above needs your tap first."

/** The note on a queued row while a question is open (2.2.20: on the row, not a passing note); it is never typed into the dialog. */
const val QUEUED_FOR_QUESTION = "Waits behind the question"

internal const val ANSWER_FIRST = "Answer the question first"

@Composable
internal fun ApproveAllDialog(vm: AppViewModel, pending: AppViewModel.ApproveAllPending, agentName: String?) {
    val ask = pending.ask
    val hooks = pending.prompt.codexHooksReview
    val skipKiroReminder = pending.prompt.kiroStartupMigration &&
        ask.label == com.billmongan.herdrdroid.herdr.KIRO_SKIP_STARTUP_REMINDER
    val title = when {
        skipKiroReminder -> "Stay on V2 and stop Kiro's startup reminder?"
        hooks -> "Trust all Codex hooks?"
        pending.prompt.hermesCutApproval -> "The rest of the command is not shown. Allow it once?"
        pending.choice.changes -> "Do this now?"
        else -> "Approve everything from now on?"
    }
    val explanation = when {
        skipKiroReminder -> "Kiro will stay on V2 and stop showing this reminder at startup."
        hooks -> "New hooks will run when their events occur and can run outside the sandbox. Trust them only if you have reviewed them."
        pending.prompt.hermesCutApproval -> "Only this one command runs, once. Nothing is sent until you confirm."
        pending.choice.changes -> "It changes or removes files, a conversation or settings. Nothing is sent until you confirm."
        else -> "${agentName ?: "The agent"} will do this again without asking you. Nothing is sent until you confirm."
    }
    ConfirmActionDialog(title, ask.label, ask.reason ?: explanation, refused = ask.reason != null,
        onConfirm = { vm.confirmApproveAll() }, onCancel = { vm.cancelApproveAll() })
}

/** The one confirmation for an answer that can do harm: [label] is what was tapped. [refused]: it only says why nothing is sent. */
@Composable
internal fun ConfirmActionDialog(title: String, label: String, text: String, refused: Boolean, onConfirm: () -> Unit, onCancel: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onCancel,
        modifier = Modifier.semantics { contentDescription = title.removeSuffix("?") }.testTag("approve-all-dialog"),
        title = { Text(if (!refused) title else "Not sent from here") },
        text = {
            Column {
                Text("\u201c$label\u201d", color = Palette.Ink, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(text, color = Palette.Ink)
            }
        },
        confirmButton = {
            if (!refused) TextButton(onClick = onConfirm, modifier = Modifier.testTag("approve-all-confirm")) { Text("Confirm") }
            else TextButton(onClick = onCancel, modifier = Modifier.testTag("approve-all-close")) { Text("Close") }
        },
        dismissButton = if (!refused) ({ TextButton(onClick = onCancel, modifier = Modifier.testTag("approve-all-cancel")) { Text("Cancel") } }) else null,
    )
}

/**
 * 2.2.15: the menu the "Open the picker" read lists from [screen]: a numbered question or a menu without
 * numbers, with at least two rows; after a picker step ([after] is its question), only a menu with another
 * question, so the step just answered is never listed again.
 */
internal fun nextPickerMenu(screen: String, after: String?, agent: String? = null): Prompt? {
    // Read as the agent's own card reader reads it (Claude's /model card, Vibe's highlight), so the
    // answer's fresh read finds the same rows; the generic readers only when that finds none.
    val found = agent?.let { detectPrompt(screen, blocked = true, agent = it) }?.takeIf { it.choices.size >= 2 }
        ?: detectPrompt(screen, blocked = true)?.takeIf { it.choices.size >= 2 }
        ?: com.billmongan.herdrdroid.herdr.detectUnnumberedMenu(screen)
    return found?.takeIf { after == null || it.question != after }
}

/** 2.2.15: a picker step that leads to another (Hermes's provider list, "← current" on a provider with "N models"). */
internal fun pickerHasNextStep(menu: Prompt): Boolean =
    menu.choices.count { Regex("""\(\d+ models?\)""").containsMatchIn(it.label) } >= 2

/**
 * 2.2.18 (card hd2218-question-type-other): dedicated inline text field shown in Chat when the user taps
 * a typed-answer row ("Type something else", "Other: type your own", etc.) on a question card.
 */
@Composable
private fun ChatTypedAnswerBar(
    draft: AppViewModel.ChatAnswerDraft,
    sending: Boolean,
    canSend: Boolean,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(draft.prompt, draft.choice) {
        focusRequester.requestFocus()
        keyboard?.show()
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Palette.Card,
        border = BorderStroke(2.dp, Palette.Orange),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).testTag("chat-typed-answer"),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    draft.choice?.let { "Answer through “${it.label}”" } ?: "Answer",
                    color = Palette.OrangeInk,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    enabled = !sending,
                    onClick = onCancel,
                    modifier = Modifier.testTag("chat-typed-answer-cancel"),
                ) { Text("Cancel") }
            }
            OutlinedTextField(
                value = draft.text,
                onValueChange = onTextChange,
                enabled = !sending,
                placeholder = { Text("Type your answer") },
                minLines = 2,
                maxLines = 5,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester).testTag("chat-typed-answer-input"),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(
                    enabled = canSend,
                    onClick = onSend,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Blue, contentColor = Palette.OnBlue),
                    modifier = Modifier.testTag("chat-typed-answer-send"),
                ) {
                    Text(if (sending) "Sending…" else "Send")
                }
            }
        }
    }
}

/** 2.3.0: one tap back to the Grok session that was on screen before "Show it". */
@Composable
internal fun GrokBackRow(vm: AppViewModel, paneId: String, target: AppViewModel.CardTarget?) {
    val server = vm.current?.id ?: return
    val two = vm.grokBack[server to paneId] ?: return
    if (target == null) return
    TextButton(onClick = { vm.grokOtherSession(target) }, modifier = Modifier.testTag("grok-back")) {
        Text(if (two) "Back to the other session" else "Go to the next session")
    }
}

internal suspend fun readPickerMenu(pause: suspend () -> Unit, read: suspend () -> Prompt?): Prompt? {
    repeat(12) {
        pause()
        read()?.let { return it }
    }
    return null
}


private fun AppViewModel.PendingSend.reconnecting() =
    awaitingLink || waiting && held == com.billmongan.herdrdroid.LINK_HOLD

@Composable
private fun recoveryOverdue(at: Long): Boolean {
    var overdue by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(at + com.billmongan.herdrdroid.typingWaitMs - System.currentTimeMillis())
        overdue = true
    }
    return overdue
}
