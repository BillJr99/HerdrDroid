package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.PhoneReport
import kotlinx.coroutines.launch

/** Take one snapshot per action. Changes while the picker or confirmation is open cannot change its contents. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReportActions(
    vm: AppViewModel, server: String?, ticket: String? = null, tag: String = "file-coordinator",
    copy: Boolean = true, share: Boolean = true, enabled: Boolean = true, saved: () -> Unit = {},
    file: () -> PhoneReport,
) {
    val context = LocalContext.current
    val delivery = vm.crashDelivery
    val key = remember(server, ticket) { ticket ?: "export-" + java.util.UUID.randomUUID() }
    val targets = delivery.targets().filter { it.problem == null && (server == null || it.server == server) }
    var selected by remember(key) { mutableStateOf<String?>(null) }
    val target = targets.firstOrNull { it.server == selected } ?: targets.firstOrNull()
    var preview by remember(key) { mutableStateOf<PhoneReport?>(null) }
    var saving by remember { mutableStateOf<PhoneReport?>(null) }
    var result by remember(key) { mutableStateOf<String?>(null) }
    val save = rememberTextSave({ result = it; saving = null }) { saving?.text }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (copy) TextButton(onClick = { copyToClipboard(context, file().text); result = "Copied." }) { Text("Copy") }
        if (share) TextButton(enabled = enabled, onClick = {
            val f = file()
            shareBytes(context, f.text.toByteArray(), f.filename,
                if (f.filename.endsWith(".md")) "text/markdown" else "text/plain", open = false)
        }) { Text("Share") }
        TextButton(enabled = enabled, onClick = { val f = file(); saving = f; save(f.filename) }) { Text("Save to phone") }
        if (target != null) TextButton(onClick = { selected = target.server; preview = file() },
            enabled = enabled && delivery.canRequest(key), modifier = Modifier.testTag(tag)) { Text("Send to coordinator") }
    }
    result?.let { Text(it) }
    val status = delivery.status(key)
    if (status != null || target != null || ticket != null)
        Text(status ?: target?.let { "Goes to ${it.agent} on ${it.label}" } ?: "No coordinator is known.",
            modifier = Modifier.testTag(if (tag == "crash-coordinator") "crash-destination" else "report-destination"))
    if (delivery.canRequest(key)) targets.filter { it != target }.forEach { other ->
        androidx.compose.runtime.key(other.server) {
            TextButton(onClick = { selected = other.server }) { Text("Choose ${other.agent} on ${other.label}") }
        }
    }
    val f = preview ?: return
    if (target == null || target.server != selected || f.server != null && target.server != f.server) {
        LaunchedEffect(Unit) { preview = null }
        return
    }
    var comment by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val reviewed = f.preview(vm, comment)
    AlertDialog(onDismissRequest = { if (!busy) preview = null },
        title = { Text("Send to ${target.agent} on ${target.label}?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (f.kind == "diagnostics") Text("Only connection details and event times are included.")
                if (reviewed.limited) Text("Private or unknown pane. Only status and timing are included, plus your optional comment.")
                OutlinedTextField(comment, { comment = it.lineSequence().first().take(240) },
                    singleLine = true, label = { Text("Optional comment") })
                Text(reviewed.text, modifier = Modifier.testTag("report-preview"))
            }
        },
        confirmButton = {
            Button(enabled = !busy && reviewed.text.isNotBlank(), modifier = Modifier.testTag("confirm-report"),
                onClick = {
                    busy = true
                    scope.launch {
                        if (delivery.submit(key, target, reviewed)) saved()
                        else result = "Could not queue the report. Check the connection and try again."
                        preview = null
                        busy = false
                    }
                }) { Text("Send file") }
        },
        dismissButton = { TextButton(onClick = { preview = null }, enabled = !busy) { Text("Cancel") } })
}
