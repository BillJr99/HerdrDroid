package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.TurnProofs
import com.billmongan.herdrdroid.herdr.Turn
import com.billmongan.herdrdroid.herdr.TurnGit
import com.billmongan.herdrdroid.herdr.TurnProof
import com.billmongan.herdrdroid.readTurnProof
import com.billmongan.herdrdroid.transcript.ActivityRow
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.Row as ChatRow
import com.billmongan.herdrdroid.turnKey
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

/** Each finished turn by the key of the row it ends in, oldest first. */
internal fun turnsByRow(rows: List<ChatRow>, turns: List<Turn>): Map<String, Turn> {
    val ends = turns.associateBy { it.end }
    val out = LinkedHashMap<String, Turn>()
    for (r in rows) when (r) {
        is OneRow -> ends[r.item.key]?.let { out[r.key] = it }
        is ActivityRow -> r.items.firstNotNullOfOrNull { ends[it.key] }?.let { out[r.key] = it }
    }
    return out
}

/** Reads Git by itself only for the newest turn; for an older one when it is opened. */
@Composable
internal fun TurnProofLine(vm: AppViewModel, paneId: String, turn: Turn) {
    val key = vm.turnKey(paneId, turn)
    val reading = vm.turnProofs.read[key]
    val scope = rememberCoroutineScope()
    var open by rememberSaveable(key) { mutableStateOf(false) }
    LaunchedEffect(key) { if (turn.last && vm.turnProofs.read[key] == null) vm.readTurnProof(paneId, turn) }
    TurnProofView(turn, reading, open, onToggle = {
        open = !open
        if (open) scope.launch { vm.readTurnProof(paneId, turn) }
    }, onAgain = { scope.launch { vm.readTurnProof(paneId, turn) } })
}

@Composable
internal fun TurnProofView(turn: Turn, reading: TurnProofs.Reading?, open: Boolean, onToggle: () -> Unit, onAgain: () -> Unit) {
    val git = reading?.git?.getOrNull()
    val line = listOfNotNull(TurnProof.testLine(turn.tests), git?.let(TurnProof::commitLine), git?.let(TurnProof::fileLine),
        "Git not read".takeIf { reading != null && git == null }).joinToString(" · ")
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = if (open) "Hide the proof" else "Show the proof", onClick = onToggle).testTag("turn-proof"),
            verticalAlignment = Alignment.CenterVertically) {
            Text(line, color = if (turn.tests.any { it.ok == false }) Palette.OrangeInk else Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
            Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = Palette.Muted)
        }
        if (open) Column(Modifier.fillMaxWidth().padding(start = 8.dp, bottom = 8.dp).testTag("turn-proof-open"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Heading("Tests")
            if (turn.tests.isEmpty()) Line("The app saw no test command that it knows in this turn.")
            if (turn.tests.size > SHOWN) Line("The last $SHOWN of ${turn.tests.size} test commands:")
            turn.tests.takeLast(SHOWN).forEach { t -> key(t.command) {
                Text(t.command, color = Palette.Ink, fontFamily = Fonts.Mono, fontSize = 12.sp)
                Line(t.result.replaceFirstChar(Char::uppercase), warn = t.ok == false)
            } }
            Heading("Commits")
            if (git == null) Line(reading?.git?.exceptionOrNull()?.let { "Not known. " + (it.message ?: "Git could not be read.") } ?: "Reading Git…")
            else {
                Commits(turn, git)
                Heading("Not committed")
                Line(TurnProof.fileLine(git)?.replaceFirstChar(Char::uppercase)?.plus(" now.") ?: "Not known for an earlier turn. Git only tells what is not committed now.")
                Line("From the test results in the agent's log, and from Git in ${git.root}, read at " +
                    "${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(reading.at))}. Commits there can be someone else's.")
            }
            if (reading != null) TextButton(onClick = onAgain) { Text("Read again") }
        }
    }
}

private const val SHOWN = 10

@Composable
private fun Commits(turn: Turn, git: TurnGit) {
    val commits = git.commits
    when {
        commits == null -> Line("Not known. " + (git.why ?: if (turn.started == null) "The app has no time for the start of this turn." else "The app has no time for the end of this turn."))
        commits.isEmpty() -> Line(if (git.more) "Not known. There is too much to read since this turn." else "None in this turn.")
        else -> {
            commits.forEach { c -> key(c.id) {
                Line("${c.id} ${c.subject}" + when {
                    c.pushed -> " (pushed)"
                    git.remote == "known" -> " (not pushed, as far as this folder knows)"
                    else -> ""
                })
            } }
            if (git.more) Line("There may be more commits than these.")
            if (git.remote == "none") Line("The folder has no remote to push to.")
            else if (git.remote != "known" && commits.any { !it.pushed }) Line("Whether they were pushed is not known: the folder keeps no copy of its remote's branches.")
        }
    }
}

@Composable
private fun Heading(text: String) = Text(text, color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)

@Composable
private fun Line(text: String, warn: Boolean = false) = Text(text, color = if (warn) Palette.OrangeInk else Palette.Muted, fontSize = 13.sp)

@Composable
internal fun TurnProofSetting(vm: AppViewModel) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("turn-proof-switch")
        .toggleable(value = vm.turnProofs.on, role = Role.Switch) { vm.turnProofs.on = it }, verticalAlignment = Alignment.CenterVertically) {
        Text("Show proof under a finished turn", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Switch(checked = vm.turnProofs.on, onCheckedChange = null)
    }
    Text("One line with the tests that ran, the commits and what is not committed. It comes from the results in the agent's log and from Git, never from what the agent says.",
        color = Palette.Muted, fontSize = 13.sp)
}
