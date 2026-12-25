package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.WRONG_CARD
import com.billmongan.herdrdroid.diag.FailureReport
import com.billmongan.herdrdroid.diag.FailureReports
import com.billmongan.herdrdroid.diag.PaneScreenExport
import com.billmongan.herdrdroid.diag.SCREEN_MARK
import com.billmongan.herdrdroid.diag.issueNumber
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.noteFailure
import com.billmongan.herdrdroid.openIssue
import com.billmongan.herdrdroid.reportOf
import com.billmongan.herdrdroid.saveReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 2.2.33: Report this for one pane. [ensure] notes a failure the app has not noted yet, as soon as its note shows;
 * [open] opens the review of it; [openCard] that of a card that looks wrong.
 */
internal class ReportThis(
    val ensure: (reason: String, mark: String?) -> Unit,
    val open: (reason: String, mark: String?) -> Unit,
    val openCard: (Prompt) -> Unit,
)

/** Null where nothing can be reported. */
internal val LocalReportThis = staticCompositionLocalOf<ReportThis?> { null }

/** Opens the review of a report by its id. */
private val LocalReportReview = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** Holds the review over every screen, so it stays when the note that led to it goes. */
@Composable
internal fun WithReports(vm: AppViewModel, content: @Composable () -> Unit) {
    var id by rememberSaveable { mutableStateOf<String?>(null) }
    val open = remember(vm) { { report: String -> vm.failureReports.reviewing = report; id = report } }
    CompositionLocalProvider(LocalReportReview provides open, content = content)
    id?.let { ReportReview(vm, it) { id = null } }
    // Last, so it opens over whatever asked for it.
    IssuePageHost(vm)
}

/** Notes in [content] are about [paneId] on [serverId], or about no single pane when it is null. */
@Composable
internal fun ReportScope(vm: AppViewModel, serverId: String?, paneId: String?, content: @Composable () -> Unit) {
    val review = LocalReportReview.current
    val report = remember(vm, serverId, paneId, review) {
        if (serverId == null || review == null) null else ReportThis(
            ensure = { why, mark -> vm.reportOf(serverId, paneId, why, mark) },
            open = { why, mark -> vm.reportOf(serverId, paneId, why, mark)?.let { review(it.id) } },
            openCard = { p -> vm.noteFailure(serverId, paneId, WRONG_CARD, known = true, card = p)?.let { review(it.id) } },
        )
    }
    CompositionLocalProvider(LocalReportThis provides report, content = content)
}

/** Report this, under a note. It shows only for a [reason] that says something failed, or that is [known] to. */
@Composable
internal fun ReportButton(reason: String?, modifier: Modifier = Modifier, known: Boolean = false, mark: String? = null) {
    val report = LocalReportThis.current ?: return
    if (reason == null || !known && !FailureReports.isFailure(reason)) return
    LaunchedEffect(report, reason, mark) { report.ensure(reason, mark) }
    TextButton(onClick = { report.open(reason, mark) }, modifier = modifier.testTag("report-this")) {
        Text("Report this", color = Palette.Blue, fontSize = 13.sp)
    }
}

/** A question card's own menu: the keys that each answer sends, and a report of a card that shows the wrong thing. */
@Composable
internal fun CardMenu(p: Prompt, keys: Boolean, onKeys: () -> Unit) {
    val report = LocalReportThis.current
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.onFocusEvent { println("PLACE menu focus $it") }.testTag("card-menu")) {
            Icon(Icons.Filled.MoreVert, contentDescription = "Card options", tint = Palette.Muted)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(if (keys) "Hide keys" else "Show keys") }, onClick = { open = false; onKeys() }, modifier = Modifier.testTag("card-keys"))
            if (report != null) DropdownMenuItem(text = { Text("Report this card") }, onClick = { open = false; report.openCard(p) })
        }
    }
}

