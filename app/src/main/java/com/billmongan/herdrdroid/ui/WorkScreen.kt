package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.ProcInfo
import com.billmongan.herdrdroid.herdr.ageText
import com.billmongan.herdrdroid.herdr.protectedPids
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.Transcript
import com.billmongan.herdrdroid.transcript.rowsOf
import kotlinx.coroutines.delay
import org.json.JSONObject
import com.billmongan.herdrdroid.herdr.RunPlace

/**
 * What runs under an agent: its subagents and background tasks (Claude, from its own files) and
 * the process tree of its pane (any agent). Each one opens: a subagent's conversation, a task's
 * output, a process's details with Stop. Read every 3 seconds while open.
 */
@Composable
fun WorkScreen(vm: AppViewModel, s: Screen.Work) {
    when (s.kind) {
        "sub" -> SubagentView(vm, s)
        "task" -> BgTaskOutputView(vm, s)
        else -> WorkList(vm, s.paneId)
    }
}

@Composable
private fun WorkHeader(title: String, subtitle: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Palette.Ink) }
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, fontSize = 12.sp, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        actions()
    }
    HorizontalDivider(color = Palette.Line)
    ScreenToast()
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ProcRow(p: ProcInfo, keep: Set<Int>, agent: String?, place: RunPlace = RunPlace.UNKNOWN, title: String? = null,
                    onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    // 2.2.15: a shell Claude started shows the command it runs (one line; long press for its details).
    val command = com.billmongan.herdrdroid.herdr.shellRowCommand(p)
    Row(
        Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClickLabel = "Details", onLongClick = onLongClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width((p.depth.coerceAtMost(8) * 10).dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title ?: p.name, color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                PlaceBadge(place)
                if (p.pid in keep) Text("  ${if (p.depth == 0) "pane shell" else if (p.name.contains(agent ?: "\u0000", true)) "the agent" else "launcher"}",
                    color = Palette.Muted, fontSize = 12.sp, maxLines = 1)
            }
            Text(if (p.shell != null) "$ $command" else command, color = Palette.Muted, fontFamily = Fonts.Mono, fontSize = 11.5.sp,
                maxLines = if (p.shell != null) 1 else 2, overflow = TextOverflow.Ellipsis)
            if (com.billmongan.herdrdroid.herdr.shellOutputFile(p) != null)
                Text("Tap for its output · long press for details", color = Palette.Blue, fontSize = 11.sp)
        }
        Text("${ageText(p.ageSec)}\n${p.cpu}% · ${p.rssKb / 1024} MB", color = Palette.Muted, fontSize = 11.sp, lineHeight = 14.sp,
            modifier = Modifier.padding(start = 8.dp), softWrap = false)
    }
}

