package com.billmongan.herdrdroid.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.AskRow
import com.billmongan.herdrdroid.questions.StuckMessage
import com.billmongan.herdrdroid.questions.Undo

/*
 * 2.2.33: the rows that "Waiting on you" ([QuestionsScreen]) has besides the question cards, and the ways to and from it.
 */

/** "waiting 4m", "waiting less than a minute". */
internal fun waitingText(since: Long, now: Long): String =
    com.billmongan.herdrdroid.herdr.ago(since, now).let { if (it == "just now") "waiting less than a minute" else "waiting " + it.removeSuffix(" ago") }

/** One tap from the agent list; there only while something waits. */
@Composable
internal fun WaitingBar(count: Int, onClick: () -> Unit) {
    if (count == 0) return
    Surface(
        color = Palette.OrangeSoft, border = BorderStroke(1.dp, Palette.OrangeEdge), shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("waiting-bar"),
    ) {
        Row(Modifier.clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) { contentDescription = "Waiting on you, $count. Open the list" },
            verticalAlignment = Alignment.CenterVertically) {
            Text("Waiting on you", color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(count.toString(), color = Palette.OrangeInk, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** Back from a chat opened in the list goes to the list, where it was left. Any other way out of that chat ends this. */
@Composable
internal fun BackToWaiting(vm: AppViewModel, s: Screen) {
    val here = (s as? Screen.Agent)?.paneId?.let { "${vm.chatServerId}|$it" }
    LaunchedEffect(here, s) { if (here == null || here != vm.waiting.place.opened) vm.waiting.place.opened = null }
    BackHandler(enabled = here != null && here == vm.waiting.place.opened && !vm.drawerOpen) {
        vm.waiting.place.opened = null
        vm.screen = Screen.Questions
    }
}

/** Opens a pane's chat from the list. */
internal fun AppViewModel.openFromWaiting(serverId: String, paneId: String) {
    waiting.place.opened = "$serverId|$paneId"
    drawerOpen = false
    switchTo(serverId, paneId)
}

/** Who asks, on which server, and for how long, in the same place on every row. */
@Composable
internal fun WaitingHead(name: String, server: String, since: Long, now: Long, onOpen: (() -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        AgentTile(name.take(1).uppercase(), Status.NEEDS_YOU, size = 30)
        Column(Modifier.weight(1f).then(if (onOpen == null) Modifier.semantics(mergeDescendants = true) { heading() }
            else Modifier.clickable(onClick = onOpen).semantics { contentDescription = "Open $name on $server" })) {
            Text(name, color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("$server · ${waitingText(since, now)}", color = Palette.Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

internal fun undoText(undo: Undo): String = when (undo) {
    Undo.YES -> "This can be undone."
    Undo.NO -> "This can't be undone."
    Undo.UNKNOWN -> "It isn't known whether this can be undone."
}


@Composable
private fun AskMark(label: String, tag: String, row: AskRow, selected: Boolean, enabled: Boolean, onClick: () -> Unit) =
    FilterChip(selected = selected, onClick = onClick, enabled = enabled, label = { Text(label) },
        modifier = Modifier.testTag(tag).semantics { contentDescription = "$label for ${row.agentName} on ${row.serverLabel}" })

/** A message that nothing sends without you. Its own chat has the rest: Send, Edit and Remove. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StuckMessageCard(m: StuckMessage, now: Long, onSend: (() -> Unit)?, onOpen: () -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), color = Palette.Card,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).tapsOnlyAtRest(m.key).testTag("stuck-message")) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WaitingHead(m.agentName, m.serverLabel, m.since, now, onOpen)
            Text("Your message to ${m.agentName} needs a tap.", color = Palette.Ink, fontSize = 15.sp)
            Text("“${m.text.trim()}”", color = Palette.Muted, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            m.note?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (onSend != null) Button(onClick = onSend, modifier = Modifier.testTag("stuck-send")) { Text("Send now") }
                OutlinedButton(onClick = onOpen, modifier = Modifier.testTag("stuck-open")) { Text("Open chat") }
            }
        }
    }
}
