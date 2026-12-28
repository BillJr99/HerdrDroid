package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.OutputWindow
import com.billmongan.herdrdroid.herdr.TaskInfo
import com.billmongan.herdrdroid.herdr.isClaudeTaskOutput
import com.billmongan.herdrdroid.herdr.redactSecrets
import com.billmongan.herdrdroid.herdr.taskEndedBadly
import com.billmongan.herdrdroid.herdr.taskStateText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * 2.2.15 (the user, 2026-12-04): each background shell row shows its command, and a tap opens a read-only terminal
 * view of its output that follows the end while it runs and says how it ended.
 */

/** A command on one line, ellipsized; a tap or a long press shows all of it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CommandLine(command: String, modifier: Modifier = Modifier) {
    var all by remember(command) { mutableStateOf(false) }
    Text(
        "$ $command",
        color = Palette.Muted, fontFamily = Fonts.Mono, fontSize = 11.5.sp, lineHeight = 15.sp,
        maxLines = if (all) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.testTag("bg-command").combinedClickable(
            onClick = { all = !all },
            onLongClickLabel = if (all) "Show one line" else "Show the whole command",
            onLongClick = { all = !all },
        ),
    )
}

/** A background task row: what it is, its whole command on one line, and its state. Tap opens its output. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TaskRow(t: TaskInfo, onClick: () -> Unit) {
    val dot = when {
        t.running -> Palette.Blue
        taskEndedBadly(t) -> Palette.Red
        else -> Palette.Muted
    }
    var all by remember(t.id) { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line),
        modifier = Modifier.fillMaxWidth().testTag("bg-task-" + t.id).combinedClickable(
            onClick = onClick,
            onLongClickLabel = if (all) "Show one line" else "Show the whole command",
            onLongClick = { all = !all },
        ),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(dot, CircleShape))
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(t.title, color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                t.command?.let {
                    Text("$ $it", color = Palette.Muted, fontFamily = Fonts.Mono, fontSize = 11.5.sp, lineHeight = 15.sp,
                        maxLines = if (all) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
                }
                Text("Background task · ${taskStateText(t)} · output ${t.kb} KB", color = if (taskEndedBadly(t)) Palette.Red else Palette.Muted, fontSize = 12.sp)
            }
            Text("›", color = Palette.Muted, fontSize = 20.sp)
        }
    }
}

/** A poll tick that must not die because one refresh failed; cancellation still propagates. */
internal suspend fun guardedPollTick(block: suspend () -> Unit) {
    try {
        block()
    } catch (c: kotlinx.coroutines.CancellationException) {
        throw c
    } catch (_: Exception) {
        // The next tick tries again.
    }
}

/**
 * A background shell's or task's output, read-only: monospace, scrollable, following the end while it runs
 * (like tail -f), with earlier output a page at a time and how it ended once it has. Only a Claude task
 * output file is ever read; the text is masked for secret-looking tokens on the computer and again here.
 */