/** 2.2.8: "Foreground" or "Background", as the agent's own screen shows it; nothing when unknown. */
@Composable
private fun PlaceBadge(place: RunPlace) {
    if (place == RunPlace.UNKNOWN) return
    val fg = place == RunPlace.FOREGROUND
    Text(
        if (fg) "Foreground" else "Background",
        color = if (fg) Palette.OrangeInk else Palette.Blue, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 6.dp).background(if (fg) Palette.Card else Palette.BlueSoft, RoundedCornerShape(6.dp))
            .border(1.dp, if (fg) Palette.OrangeInk else Palette.Blue, RoundedCornerShape(6.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
        maxLines = 1,
    )
}

private fun ago(epochSec: Long): String = ageText((System.currentTimeMillis() / 1000 - epochSec).coerceAtLeast(0)) + " ago"

@Composable
private fun WorkList(vm: AppViewModel, paneId: String) {
    val pane = vm.pane(paneId)
    LaunchedEffect(paneId) {
        while (true) {
            vm.refreshWork(paneId)
            // 2.2.8: the screen too, for each shell's and subagent's Foreground or Background mark.
            vm.refreshWorkScreen(paneId)
            delay(3_000)
        }
    }
    var asking by remember(paneId) { mutableStateOf<ProcInfo?>(null) }
    var foregroundAsk by remember(paneId) { mutableStateOf<ForegroundConfirmation?>(null) }
    val w = vm.work[paneId]
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        WorkHeader("Running under ${pane?.agentName ?: "this pane"}", pane?.folder ?: paneId, onBack = { vm.screen = Screen.Agent(paneId) })
        if (pane?.isProbe == true) {
            Text("Work tracking is disabled for probe tabs.", modifier = Modifier.padding(16.dp), color = Palette.Muted)
            return@Column
        }
        if (w == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Palette.Blue) }
            return@Column
        }
        val keep = remember(w) { protectedPids(w, pane?.agent) }
        val places = vm.shellPlaces(paneId)
        val activeProcs = remember(w) { w.activeProcs(pane?.agent) }
        val activePids = activeProcs.map { it.pid }.toSet()
        val ended = vm.endedProcs[paneId].orEmpty()
        val doneSubs = w.subagents.filter { !it.active }
        val doneTasks = w.tasks.filter { !it.running }
        val other = w.procs.filter { it.pid !in activePids }
        var showOther by remember { mutableStateOf(false) }
        PullRefresh({ vm.refreshWork(paneId) }, Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Spacer(Modifier.height(6.dp)) }
            // Three groups, matching the header's "N sh / K ag": shells, subagents, then finished.
            val claude = pane?.agent.equals("claude", true)
            // 2.2.13 (the user, 2026-12-01): a working Claude with queued messages and no shell still gets Send now (interrupt).
            val queuedOnly = claude && vm.claudeSendNowOffer(paneId) is com.billmongan.herdrdroid.herdr.ClaudeOffer.QueuedOnly
            if (w.activeCount(pane?.agent) == 0 && w.subagentCount(pane?.agent) != null && !queuedOnly) item {
                Text("Nothing is running underneath right now.", color = Palette.Muted, fontSize = 13.sp)
            }
            if (w.subagentCount(pane?.agent) == null) item {
                Text("Subagent count unavailable for this pane.", color = Palette.Muted, fontSize = 13.sp)
            }
            // ---- Shells ----------------------------------------------------------------------
            val runningTasks = w.tasks.filter { it.running }
            // 2.2.13 (the user, 2026-12-01): foreground commands Claude's screen shows that no listed shell runs.
            val screenOnly = vm.screenOnlyForeground(paneId)
            val shellCount = maxOf(w.shellCount(pane?.agent), screenOnly.size)
            // 2.2.20: the same heading and buttons with a shell and without one, so the last shell's end moves neither button.
            if (shellCount > 0 || queuedOnly) {
                item { SectionTitle("Shells", if (shellCount > 0) "$shellCount observed running" else "none running") }
                if (claude) item { ClaudeKeyButtons(vm, paneId, pane?.agentName ?: "Claude") }
                w.reportedBackgroundShells?.let { count ->
                    item { Text("$count background reported by Claude Code", color = Palette.Muted, fontSize = 13.sp) }
                }
                if (!claude && activeProcs.isNotEmpty() && com.billmongan.herdrdroid.herdr.Backgrounding.supported(pane?.agent)) item {
                    // 2.2.8: only where the screen shows the move; elsewhere, why not.
                    val off = com.billmongan.herdrdroid.herdr.backgroundSupport(pane?.agent, pane?.agentName ?: "The agent", manual = true)
                    if (off == null) BackgroundButton(vm, paneId, pane?.agentName ?: "The agent")
                    else Text(off, color = Palette.Muted, fontSize = 12.sp)
                }
                // 2.2.15: a task whose shell is listed below is shown once, as that shell (with its Stop).
                val shellFiles = activeProcs.mapNotNull { com.billmongan.herdrdroid.herdr.shellOutputFile(it) }.toSet()
                items(runningTasks.filter { it.file !in shellFiles }, key = { "t:" + it.id }) { t ->
                    TaskRow(t) { vm.screen = Screen.Work(paneId, "task", t.file, t.title) }
                }
                items(activeProcs, key = { "ap:" + it.pid }) { p ->
                    val out = com.billmongan.herdrdroid.herdr.shellOutputFile(p)
                    val task = out?.let { f -> w.tasks.firstOrNull { it.file == f } }
                    ProcRow(p, keep, pane?.agent, places[p.pid] ?: RunPlace.UNKNOWN, title = task?.title?.takeIf { out != null },
                        onLongClick = { asking = p }) {
                        if (out != null) vm.screen = Screen.Work(paneId, "task", out, task?.title ?: shellRowCommandTitle(p)) else asking = p
                    }
                }
                items(screenOnly, key = { it.rowKey }) { row ->
                    ScreenForegroundRow(row.shown) {
                        foregroundAsk = ForegroundConfirmation(row.shown, vm.commandTarget(paneId, row.command))
                    }
                }
            }
            // ---- Subagents -------------------------------------------------------------------
            val runningSubs = w.subagents.filter { it.active }
            val reportedSubs = w.reportedSubagents
            if (runningSubs.isNotEmpty()) {
                item { SectionTitle("Subagents", "${runningSubs.size} running") }
                items(runningSubs, key = { "s:" + it.id }) { a ->
                    // 2.2.8: no Foreground or Background mark: nothing on screen ties a subagent to its log for certain.
                    WorkRow(Palette.Blue, a.title, "Subagent · running · updated ${ago(a.updated)} · ${a.kb} KB") { vm.screen = Screen.Work(paneId, "sub", a.file, a.title) }
                }
            } else if (reportedSubs != null && reportedSubs > 0) {
                item { SectionTitle("Subagents", "$reportedSubs reported on screen") }
                // 2.2.15: tappable, to say plainly that no transcript can be read for this agent.
                item { ReportedSubagentsRow(reportedSubs, pane?.agentName ?: "the agent") { vm.screen = Screen.Work(paneId, "sub", null, "Subagents") } }
            }
            // ---- Finished --------------------------------------------------------------------
            if (doneSubs.isNotEmpty() || doneTasks.isNotEmpty() || ended.isNotEmpty()) {
                item { SectionTitle("Finished", "${doneSubs.size + doneTasks.size + ended.size} in this session") }
                items(ended, key = { "e:" + it.proc.pid + ":" + it.endedAt }) { e ->
                    val out = com.billmongan.herdrdroid.herdr.shellOutputFile(e.proc)
                    WorkRow(Palette.Muted, e.proc.name + "  " + com.billmongan.herdrdroid.herdr.shellRowCommand(e.proc),
                        "Process · ended ${ago(e.endedAt / 1000)} · ran at least ${ageText(e.proc.ageSec)}" + if (out != null) " · tap for its output" else "") {
                        if (out != null) vm.screen = Screen.Work(paneId, "task", out, shellRowCommandTitle(e.proc))
                    }
                }
                items(doneTasks, key = { "t:" + it.id }) { t ->
                    TaskRow(t) { vm.screen = Screen.Work(paneId, "task", t.file, t.title) }
                }
                items(doneSubs, key = { "s:" + it.id }) { a ->
                    WorkRow(Palette.Muted, a.title, "Subagent · done · ${ago(a.updated)} · ${a.kb} KB") { vm.screen = Screen.Work(paneId, "sub", a.file, a.title) }
                }
            }
            // Legacy responses may still contain a separate diagnostic list.
            if (other.isNotEmpty()) item {
                Row(Modifier.fillMaxWidth().clickable { showOther = !showOther }.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Other processes", color = Palette.Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("${other.size} · the pane's shell, the agent, and helpers it runs all the time", color = Palette.Muted, fontSize = 12.sp)
                    }
                    Text(if (showOther) "▾" else "▸", color = Palette.Muted, fontSize = 18.sp)
                }
            }
            if (showOther) items(other, key = { "p:" + it.pid }) { p -> ProcRow(p, keep, pane?.agent) { asking = p } }
            item { Spacer(Modifier.height(24.dp)) }
        }
        }
    }
    asking?.let { p -> ProcessDialog(vm, paneId, p, canStop = w != null && p.pid !in protectedPids(w, pane?.agent),
        place = vm.shellPlaces(paneId)[p.pid] ?: RunPlace.UNKNOWN, agent = pane?.agent,
        shellCommand = vm.shellCommandOf(paneId, p.pid)) { asking = null } }
    foregroundAsk?.let { confirmation ->
        ScreenForegroundDialog(confirmation, onDismiss = { foregroundAsk = null }) { occupant, task ->
            foregroundAsk = null
            vm.backgroundCommand(paneId, occupant, task)
        }
    }
    ClaudeSendNowDialog(vm, paneId, pane?.agentName ?: "Claude")
}

