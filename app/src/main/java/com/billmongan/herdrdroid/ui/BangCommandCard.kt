package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.liveItems
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.SHELL_APPROVAL
import com.billmongan.herdrdroid.questions.AsMe
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.BangRun
import com.billmongan.herdrdroid.questions.BangState
import com.billmongan.herdrdroid.questions.MAY_HAVE_RUN
import com.billmongan.herdrdroid.questions.bangCardsInPane
import com.billmongan.herdrdroid.questions.bangRun
import com.billmongan.herdrdroid.questions.dismissBangCard
import com.billmongan.herdrdroid.questions.editBangCard
import com.billmongan.herdrdroid.questions.heldBangs
import com.billmongan.herdrdroid.questions.readBangCards
import com.billmongan.herdrdroid.questions.settleTakenBangs
import com.billmongan.herdrdroid.questions.stopBangSteps
import com.billmongan.herdrdroid.questions.ShellRun
import com.billmongan.herdrdroid.questions.asMe
import com.billmongan.herdrdroid.questions.askShellRun
import com.billmongan.herdrdroid.questions.confirmShellRun
import com.billmongan.herdrdroid.questions.turnOver
import com.billmongan.herdrdroid.questions.runBangCommand
import kotlin.math.abs

internal const val REDACTION_NOTICE = "Redacted for display. Running or copying uses the original text."

internal const val HIDDEN_PART = "Part of this is hidden here (a key, token or password), so it can't run from here. Copy includes the original text. Review it before running."

/** Why a card offers Copy and not Run, or null when it can run. */
internal fun bangCopyOnlyWhy(card: BangCard): String? = when {
    card.masked -> HIDDEN_PART
    card.blank != null -> "Fill in ${card.blank} first. Edit puts the line in the message box."
    card.runnable -> null
    else -> "The app will not run this command: it is too long, or it has characters that can't be seen or that look like other ones. Copy it and check it first."
}

/** The card's one line about how its run stands. */
internal fun bangStateText(card: BangCard, run: BangRun): String = if (card.several) severalStateText(card, run) else when (run.state) {
    BangState.READY -> run.note ?: if (card.composer) "Run sends it to ${card.agentName}, at once or as soon as ${card.agentName} can take it."
        else "Run opens a new Command tab for it."
    BangState.QUEUED -> run.note ?: "Waiting for ${card.agentName} to be ready. It runs by itself."
    BangState.SENDING, BangState.RAN -> "Running…"
    BangState.MAYBE, BangState.FAILED -> run.note ?: "Not run."
}

/** 2.2.33: the same line for a card with several commands: how many went, what is next, and what was not confirmed. */
private fun severalStateText(card: BangCard, run: BangRun): String {
    val all = card.request.steps.size
    val done = run.sent + run.unsure
    val past = if (done == 0) "" else "${run.sent} of $all sent. " +
        if (run.unsure > 0) "${run.unsure} not confirmed, not sent again. " else ""
    return when (run.state) {
        BangState.READY -> run.note ?: if (done > 0) past + "${all - done} not sent."
            else "Run sends these $all commands to ${card.agentName}, one at a time, each when the one before is done."
        BangState.QUEUED -> "${done + 1} of $all. " + (run.note ?: "It runs as soon as ${card.agentName} can take it.")
        BangState.SENDING, BangState.RAN -> "Running ${done + 1} of $all…"
        BangState.MAYBE -> past + "Not confirmed: command ${done + 1}. ${all - done - 1} after it not sent. Check the chat before you go on."
        BangState.FAILED -> past + (run.note ?: "Not run.")
    }
}

/**
 * A tap counts only for what was under the finger: a card that has just appeared, moved, or changed what it would do
 * ([identity]) while the finger was down, or a moment before, takes no tap (2.2.20). [onMissed] hears of a tap that did
 * not count, so that it can be said (2.2.33).
 */
