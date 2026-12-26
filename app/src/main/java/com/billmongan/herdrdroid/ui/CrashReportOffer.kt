package com.billmongan.herdrdroid.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import com.billmongan.herdrdroid.AppViewModel
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.billmongan.herdrdroid.diag.CrashReport
import com.billmongan.herdrdroid.diag.PendingCrashReport
import com.billmongan.herdrdroid.diag.issueNumber
import java.io.File

/** Puts a report on the open server, then says what happened. */
typealias SaveCrash = (PendingCrashReport, (String, Boolean) -> Unit) -> Unit

/** On the next start after a crash or freeze, offers to send the report. Each report is offered once, and stays. */
@Composable
fun CrashReportOffer(onPost: ((PendingCrashReport) -> Unit)? = null, onSave: SaveCrash? = null, vm: AppViewModel? = null) {
    val context = LocalContext.current
    // By name, so a rotation keeps the box that is up although it is already marked as offered.
    var queue by rememberSaveable { mutableStateOf(ArrayList(CrashReport.unoffered(context).map { it.name })) }
    val name = queue.firstOrNull() ?: return
    val report = remember(name) { CrashReport.pending(context).firstOrNull { it.name == name } }
    val done = { queue = ArrayList(queue.drop(1)) }
    if (report == null) {
        LaunchedEffect(name) { done() }
        return
    }
    LaunchedEffect(name) { CrashReport.markOffered(report) }
    key(name) { CrashReportDialog(report, onPost, onSave, vm, done) }
}

@Composable
private fun CrashReportDialog(report: PendingCrashReport, onPost: ((PendingCrashReport) -> Unit)?, onSave: SaveCrash?, vm: AppViewModel?, onDone: () -> Unit) {
    val context = LocalContext.current
    var saving by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Report a problem") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "HerdrDroid found a ${report.kind} report from last time. It holds the stack, the app version, the " +
                        "agent list, the phone's memory and which pages were open, with secrets taken out. No screen text is included. It is kept in Diagnostics.",
                )
                result?.let { Said(it, "crash-result") }
                if (vm != null) CoordinatorButton(vm, report, onDone)
                onSave?.let { save ->
                    TextButton(
                        enabled = !saving,
                        onClick = {
                            saving = true
                            result = "Saving…"
                            save(report) { line, _ -> result = line; saving = false }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("crash-save"),
                    ) { Text("Save on server") }
                }
                onPost?.let { post ->
                    TextButton(onClick = { post(report); onDone() }, modifier = Modifier.fillMaxWidth().testTag("crash-post")) { Text("Post to GitHub") }
                }
                TextButton(
                    onClick = { if (shareCrashReport(context, report)) onDone() },
                    modifier = Modifier.fillMaxWidth().testTag("crash-send"),
                ) { Text("Send crash report") }
                TextButton(onClick = onDone, modifier = Modifier.fillMaxWidth().testTag("crash-dismiss")) { Text("Not now") }
            }
        },
        confirmButton = {},
    )
}

@Composable
private fun CoordinatorButton(vm: AppViewModel, report: PendingCrashReport, close: () -> Unit) {
    val delivery = vm.crashDelivery
    val targets = delivery.targets()
    var selected by rememberSaveable(report.name) { mutableStateOf<String?>(null) }
    val target = targets.firstOrNull { it.server == selected } ?: targets.firstOrNull { it.problem == null } ?: targets.firstOrNull()
    val status = delivery.status(report.name)
    Button(
        onClick = { if (target != null) { delivery.request(report, target); close() } },
        enabled = delivery.canRequest(report.name) && target != null && target.problem == null,
        modifier = Modifier.fillMaxWidth().testTag("crash-coordinator"),
    ) { Text("Send to coordinator") }
    Said(status ?: target?.problem ?: if (target == null) "No coordinator is known."
        else "Goes to ${target.agent} on ${target.label}", "crash-destination")
    if (delivery.canRequest(report.name)) targets.filter { it != target && it.problem == null }.forEach { other ->
        key(other.server) {
            TextButton(onClick = { selected = other.server }, modifier = Modifier.fillMaxWidth()) {
                Text("Choose ${other.agent} on ${other.label}")
            }
        }
    }
}

@Composable
private fun Said(line: String, tag: String) =
    Text(line, color = Palette.Blue, fontSize = 13.sp, modifier = Modifier.testTag(tag).semantics { liveRegion = LiveRegionMode.Polite })

/** A report's time, from its name, which holds the phone's own time when it was written. */
private fun written(report: PendingCrashReport): String =
    Regex("""(\d{4})(\d\d)(\d\d)-(\d\d)(\d\d)""").find(report.name)?.destructured
        ?.let { (year, month, day, hour, minute) -> "$year-$month-$day $hour:$minute" }.orEmpty()