/**
 * 2.2.13: a command Claude's screen shows running in the foreground that the process list doesn't have (yet).
 * Tapping it binds the row to that command's task and the pane's occupant as shown (review round 2), then offers
 * Background: the same checked Ctrl+B, sent only while a fresh read still shows that task.
 */
@Composable
private fun ScreenForegroundRow(shown: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Shown on screen", color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1)
                PlaceBadge(RunPlace.FOREGROUND)
            }
            Text(shown, color = Palette.Muted, fontFamily = Fonts.Mono, fontSize = 11.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

private data class ForegroundConfirmation(
    val shown: String,
    val target: Pair<com.billmongan.herdrdroid.herdr.Pane, String>?,
)

@Composable
private fun ScreenForegroundDialog(
    confirmation: ForegroundConfirmation,
    onDismiss: () -> Unit,
    onConfirm: (com.billmongan.herdrdroid.herdr.Pane, String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Running in the foreground") },
        text = { Text("${confirmation.shown}\n\n" + if (confirmation.target != null) "Claude shows this command running in the foreground. Background sends Ctrl+B, Claude's key for moving it to the background, only while the screen still shows this same command."
            else "The app can't tie this row to one running task on Claude's screen right now, so it offers no key. Use Terminal.",
            color = Palette.Ink, fontSize = 13.sp) },
        confirmButton = {
            confirmation.target?.let { (occupant, task) ->
                TextButton(onClick = { onConfirm(occupant, task) }) { Text("Background it (Ctrl+B)") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun SectionTitle(title: String, detail: String) {
    Column(Modifier.padding(top = 8.dp, bottom = 2.dp)) {
        Text(title, color = Palette.Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        Text(detail, color = Palette.Muted, fontSize = 12.sp)
    }
}

@Composable
private fun WorkRow(dot: androidx.compose.ui.graphics.Color, title: String, detail: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(dot, CircleShape))
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(title, color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(detail, color = Palette.Muted, fontSize = 12.sp)
            }
            Text("›", color = Palette.Muted, fontSize = 20.sp)
        }
    }
}

/**
 * Moves the command the agent is running in the foreground to the background, with the agent's own
 * key (Ctrl+B), so the agent can carry on while it runs. Only for agents where Ctrl+B does that.
 */
@Composable
private fun BackgroundButton(vm: AppViewModel, paneId: String, agentName: String) {
    val busy = paneId in vm.backgroundingPanes
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(
            // 2.2.8: each key checked on the computer first (the same occupant, the hint still shown, no dialog).
            onClick = { vm.backgroundForeground(paneId) },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "Moving to the background…" else "Background it") }
        Text(
            "Sends Ctrl+B, $agentName's key for moving the command it is running in the foreground to the background, " +
                "only while its screen shows one and nothing is open over it.",
            color = Palette.Muted, fontSize = 12.sp,
        )
    }
}

/**
 * Claude Code (2.2.13, best effort and honest): Background (Ctrl+B) is offered only while Claude's
 * latest screen shows exactly one running task, an empty input box and no dialog; otherwise the reason is shown.
 * Send now (interrupt), Claude's own Ctrl+Enter behind a confirmation, is offered whenever Claude holds queued
 * messages behind a running turn, with or without a running task (2.2.18, the user: "Yes, send it now").
 * One key per tap. The result is never called a move: the pane says what it shows.
 */
@Composable
private fun ClaudeKeyButtons(vm: AppViewModel, paneId: String, agentName: String) {
    val busy = paneId in vm.backgroundingPanes
    val offer = vm.claudeKeyOffer(paneId)
    val sendNow = vm.claudeSendNowOffer(paneId) as? com.billmongan.herdrdroid.herdr.ClaudeOffer.QueuedOnly
    val ready = offer is com.billmongan.herdrdroid.herdr.ClaudeOffer.Ready
    // 2.2.20: both buttons are always there, each in its own place, and grey while Claude's screen does not allow it.
    // Before, "Send now (interrupt)" took the place of "Background it" as soon as the running task ended.
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = { vm.backgroundForeground(paneId) }, enabled = ready && !busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (ready && busy) "Moving to the background…" else "Background it (Ctrl+B)")
        }
        OutlinedButton(onClick = { vm.askClaudeSendNow(paneId) }, enabled = sendNow != null && !busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (sendNow != null && busy) "Sending…" else "Send now (interrupt)")
        }
        Text(
            when (offer) {
                is com.billmongan.herdrdroid.herdr.ClaudeOffer.Ready ->
                    "Background sends one key to $agentName, which should move the task it is running to the background."
                is com.billmongan.herdrdroid.herdr.ClaudeOffer.QueuedOnly -> "Nothing to move to the background."
                is com.billmongan.herdrdroid.herdr.ClaudeOffer.Refused -> "No background key offered: ${offer.why}."
            },
            color = Palette.Muted, fontSize = 12.sp,
        )
        // 2.2.18: queued messages can be sent into the turn with or without a running task.
        sendNow?.let {
            Text(
                "$agentName holds ${it.queued.size} queued ${if (it.queued.size == 1) "message" else "messages"} until its turn ends; " +
                    if (offer is com.billmongan.herdrdroid.herdr.ClaudeOffer.QueuedOnly) "Send now interrupts the turn to take them."
                    else "Send now sends ${it.sendKey.label} to take them now.",
                color = Palette.Muted, fontSize = 12.sp,
            )
        }
    }
}