@Composable
internal fun Modifier.tapsOnlyAtRest(identity: Any, onMissed: () -> Unit = {}): Modifier {
    val now = rememberUpdatedState(identity)
    val missed = rememberUpdatedState(onMissed)
    val slop = with(LocalDensity.current) { 8.dp.toPx() }
    /** Where the card counts as standing, and where it is now. */
    val place = remember { floatArrayOf(Float.NaN, 0f) }
    var moves by remember { mutableIntStateOf(0) }
    val rest = remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(identity, moves) {
        rest.value = null
        val from = withFrameMillis { it }
        while (withFrameMillis { it } - from < REST_MS) Unit
        rest.value = identity
    }
    return onGloballyPositioned {
        val y = it.positionInRoot().y
        place[1] = y
        if (!(abs(y - place[0]) <= slop)) { place[0] = y; rest.value = null; moves++ }
    }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val aimed = now.value
            val still = rest.value == aimed
            if (!still) down.consume()
            // A drag is no tap: judged by where the finger is on the screen, for a scrolled card follows it.
            val x = down.position.x
            val y = down.position.y + place[1]
            var tap = true
            var refused = false
            do {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (e.changes.any { abs(it.position.x - x) > slop || abs(it.position.y + place[1] - y) > slop }) tap = false
                if (!still || now.value != aimed || rest.value != aimed) e.changes.forEach { if (it.changedToUpIgnoreConsumed()) { it.consume(); refused = true } }
            } while (e.changes.any { it.pressed })
            if (tap && refused) missed.value()
        }
    }
}
private const val REST_MS = 300L
private val COMMAND_HEIGHT = 180.dp