/** The review of one report, bound to the view model. */
@Composable
internal fun ReportReview(vm: AppViewModel, id: String, onDone: () -> Unit) {
    val store = vm.failureReports
    val report = remember(id, store.version) { store.get(id) }
    if (report == null && !store.ready) {
        AlertDialog(onDismissRequest = onDone, text = { Text("Loading the report…") }, confirmButton = { TextButton(onClick = onDone) { Text("Close") } })
        return
    }
    if (report == null) {
        LaunchedEffect(id) { onDone() }
        return
    }
    DisposableEffect(id) {
        store.reviewing = id
        onDispose { if (store.reviewing == id) store.reviewing = null }
    }
    val context = LocalContext.current
    val server = vm.servers.firstOrNull { it.id == report.serverId }?.label ?: "its server"
    var saving by remember(id) { mutableStateOf(false) }
    var result by remember(id) { mutableStateOf<String?>(null) }
    ReportReviewDialog(
        report, leftOut = store.leftOutScreen(id), server = server, saving = saving, result = result,
        onSave = { lines, note ->
            store.keep(id, lines, note)?.let { kept ->
                saving = true
                vm.viewModelScope.launch {
                    result = try {
                        "Saved on $server: ${vm.saveReport(kept)}"
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Exception) {
                        "It could not be saved on $server: ${e.message ?: e.javaClass.simpleName}. " +
                            if (store.stored(id)) "It is kept on this phone only (Diagnostics, Reports)."
                            else "This phone could not store it either, so share it now or save it again: it goes when the app closes."
                    } finally {
                        saving = false
                    }
                }
            }
        },
        onShare = { lines, note ->
            store.keep(id, lines, note)?.let { shareBytes(context, it.text().toByteArray(), it.fileName, "text/plain", open = false) }
        },
        onPost = { lines, note ->
            val url = report.issue?.takeIf { issueNumber(it) != null }
            if (url != null) openWeb(context, url) else vm.openIssue(report, lines, note)
        },
        onDone = {
            // A card is reported by a tap, not by a failure the app saw: cancelled, it leaves nothing.
            if (store.get(id)?.let { !it.kept && it.title == WRONG_CARD } == true) store.delete(id)
            onDone()
        },
    )
}

/** What the user may take out of the report and add to it before it goes anywhere. */
@Composable
internal fun ReportReviewDialog(
    report: FailureReport, leftOut: List<String>?, server: String, saving: Boolean, result: String?,
    onSave: (List<String>, String) -> Unit, onShare: (List<String>, String) -> Unit, onDone: () -> Unit,
    onPost: ((List<String>, String) -> Unit)? = null,
) {
    // Saved small, by line number, so the review survives a restart whatever the report's length. Once the kept text changes, the old numbers mean nothing.
    var removed by rememberSaveable(report.id, report.lines) { mutableStateOf(intArrayOf()) }
    var added by rememberSaveable(report.id, report.lines) { mutableStateOf(false) }
    var note by rememberSaveable(report.id) { mutableStateOf(report.note) }
    val lines = report.lines + if (added) leftOut.orEmpty() else emptyList()
    fun left() = lines.filterIndexed { i, _ -> i !in removed } +
        listOfNotNull("Screen: left out.".takeIf { report.leftOut != null && !(added && leftOut != null) })
    ScreenFixturePreview(
        PaneScreenExport(report.fileName, report.text(lines, note)), failed = false, onDone = onDone,
        onShare = { onShare(left(), note) },
        onSave = { onSave(left(), note) }.takeIf { !saving && report.path == null },
        doneLabel = if (report.kept) "Close" else "Cancel",
        onPost = onPost?.let { post -> { post(left(), note) } },
        postLabel = issueNumber(report.issue)?.let { "Open issue #$it" } ?: "Post to GitHub",
    ) {
        Text(report.times(), color = Palette.Ink, fontSize = 13.sp)
        result?.let { Text(it, color = Palette.Ink, fontSize = 13.sp, modifier = Modifier.testTag("report-result").semantics { liveRegion = LiveRegionMode.Polite }) }
        if (result == null) Text(
            when {
                report.path != null -> "Saved on $server: ${report.path}"
                saving -> "Saving…"
                else -> "Save puts it on $server. Until you save or share it, it stays on this phone."
            }, color = Palette.Muted, fontSize = 13.sp)
        report.leftOut?.let { why ->
            Text(why, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("report-left-out"))
            if (leftOut != null) OutlinedButton(onClick = { added = !added }) { Text(if (added) "Leave the screen out" else "Add the screen text") }
        }
        OutlinedTextField(note, { note = it }, label = { Text("Add a sentence (optional)") }, enabled = !saving,
            maxLines = 4, modifier = Modifier.fillMaxWidth().testTag("report-note"))
        Text("Tap a line to take it out.", color = Palette.Muted, fontSize = 13.sp)
        Column(Modifier.fillMaxWidth()) {
            lines.forEachIndexed { i, line ->
                if (line.isBlank()) return@forEachIndexed
                if (line == SCREEN_MARK) {
                    Text(line, color = Palette.Ink, fontFamily = Fonts.Mono, fontSize = 12.sp, modifier = Modifier.padding(vertical = 4.dp))
                    return@forEachIndexed
                }
                val here = i !in removed
                key(i) {
                    Text(
                        line, color = if (here) Palette.Ink else Palette.Muted, fontFamily = Fonts.Mono, fontSize = 12.sp,
                        textDecoration = if (here) null else TextDecoration.LineThrough,
                        modifier = Modifier.fillMaxWidth()
                            .toggleable(value = here, enabled = !saving, role = Role.Checkbox) { removed = if (here) removed + i else removed.filter { it != i }.toIntArray() }
                            .semantics { stateDescription = if (here) "In the report" else "Taken out" }
                            .padding(vertical = 4.dp).testTag("report-line-$i"),
                    )
                }
            }
        }
    }
}

