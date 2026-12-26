package com.billmongan.herdrdroid.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import com.billmongan.herdrdroid.AppViewModel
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.billmongan.herdrdroid.diag.CrashReport
import com.billmongan.herdrdroid.diag.PendingCrashReport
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
                // 2.3.6 slice 5: a copy of the report, before it is kept anywhere.
                IconButton(
                    onClick = { copyToClipboard(context, report.text); result = "Copied." },
                    modifier = Modifier.testTag("crash-copy"),
                ) { Icon(Icons.Filled.ContentCopy, contentDescription = "Copy report", tint = Palette.Muted) }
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

/**
 * 2.3.6 slice 5: the coordinator part of a report's actions, for a crash file and a problem report alike. [key] names
 * its ticket; [done] runs after a tap, when the caller closes its own dialog. The button is there even with no
 * coordinator: off, with the reason under it.
 */
@Composable
internal fun ReportCoordinatorActions(vm: AppViewModel, key: String, done: () -> Unit = {}) {
    val delivery = vm.crashDelivery
    val targets = delivery.targets()
    var selected by rememberSaveable(key) { mutableStateOf<String?>(null) }
    val target = targets.firstOrNull { it.server == selected } ?: targets.firstOrNull { it.problem == null } ?: targets.firstOrNull()
    val status = delivery.status(key)
    Button(
        onClick = { if (target != null) { delivery.request(key, target); done() } },
        enabled = delivery.canRequest(key) && target != null && target.problem == null,
        modifier = Modifier.fillMaxWidth().testTag("crash-coordinator"),
    ) { Text("Send to coordinator") }
    Said(status ?: target?.problem ?: if (target == null) "No coordinator is known."
        else "Goes to ${target.agent} on ${target.label}", "crash-destination")
    if (delivery.canRequest(key)) targets.filter { it != target && it.problem == null }.forEach { other ->
        key(other.server) {
            TextButton(onClick = { selected = other.server }, modifier = Modifier.fillMaxWidth()) {
                Text("Choose ${other.agent} on ${other.label}")
            }
        }
    }
}

/** The offer dialog's own button, so the start-of-run box reads as the list does. */
@Composable
private fun CoordinatorButton(vm: AppViewModel, report: PendingCrashReport, close: () -> Unit) =
    ReportCoordinatorActions(vm, report.name, close)

@Composable
private fun Said(line: String, tag: String) =
    Text(line, color = Palette.Blue, fontSize = 13.sp, modifier = Modifier.testTag(tag).semantics { liveRegion = LiveRegionMode.Polite })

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
