package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.PhoneReport

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.questions.QuestionStage

/** hd-waiting-speed-1231: one question-read stage time for Diagnostics, with no question text. */
internal fun stageLine(stage: QuestionStage): String =
    "${stage.paneId} · ${stage.readyMs / 1000}.${(stage.readyMs % 1000) / 100} s · " +
        if (stage.viaStream) "streamed screen" else "pane read"

/**
 * 2.2.15 (the user, 2026-12-04: "Debug bundle menus can go to settings screen with diagnostics instead"): the per-agent
 * debug tools that were in the Chat view's top-right menu, now in Diagnostics. The agent is the one Settings
 * was opened from (any other on this server can be picked). Each tool works as before:
 *  - Copy debug bundle: [AppViewModel.debugBundle] (secrets redacted) to this phone's clipboard only;
 *  - Share debug bundle: the same text to Android's share sheet (ACTION_SEND, text/plain, a chooser);
 *  - Export pane screen…: read fresh, shared only from its dialog (PaneScreenExportDialog.kt);
 *  - Pane reads…: the reads kept on this phone (PaneReadPanel.kt).
 */
@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
internal fun PaneDiagnostics(vm: AppViewModel, back: Screen) {
    val context = LocalContext.current
    val from = back.agentBehind()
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

    SettingNoteInfo("One agent's state for a bug report, with secrets taken out.",
        "The debug bundle has the parser's decision, the chat's cursor, this agent's " +
        "log lines and its last screen, with secrets taken out. Check the preview before sending it to the coordinator.", "agent debug tools")
    if (paneId == null) {
        Text("No agent to report on. Open an agent, then come back here.", color = Palette.Muted, fontSize = 13.sp)
    } else androidx.compose.foundation.layout.Box {
        OutlinedButton(
            onClick = { picking = true },
            modifier = Modifier.fillMaxWidth().testTag("diag-agent").semantics { contentDescription = "Agent for debug tools: ${label(paneId)}" },
        ) { Text("Agent: ${label(paneId)}  ▾", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        DropdownMenu(expanded = picking, onDismissRequest = { picking = false }) {
            rememberSteadyRows(ids, id = { it }).forEach { (id, here) -> androidx.compose.runtime.key(id) {
                DropdownMenuItem(text = { Text((if (id == paneId) "✓ " else "") + label(id), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    enabled = here, onClick = { picking = false; chosen = id; note = null })
            } }
        }
    }
    // 2.3.5 (the tour): Copy and Share side by side; the rest opens under one More tools line.
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        maxItemsInEachRow = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f) 1 else 2) {
        OutlinedButton(enabled = paneId != null, modifier = Modifier.weight(1f), onClick = {
            val id = paneId ?: return@OutlinedButton
            val text = vm.debugBundle(id)
            runCatching {
                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("HerdrDroid debug bundle", text))
            }
            note = "Debug bundle copied (${text.length} characters, secrets redacted)"
        }) { Text("Copy bundle") }
        OutlinedButton(enabled = paneId != null, modifier = Modifier.weight(1f), onClick = {
            val id = paneId ?: return@OutlinedButton
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                .putExtra(android.content.Intent.EXTRA_TEXT, vm.debugBundle(id))
            runCatching { context.startActivity(android.content.Intent.createChooser(send, "Share debug bundle")) }
        }) { Text("Share bundle") }
    }
    if (paneId != null) ReportActions(vm, vm.current?.id, copy = false, share = false) {
        PhoneReport("debug", vm.debugBundle(paneId), vm.current?.id, paneId)
    }
    var tools by rememberSaveable { mutableStateOf(false) }
    androidx.compose.material3.TextButton(
        onClick = { tools = !tools },
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = if (tools) "Hide more tools" else "More tools" },
    ) { Text(if (tools) "Hide tools" else "More tools", color = Palette.Blue, fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold) }
    if (tools) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(enabled = paneId != null, modifier = Modifier.fillMaxWidth(), onClick = { exporting = true }) { Text("Export pane screen…") }
        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { reads = true }) { Text("Pane reads…") }
        // hd-waiting-speed-1231: how long each question took to become readable, so a complaint has numbers.
        val stages = vm.questionsFeed.stages()
        if (stages.isNotEmpty()) {
            Text("Question read stages", color = Palette.Muted, fontSize = 12.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
            stages.takeLast(8).forEach { Text(stageLine(it), color = Palette.Muted, fontSize = 12.sp) }
        }
    }
    note?.let { Text(it, color = Palette.Blue, fontSize = 13.sp) }
    if (exporting && paneId != null) PaneScreenExportHost(vm, paneId) { exporting = false }
    if (reads) PaneReadsDialog(vm) { reads = false }
}
