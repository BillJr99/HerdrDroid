package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.paneIsPrivate
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.LoopRow
import com.billmongan.herdrdroid.plugins.loop
import com.billmongan.herdrdroid.plugins.loopIdentity
import kotlinx.coroutines.delay
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.store.Server

/** The last round's reason as a person reads it. */
internal fun loopReason(reason: String?): String = when (reason) {
    null, "" -> "No round yet"
    "started" -> "Started"
    "sent" -> "Typed"
    "not confirmed" -> "Sent, not confirmed"
    "busy" -> "The pane was working"
    "question" -> "A question or approval was open"
    "draft" -> "The box held a draft"
    "private" -> "The pane is private"
    "private list unreadable" -> "The private pane list could not be read"
    "private unreadable" -> "The private pane list could not be read"
    "agent changed" -> "The agent in the pane changed"
    "no box" -> "The box could not be read"
    "unreadable", "unreadable list", "unreadable screen" -> "The pane could not be read"
    "pane closed" -> "The pane closed"
    "board unreadable" -> "The board could not be read"
    "no card" -> "No doing card had a next step"
    "bad prompt" -> "The card's text could not be sent"
    "phrase" -> "The stop phrase appeared"
    "rounds" -> "It ran its rounds"
    else -> reason
}

/** 2.3.7: the Loop plugin's own settings: the loops on each server, and a form to start one. */
@Composable
internal fun LoopSettings(vm: AppViewModel, servers: List<Server>) {
    if (servers.isEmpty()) return
    SectionHead("Loops")
    servers.forEach { s -> key(s.id) {
        val online = vm.serverLive(s.id) && !vm.locked
        val client = vm.clientFor(s.id)
        val disabled = vm.pluginChecks.off(s.id, AppPlugin.LOOP)
        val loops = vm.loop.loops(s.id)
        LaunchedEffect(s.id, online, disabled, client?.connectionIdentity) {
            if (online && !disabled) while (true) {
                vm.loop.refresh(s.id)
                delay(30_000)
            }
        }
        Section("Loops on ${s.label}") {
            if (online && disabled) {
                SettingNote("Loop is off.", "loop-worker-${s.id}")
            } else {
                if (online) {
                    val worker = when {
                        vm.loop.starting(s.id) -> "Starting worker…"
                        !vm.loop.loaded(s.id) -> if (vm.loop.problem(s.id) == null) "Checking worker…" else "Worker status unknown"
                        vm.loop.running(s.id) -> "Worker running"
                        else -> "Worker stopped. Checking again shortly."
                    }
                    SettingNote(worker, "loop-worker-${s.id}")
                }
                val message = when {
                    !online -> "Offline. Reconnect to check Loop."
                    !vm.loop.loaded(s.id) -> if (vm.loop.problem(s.id) == null) "Reading loops…" else "Couldn't read the loops."
                    !vm.loop.running(s.id) -> null
                    !vm.loop.known(s.id) -> "Could not check which panes are public."
                    loops.isEmpty() -> "No loop is running."
                    else -> null
                }
                if (message != null) SettingNote(message, "loop-empty-${s.id}")
                if (online && vm.loop.loaded(s.id)) {
                    loops.forEach { row -> LoopRowView(vm, s, row) }
                    if (loops.isNotEmpty()) TextButton(
                        enabled = !vm.loop.busy(s.id), onClick = { vm.loop.stopAll(s.id, loops) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("loop-stop-all-${s.id}"),
                    ) { Text("Stop all loops on ${s.label}") }
                    if (vm.loop.running(s.id) && vm.loop.known(s.id)) StartLoop(vm, s)
                }
                if (online) TextButton(
                    enabled = !vm.loop.busy(s.id), onClick = { vm.loop.refresh(s.id, true) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("loop-refresh-${s.id}"),
                ) { Text("Refresh loops") }
                vm.loop.problem(s.id)?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("loop-error-${s.id}")) }
            }
        }
    } }
}

