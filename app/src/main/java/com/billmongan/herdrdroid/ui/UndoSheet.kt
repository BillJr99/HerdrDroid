package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.UndoHere
import com.billmongan.herdrdroid.UndoSheet
import com.billmongan.herdrdroid.herdr.Checkpoints
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.UndoFiles
import com.billmongan.herdrdroid.herdr.UndoMark
import com.billmongan.herdrdroid.herdr.redactSecrets

/** What a long press on one of your messages offers: [open] the sheet, or [why] not. [again] takes the last undo to here back. */
class UndoOffer(val open: (() -> Unit)?, val why: String? = null, val again: (() -> Unit)? = null)

internal fun undoOffer(undo: UndoHere, pane: Pane, mark: UndoMark?): UndoOffer = when {
    mark?.id != null -> UndoOffer({ undo.open(pane, mark, again = false) }, again = mark.undone?.let { { undo.open(pane, mark, again = true) } })
    else -> UndoOffer(null, mark?.why ?: if (undo.on) Checkpoints.NONE else "It is turned off in Settings.")
}

@Composable
internal fun UndoItems(offer: UndoOffer, onDismiss: () -> Unit) {
    val open = offer.open
    DropdownMenuItem(
        text = {
            Column {
                Text("Undo to here")
                Text(if (open != null) "Shows first what would change" else "Not possible. ${offer.why}", fontSize = 12.sp, color = Palette.Muted)
            }
        },
        enabled = open != null,
        onClick = { open?.invoke(); onDismiss() },
    )
    if (offer.again != null) DropdownMenuItem(text = { Text("Undo the undo") }, onClick = { offer.again.invoke(); onDismiss() })
}

@Composable
internal fun UndoSetting(on: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { change(!on) }, verticalAlignment = Alignment.CenterVertically) {
        Text("Make a checkpoint before each message", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = change)
    }
    Text(
        "Before a message goes to an agent in a git repository, the app keeps the state of its files there. Long-press the message and choose Undo to here to go back. " +
            "Your branches, commits and staged files are never touched. Files that git ignores, files that look like secrets and files over 20 MB are not kept.",
        color = Palette.Muted, fontSize = 13.sp,
    )
}

/** The sheet for this pane, if one is open. */
@Composable
internal fun UndoSheetHost(vm: AppViewModel, paneId: String) {
    val undo = vm.undoHere
    val s = undo.sheet?.takeIf { it.pane.id == paneId && it.mark.server == vm.current?.id } ?: return
    val working = undo.working(s)
    var waited by remember(s.mark, s.again) { mutableStateOf(false) }
    // The list was read while someone worked here, so it is old by now.
    LaunchedEffect(working.isEmpty()) { if (working.isNotEmpty()) waited = true else if (waited && s.done == null) { waited = false; undo.look() } }
    val sent = awayClock(LocalContext.current, s.mark.at + vm.hostOffsetMs())
    UndoSheetView(s, sent, working, Checkpoints.shared(vm.panes, s.mark.root, s.pane.id), vm.panes.any { it.id == s.pane.id && it.backgroundBusy }, onStop = { vm.stopPane(it) },
        onUndo = undo::undo, onLook = undo::look, onAgain = { undo.open(s.pane, s.mark, again = true) }, onClose = undo::close)
}

