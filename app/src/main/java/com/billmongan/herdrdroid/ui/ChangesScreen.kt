package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.ChangeComments
import com.billmongan.herdrdroid.herdr.ChangeList
import com.billmongan.herdrdroid.herdr.ChangePart
import com.billmongan.herdrdroid.herdr.ChangedFile
import com.billmongan.herdrdroid.herdr.Changes
import com.billmongan.herdrdroid.herdr.DiffLine
import com.billmongan.herdrdroid.herdr.FileDiff
import com.billmongan.herdrdroid.herdr.LineComment
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.readChanges
import com.billmongan.herdrdroid.readFileDiff
import com.billmongan.herdrdroid.sendChangeComments
import kotlinx.coroutines.launch

/**
 * 2.3.1: everything the agent changed in its folder, file by file, and the lines of a tapped file. A tap on a line writes a
 * comment. The comments go to the agent as one message, which is shown first. Reading changes nothing in the folder.
 */
@Composable
fun ChangesScreen(vm: AppViewModel, s: Screen.Changes) {
    val pane = vm.pane(s.paneId)
    val file = s.file
    var list by remember(s.paneId) { mutableStateOf<ChangeList?>(null) }
    var problem by remember(s.paneId) { mutableStateOf<String?>(null) }
    var diff by remember(file?.key) { mutableStateOf<FileDiff?>(null) }
    var diffProblem by remember(file?.key) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    suspend fun readList() { vm.readChanges(s.paneId).onSuccess { list = it; problem = null }.onFailure { problem = it.message ?: "The changes could not be read." } }
    suspend fun readDiff(f: ChangedFile) {
        vm.readFileDiff(s.paneId, f).onSuccess { diff = it; diffProblem = null }.onFailure { diffProblem = it.message ?: "The file could not be read." }
    }
    suspend fun read() = if (file == null) readList() else readDiff(file)
    LaunchedEffect(s.paneId) { readList() }
    LaunchedEffect(file?.key) { file?.let { readDiff(it) } }

    val server = vm.current?.id
    val place = list?.root?.let { root -> server?.let { ChangeComments.place(it, s.paneId, root) } }
    val comments = place?.let(vm.changeComments::of).orEmpty()
    var editing by remember(s.paneId) { mutableStateOf<LineComment?>(null) }
    /** The pane the message was shown for: it goes to that agent or to nobody. */
    var reviewing by remember(s.paneId) { mutableStateOf<Pane?>(null) }
    var refused by remember(s.paneId) { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.screen = if (file != null) Screen.Changes(s.paneId) else Screen.Agent(s.paneId) }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Palette.Ink)
            }
            Column(Modifier.weight(1f)) {
                Text(file?.path?.trimEnd('/')?.substringAfterLast('/') ?: "Changes", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                Text(file?.path ?: list?.let { l -> l.root + " · " + (l.branch ?: "no branch, at ${l.commit}") } ?: pane?.cwd.orEmpty(),
                    fontSize = 12.sp, color = Palette.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = { scope.launch { read() } }) { Text("Refresh") }
        }
        HorizontalDivider(color = Palette.Line)
        ScreenToast()
        if (file == null && list != null) {
            TextButton(onClick = { vm.screen = Screen.Pull(s.paneId, s) }) { Text("Pull request") }
        }
        PullRefresh(onRefresh = { read() }, modifier = Modifier.weight(1f)) {
            if (file == null) ChangedFiles(list, problem, comments, listState) { vm.screen = Screen.Changes(s.paneId, it) }
            else DiffLines(file, diff, diffProblem, comments, enabled = place != null, size = vm.current?.textSize ?: 12.5f) { editing = it }
        }
        if (comments.isNotEmpty() && pane != null) {
            HorizontalDivider(color = Palette.Line)
            Row(Modifier.fillMaxWidth().background(Palette.Card).padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(commentCount(comments.size), color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Button(onClick = { refused = null; reviewing = pane }, modifier = Modifier.testTag("changes-review")) { Text("Review and send") }
            }
        }
    }
    reviewing?.let { to ->
        ReviewComments(comments, to.agentName, refused, onEdit = { editing = it }, onClose = { reviewing = null }) {
            refused = vm.sendChangeComments(to, place ?: return@ReviewComments, comments)
            if (refused == null) { reviewing = null; vm.screen = Screen.Agent(s.paneId) }
        }
    }
    editing?.let { c ->
        CommentDialog(c, onClose = { editing = null }) { text ->
            place?.let { vm.changeComments.put(it, c.copy(text = text)); if (vm.changeComments.of(it).isEmpty()) reviewing = null }
            editing = null
        }
    }
}