/** Settings: the reports kept on this phone. */
@Composable
internal fun ReportsSetting(vm: AppViewModel) {
    val store = vm.failureReports
    val context = LocalContext.current
    val reports = remember(store.version) { store.kept() }
    var listed by rememberSaveable { mutableStateOf(false) }
    var viewed by rememberSaveable { mutableStateOf<String?>(null) }
    OutlinedButton(onClick = { listed = true }, modifier = Modifier.fillMaxWidth().testTag("reports")) { Text(if (store.ready) "Reports (${reports.size})" else "Reports") }
    if (listed) ReportsList(
        reports, onView = { viewed = it.id },
        onShare = { shareBytes(context, it.text().toByteArray(), it.fileName, "text/plain", open = false) },
        onDelete = { store.delete(it.id) }, onClose = { listed = false },
    )
    viewed?.let { ReportReview(vm, it) { viewed = null } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReportsList(
    reports: List<FailureReport>, onView: (FailureReport) -> Unit, onShare: (FailureReport) -> Unit,
    onDelete: (FailureReport) -> Unit, onClose: () -> Unit,
) {
    var deleting by remember { mutableStateOf<FailureReport?>(null) }
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Reports") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (reports.isEmpty()) "No reports yet. Tap Report this under a note that says something did not go."
                    else "The last ${FailureReports.KEEP} reports you saved or shared.", color = Palette.Muted, fontSize = 13.sp)
                reports.forEach { r ->
                    key(r.id) {
                        HorizontalDivider(color = Palette.Line)
                        Text(r.title, color = Palette.Ink, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Text("${r.agent} · ${r.times()} · ${if (r.path != null) "saved on its server" else "on this phone only"}",
                            color = Palette.Muted, fontSize = 12.5.sp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            val issue = issueNumber(r.issue)?.let { "Open issue #$it" to { posted: FailureReport -> openWeb(context, posted.issue.orEmpty()); Unit } }
                            listOfNotNull<Pair<String, (FailureReport) -> Unit>>(issue, "View" to onView, "Share" to onShare, "Delete" to { gone: FailureReport -> deleting = gone }).forEach { (label, act) -> key(label) {
                                TextButton(onClick = { act(r) }, modifier = Modifier.semantics { contentDescription = "$label report: ${r.title}" }) { Text(label) }
                            } }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
    deleting?.let { r ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this report?") },
            text = { Text("It goes from this phone. A copy saved on a server or shared stays there.") },
            confirmButton = { TextButton(onClick = { deleting = null; onDelete(r) }) { Text("Delete report") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}