/**
 * 2.2.13 (the user, 2026-12-01): the confirmation for Send now (interrupt), asked when Background finds no task but
 * Claude holds queued messages. Only Send now sends (one Ctrl+Enter, behind the computer's check).
 */
@Composable
internal fun ClaudeSendNowDialog(vm: AppViewModel, paneId: String, agentName: String) {
    if (!vm.claudeSendNowAskedFor(paneId)) return
    // The count the confirmation was raised for (its own queue), not a later read.
    val ask = vm.claudeSendNowAsk
    val queued = ask?.count ?: 1
    AlertDialog(
        onDismissRequest = { vm.cancelClaudeSendNow() },
        title = { Text("Send now (interrupt)?") },
        text = { Text(com.billmongan.herdrdroid.herdr.claudeSendNowConfirmText(agentName, queued, ask?.key ?: com.billmongan.herdrdroid.herdr.ClaudeTaskKey.CTRL_ENTER), color = Palette.Ink) },
        confirmButton = { TextButton(onClick = { vm.confirmClaudeSendNow(paneId) }) { Text("Send now", color = Palette.OrangeInk) } },
        dismissButton = { TextButton(onClick = { vm.cancelClaudeSendNow() }) { Text("Cancel") } },
    )
}

/**
 * 2.2.18 (card hd2218-remove-queued): the confirmation for Remove on a message in Claude's own queue. Only Remove
 * types anything (Up, then the checked Backspaces), and only for the message it names.
 */