private fun commentCount(n: Int) = if (n == 1) "1 comment" else "$n comments"

@Composable
private fun Note(text: String, tag: String? = null, warn: Boolean = false) = Text(text, color = if (warn) Palette.OrangeInk else Palette.Muted, fontSize = 13.5.sp,
    modifier = Modifier.padding(vertical = 6.dp).then(if (tag == null) Modifier else Modifier.testTag(tag)))

@Composable
private fun Reading() = Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Palette.Blue) }

/** The changed files, by where they stand in Git. */
@Composable
internal fun ChangedFiles(list: ChangeList?, problem: String?, comments: List<LineComment>, state: LazyListState = rememberLazyListState(), onOpen: (ChangedFile) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        if (problem != null) item(key = "problem") { Note(problem, "changes-problem", warn = true) }
        if (list == null) { if (problem == null) item(key = "reading") { Reading() }; return@LazyColumn }
        if (list.files.isEmpty()) item(key = "none") {
            Note(if (list.commit == null) "Nothing here yet: no commits and no files." else "No changes since the last commit.", "changes-none")
        }
        if (list.more) item(key = "more") { Note("There are more changes than the app shows. These are the first ${list.files.size}.", "changes-more", warn = true) }
        items(list.notes, key = { "note|$it" }) { Note(it, warn = true) }
        ChangePart.entries.forEach { part ->
            val files = list.files.filter { it.part == part }
            if (files.isEmpty()) return@forEach
            item(key = "part|${part.key}") {
                Text("${part.title} · ${files.size}", color = Palette.Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp,
                    modifier = Modifier.padding(top = 10.dp, bottom = 4.dp).semantics { heading() })
            }
            items(files, key = { it.key }) { f ->
                FileRow(f, comments.count { it.fileKey == f.key }) { onOpen(f) }
                HorizontalDivider(color = Palette.Line)
            }
        }
    }
}

@Composable
private fun FileRow(f: ChangedFile, comments: Int, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onOpen).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(f.path, color = Palette.Ink, fontSize = 14.5.sp, maxLines = 6, overflow = TextOverflow.Ellipsis)
            f.was?.let { Text("was $it", color = Palette.Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            Text(listOfNotNull(f.what, "may hold a secret, not shown".takeIf { f.secret }, commentCount(comments).takeIf { comments > 0 }).joinToString(" · "),
                color = Palette.Muted, fontSize = 12.sp)
        }
        if (f.added != null && f.removed != null && f.lines != null) Row(Modifier.padding(start = 10.dp)) {
            Text("+${f.added}", color = Palette.DiffAddInk, fontFamily = Fonts.Mono, fontSize = 12.5.sp)
            Text(" −${f.removed}", color = Palette.DiffDelInk, fontFamily = Fonts.Mono, fontSize = 12.5.sp)
        } else f.lines?.let { Text(it, color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.padding(start = 10.dp)) }
    }
}

/** The changed lines of [file]. A tap on one hands [onComment] its comment, or a new one with no text yet. */
@Composable
internal fun DiffLines(file: ChangedFile, diff: FileDiff?, problem: String?, comments: List<LineComment>, enabled: Boolean = true, size: Float = 12.5f, onComment: (LineComment) -> Unit) {
    val mine = comments.filter { it.fileKey == file.key }
    // The file changed after these were written, so their line is not here as it was.
    val moved = if (diff == null) emptyList() else mine.filter { c -> diff.lines.none { c.isOn(file, it) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item(key = "about") {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Note(listOfNotNull(file.what, file.was?.let { "was $it" }, file.lines).joinToString(" · "))
                if (problem != null) Note(problem, "changes-problem", warn = true)
                if (file.filter) Note("Git runs a program on this file before it compares it (Git LFS, for one). The app does not run it, so the file can look changed when it is not.", warn = true)
                diff?.modeNew?.let { Note("File mode: ${diff.modeOld} before, $it now.") }
                when {
                    diff == null -> if (problem == null) Reading()
                    diff.secret -> Note("The name of this file says that it may hold a secret, so the app does not read it.", "diff-secret")
                    diff.binary -> Note("This is a binary file or a very large one, so there are no lines to show.", "diff-binary")
                    diff.lines.isEmpty() && diff.modeNew == null -> Note(when {
                        file.what == "Renamed" -> "Only the name changed."
                        file.part == ChangePart.UNTRACKED || file.what == "Added" -> "This file is empty."
                        else -> "No changed lines now. Go back and refresh the list."
                    }, "diff-empty")
                    else -> if (enabled) Note("Tap a line to comment on it.")
                }
                if (diff?.cut == true) Note("This diff is too long to show whole. Only the first ${diff.lines.size} lines are here.", "diff-cut", warn = true)
                if (moved.isNotEmpty()) Note("The lines of these comments have changed since:")
                moved.forEach { c -> key(c.key) { CommentRow(c, "line ${c.line}: ") { onComment(c) } } }
            }
        }
        itemsIndexed(diff?.lines.orEmpty(), key = { i, _ -> i }) { _, l ->
            val here = mine.firstOrNull { it.isOn(file, l) }
            LineRow(l, size, enabled && l.takesComment) { onComment(here ?: LineComment(file.key, file.path, l.number, l.sign == '-', l.text, "")) }
            here?.let { Box(Modifier.padding(horizontal = 16.dp)) { CommentRow(it) { onComment(it) } } }
        }
    }
}

