package com.billmongan.herdrdroid.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.core.content.FileProvider
import com.billmongan.herdrdroid.diag.CrashReport
import com.billmongan.herdrdroid.diag.PendingCrashReport
import java.io.File

/** On the next start after a crash or freeze, offers to send the report. One file per event. */
@Composable
fun CrashReportOffer(onPost: ((PendingCrashReport) -> Unit)? = null, onSave: SaveCrash? = null) {
    val context = LocalContext.current
    var pending by remember { mutableStateOf(CrashReport.pending(context)) }
    val first = pending.firstOrNull() ?: return
    key(first.name) { CrashReportDialog(first, onPost, onSave) { pending = pending - it } }
}

/** The same offer as a button in Settings, Diagnostics, while reports are pending. */
@Composable
fun ReportProblemRow(onPost: ((PendingCrashReport) -> Unit)? = null, onSave: SaveCrash? = null) {
    val context = LocalContext.current
    var pending by remember { mutableStateOf(CrashReport.pending(context)) }
    var open by remember { mutableStateOf(false) }
    // The launch offer may have deleted the file while this row was behind it.
    androidx.compose.runtime.LaunchedEffect(open) { if (!open) pending = CrashReport.pending(context) }
    if (pending.isEmpty()) return
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().testTag("report-problem")) {
        Text("Report a problem (${pending.size})")
    }
    if (open) CrashReportDialog(pending.first(), onPost, onSave, onPosting = { open = false }) { pending = pending - it; open = false }
}

/** Puts a report on the open server, then says what happened: the line to show, and whether it is confirmed there. */
typealias SaveCrash = (PendingCrashReport, (String, Boolean) -> Unit) -> Unit

/** The report is deleted only by Dismiss, or after a save or a post that was confirmed. */
@Composable
private fun CrashReportDialog(
    report: PendingCrashReport, onPost: ((PendingCrashReport) -> Unit)?, onSave: SaveCrash?,
    onPosting: ((PendingCrashReport) -> Unit)? = null, onDone: (PendingCrashReport) -> Unit,
) {
    val context = LocalContext.current
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { onDone(report) },
        title = { Text("Report a problem") },
        text = {
            Column {
                Text(
                    "HerdrDroid found a ${report.kind} report from last time. It holds the stack, the app version and the " +
                        "agent list, with secrets taken out. No screen text is included. It stays in Settings, " +
                        "Diagnostics until you dismiss it, or a save or a post is confirmed.",
                )
                result?.let { Text(it, modifier = Modifier.testTag("crash-result").semantics { liveRegion = LiveRegionMode.Polite }) }
            }
        },
        confirmButton = {
            if (saved) TextButton(onClick = { onDone(report) }) { Text("Close") }
            else {
                onSave?.let { save ->
                    TextButton(
                        enabled = !saving,
                        onClick = {
                            saving = true
                            result = "Saving…"
                            save(report) { line, there -> result = line; saved = there; saving = false }
                        },
                        modifier = Modifier.testTag("crash-save"),
                    ) { Text("Save on server") }
                }
                onPost?.let { post ->
                    TextButton(onClick = { post(report); (onPosting ?: onDone)(report) }, modifier = Modifier.testTag("crash-post")) { Text("Post to GitHub") }
                }
                TextButton(
                    onClick = { if (shareCrashReport(context, report)) onDone(report) },
                    modifier = Modifier.testTag("crash-send"),
                ) { Text("Send crash report") }
            }
        },
        dismissButton = {
            if (!saved) TextButton(
                onClick = { CrashReport.discard(report); onDone(report) },
                modifier = Modifier.testTag("crash-dismiss"),
            ) { Text("Dismiss") }
        },
    )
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
