package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.PhoneReport

import com.billmongan.herdrdroid.paneScreenExport
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.openIssue
import com.billmongan.herdrdroid.diag.PaneScreenExport
import com.billmongan.herdrdroid.diag.PaneScreenExports

/**
 * 2.2.7: Export pane screen, opened from the pane's menu. It reads the visible screen once, then
 * shows the file's size and a one-line warning; only Share hands the file to the share sheet.
 */
@Composable
internal fun PaneScreenExportHost(vm: AppViewModel, paneId: String, onDone: () -> Unit) {
    val context = LocalContext.current
    val server = remember(paneId) { vm.current?.id }
    var export by remember(paneId) { mutableStateOf<PaneScreenExport?>(null) }
    var problem by remember(paneId) { mutableStateOf<String?>(null) }
    LaunchedEffect(paneId) {
        try {
            export = vm.paneScreenExport(paneId) ?: run { problem = "Not connected, so the screen couldn't be read."; null }
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (e: Exception) {
            problem = "The screen couldn't be read: ${e.message ?: e.javaClass.simpleName}"
        }
    }
    PaneScreenExportDialog(
        export = export, problem = problem,
        onShare = { e -> shareBytes(context, e.bytes, e.fileName, "text/plain", open = false); onDone() },
        actions = { f -> ReportActions(vm, server, share = false) {
            PhoneReport("screen", f.text, server, paneId, filename = f.fileName)
        } },
        onCancel = onDone,
    )
}

/** The dialog itself: nothing leaves the phone unless Share is tapped. */
@Composable
internal fun PaneScreenExportDialog(
    export: PaneScreenExport?,
    problem: String?,
    onShare: (PaneScreenExport) -> Unit,
    onCancel: () -> Unit,
    actions: (@Composable (PaneScreenExport) -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        modifier = Modifier.semantics { contentDescription = "Export pane screen" },
        title = { Text("Export pane screen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when {
                    problem != null -> Text(problem, color = Palette.Ink)
                    export == null -> Text("Reading the screen…", color = Palette.Muted)
                    else -> {
                        actions?.invoke(export)
                        Text(export.fileName, color = Palette.Ink, fontSize = 13.sp)
                        Text("Size: ${PaneScreenExports.sizeLabel(export.size)}", color = Palette.Ink)
                        Text(PaneScreenExports.WARNING, color = Palette.OrangeInk, fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { export?.let(onShare) }, enabled = export != null && problem == null) { Text("Share") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

/** The drawer's report uses the selected server and a single connection for both reads. */
@Composable
internal fun ScreenFixtureDialog(vm: AppViewModel, session: AppViewModel.Session, onDone: () -> Unit) {
    val context = LocalContext.current
    var file by remember(session) { mutableStateOf<PaneScreenExport?>(null) }
    var failed by remember(session) { mutableStateOf(false) }
    LaunchedEffect(session) {
        try {
            val server = session.server
            val client = checkNotNull(vm.clientFor(server.id))
            val link = checkNotNull(client.connectionIdentity)
            val (_, capture) = client.readTerminalFrame(session.pane, link) { live ->
                val visible = client.readVisible(live.id, preserveGlyphs = false, expectedConnection = link)
                val recent = client.read(live.id, lines = 200, expectedConnection = link)
                com.billmongan.herdrdroid.diag.screenFixture(
                    live.agent, visible, recent, listOfNotNull(server.user, server.host, server.name, live.tabLabel),
                    System.currentTimeMillis(),
                )
            }
            file = capture
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    ScreenFixturePreview(file, failed, onDone, onShare = {
        shareBytes(context, it.bytes, it.fileName, "text/plain", open = false)
    }, actions = { file?.let { f ->
        ReportActions(vm, session.server.id, share = false) {
            PhoneReport("screen", f.text, session.server.id, session.pane.id, filename = f.fileName)
        }
    } }, onPost = { file?.let { vm.openIssue(session.server.id, session.pane, it.fileName, it.text) } })
}

/** The check before a report leaves the phone. [body] replaces the plain text where the report can be edited and saved. */
@Composable
internal fun ScreenFixturePreview(
    file: PaneScreenExport?, failed: Boolean, onDone: () -> Unit, onShare: (PaneScreenExport) -> Unit,
    onCopy: (() -> Unit)? = null, onSave: (() -> Unit)? = null, doneLabel: String = "Cancel",
    /** 2.3.2: opens the page before a public issue; [postLabel] names what a tap does. */
    actions: (@Composable () -> Unit)? = null,
    onPost: (() -> Unit)? = null, postLabel: String = "Post to GitHub", body: (@Composable () -> Unit)? = null,
) {
    FieldDialog(
        onDismissRequest = onDone,
        title = { Text("Report a problem") },
        text = {
            Text(if (body == null) "Check the attachment for personal details before sharing. Cancel if anything private remains."
                else "Check the report for personal details before you save or share it.")
            actions?.invoke()
            if (body != null) body() else {
                Text(file?.fileName ?: if (failed) "Could not read this session." else "Reading the screen…")
                file?.let { Text(it.text) }
            }
        },
        confirmButton = {
            onSave?.let { TextButton(onClick = it) { Text("Save") } }
            onPost?.let { TextButton(onClick = it, enabled = file != null) { Text(postLabel) } }
            onCopy?.let {
                TextButton(onClick = it, modifier = Modifier.testTag("report-copy")) { Text("Copy") }
            }
            TextButton(enabled = file != null, onClick = {
                file?.let(onShare)
                if (body == null) onDone()
            }) { Text("Share report") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(doneLabel) } },
    )
}