@Composable
internal fun BgTaskOutputView(vm: AppViewModel, s: Screen.Work) {
    val file = s.file
    val back = { vm.screen = Screen.Work(s.paneId) }
    if (!isClaudeTaskOutput(file)) {
        Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
            OutputHeader(s.title ?: "Background task", "Output · read-only", back)
            Text("This output isn't available: only a Claude Code task's own output file can be shown.",
                color = Palette.Muted, modifier = Modifier.padding(16.dp))
        }
        return
    }
    file!!
    var window by remember(file) { mutableStateOf(OutputWindow()) }
    var problem by remember(file) { mutableStateOf<String?>(null) }
    var follow by remember(file) { mutableStateOf(true) }
    var paging by remember(file) { mutableStateOf(false) }
    // Bumped to go back to the end after paging back past the phone's cap.
    var epoch by remember(file) { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val task = vm.work[s.paneId]?.tasks?.firstOrNull { it.file == file }
    val proc = vm.work[s.paneId]?.procs?.firstOrNull { it.output == file }
    val running = proc != null || task?.running == true
    LaunchedEffect(file, epoch) {
        var tick = 0
        while (true) {
            val w = window
            // Detached (an earlier page pushed the end out of the window): wait for "Back to the end".
            if (!(w.start >= 0 && w.end < 0)) {
                vm.tailTask(file, if (w.end >= 0) w.end else -1).onSuccess { r ->
                    val cur = window
                    if (!(cur.start >= 0 && cur.end < 0)) window = cur.append(r.start, r.text, r.next)
                    problem = null
                }.onFailure { problem = it.message }
            }
            // The task's state (running, how it ended) comes with the pane's work list.
            // races-ab5ce462f5 @153: a throw here used to skip the delay and kill the poll for good.
            if (tick++ % 2 == 0) guardedPollTick { vm.refreshWork(s.paneId) }
            delay(2_000)
        }
    }
    val detached = window.start >= 0 && window.end < 0
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        val state = when {
            running -> "running"
            task != null -> taskStateText(task)
            else -> "ended"
        }
        OutputHeader(s.title ?: task?.title ?: "Background task", "Output · read-only · $state", back) {
            TextButton(onClick = { follow = !follow }) { Text(if (follow) "Following" else "Follow", softWrap = false) }
        }
        (task?.command ?: proc?.shell)?.let {
            CommandLine(it, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
        }
        problem?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (window.hasEarlier) TextButton(enabled = !paging, onClick = {
                paging = true
                follow = false
                scope.launch {
                    val at = window.start
                    vm.tailTask(file, 0, before = at).onSuccess { r ->
                        // Only when the window still begins where this page ends.
                        if (window.start == at && r.next == at) {
                            window = window.prepend(if (r.start >= 0) r.start else 0, r.text)
                            scroll.scrollTo(0)
                        }
                    }.onFailure { problem = it.message }
                    paging = false
                }
            }) { Text(if (paging) "Loading…" else "Load earlier output") }
            if (detached) TextButton(onClick = { window = OutputWindow(); follow = true; epoch++ }) { Text("Back to the end") }
        }
        // Masked as a whole, so a token split between two reads (each masked on the computer) is still caught.
        // Off the main thread: 256 KB through the patterns is real work on a phone.
        val shown by androidx.compose.runtime.produceState("", window.text) {
            val raw = window.text
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { redactSecrets(raw) }
        }
        // Keyed on the masked text the view draws, which arrives after the window changes.
        LaunchedEffect(shown, follow) { if (follow) { delay(30); scroll.scrollTo(scroll.maxValue) } }
        SelectionContainer(Modifier.weight(1f)) {
            Text(
                shown.ifEmpty { "No output yet." },
                color = Palette.TerminalInk, fontFamily = Fonts.Mono, fontSize = 11.5.sp, lineHeight = 15.sp, softWrap = false,
                modifier = Modifier.fillMaxSize().background(Palette.Terminal).verticalScroll(scroll)
                    .horizontalScroll(rememberScrollState()).padding(12.dp).testTag("bg-output"),
            )
        }
        if (!running && task != null) {
            val bad = taskEndedBadly(task)
            Text(
                if (task.status == null && task.exit == null) "Finished. Claude's log doesn't say how it ended."
                else "Ended: ${taskStateText(task)}.",
                color = if (bad) Palette.Red else Palette.Green, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("bg-exit"),
            )
        }
    }
}

@Composable
private fun OutputHeader(title: String, subtitle: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Palette.Ink) }
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, fontSize = 12.sp, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        actions()
    }
    HorizontalDivider(color = Palette.Line)
}

/** A row standing in for subagents the agent only reports a count of; it opens the "not available" note. */
@Composable
internal fun ReportedSubagentsRow(count: Int, agentName: String, onClick: () -> Unit) {
    WorkRowLike(Palette.Blue, "$count ${if (count == 1) "subagent" else "subagents"} running",
        "Reported by $agentName in its footer · transcript not available", onClick)
}

@Composable
private fun WorkRowLike(dot: Color, title: String, detail: String, onClick: () -> Unit) {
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
