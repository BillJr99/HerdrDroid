package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.ASK_TWO_KEPT
import com.billmongan.herdrdroid.askTwoAskAgain
import com.billmongan.herdrdroid.askTwoClose
import com.billmongan.herdrdroid.askTwoCompare
import com.billmongan.herdrdroid.herdr.askTwoDone
import com.billmongan.herdrdroid.askTwoEnsureHistory
import com.billmongan.herdrdroid.askTwoHeldFor
import com.billmongan.herdrdroid.askTwoOpenSession
import com.billmongan.herdrdroid.askTwoPoll
import com.billmongan.herdrdroid.askTwoReadPrivacy
import com.billmongan.herdrdroid.askTwoRefresh
import com.billmongan.herdrdroid.askTwoSend
import com.billmongan.herdrdroid.askTwoPanes
import com.billmongan.herdrdroid.askTwoUnsure
import com.billmongan.herdrdroid.herdr.AskTwoPick
import com.billmongan.herdrdroid.herdr.AskTwoSide
import com.billmongan.herdrdroid.herdr.AskTwoSideState
import com.billmongan.herdrdroid.openAskTwoSide

/** hd232-ask-two step 1: one question box and two agent pickers. Sending is step 2. */
@Composable
fun AskTwoScreen(vm: AppViewModel) {
    var first by rememberSaveable { mutableStateOf<String?>(null) }
    var second by rememberSaveable { mutableStateOf<String?>(null) }
    var askedId by rememberSaveable { mutableStateOf<String?>(null) }
    // The privacy answers are read here, so the lists follow them.
    val said = vm.askTwoPrivacy.toMap()
    val picks = remember(vm.panes, vm.servers, vm.fleetStates, vm.link, vm.current, vm.tmpProbeResult, said) { vm.askTwoPanes() }
    val live = vm.servers.filter { vm.serverLive(it.id) }.map { it.id }
    LaunchedEffect(live) { vm.askTwoReadPrivacy() }
    fun keyOf(p: AskTwoPick) = "${p.serverId}|${p.pane.id}"

    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.screen = vm.chatToolBack }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Palette.Ink) }
            Text("Ask two agents", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Ink, modifier = Modifier.semantics { heading() })
        }
        HorizontalDivider(color = Palette.Line)
        ScreenToast()
        val open = askedId?.let { vm.askTwoLive[it] }
        if (open != null) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(open.question, color = Palette.Ink, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.semantics { heading() })
                AskedSides(vm, open)
                CompareSection(vm, picks, open)
                TextButton(onClick = { askedId = null }, modifier = Modifier.testTag("ask-two-close")) { Text("Close") }
            }
            return@Column
        }
        LaunchedEffect(Unit) { vm.askTwoEnsureHistory() }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (picks.isEmpty()) {
                Text(if (vm.askTwoUnsure()) "The app can't tell yet which of the connected agents are private, so it offers none."
                    else "No idle agent is connected. Connect a server first.", color = Palette.Muted, fontSize = 15.sp)
                return@Column
            }
            Text("The question", color = Palette.Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
            OutlinedTextField(vm.askTwoQuestion, { vm.askTwoQuestion = it }, label = { Text("Ask both agents") }, minLines = 2,
                modifier = Modifier.fillMaxWidth().testTag("ask-two-question"))
            AskTwoPicker("First agent", picks, first, "ask-two-first", { first = it }, except = second)
            AskTwoPicker("Second agent", picks, second, "ask-two-second", { second = it }, except = first)
            val a = first?.let { k -> picks.firstOrNull { keyOf(it) == k } }
            val b = second?.let { k -> picks.firstOrNull { keyOf(it) == k } }
            val ready = vm.askTwoQuestion.isNotBlank() && a?.note == null && b?.note == null && a != null && b != null &&
                (a.serverId != b.serverId || a.pane.id != b.pane.id)
            Button(onClick = {
                val asked = a?.let { x -> b?.let { y -> vm.askTwoSend(vm.askTwoQuestion, x, y) } }
                asked?.let { askedId = it.id }
            }, enabled = ready, modifier = Modifier.testTag("ask-two-ask")) { Text("Ask both") }
            AskTwoHistory(vm, onOpen = { askedId = it })
        }
    }
}