@Composable
internal fun ClaudeRemoveDialog(vm: AppViewModel, paneId: String, agentName: String) {
    if (!vm.claudeRemoveAskedFor(paneId)) return
    val text = vm.claudeRemoveAsk?.text.orEmpty()
    AlertDialog(
        onDismissRequest = { vm.cancelClaudeRemove() },
        title = { Text("Remove from $agentName's queue?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text, color = Palette.Ink, maxLines = 6, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().background(Palette.Gray, RoundedCornerShape(8.dp)).padding(8.dp))
                Text(com.billmongan.herdrdroid.herdr.claudeRemoveConfirmText(agentName), color = Palette.Ink)
            }
        },
        confirmButton = { TextButton(onClick = { vm.confirmClaudeRemove(paneId) }) { Text("Remove", color = Palette.OrangeInk) } },
        dismissButton = { TextButton(onClick = { vm.cancelClaudeRemove() }) { Text("Cancel") } },
    )
}

/**
 * A process's details, with Stop (TERM, then Force stop with KILL) when it isn't the agent itself. 2.2.13: a shell
 * Claude's screen shows in the foreground ([place]) also has Background (the checked Ctrl+B), bound when the dialog
 * opens to [shellCommand]'s task and the pane's occupant (review round 2): it never moves another command.
 */