private fun count(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"

@Composable
internal fun UndoSheetView(
    s: UndoSheet, sent: String, working: List<Pane>, shared: Boolean, background: Boolean,
    onStop: (Pane) -> Unit, onUndo: () -> Unit, onLook: () -> Unit, onAgain: () -> Unit, onClose: () -> Unit,
) {
    val look = s.look
    val done = s.done
    AlertDialog(
        onDismissRequest = onClose,
        modifier = Modifier.testTag("undo-sheet"),
        title = { Text(if (s.again) "Undo the undo" else "Undo to here", modifier = Modifier.semantics { heading() }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    s.busy -> Note(if (look == null) "Reading the folder…" else "Working on it…")
                    s.problem != null -> Text(s.problem, color = Palette.Red, fontSize = 14.sp)
                    done != null -> {
                        Text("${count(done.restored, "file", "files")} restored, ${done.removed} removed.", color = Palette.Ink, fontSize = 15.sp)
                        if (done.failedCount > 0) Files("${count(done.failedCount, "file was", "files were")} left as they are", done.failed.map { "${it.first}: ${it.second}" }, done.failedCount, Palette.Red)
                        Note("${s.pane.agentName} doesn't know about this. Tell it in your next message.")
                        if (s.mark.undone != null) Note("Undo the undo brings back the files as they were a moment ago. It is also in this message's menu, for 14 days.")
                    }
                    look != null -> {
                        val folder = redactSecrets(s.mark.root)
                        Text(if (s.again) "The files in $folder go back to how they were before your undo."
                            else "The files in $folder go back to how they were when you sent this message ($sent).", color = Palette.Ink, fontSize = 15.sp)
                        if (look.nothing) Text("Nothing the app kept has changed since, so there is nothing to undo.", color = Palette.Ink, fontSize = 15.sp)
                        Files("${count(look.changed.count, "changed file goes", "changed files go")} back", look.changed)
                        Files("${count(look.deleted.count, "deleted file comes", "deleted files come")} back", look.deleted)
                        Files("${count(look.new.count, "new file is", "new files are")} removed", look.new)
                        if (shared && !look.nothing) Text("Other agents work in this repository. Their changes since then go back too.", color = Palette.OrangeInk, fontSize = 14.sp)
                        if (look.commits > 0) Note("${count(look.commits, "commit", "commits")} made since then stay in git. Only the files change.")
                        if (look.moved) Note("The branch or its history changed since then. That stays as it is.")
                        if (look.leftCount > 0) Files("Left alone, because the app kept no copy", look.left.map { "${it.first}: ${it.second}" }, look.leftCount, Palette.Muted)
                        Note("This can't undo changes in other folders, in databases, in files that git ignores, or anything that was pushed or sent.")
                        if (!look.nothing) Note("The app first keeps the files as they are now, so you can undo this too.")
                    }
                }
                if (done == null && working.isNotEmpty()) working.forEach { p -> key(p.id) {
                    Text("${p.agentName} is working in this folder. Stop it first, or wait until it is done.", color = Palette.OrangeInk, fontSize = 14.sp)
                    TextButton(onClick = { onStop(p) }) { Text("Stop ${p.agentName}") }
                } } else if (done == null && background && look != null) Note("${s.pane.agentName} has work running in the background, which may change files again.")
            }
        },
        confirmButton = {
            when {
                s.busy -> {}
                done != null -> if (s.mark.undone != null) TextButton(onClick = onAgain) { Text("Undo the undo") }
                look == null -> TextButton(onClick = onLook) { Text("Look again") }
                !look.nothing && working.isEmpty() -> TextButton(onClick = onUndo) { Text(if (s.again) "Bring the files back" else "Undo") }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(if (done != null || look?.nothing == true) "Close" else "Cancel") } },
    )
}

@Composable
private fun Note(text: String) = Text(text, color = Palette.Muted, fontSize = 13.sp)

@Composable
private fun Files(title: String, files: UndoFiles) { if (files.count > 0) Files(title, files.names, files.count, Palette.Ink) }

/** A few names, and the rest after a tap. The server names at most 200. */
@Composable
private fun Files(title: String, names: List<String>, count: Int, color: androidx.compose.ui.graphics.Color) {
    var all by remember(names) { mutableStateOf(false) }
    val shown = if (all) names else names.take(FEW)
    Column {
        Text(title, color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        shown.forEach { Text(it, color = Palette.Muted, fontSize = 13.sp, fontFamily = Fonts.Mono) }
        if (shown.size < names.size) TextButton(onClick = { all = true }) { Text(if (names.size == count) "Show all $count" else "Show ${names.size} of $count") }
        else if (names.size < count) Text("and ${count - names.size} more", color = Palette.Muted, fontSize = 13.sp)
    }
}

private const val FEW = 6