/**
 * An agent asked you to run a command (2.2.15; every clear request since 2.2.20). Like a question card: the exact
 * command in monospace (long lines wrap, and a tall one says how many lines are left and is opened before Run works),
 * which pane asked, where it runs and in which folder, one plain line for a command that can do harm, then Run, Copy and Dismiss. One tap on Run is the
 * approval. The same card then says how the run stands, in a line whose room is always kept, so no button moves.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BangCommandCard(
    card: BangCard,
    run: BangRun,
    onRun: () -> Unit,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onNewTab: () -> Unit = {},
    onMissed: () -> Unit = {},
    onStop: () -> Unit = {},
    shell: ShellRun? = null,
    asMe: AsMe = AsMe.OFF,
    onShell: () -> Unit = {},
    onSetUp: () -> Unit = {},
    onQueue: () -> Unit = {},
    onCopyText: (String) -> Unit = {},
    onEdit: () -> Unit = {},
) {
    if (run.state == BangState.RAN && shell == null) return
    // 2.2.33: after a command that may have run, another run is asked for twice.
    val mayHaveRun = !card.several && (run.state == BangState.MAYBE || run.state == BangState.READY && run.note == MAY_HAVE_RUN)
    var again by remember(card.key) { mutableStateOf<(() -> Unit)?>(null) }
    again?.let { send ->
        AlertDialog(onDismissRequest = { again = null },
            title = { Text("This may already have run") },
            text = { Text("Check the chat first. If it did run, this runs it a second time.") },
            confirmButton = { TextButton(onClick = { again = null; send() }, modifier = Modifier.testTag("bang-again")) { Text("Run again") } },
            dismissButton = { TextButton(onClick = { again = null }, modifier = Modifier.testTag("bang-again-no")) { Text("Cancel") } })
    }
    val copyOnly = bangCopyOnlyWhy(card)
    var opened by remember(card.displayed) { mutableStateOf(false) }
    /** Lines below the edge of the box; null until it is laid out. */
    var more by remember(card.displayed) { mutableStateOf<Int?>(null) }
    val seen = opened || more == 0
    val ranAsMe = shell != null && run.state == BangState.RAN
    val offersRun = shell?.running != true && (run.state == BangState.READY || run.state == BangState.FAILED || run.state == BangState.MAYBE)
    Surface(shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.5.dp, Palette.Orange),
        modifier = modifier.fillMaxWidth().tapsOnlyAtRest(Triple(card.key, card.displayed, card.folder to offersRun)) { if (offersRun) onMissed() }.testTag("bang-card")) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(card.title, color = Palette.OrangeInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("bang-title"))
            Text(card.source, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("bang-source"))
            Surface(shape = RoundedCornerShape(8.dp), color = Palette.Code, modifier = Modifier.fillMaxWidth()) {
                val edge = with(LocalDensity.current) { (COMMAND_HEIGHT - 8.dp).toPx() }
                Column(if (opened) Modifier else Modifier.heightIn(max = COMMAND_HEIGHT).verticalScroll(rememberScrollState(), enabled = false)) {
                    Text(commandText(card.preview), color = Palette.Ink, fontSize = 13.sp, fontFamily = Fonts.Mono,
                        onTextLayout = { l -> more = (0 until l.lineCount).count { l.getLineBottom(it) > edge } },
                        modifier = Modifier.padding(8.dp).testTag("bang-command"))
                }
            }
            if (!seen && (more ?: 0) > 0) TextButton(onClick = { opened = true }, modifier = Modifier.testTag("bang-more")) {
                Text("Show $more more ${if (more == 1) "line" else "lines"}")
            }
            GapNote(card.preview)
            Text("Folder ${card.folder} · ${if (copyOnly != null) "Copy only" else "runs in ${card.where}"}", color = Palette.Muted, fontSize = 13.sp,
                modifier = Modifier.testTag("bang-where"))
            BangCommands.warning(card.request.command)?.let {
                Text(it, color = Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("bang-warning"))
            }
            shell?.let { s ->
                ShellResult(s, onCopyText)
                if (s.line == SHELL_APPROVAL) OutlinedButton(onClick = onQueue, modifier = Modifier.testTag("shell-queue")) { Text("Open the approval requests") }
                if (s.terminal && !s.running && copyOnly == null) OutlinedButton(onClick = { if (mayHaveRun) again = onNewTab else onNewTab() },
                    modifier = Modifier.testTag("shell-terminal")) { Text("Run in a terminal tab") }
            }
            if (copyOnly != null) Text(copyOnly, color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.testTag("bang-copy-why"))
            else if (!ranAsMe) Text(bangStateText(card, run), fontSize = 13.sp, minLines = 2,
                color = if (run.note != null && offersRun) Palette.OrangeInk else Palette.Muted, modifier = Modifier.testTag("bang-state"))
            if (copyOnly == null && (run.state == BangState.FAILED || run.state == BangState.MAYBE)) ReportButton(bangStateText(card, run), known = true)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (copyOnly == null && !ranAsMe) {
                    Button(onClick = { if (mayHaveRun) again = onRun else onRun() }, enabled = offersRun && seen, modifier = Modifier.widthIn(min = 104.dp).testTag("bang-run")) {
                        val rest = card.several && run.sent + run.unsure > 0
                        Text(when (run.state) {
                            BangState.READY, BangState.FAILED -> if (rest) "Run the rest" else "Run"
                            BangState.MAYBE -> if (card.several) "Run the rest" else "Run again"
                            BangState.QUEUED -> "Queued"
                            BangState.SENDING, BangState.RAN -> "Running"
                        }, maxLines = 1)
                    }
                }
                // The user's own choice, never the first button and never taken for them.
                if (asMe != AsMe.OFF && card.blank == null && !card.masked && !ranAsMe) {
                    if (asMe == AsMe.READY) OutlinedButton(onClick = onShell, enabled = offersRun && seen, modifier = Modifier.testTag("bang-shell")) { Text("Run as me") }
                    else OutlinedButton(onClick = onSetUp, modifier = Modifier.semantics { contentDescription = "Run as me needs the code tool. Opens Settings" }.testTag("bang-shell-setup")) {
                        Text("Needs the code tool")
                    }
                }
                shell?.stop?.takeIf { shell.running }?.let { OutlinedButton(onClick = it, modifier = Modifier.testTag("shell-stop")) { Text("Stop") } }
                if (card.blank != null && card.composer && !card.masked) Button(onClick = onEdit, modifier = Modifier.testTag("bang-edit")) { Text("Edit") }
                OutlinedButton(onClick = onCopy, modifier = Modifier.testTag("bang-copy")) { Text("Copy") }
                OutlinedButton(onClick = onDismiss, modifier = Modifier.testTag("bang-dismiss")) { Text("Dismiss") }
                // The agent's own shell may be passed over for a new tab.
                // A waiting command can be taken back and keep its card.
                if (run.state == BangState.QUEUED || card.several && run.state == BangState.SENDING) {
                    OutlinedButton(onClick = onStop, modifier = Modifier.testTag("bang-stop")) { Text(if (card.several) "Stop" else "Cancel") }
                }
                if (copyOnly == null && card.composer && !card.several) TextButton(onClick = { if (mayHaveRun) again = onNewTab else onNewTab() }, enabled = (offersRun || run.state == BangState.QUEUED) && seen,
                    modifier = Modifier.testTag("bang-new-tab")) { Text("Run now in a new tab") }
            }
        }
    }
}