@Composable
private fun LineRow(l: DiffLine, size: Float, tappable: Boolean, onTap: () -> Unit) {
    val (ground, ink) = when (l.sign) {
        '+' -> Palette.DiffAdd to Palette.DiffAddInk
        '-' -> Palette.DiffDel to Palette.DiffDelInk
        '@' -> Palette.CodeHead to Palette.Muted
        else -> Palette.Code to Palette.Ink
    }
    val font = (size * 0.88f).sp
    Row(
        Modifier.fillMaxWidth().background(ground)
            .then(if (tappable) Modifier.clickable(onClickLabel = "Comment on line ${l.number}", onClick = onTap).testTag("line-${l.sign}${l.number}") else Modifier)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        if (l.sign == '@' || l.sign == '\\') { Text(l.text, color = Palette.Muted, fontFamily = Fonts.Mono, fontSize = font); return@Row }
        Text("${l.number}", color = Palette.Muted, fontFamily = Fonts.Mono, fontSize = font, maxLines = 1, modifier = Modifier.width(44.dp))
        Text(if (l.sign == '-') "−" else l.sign.toString(), color = ink, fontFamily = Fonts.Mono, fontSize = font, modifier = Modifier.width(14.dp))
        Text(l.text, color = ink, fontFamily = Fonts.Mono, fontSize = font, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun CommentRow(c: LineComment, lead: String = "", onTap: () -> Unit) {
    Surface(shape = RoundedCornerShape(10.dp), color = Palette.BlueSoft, border = BorderStroke(1.dp, Palette.Line), onClick = onTap,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(lead + c.text, color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp))
    }
}

/** Writes or changes one comment. An outside tap does not close it, so no text is lost by accident. */
@Composable
internal fun CommentDialog(c: LineComment, onClose: () -> Unit, onSave: (String) -> Unit) {
    var text by rememberSaveable(c.key) { mutableStateOf(c.text) }
    FieldDialog(
        onDismissRequest = onClose,
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text("Comment on line ${c.line}") },
        text = {
            Text(c.quote.trim().ifEmpty { "(empty line)" }, color = Palette.Muted, fontFamily = Fonts.Mono, fontSize = 12.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
            OutlinedTextField(text, { text = it }, label = { Text("Your comment") }, modifier = Modifier.fillMaxWidth().testTag("comment-text"))
        },
        confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { onSave(text.trim()) }) { Text("Save") } },
        dismissButton = {
            if (c.text.isNotEmpty()) TextButton(onClick = { onSave("") }) { Text("Delete") }
            TextButton(onClick = onClose) { Text("Cancel") }
        },
    )
}

/** The whole message as the agent gets it. A tap on a comment changes it; only Send sends. */
@Composable
internal fun ReviewComments(comments: List<LineComment>, agent: String, refused: String?, onEdit: (LineComment) -> Unit, onClose: () -> Unit, onSend: () -> Unit) {
    FieldDialog(
        onDismissRequest = onClose,
        title = { Text("Send to $agent") },
        text = {
            Text("This goes as one message. Tap a comment to change it.", color = Palette.Muted, fontSize = 13.sp)
            Column(Modifier.fillMaxWidth().background(Palette.Code, RoundedCornerShape(10.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(Changes.INTRO, color = Palette.Ink, fontSize = 14.sp)
                comments.forEachIndexed { i, c -> key(c.key) {
                    Text(Changes.block(i + 1, c), color = Palette.Ink, fontSize = 14.sp,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = "Change this comment") { onEdit(c) })
                } }
            }
            refused?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.5.sp, modifier = Modifier.testTag("review-refused")) }
        },
        confirmButton = { Button(onClick = onSend, modifier = Modifier.testTag("changes-send")) { Text("Send") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Not now") } },
    )
}
