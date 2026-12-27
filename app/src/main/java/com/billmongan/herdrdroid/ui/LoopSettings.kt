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
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.paneIsPrivate
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.LoopRow
import com.billmongan.herdrdroid.plugins.loop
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
    "private unreadable" -> "The private pane list could not be read"
    "agent changed" -> "The agent in the pane changed"
    "no box" -> "The box could not be read"
    "unreadable", "unreadable list", "unreadable screen" -> "The pane could not be read"
    "pane closed" -> "The pane closed"
    "phrase" -> "The stop phrase appeared"
    "rounds" -> "It ran its rounds"
    else -> reason
}

/** 2.3.7: the Loop plugin's own settings: the loops on each server, and a form to start one. */
@Composable
internal fun LoopSettings(vm: AppViewModel, servers: List<Server>) {
    val having = servers.filter { vm.pluginChecks.shows(it.id, AppPlugin.LOOP) }
    if (having.isEmpty()) return
    SectionHead("Loops")
    having.forEach { s -> key(s.id) {
        val loops = vm.loop.loops(s.id)
        LaunchedEffect(s.id, vm.serverLive(s.id)) { vm.loop.refresh(s.id) }
        if (loops.isEmpty()) SettingNote("No loop is running.", "loop-empty-${s.id}")
        loops.forEach { row -> LoopRowView(vm, s, row) }
        StartLoop(vm, s)
        vm.loop.problem(s.id)?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("loop-error-${s.id}")) }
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
        Text(loopReason(row.lastReason), color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("loop-last-${server.id}-${row.pane}"))
        TextButton(
            onClick = { vm.loop.stop(server.id, row.pane) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("loop-stop-${server.id}-${row.pane}")
                .semantics { contentDescription = "Stop the loop on ${row.pane}" },
        ) { Text("Stop") }
    }
}

@Composable
private fun StartLoop(vm: AppViewModel, server: Server) {
    var pane by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }
    var minutes by remember { mutableStateOf("5") }
    var rounds by remember { mutableStateOf("") }
    var phrase by remember { mutableStateOf("") }
    var summary by remember { mutableStateOf(false) }
    val choices = eligiblePanes(vm, server).map { it.id to sessionName(it) }
    Column(Modifier.fillMaxWidth().testTag("loop-start-${server.id}"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Start a loop", color = Palette.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        ChoiceMenu(
            if (pane.isBlank()) "Choose a pane" else choices.firstOrNull { it.first == pane }?.second ?: "Choose a pane",
            "Choose a pane", "loop-pane-${server.id}", choices,
        ) { pane = it }
        OutlinedTextField(
            prompt, { prompt = it }, label = { Text("Prompt") }, modifier = Modifier.fillMaxWidth().testTag("loop-prompt-${server.id}"),
        )
        OutlinedTextField(
            minutes, { minutes = it.filter(Char::isDigit) }, label = { Text("Minutes between rounds (5 or more)") },
            singleLine = true, modifier = Modifier.fillMaxWidth().testTag("loop-minutes-${server.id}"),
        )
        OutlinedTextField(
            rounds, { rounds = it.filter(Char::isDigit) }, label = { Text("Rounds (empty for a phrase alone)") },
            singleLine = true, modifier = Modifier.fillMaxWidth().testTag("loop-rounds-${server.id}"),
        )
        OutlinedTextField(
            phrase, { phrase = it }, label = { Text("Stop phrase (optional)") },
            modifier = Modifier.fillMaxWidth().testTag("loop-phrase-${server.id}"),
        )
        SettingNote("Ask the agent to write the stop phrase on its own line.")
        val mins = minutes.toIntOrNull() ?: 0
        val count = rounds.toIntOrNull()
        if (summary) {
            val chosen = choices.firstOrNull { it.first == pane }?.second ?: pane
            Text(
                "A loop on $chosen: every ${mins.coerceAtLeast(5)} minutes, " +
                    (count?.let { "$it rounds" } ?: "until the phrase appears") + ".",
                color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.testTag("loop-summary-${server.id}"),
            )
            Button(
                onClick = {
                    summary = false
                    vm.loop.start(server.id, pane, prompt, mins.coerceAtLeast(5), count, phrase.takeIf { it.isNotBlank() }, replace = false)
                },
                enabled = pane.isNotBlank() && prompt.isNotBlank() && mins >= 5 && (count != null || phrase.isNotBlank()),
                modifier = Modifier.heightIn(min = 48.dp).testTag("loop-start-go-${server.id}"),
            ) { Text("Start") }
        } else {
            Button(
                onClick = { summary = true },
                enabled = pane.isNotBlank() && prompt.isNotBlank() && mins >= 5 && (count != null || phrase.isNotBlank()),
                modifier = Modifier.heightIn(min = 48.dp).testTag("loop-summary-go-${server.id}"),
            ) { Text("Summary") }
        }
    }
}

/** The panes a loop can use: a named agent, not a probe, not private. */
private fun eligiblePanes(vm: AppViewModel, server: Server): List<Pane> = vm.sessions()
    .filter { it.server.id == server.id && !it.pane.isProbe && !it.pane.agent.isNullOrBlank() }
    .filter { vm.paneIsPrivate(server.id, it.pane) != true }
    .filter { it.pane.status == Status.IDLE || it.pane.status == Status.DONE || it.pane.status == Status.WORKING }
    .map { it.pane }
    .distinctBy { it.id }