/** Puts [card]'s command on the clipboard as the card shows it, exactly as the agent wrote it. */
internal fun copyBangCommand(context: android.content.Context, card: BangCard, text: String = card.displayed) {
    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
    runCatching {
        val clip = android.content.ClipData.newPlainText("Command", text)
        if (android.os.Build.VERSION.SDK_INT >= 24) {
            clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        clipboard?.setPrimaryClip(clip)
    }
}

/** A card wired to the view model. */
@Composable
internal fun BangCommandCardFor(vm: AppViewModel, card: BangCard, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val run = vm.bangRun(card)
    // Whether the server can check a code, for the button's words. The form asks again.
    LaunchedEffect(card.serverId, card.serverId in vm.runAsMeServers, vm.link) {
        if (card.serverId in vm.runAsMeServers && vm.link == Link.CONNECTED) vm.waiting.code.refresh(card.serverId)
    }
    BangCommandCard(card, run,
        onRun = { vm.runBangCommand(card) },
        onCopy = { copyBangCommand(context, card); vm.flashNote("Copied the command.") },
        onDismiss = { vm.dismissBangCard(card) },
        modifier = modifier,
        onNewTab = { vm.runBangCommand(card, newTab = true) },
        onMissed = { vm.flashNote("The card moved as you tapped, so nothing happened. Tap again.") },
        onStop = { vm.stopBangSteps(card) },
        shell = vm.bangCards.shells[card.key],
        asMe = vm.asMe(card.serverId),
        onShell = { vm.askShellRun(card) },
        onSetUp = { vm.screen = Screen.Settings(vm.screen) },
        onQueue = { vm.screen = Screen.Questions },
        onCopyText = { text -> copyBangCommand(context, card, text); vm.flashNote("Copied the output.") },
        onEdit = { vm.editBangCard(card) })
    vm.bangCards.shellAsk?.takeIf { it.card.key == card.key && !vm.locked }?.let { ask ->
        ShellConfirm(ask, onRun = { vm.confirmShellRun(ask, it) }, onCancel = { vm.bangCards.shellAsk = null })
    }
}

/** 2.2.33: the commands [agentName] has taken and runs by itself once its turn ends. The chat shows each one when it starts. */
@Composable
internal fun HeldCommands(agentName: String, commands: List<String>) {
    for (command in commands) Text("Waits for $agentName to finish: ${BangCommands.shown(command.replace(" \n", " ").replace('\n', ' '))}", color = Palette.Muted, fontSize = 13.sp,
        maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp).testTag("bang-held"))
}

/**
 * Where each command card of a chat stands: over the cards with buttons of their own (Reply, sign-in, update), or with
 * true under them. Decided once, when it comes: in a chat that follows its end the room grows upwards, in one you have
 * scrolled up it grows downwards, and neither way do those buttons move (2.2.20).
 */
internal class BangPlaces(val scrolledUp: () -> Boolean) { val below = HashMap<String, Boolean>() }

/**
 * The open chat's cards (2.2.15), under the chat and over the message box. They stay while the agent works or asks a
 * question (2.2.20); a card that is new while a question is open waits for it, so that the question does not move.
 */
@Composable
internal fun PaneBangCards(vm: AppViewModel, paneId: String, pane: Pane?, questionOpen: Boolean, places: BangPlaces, below: Boolean = false) {
    val server = vm.current?.id ?: return
    if (pane == null) return
    val items = vm.liveItems
    if (!below && vm.transcriptPaneId == paneId) LaunchedEffect(server, paneId, items, pane.sessionId, pane.terminalId, pane.cwd, pane.agent, vm.turnOver(pane)) {
        vm.readBangCards(server, pane, items, vm.transcriptLogTimes)
    }
    val held = vm.heldBangs(paneId)
    if (!below) {
        if (held.isNotEmpty()) LaunchedEffect(server, paneId, held, vm.queued) { vm.settleTakenBangs(server, pane, emptyList(), emptyMap(), held) }
        HeldCommands(pane.agentName, held)
    }
    val cards = vm.bangCardsInPane(pane)
    val shown = cards.filter { !questionOpen || it.key in places.below }
        .filter { places.below.getOrPut(it.key) { places.scrolledUp() } == below }
    if (!below) LaunchedEffect(cards) { places.below.keys.retainAll(cards.map { it.key }.toSet()) }
    if (shown.isEmpty()) return
    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState(), reverseScrolling = true)) {
        shown.forEach { card -> androidx.compose.runtime.key(card.key) { BangCommandCardFor(vm, card, Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) } }
    }
}