/**
 * The two answers: side by side at 600 dp and wider, else two tabs with the agent's name.
 * The page scrolls, so a long list of agents to compare with can't push the answers or the buttons off it;
 * a long answer scrolls on its own.
 */
@Composable
private fun AskedSides(vm: AppViewModel, session: com.billmongan.herdrdroid.herdr.AskTwoSession) {
    val done = askTwoDone(session)
    LaunchedEffect(session.id, done, session.compare?.state) {
        vm.askTwoRefresh(vm.askTwoLive[session.id] ?: session)
        while (true) {
            val cur = vm.askTwoLive[session.id] ?: break
            if (askTwoDone(cur)) break
            delay(3_000)
            vm.askTwoLive[session.id]?.let { vm.askTwoPoll(it) }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
        if (maxWidth >= 600.dp) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                session.sides.forEachIndexed { i, side ->
                    key(side.serverId, side.paneId) {
                        Box(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                            AskTwoSideColumn(vm, session.id, i, side)
                        }
                    }
                }
            }
        } else {
            var tab by rememberSaveable(session.id) { mutableStateOf(0) }
            Column(Modifier.fillMaxWidth()) {
                TabRow(selectedTabIndex = tab) {
                    session.sides.forEachIndexed { i, side ->
                        key(side.serverId, side.paneId) {
                            Tab(selected = i == tab, onClick = { tab = i }, text = { Text(side.agentName) },
                                modifier = Modifier.testTag("ask-two-tab-${side.paneId}"))
                        }
                    }
                }
                key(session.id, tab) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        session.sides.getOrNull(tab)?.let { AskTwoSideColumn(vm, session.id, tab, it) }
                    }
                }
            }
        }
    }
}

@Composable
private fun AskTwoSideColumn(vm: AppViewModel, id: String, index: Int, side: AskTwoSide) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(side.serverId, side.paneId, side.answer) { mutableStateOf(false) }
    if (copied) LaunchedEffect(Unit) { delay(1500); copied = false }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text("${side.agentName} · ${side.serverLabel}", color = Palette.Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        when (side.state) {
            AskTwoSideState.WAITING -> {
                Text("Waiting to send.", color = Palette.Muted, fontSize = 13.5.sp, modifier = Modifier.testTag("ask-two-state-${side.paneId}"))
                if (vm.askTwoHeldFor(side)) TextButton(onClick = { vm.openAskTwoSide(side) }, modifier = Modifier.testTag("ask-two-open-${side.paneId}")) { Text("Open chat") }
            }
            AskTwoSideState.SENT -> Text("Sent. Waiting for the answer.", color = Palette.Muted, fontSize = 13.5.sp, modifier = Modifier.testTag("ask-two-state-${side.paneId}"))
            AskTwoSideState.ANSWERING -> Text("${side.agentName} is answering.", color = Palette.Muted, fontSize = 13.5.sp, modifier = Modifier.testTag("ask-two-state-${side.paneId}"))
            AskTwoSideState.STOPPED -> {
                Text("Stopped on a question.", color = Palette.OrangeInk, fontSize = 13.5.sp, modifier = Modifier.testTag("ask-two-state-${side.paneId}"))
                TextButton(onClick = { vm.openAskTwoSide(side) }, modifier = Modifier.testTag("ask-two-open-${side.paneId}")) { Text("Open chat") }
            }
            AskTwoSideState.UNCERTAIN -> {
                Text(side.note ?: "It may have reached the agent. Check its chat.", color = Palette.OrangeInk, fontSize = 13.5.sp, modifier = Modifier.testTag("ask-two-state-${side.paneId}"))
                TextButton(onClick = { vm.openAskTwoSide(side) }, modifier = Modifier.testTag("ask-two-open-${side.paneId}")) { Text("Open chat") }
            }
            AskTwoSideState.FAILED -> {
                Text("Not sent${side.note?.let { ": $it" }.orEmpty()}.", color = Palette.OrangeInk, fontSize = 13.5.sp, modifier = Modifier.testTag("ask-two-state-${side.paneId}"))
                if (!side.sent) TextButton(onClick = { vm.askTwoAskAgain(id, index) }, modifier = Modifier.testTag("ask-two-again-${side.paneId}")) { Text("Ask again") }
            }
            AskTwoSideState.ANSWERED -> Text("Answered.", color = Palette.Muted, fontSize = 13.5.sp, modifier = Modifier.testTag("ask-two-state-${side.paneId}"))
        }
        if (side.state == AskTwoSideState.WAITING || side.state == AskTwoSideState.SENT) side.note?.let { Text(it, color = Palette.Muted, fontSize = 13.sp) }
        side.answer?.let { answer ->
            MarkdownText(answer, 15f, Fonts.Sans, Modifier.testTag("ask-two-answer-${side.paneId}"))
            TextButton(onClick = { clipboard.setText(AnnotatedString(answer)); copied = true },
                modifier = Modifier.testTag("ask-two-copy-${side.paneId}")) { Text(if (copied) "Copied" else "Copy") }
        }
    }
}

