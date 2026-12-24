package com.billmongan.herdrdroid.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.core.content.FileProvider
import com.billmongan.herdrdroid.diag.CrashReport
import com.billmongan.herdrdroid.diag.PendingCrashReport
import java.io.File

/**
 * On the next start after a crash or freeze, offers to send the report. One file per event; the
 * report is deleted after Send or Dismiss. Back only puts the offer away.
 */
@Composable
fun CrashReportOffer() {
    val context = LocalContext.current
    var pending by remember { mutableStateOf(CrashReport.pending(context)) }
    val first = pending.firstOrNull() ?: return
    CrashReportDialog(first) { pending = pending - it }
}

/** The same offer as a button in Settings, Diagnostics, while reports are pending. */
@Composable
fun ReportProblemRow() {
    val context = LocalContext.current
    var pending by remember { mutableStateOf(CrashReport.pending(context)) }
    var open by remember { mutableStateOf(false) }
    // The launch offer may have deleted the file while this row was behind it.
    androidx.compose.runtime.LaunchedEffect(open) { if (!open) pending = CrashReport.pending(context) }
    if (pending.isEmpty()) return
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().testTag("report-problem")) {
        Text("Report a problem (${pending.size})")
    }
    if (open) CrashReportDialog(pending.first()) { pending = pending - it; open = false }
}

@Composable
private fun CrashReportDialog(report: PendingCrashReport, onDone: (PendingCrashReport) -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        // 2.3.2: Back or a tap beside it keeps the report for Settings; only the buttons delete it.
        onDismissRequest = { onDone(report) },
        title = { Text("Report a problem") },
        text = {
            Text(
                "HerdrDroid found a ${report.kind} report from last time. Send it? It holds the stack, the app " +
                    "version, the agent list, the phone's memory and which pages were open, with secrets taken out. No screen text is included.",
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (shareCrashReport(context, report)) { CrashReport.discard(report); onDone(report) } },
                modifier = Modifier.testTag("crash-send"),
            ) { Text("Send crash report") }
        },
        dismissButton = {
            TextButton(
                onClick = { CrashReport.discard(report); onDone(report) },
                modifier = Modifier.testTag("crash-dismiss"),
            ) { Text("Dismiss") }
        },
    )
}

internal fun shareCrashReport(context: Context, report: PendingCrashReport): Boolean {
    // The share sheet reads the attachment after this returns, so share a copy in the app's shared
    // cache and delete the report itself now (one file per event, deleted after send).
    val shared = File(context.cacheDir, "shared").apply { mkdirs() }
    shared.listFiles()?.forEach { it.delete() }
    val copy = File(shared, report.file.name)
    // L2: a copy or a provider lookup that fails keeps the report for the next start.
    if (runCatching { report.file.copyTo(copy, overwrite = true) }.isFailure) return false
    val uri = runCatching { FileProvider.getUriForFile(context, context.packageName + ".files", copy) }.getOrElse { return false }
    val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val opened = runCatching { context.startActivity(Intent.createChooser(intent, "Send crash report")) }.isSuccess
    return opened
}
