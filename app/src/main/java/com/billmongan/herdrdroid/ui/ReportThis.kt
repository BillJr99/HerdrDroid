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
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.painterResource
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
import com.billmongan.herdrdroid.R
import com.billmongan.herdrdroid.ReportEntry
import com.billmongan.herdrdroid.WRONG_CARD
import com.billmongan.herdrdroid.diag.ISSUE_REPO
import com.billmongan.herdrdroid.diag.CrashReport
import com.billmongan.herdrdroid.diag.FailureReport
import com.billmongan.herdrdroid.diag.FailureReports
import com.billmongan.herdrdroid.diag.PaneScreenExport
import com.billmongan.herdrdroid.diag.SCREEN_MARK
import com.billmongan.herdrdroid.diag.issueNumber
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.noteFailure
import com.billmongan.herdrdroid.openIssue
import com.billmongan.herdrdroid.reportEntries
import com.billmongan.herdrdroid.reportOf
import com.billmongan.herdrdroid.saveCrash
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
        IconButton(onClick = { open = true }, modifier = Modifier.testTag("card-menu")) {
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
    var copied by remember(id) { mutableStateOf(false) }
    var deleting by remember(id) { mutableStateOf(false) }
    val delivery = vm.crashDelivery
    val targets = delivery.targets()
    var selected by rememberSaveable(id) { mutableStateOf<String?>(null) }
    val target = targets.firstOrNull { it.server == selected } ?: targets.firstOrNull { it.problem == null } ?: targets.firstOrNull()
    // A ticket is askable while none is on its way; a second tap finds the button off.
    val canSend = target != null && target.problem == null && delivery.canRequest(id)
    ReportReviewDialog(
        report, leftOut = store.leftOutScreen(id), server = server, saving = saving, result = result, copied = copied,
        onCopy = { lines, note ->
            // Exactly what the review shows: lines taken out stay out, the sentence goes along.
            copyToClipboard(context, report.text(lines, note))
            copied = true
        },
        deliveryLine = target?.let { t -> delivery.status(id) ?: t.problem ?: "Goes to ${t.agent} on ${t.label}" }
            ?: "No coordinator is known.",
        // The ticket reads the kept report, so the review's own words are kept before it is asked for.
        onSend = if (canSend) {
            { lines, note ->
                val kept = store.keep(id, lines, note)
                // The line under the button says how the ticket goes; a line here would stay behind.
                if (kept == null) result = "It could not be kept on this phone, so it was not sent."
                else { result = null; delivery.request(kept.id, target!!) }
            }
        } else null,
        otherTargets = targets.filter { it != target && it.problem == null }
            .map { Triple(it.agent, it.label, it.server) },
        onChooseTarget = { selected = it },
        onDelete = { deleting = true },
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
    if (deleting) DeleteReportDialog({ deleting = false }) { store.delete(id); delivery.forget(report.id); onDone() }
}

/** Every way to delete a report asks first. */
@Composable
private fun DeleteReportDialog(onCancel: () -> Unit, onDelete: () -> Unit) = AlertDialog(
    onDismissRequest = onCancel,
    title = { Text("Delete this report?") },
    text = { Text("It goes from this phone. A copy saved on a server or shared stays there.") },
    confirmButton = { TextButton(onClick = onDelete) { Text("Delete report") } },
    dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
)

/**
 * The review of a crash or freeze file, which has no store of its own: the same actions the file's old dialog had,
 * over the same text, with Send to coordinator on the file's own ticket.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewCrashReport(vm: AppViewModel, entry: ReportEntry, onDone: () -> Unit) {
    val context = LocalContext.current
    val r = remember(entry.name) { CrashReport.pending(context).firstOrNull { it.name == entry.name } }
    if (r == null) {
        LaunchedEffect(entry.name) { onDone() }
        return
    }
    var note by remember(r.name) { mutableStateOf<String?>(null) }
    var deleting by remember(r.name) { mutableStateOf(false) }
    val save = rememberTextSave({ note = it }) { r.text }
    // The same words the row said, so a reader hears one report named twice rather than two things.
    val said = stackFirst(r.text).ifBlank { "${r.kind} report" }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("${r.kind} report") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(r.text, color = Palette.Ink, fontFamily = Fonts.Mono, fontSize = 12.sp,
                    modifier = Modifier.heightIn(max = 240.dp).testTag("report-text"))
                note?.let { Text(it, color = Palette.Blue, fontSize = 13.sp, modifier = Modifier.testTag("report-result").semantics { liveRegion = LiveRegionMode.Polite }) }
                ReportCoordinatorActions(vm, r.name)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val issue = CrashReport.issue(r)?.takeIf { issueNumber(it) != null }
                    if (issue != null) ReportAction("Open issue #${issueNumber(issue)}", said) { openWeb(context, issue) }
                    else ReportAction("Post to GitHub", said) { vm.openIssue(r) }
                    ReportAction("Copy", said) { copyToClipboard(context, r.text); note = "Copied." }
                    ReportAction("Share", said) { shareCrashReport(context, r) }
                    ReportAction("Save…", said) { save("herdrdroid-${r.name}") }
                    ReportAction("Save on server", said) { note = "Saving…"; vm.saveCrash(r) { line, _ -> note = line } }
                    ReportAction("Delete", said) { deleting = true }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text("Done") } },
    )
    if (deleting) DeleteReportDialog({ deleting = false }) { CrashReport.discard(r); vm.crashDelivery.forget(r.name); onDone() }
}

/** What the user may take out of the report and add to it before it goes anywhere. [left] is the screen's own current choice. */
@Composable
internal fun ReportReviewDialog(
    report: FailureReport, leftOut: List<String>?, server: String, saving: Boolean, result: String?, copied: Boolean = false,
    onSave: (List<String>, String) -> Unit, onShare: (List<String>, String) -> Unit, onDone: () -> Unit,
    onPost: ((List<String>, String) -> Unit)? = null, onCopy: ((List<String>, String) -> Unit)? = null,
    deliveryLine: String? = null, onSend: ((List<String>, String) -> Unit)? = null,
    otherTargets: List<Triple<String, String, String>> = emptyList(), onChooseTarget: (String) -> Unit = {},
    onDelete: (() -> Unit)? = null,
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
        onCopy = { onCopy?.invoke(left(), note) },
        onSave = { onSave(left(), note) }.takeIf { !saving && report.path == null },
        doneLabel = if (report.kept) "Close" else "Cancel",
        onPost = onPost?.let { post -> { post(left(), note) } },
        postLabel = issueNumber(report.issue)?.let { "Open issue #$it" } ?: "Post to GitHub",
    ) {
        Text(report.times(), color = Palette.Ink, fontSize = 13.sp)
        result?.let { Text(it, color = Palette.Ink, fontSize = 13.sp, modifier = Modifier.testTag("report-result").semantics { liveRegion = LiveRegionMode.Polite }) }
        copied.takeIf { it }?.let { Text("Copied.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("report-copied")) }
        if (result == null) Text(
            when {
                report.path != null -> "Saved on $server: ${report.path}"
                saving -> "Saving…"
                else -> "Save puts it on $server. Until you save or share it, it stays on this phone."
            }, color = Palette.Muted, fontSize = 13.sp)
        // The button is always there while a target is known: off with its reason when none can take it.
        if (deliveryLine != null) {
            Button(onClick = { onSend?.invoke(left(), note) }, enabled = saving.not() && onSend != null,
                modifier = Modifier.fillMaxWidth().testTag("report-coordinator")) { Text("Send to coordinator") }
            Text(deliveryLine, color = Palette.Blue, fontSize = 13.sp,
                modifier = Modifier.testTag("report-destination").semantics { liveRegion = LiveRegionMode.Polite })
            otherTargets.forEach { (agent, label, server) -> key(server) {
                TextButton(onClick = { onChooseTarget(server) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Choose $agent on $label")
                }
            } }
        }
        if (onDelete != null) {
            TextButton(onClick = onDelete, enabled = saving.not(),
                modifier = Modifier.fillMaxWidth().testTag("report-delete")) { Text("Delete", color = Palette.OrangeInk) }
        }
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

/**
 * Settings, Diagnostics: one list of every report on this phone, newest first: crash and freeze reports, and the
 * problem reports of Report this. Each row opens the same review, so a report saved only on its server still shows.
 */
@Composable
internal fun ReportsSetting(vm: AppViewModel) {
    val context = LocalContext.current
    var listed by rememberSaveable { mutableStateOf(false) }
    // The name only: the report itself is not state to save.
    var viewed by rememberSaveable { mutableStateOf<String?>(null) }
    // Crash files have no version of their own, so opening, closing a review and deleting each read them again.
    var reads by remember { mutableStateOf(0) }
    val entries = remember(vm.failureReports.version, reads) { reportEntries(context, vm) }
    OutlinedButton(onClick = { reads++; listed = true }, modifier = Modifier.fillMaxWidth().testTag("reports")) {
        Text(if (vm.failureReports.ready) "Reports (${entries.size})" else "Reports")
    }
    if (listed) ReportsList(vm, entries, onClose = { listed = false }, onView = { viewed = it.name }, onDeleted = { reads++ })
    entries.firstOrNull { it.name == viewed }?.let { entry ->
        val done: () -> Unit = { viewed = null; reads++ }
        if (entry.reviewId == null) ReviewCrashReport(vm, entry, done) else ReportReview(vm, entry.name, done)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReportsList(
    vm: AppViewModel, entries: List<ReportEntry>,
    onClose: () -> Unit,
    /** Which row is open, so the caller shows its review over this list. */
    onView: (ReportEntry) -> Unit,
    onDeleted: () -> Unit,
) {
    val context = LocalContext.current
    var deleting by remember { mutableStateOf<ReportEntry?>(null) }
    // Save… writes through the phone's own picker, so a row and the connection log save the same way.
    var note by remember { mutableStateOf<String?>(null) }
    val save = rememberTextSave({ note = it }) { name -> entries.firstOrNull { it.name + ".txt" == name }?.text }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Reports") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (entries.isEmpty()) "No reports yet. Tap Report this under a note that says something did not go."
                    else "Crash, freeze and problem reports, newest first. The last ${FailureReports.KEEP} problem reports are kept.",
                    color = Palette.Muted, fontSize = 13.sp)
                note?.let { Text(it, color = Palette.Blue, fontSize = 13.sp, modifier = Modifier.testTag("report-list-note").semantics { liveRegion = LiveRegionMode.Polite }) }
                entries.forEach { r ->
                    key(r.name) {
                        HorizontalDivider(color = Palette.Line)
                        // The title is a crash report's stack first line (never the exception's message, which can hold
                        // a path or host name), or a problem report's own title.
                        // A problem report's own words name its row, not its agent alone: two rows of one pane would
                        // read alike otherwise.
                        val title = when {
                            r.reviewId == null -> stackFirst(r.text)
                            else -> vm.failureReports.get(r.name)?.title?.takeIf { it.isNotBlank() } ?: r.headline
                        }
                        Text(title.ifBlank { r.kind }, color = Palette.Ink, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Text(listLine(r, vm.crashDelivery.status(r.name)), color = Palette.Muted, fontSize = 12.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            // Every row opens the same review, so each kind has the same actions.
                            ReportAction("View", title) { onView(r) }
                            IconButton(onClick = { copyToClipboard(context, r.text); note = "Copied." }, modifier = Modifier.semantics { contentDescription = "Copy report: $title" }) {
                                Icon(painterResource(R.drawable.ic_copy), contentDescription = null, tint = Palette.Muted)
                            }
                            // F6: a posted issue is an action of its own, on either kind.
                            r.issue?.let { n -> ReportAction("Open issue #$n", "report") { openWeb(context, "https://github.com/$ISSUE_REPO/issues/$n") } }
                            ReportAction("Share", title) { shareBytes(context, r.text.toByteArray(), r.name + ".txt", "text/plain", open = false) }
                            ReportAction("Save…", title) { save(r.name + ".txt") }
                            ReportAction("Delete", title) { deleting = r }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
    deleting?.let { r ->
        DeleteReportDialog({ deleting = null }) {
            deleting = null
            if (r.reviewId != null) vm.failureReports.delete(r.reviewId)
            else CrashReport.pending(context).firstOrNull { it.name == r.name }?.let(CrashReport::discard)
            vm.crashDelivery.forget(r.name)
            onDeleted()
        }
    }
}

/** One action of a report row or a crash review. [name] is the title of the report it acts on. */
@Composable
private fun ReportAction(label: String, name: String, go: () -> Unit) = key(label) {
    TextButton(onClick = go, modifier = Modifier.semantics { contentDescription = "$label report: $name" }) { Text(label) }
}

/**
 * A crash file's stack first line, as a title: "thread main: IllegalStateException". The exception's message is
 * left out, because it can hold a path or host name the report's own cleaning does not cover.
 */
internal fun stackFirst(text: String): String {
    val line = text.lineSequence().firstOrNull { it.startsWith("thread ") } ?: return ""
    // The class after "thread <name>: " and its package, with any ": <message>" left off.
    val kind = Regex("""^thread [^:]*: (?:\w+\.)*(\w+)""").find(line)?.groupValues?.get(1) ?: return ""
    return Regex("""^thread [^:]*""").find(line)?.value + ": " + kind
}

/**
 * What one row says under its title: what it is, when, whose, and where it is now. Both kinds read the same way,
 * so a crash file says its app version where a problem report says its agent.
 */
private fun listLine(r: ReportEntry, ticket: String?): String {
    // A crash file's headline is the app version it was written by; a problem report's is its agent.
    val state = r.issue?.let { "issue #$it" } ?: ticket ?: r.saved?.let { "saved on $it" } ?: "on this phone"
    return listOfNotNull(r.kind, writtenAt(r.at).ifBlank { null }, r.headline.ifBlank { null }, state).joinToString(" · ")
}

/** A report's time, from when it was written: a file's own time, or a kept report's last moment. */
private fun writtenAt(at: Long): String =
    if (at <= 0L) "" else java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(at))

/** Puts [text] on this phone's clipboard, as a share would read it. */
internal fun copyToClipboard(context: android.content.Context, text: String) {
    (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
        ?.setPrimaryClip(android.content.ClipData.newPlainText("report", text))
}