@Composable
private fun ProcessDialog(vm: AppViewModel, paneId: String, p: ProcInfo, canStop: Boolean, place: RunPlace = RunPlace.UNKNOWN,
                          agent: String? = null, shellCommand: String? = null, onDismiss: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var stopped by remember { mutableStateOf(false) }
    val bgTarget = remember(p.pid) {
        if (place != RunPlace.FOREGROUND || !agent.equals("claude", true) || shellCommand == null) null
        else vm.workScreen(paneId)?.let { com.billmongan.herdrdroid.herdr.foregroundCommandForShell(it, shellCommand) }
            ?.let { vm.commandTarget(paneId, it) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(p.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectionContainer {
                    Text(p.cmd, fontFamily = Fonts.Mono, fontSize = 12.sp, color = Palette.Ink,
                        modifier = Modifier.fillMaxWidth().background(Palette.Gray, RoundedCornerShape(8.dp)).padding(8.dp))
                }
                Text("pid ${p.pid} · running ${ageText(p.ageSec)} · ${p.cpu}% CPU on average · ${p.rssKb / 1024} MB", color = Palette.Muted, fontSize = 13.sp)
                if (!canStop) Text("This is the pane's shell or the agent itself, so it has no Stop here. Use the agent's Stop to interrupt it.",
                    color = Palette.Muted, fontSize = 13.sp)
                bgTarget?.let { (occupant, task) ->
                    TextButton(
                        onClick = { onDismiss(); vm.backgroundCommand(paneId, occupant, task) },
                        enabled = result == null && paneId !in vm.backgroundingPanes,
                    ) { Text("Background it (Ctrl+B)") }
                }
                if (canStop) {
                    val asks = "Stop ${p.name} and everything it started? They get a stop signal (TERM) and can clean up; anything unsaved in them may be lost."
                    val first = "Stop… asks first. Force stop is there if it does not end."
                    SteadyText(result ?: if (confirm) asks else first, among = listOf(asks, first, stopSent(999)),
                        color = if (result != null) Palette.Blue else if (confirm) Palette.OrangeInk else Palette.Muted, fontSize = 13.sp)
                }
            }
        },
        confirmButton = {
            // 2.2.20: the three steps each have their own place from the start, and only the next one is enabled. They
            // used to replace each other in one slot, which also moved up and down with the text above it.
            if (canStop) {
                TextButton(enabled = !confirm, onClick = { confirm = true }) { Text("Stop…") }
                Button(
                    enabled = confirm && result == null,
                    onClick = {
                        result = "Stopping…"
                        vm.stopProcess(paneId, p.pid, force = false) { r ->
                            stopped = r.isSuccess
                            result = r.fold(::stopSent, { it.message ?: "Couldn't stop it." })
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Orange, contentColor = Palette.OnBlue),
                ) { Text("Stop it") }
                TextButton(enabled = stopped, onClick = {
                    vm.stopProcess(paneId, p.pid, force = true) { r ->
                        result = r.fold({ "Force stop (KILL) sent to $it process(es)." }, { it.message ?: "Couldn't stop it." })
                    }
                }) { Text("Force stop") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

private fun stopSent(count: Int) = "Stop sent to $count process(es). If it is still listed in a few seconds, use Force stop."

/** A Claude subagent's conversation, read from its own log, live while it runs. */
@Composable
private fun SubagentView(vm: AppViewModel, s: Screen.Work) {
    val pane = vm.pane(s.paneId)
    val context = LocalContext.current
    var items by remember(s.file) { mutableStateOf<List<Item>>(emptyList()) }
    var times by remember(s.file) { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var more by remember(s.file) { mutableStateOf(false) }
    var problem by remember(s.file) { mutableStateOf<String?>(null) }
    var loaded by remember(s.file) { mutableStateOf(false) }
    // 2.2.15: only a Claude subagent's own log is read; anything else says the transcript isn't available.
    val unavailable = com.billmongan.herdrdroid.herdr.subagentTranscriptUnavailable(pane?.agent, pane?.agentName, s.file,
        vm.work[s.paneId]?.subagents?.firstOrNull { it.file == s.file }?.let { "Status: " + if (it.active) "running" else "done" })
    if (unavailable != null) {
        Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
            WorkHeader(s.title ?: "Subagent", "Subagent of ${pane?.agentName ?: "the agent"} · read-only", onBack = { vm.screen = Screen.Work(s.paneId) })
            Text(unavailable, color = Palette.Muted, modifier = Modifier.padding(16.dp))
        }
        return
    }
    LaunchedEffect(s.file) {
        var cursor = JSONObject().put("pin", s.file).toString()
        while (true) {
            vm.readSubagent(s.paneId, cursor).onSuccess { r ->
                cursor = r.cursor
                if (r.reset || r.items.isNotEmpty()) {
                    items = Transcript.merge(items, r.items, r.reset).map { com.billmongan.herdrdroid.herdr.redactItem(it) }
                    val recorded = Transcript.labelTimesOf(r.items)
                    times = if (r.reset) recorded else times + recorded
                }
                if (r.reset) more = r.more
                problem = null
            }.onFailure { problem = it.message }
            loaded = true
            delay(2_500)
        }
    }
    val title = s.title ?: "Subagent"
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        WorkHeader(title, "Subagent of ${pane?.agentName ?: "the agent"} · read-only", onBack = { vm.screen = Screen.Work(s.paneId) }) {
            if (items.isNotEmpty()) TextButton(onClick = { vm.exportMarkdown(s.paneId, title, "Subagent", items) }) { Text("Export", softWrap = false) }
        }
        when {
            problem != null && items.isEmpty() -> Text(problem!!, color = Palette.OrangeInk, modifier = Modifier.padding(16.dp))
            !loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Palette.Blue) }
            items.isEmpty() -> Text("Nothing in this subagent's log yet.", color = Palette.Muted, modifier = Modifier.padding(16.dp))
            else -> ProvideAttachments(vm::attachmentBytes, vm.transfers::destination) {
                TranscriptChat(
                    rows = remember(items) { rowsOf(items) },
                    itemTimes = times,
                    working = false, workingLabel = "", agentName = "Subagent", pending = emptyList(), more = more,
                    size = vm.current?.textSize ?: 12.5f, family = vm.readingFont.family,
                    actions = ChatActions(onQuote = {}, onForward = null),
                    header = {}, footer = {}, state = rememberLazyListState(), modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/** A shell's title for its output view: the first word of the command it runs. */
private fun shellRowCommandTitle(p: ProcInfo): String =
    com.billmongan.herdrdroid.herdr.shellRowCommand(p).trim().substringBefore(' ').substringAfterLast('/').ifBlank { p.name }