/** The app version a report was written by, and the first line of its stack. */
private fun summary(text: String): Pair<String, String> {
    val lines = text.lines()
    val version = lines.firstOrNull { it.startsWith("app version: ") }?.removePrefix("app version: ") ?: "unknown version"
    return version to lines.dropWhile { it.isNotBlank() }.firstOrNull { it.isNotBlank() }.orEmpty().trim()
}

/** Diagnostics: every crash and freeze report on this phone. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CrashReportsRow(onPost: ((PendingCrashReport) -> Unit)? = null, onSave: SaveCrash? = null, vm: AppViewModel? = null) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var reports by remember { mutableStateOf(CrashReport.pending(context).asReversed()) }
    var listed by rememberSaveable { mutableStateOf(false) }
    var viewed by rememberSaveable { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<PendingCrashReport?>(null) }
    val save = rememberTextSave({ note = it }) { name -> reports.firstOrNull { "herdrdroid-${it.name}" == name }?.text }
    // A report written while this screen was up shows when the list is opened.
    OutlinedButton(onClick = { reports = CrashReport.pending(context).asReversed(); note = null; listed = true }, modifier = Modifier.fillMaxWidth().testTag("crash-reports")) {
        Text("Crash reports (${reports.size})")
    }
    if (reports.isEmpty()) Text("No crashes recorded", color = Palette.Muted, fontSize = 13.sp)
    if (listed) AlertDialog(
        onDismissRequest = { listed = false },
        title = { Text("Crash reports") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (reports.isEmpty()) "No crashes recorded" else "The newest ${CrashReport.MAX_FILES} are kept on this phone.",
                    color = Palette.Muted, fontSize = 13.sp)
                note?.let { Said(it, "crash-note") }
                reports.forEach { r ->
                    key(r.name) {
                        val (version, first) = remember(r) { summary(r.text) }
                        val issue = CrashReport.issue(r)?.let(::issueNumber)
                        HorizontalDivider(color = Palette.Line)
                        Text("${written(r)} · ${r.kind} · $version", color = Palette.Ink, fontSize = 14.sp)
                        Text(first, color = Palette.Muted, fontFamily = Fonts.Mono, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (vm != null) CoordinatorButton(vm, r) { listed = false }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            @Composable
                            fun act(label: String, onClick: () -> Unit) = TextButton(
                                onClick = onClick, modifier = Modifier.semantics { contentDescription = "$label report of ${written(r)}" },
                            ) { Text(label) }
                            act("View") { viewed = r.name }
                            act("Copy") { clipboard.setText(AnnotatedString(r.text)); note = "Copied." }
                            act("Save…") { save("herdrdroid-${r.name}") }
                            onSave?.let { put -> act("Save on server") { note = "Saving…"; put(r) { line, _ -> note = line } } }
                            if (issue != null) act("Open issue #$issue") { openWeb(context, CrashReport.issue(r).orEmpty()) }
                            else onPost?.let { post -> act("Post to GitHub") { post(r) } }
                            act("Delete") { deleting = r }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { listed = false }) { Text("Close") } },
    )
    reports.firstOrNull { it.name == viewed }?.let { r ->
        AlertDialog(
            onDismissRequest = { viewed = null },
            title = { Text("${r.kind} report, ${written(r)}") },
            text = {
                Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    Text(r.text, color = Palette.Ink, fontFamily = Fonts.Mono, fontSize = 12.sp, modifier = Modifier.testTag("crash-text"))
                }
            },
            confirmButton = { TextButton(onClick = { viewed = null }) { Text("Done") } },
        )
    }
    deleting?.let { r ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this report?") },
            text = { Text("It goes from this phone. A copy saved or shared elsewhere stays there.") },
            confirmButton = {
                TextButton(onClick = { deleting = null; CrashReport.discard(r); vm?.crashDelivery?.forget(r.name); reports = CrashReport.pending(context).asReversed() }) { Text("Delete report") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

internal fun shareCrashReport(context: Context, report: PendingCrashReport): Boolean {
    // The share sheet reads the attachment after this returns, so share a copy in the app's shared
    // cache. The report itself stays: nothing says whether the share worked.
    val shared = File(context.cacheDir, "shared").apply { mkdirs() }
    shared.listFiles()?.forEach { it.delete() }
    val copy = File(shared, report.file.name)
    // L2: a copy or a provider lookup that fails keeps the offer up.
    if (runCatching { report.file.copyTo(copy, overwrite = true) }.isFailure) return false
    val uri = runCatching { FileProvider.getUriForFile(context, context.packageName + ".files", copy) }.getOrElse { return false }
    val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val opened = runCatching { context.startActivity(Intent.createChooser(intent, "Send crash report")) }.isSuccess
    return opened
}