/** Compare, once both sides answered: one of the two, or a third idle agent, gets both answers. */
@Composable
private fun CompareSection(vm: AppViewModel, picks: List<AskTwoPick>, session: com.billmongan.herdrdroid.herdr.AskTwoSession) {
    val a = session.sides.getOrNull(0)
    val b = session.sides.getOrNull(1)
    if (a?.answer == null || b?.answer == null) return
    var choice by rememberSaveable(session.id, "compare") { mutableStateOf<String?>(null) }
    Text("Compare", color = Palette.Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
    val keyA = "${a.serverId}|${a.paneId}"
    val keyB = "${b.serverId}|${b.paneId}"
    CompareRadio("ask-two-compare-a", a.agentName, choice == "A", { choice = "A" })
    CompareRadio("ask-two-compare-b", b.agentName, choice == "B", { choice = "B" })
    val third = picks.filter { "${it.serverId}|${it.pane.id}" != keyA && "${it.serverId}|${it.pane.id}" != keyB }
    if (third.isNotEmpty()) AskTwoPicker("A third agent", third, choice?.takeIf { it != "A" && it != "B" }, "ask-two-compare-third", { choice = it }, except = null)
    val target = when (choice) {
        "A" -> picks.firstOrNull { "${it.serverId}|${it.pane.id}" == keyA }
        "B" -> picks.firstOrNull { "${it.serverId}|${it.pane.id}" == keyB }
        else -> third.firstOrNull { "${it.serverId}|${it.pane.id}" == choice && it.note == null }
    }
    val over = session.compare?.let { it.state == AskTwoSideState.FAILED } ?: true
    Button(onClick = { target?.let { vm.askTwoCompare(session, it) } }, enabled = target != null && over,
        modifier = Modifier.testTag("ask-two-compare")) { Text("Compare") }
    session.compare?.let { c ->
        Text("${c.agentName} compares.", color = Palette.Muted, fontSize = 13.5.sp)
        when (c.state) {
            AskTwoSideState.WAITING -> {
                Text("Waiting to send.", color = Palette.Muted, fontSize = 13.5.sp)
                c.note?.let { Text(it, color = Palette.Muted, fontSize = 13.sp) }
            }
            AskTwoSideState.SENT -> Text("Sent. Waiting for the answer.", color = Palette.Muted, fontSize = 13.5.sp)
            AskTwoSideState.ANSWERING -> Text("${c.agentName} is comparing.", color = Palette.Muted, fontSize = 13.5.sp)
            AskTwoSideState.STOPPED -> {
                Text("Stopped on a question.", color = Palette.OrangeInk, fontSize = 13.5.sp)
                TextButton(onClick = { vm.openAskTwoSide(com.billmongan.herdrdroid.herdr.AskTwoSide(c.serverId, c.serverLabel, c.paneId, c.agentName)) }) { Text("Open chat") }
            }
            AskTwoSideState.UNCERTAIN -> {
                Text(c.note ?: "It may have reached the agent. Check its chat.", color = Palette.OrangeInk, fontSize = 13.5.sp)
                TextButton(onClick = { vm.openAskTwoSide(com.billmongan.herdrdroid.herdr.AskTwoSide(c.serverId, c.serverLabel, c.paneId, c.agentName)) }) { Text("Open chat") }
            }
            AskTwoSideState.FAILED -> Text("Not sent${c.note?.let { ": $it" }.orEmpty()}.", color = Palette.OrangeInk, fontSize = 13.5.sp)
            AskTwoSideState.ANSWERED -> c.answer?.let {
                Box(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    MarkdownText(it, 15f, Fonts.Sans, Modifier.testTag("ask-two-compare-answer"))
                }
            }
        }
    }
}

@Composable
private fun CompareRadio(tag: String, label: String, chosen: Boolean, onPick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = chosen, role = Role.RadioButton) { onPick() }.testTag(tag),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = chosen, onClick = null, modifier = Modifier.padding(end = 10.dp))
        Text(label, color = Palette.Ink, fontSize = 15.sp)
    }
}

