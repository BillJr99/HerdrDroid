package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.askTwoPanes
import com.billmongan.herdrdroid.herdr.AskTwoPick

/** hd232-ask-two step 1: one question box and two agent pickers. Sending is step 2. */
@Composable
fun AskTwoScreen(vm: AppViewModel) {
    var question by rememberSaveable { mutableStateOf("") }
    var first by rememberSaveable { mutableStateOf<String?>(null) }
    var second by rememberSaveable { mutableStateOf<String?>(null) }
    val picks = remember(vm.panes, vm.servers, vm.fleetStates, vm.link, vm.current) { vm.askTwoPanes() }
    fun keyOf(p: AskTwoPick) = "${p.serverId}|${p.pane.id}"

    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.screen = Screen.Home }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Palette.Ink) }
            Text("Ask two agents", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Ink, modifier = Modifier.semantics { heading() })
        }
        HorizontalDivider(color = Palette.Line)
        ScreenToast()
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (picks.isEmpty()) {
                Text("No idle agent is connected. Connect a server first.", color = Palette.Muted, fontSize = 15.sp)
                return@Column
            }
            Text("The question", color = Palette.Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
            OutlinedTextField(question, { question = it }, label = { Text("Ask both agents") }, minLines = 2,
                modifier = Modifier.fillMaxWidth().testTag("ask-two-question"))
            AskTwoPicker("First agent", picks, first, "ask-two-first", { first = it }, except = second)
            AskTwoPicker("Second agent", picks, second, "ask-two-second", { second = it }, except = first)
        }
    }
}

/** One picker's radio list. A greyed pane shows why and cannot be picked; the other picker's pane cannot be picked twice. */
@Composable
private fun AskTwoPicker(title: String, picks: List<AskTwoPick>, chosen: String?, tag: String, onPick: (String) -> Unit, except: String?) {
    Text(title, color = Palette.Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
    picks.forEach { p ->
        val key = "${p.serverId}|${p.pane.id}"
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
