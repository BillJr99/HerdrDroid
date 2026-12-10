package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen

/**
 * 2.2.15 (Bill, 2026-12-04: "Debug bundle menus can go to settings screen with diagnostics instead"): the per-agent
 * debug tools that were in the Chat view's top-right menu, now in Settings, Diagnostics. The agent is the one Settings
 * was opened from (any other on this server can be picked). Each tool works as before:
 *  - Copy debug bundle: [AppViewModel.debugBundle] (secrets redacted) to this phone's clipboard only;
 *  - Share debug bundle: the same text to Android's share sheet (ACTION_SEND, text/plain, a chooser);
 *  - File bug report: the same bundle, scrubbed, as a Board card through the app's card-creating path;
 *  - Export pane screen…: read fresh, shared only from its dialog (PaneScreenExportDialog.kt);
 *  - Pane reads…: the reads kept on this phone (PaneReadPanel.kt).
 */
@Composable
internal fun PaneDiagnostics(vm: AppViewModel, back: Screen) {
    val context = LocalContext.current
    val from = (back as? Screen.Agent)?.paneId
    var chosen by remember { mutableStateOf(from) }
    var picking by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var reads by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val panes = vm.panes
    // The pane Settings came from stays offered even when this server's list doesn't hold it (yet).
    val ids = (listOfNotNull(from) + panes.map { it.id }).distinct()
    val paneId = chosen?.takeIf { it in ids } ?: ids.firstOrNull()
    fun label(id: String) = vm.pane(id)?.let { p -> listOf(sessionName(p), p.folder).filter { it.isNotBlank() }.joinToString(" · ") } ?: id

    Text("Agent debug tools", color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    Text(
        "One agent's state for a bug report. The debug bundle has the parser's decision, the chat's cursor, this agent's " +
            "log lines and its last screen, with secrets taken out. It goes only to this phone's clipboard or share sheet.",
        color = Palette.Muted, fontSize = 13.sp,
    )
    if (paneId == null) {
        Text("No agent to report on. Open an agent, then come back here.", color = Palette.Muted, fontSize = 13.sp)
    } else androidx.compose.foundation.layout.Box {
        OutlinedButton(
            onClick = { picking = true },
            modifier = Modifier.fillMaxWidth().testTag("diag-agent").semantics { contentDescription = "Agent for debug tools: ${label(paneId)}" },
        ) { Text("Agent: ${label(paneId)}  ▾", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        DropdownMenu(expanded = picking, onDismissRequest = { picking = false }) {
            ids.forEach { id ->
                DropdownMenuItem(text = { Text((if (id == paneId) "✓ " else "") + label(id), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = { picking = false; chosen = id; note = null })
            }
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(enabled = paneId != null, modifier = Modifier.fillMaxWidth(), onClick = {
            val id = paneId ?: return@OutlinedButton
            val text = vm.debugBundle(id)
            runCatching {
                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("HerdrDroid debug bundle", text))
            }
            note = "Debug bundle copied (${text.length} characters, secrets redacted)"
        }) { Text("Copy debug bundle") }
        OutlinedButton(enabled = paneId != null, modifier = Modifier.fillMaxWidth(), onClick = {
            val id = paneId ?: return@OutlinedButton
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                .putExtra(android.content.Intent.EXTRA_TEXT, vm.debugBundle(id))
            runCatching { context.startActivity(android.content.Intent.createChooser(send, "Share debug bundle")) }
        }) { Text("Share debug bundle") }
        OutlinedButton(enabled = paneId != null, modifier = Modifier.fillMaxWidth(), onClick = {
            val id = paneId ?: return@OutlinedButton
            note = vm.fileBugReport(id) ?: "No board is ready. Open the Board and set one up, then file the report."
        }) { Text("File bug report") }
        OutlinedButton(enabled = paneId != null, modifier = Modifier.fillMaxWidth(), onClick = { exporting = true }) { Text("Export pane screen…") }
        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { reads = true }) { Text("Pane reads…") }
    }
    note?.let { Text(it, color = Palette.Blue, fontSize = 13.sp) }
    if (exporting && paneId != null) PaneScreenExportHost(vm, paneId) { exporting = false }
    if (reads) PaneReadsDialog(vm) { reads = false }
    Text("Connection log", color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
}