/** Earlier pairs on this phone, newest first: open one again, or delete it. Reads view-model state, never sealed storage. */
@Composable
private fun AskTwoHistory(vm: AppViewModel, onOpen: (String) -> Unit) {
    val hist = vm.askTwoHistory.value
    val live = vm.askTwoLive
    val kept = remember(hist, live.size) {
        val byId = live.values.associateBy { it.id }
        (hist.map { byId[it.id] ?: it } + live.values.filter { v -> hist.none { it.id == v.id } })
            .distinctBy { it.id }.sortedByDescending { it.at }.take(ASK_TWO_KEPT)
    }
    if (kept.isEmpty()) return
    Text("Earlier", color = Palette.Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
    kept.forEach { s ->
        key(s.id) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.question, color = Palette.Ink, fontSize = 15.sp, maxLines = 2)
                    Text(s.sides.joinToString(" · ") { it.agentName }, color = Palette.Muted, fontSize = 13.sp, maxLines = 1)
                }
                TextButton(onClick = { vm.askTwoOpenSession(s); onOpen(s.id) }, modifier = Modifier.testTag("ask-two-history-open-${s.id}")) { Text("Open") }
                TextButton(onClick = { vm.askTwoClose(s.id) }, modifier = Modifier.testTag("ask-two-history-delete-${s.id}")) { Text("Delete") }
            }
        }
    }
}

/** One picker's radio list. A greyed pane shows why and cannot be picked; the other picker's pane cannot be picked twice. */
@Composable
private fun AskTwoPicker(title: String, picks: List<AskTwoPick>, chosen: String?, tag: String, onPick: (String) -> Unit, except: String?) {
    Text(title, color = Palette.Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
    picks.forEach { p ->
        val key = "${p.serverId}|${p.pane.id}"
        key(key) {
            val enabled = p.note == null && key != except
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = key == chosen, enabled = enabled, role = Role.RadioButton) { onPick(key) }
                    .testTag("$tag-${p.pane.id}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = key == chosen, onClick = null, enabled = enabled, modifier = Modifier.padding(end = 10.dp))
                Column(Modifier.weight(1f)) {
                    Text("${sessionName(p.pane)} · ${p.serverLabel}", color = if (enabled) Palette.Ink else Palette.Muted,
                        fontSize = 15.sp, maxLines = 1)
                    if (p.note != null) Text(p.note, color = Palette.Muted, fontSize = 13.sp)
                    else if (!enabled) Text("picked above", color = Palette.Muted, fontSize = 13.sp)
                }
            }
        }
    }
}