@Composable
private fun LoopRowView(vm: AppViewModel, server: Server, row: LoopRow) {
    Column(Modifier.fillMaxWidth().testTag("loop-row-${server.id}-${row.pane}"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(row.pane, color = Palette.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text(
            "Next round ${if (row.nextRound <= 0) "soon" else com.billmongan.herdrdroid.update.lastCheckLabel(row.nextRound * 1000)}",
            color = Palette.Muted, fontSize = 13.sp,
        )
        Text("${row.roundsDone} of ${row.rounds} rounds", color = Palette.Muted, fontSize = 13.sp)
        row.phrase?.let { Text("Stops on: $it", color = Palette.Muted, fontSize = 13.sp) }
        row.goal?.let { Text("Resume board work", color = Palette.Muted, fontSize = 13.sp) }
        Text(loopReason(row.lastReason), color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("loop-last-${server.id}-${row.pane}"))
        TextButton(
            enabled = !vm.loop.busy(server.id), onClick = { vm.loop.stop(server.id, row) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("loop-stop-${server.id}-${row.pane}")
                .semantics { contentDescription = "Stop the loop on ${row.pane} on ${server.label}" },
        ) { Text("Stop") }
    }
}

@Composable
private fun StartLoop(vm: AppViewModel, server: Server) {
    var pane by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }
    var goal by remember { mutableStateOf(false) }
    var goalCard by remember { mutableStateOf("") }
    var minutes by remember { mutableStateOf("5") }
    var rounds by remember { mutableStateOf("") }
    var phrase by remember { mutableStateOf("") }
    val panes = eligiblePanes(vm, server)
    val choices = panes.map { it.id to sessionName(it) }
    val chosen = panes.firstOrNull { it.id == pane }
    val board by vm.boardStore.state.collectAsState()
    val doingCards = chosen?.let { selected ->
        board[server.id]?.cards?.values?.filter {
            it.status == "doing" && it.owner.equals(selected.tabLabel.trim(), ignoreCase = true)
        }?.sortedBy { it.id }.orEmpty()
    }.orEmpty()
    val cardLabel: (BoardCard) -> String = { "${it.id} (${it.title.ifBlank { it.id }})" }
    val cardChoices = listOf("" to "Oldest card") + doingCards.map { it.id to cardLabel(it) }
    val existing = vm.loop.loops(server.id).firstOrNull { it.pane == pane }
    var summary by remember(pane, chosen?.loopIdentity(), existing?.id) { mutableStateOf(false) }
    var replace by remember(pane, chosen?.loopIdentity(), existing?.id) { mutableStateOf(false) }
    val mins = minutes.takeIf { it.all(Char::isDigit) }?.toIntOrNull() ?: 0
    val count = rounds.takeIf { it.all(Char::isDigit) }?.toIntOrNull()
    val roundsBad = rounds.isNotBlank() && (count == null || count < 1)
    val roundsOk = count != null && count >= 1
    /** Any edit drops the old confirmation, so a changed pane, prompt or rule never starts unchecked. */
    fun edit(block: () -> Unit) { summary = false; block() }
    Column(Modifier.fillMaxWidth().testTag("loop-start-${server.id}"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Start a loop", color = Palette.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        ChoiceMenu(
            chosen?.let { sessionName(it) } ?: "Choose a pane",
            "Choose a pane", "loop-pane-${server.id}", choices,
        ) { edit { pane = it; replace = false } }
        SettingSwitch(
            "Resume board work", goal,
            "The loop reads your doing cards on this server and types the next step.",
            tag = "loop-goal-${server.id}",
        ) { on -> edit { goal = on; if (on) prompt = "" } }
        if (goal) {
            ChoiceMenu(
                doingCards.firstOrNull { it.id == goalCard }?.let(cardLabel) ?: "Oldest card",
                "Oldest card", "loop-card-${server.id}", cardChoices,
            ) { edit { goalCard = it } }
            if (doingCards.isEmpty()) SettingNote(
                "No doing card is cached for this pane. Open the Board on this server to load the cards.",
                "loop-cards-${server.id}",
            )
        }
        if (!goal) OutlinedTextField(
            prompt, { edit { prompt = it } }, label = { Text("Prompt") }, modifier = Modifier.fillMaxWidth().testTag("loop-prompt-${server.id}"),
        )
        OutlinedTextField(
            minutes, { v -> edit { minutes = v } }, label = { Text("Minutes between rounds (5 or more)") },
            singleLine = true, modifier = Modifier.fillMaxWidth().testTag("loop-minutes-${server.id}"),
        )
        OutlinedTextField(
            rounds, { v -> edit { rounds = v } }, label = { Text("Rounds (a positive whole number)") },
            singleLine = true, isError = roundsBad, modifier = Modifier.fillMaxWidth().testTag("loop-rounds-${server.id}"),
        )
        OutlinedTextField(
            phrase, { v -> edit { phrase = v } }, label = { Text("Stop phrase (optional)") },
            modifier = Modifier.fillMaxWidth().testTag("loop-phrase-${server.id}"),
        )
        SettingNote(
            if (rounds.isBlank() && phrase.isBlank()) "Set rounds or a stop phrase. A phrase alone runs at most 50 rounds."
            else "Ask the agent to write the stop phrase on its own line."
        )
        if (roundsBad) Text("Rounds is a positive whole number.", color = Palette.OrangeInk, fontSize = 13.sp)
        if (existing != null) TextButton(
            onClick = { replace = !replace; summary = false },
            modifier = Modifier.heightIn(min = 48.dp).testTag("loop-replace-${server.id}")
                .semantics { contentDescription = if (replace) "Keep the current loop" else "Replace the loop on ${existing.pane}" },
        ) { Text(if (replace) "Keep the current loop" else "Replace the loop on ${existing.pane}") }
        val canStart = chosen != null && !vm.loop.busy(server.id) && (goal || prompt.isNotBlank()) && mins >= 5 && !roundsBad &&
            (roundsOk || phrase.isNotBlank()) && (existing == null || replace)
        if (summary && chosen != null) {
            Text(
                "${sessionName(chosen)} on ${server.label}, every $mins minutes for up to ${count ?: 50} rounds." +
                    (if (phrase.isNotBlank()) " Stop on “$phrase”." else "") +
                    (if (goal) "\nResume board work: " +
                        (doingCards.firstOrNull { it.id == goalCard }?.let(cardLabel) ?: "the oldest doing card") +
                        "." else "\n$prompt"),
                color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.testTag("loop-summary-${server.id}"),
            )
            Button(
                onClick = {
                    summary = false
                    vm.loop.start(server.id, chosen, prompt, mins, count, phrase, existing?.id?.takeIf { replace },
                        if (goal) goalCard.ifBlank { "board" } else null)
                },
                enabled = canStart,
                modifier = Modifier.heightIn(min = 48.dp).testTag("loop-start-go-${server.id}"),
            ) { Text(if (existing != null) "Replace" else "Start") }
        } else {
            Button(
                onClick = { summary = true },
                enabled = canStart,
                modifier = Modifier.heightIn(min = 48.dp).testTag("loop-summary-go-${server.id}"),
            ) { Text("Summary") }
        }
    }
}

/** The panes a loop can use: a named agent, not a probe, not private. */
private fun eligiblePanes(vm: AppViewModel, server: Server): List<Pane> = vm.sessions()
    .filter { it.server.id == server.id && !it.pane.isProbe && !it.pane.agent.isNullOrBlank() }
    // The server list has just checked privacy and reader support for this exact session.
    .filter { vm.loop.eligible(server.id, it.pane) && vm.paneIsPrivate(server.id, it.pane) != true }
    .filter { it.pane.status == Status.IDLE || it.pane.status == Status.DONE || it.pane.status == Status.WORKING }
    .map { it.pane }
    .distinctBy { it.id }
