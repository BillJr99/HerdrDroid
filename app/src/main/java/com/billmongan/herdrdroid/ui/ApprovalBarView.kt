package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginAct
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.plugins.pluginConfirmation
import com.billmongan.herdrdroid.questions.ASK_CODE_FIELD
import com.billmongan.herdrdroid.questions.AskAnswer
import com.billmongan.herdrdroid.questions.AskResult
import com.billmongan.herdrdroid.questions.AskRow
import com.billmongan.herdrdroid.questions.askConfirmWhy
import com.billmongan.herdrdroid.questions.inert

private val CODE = Regex("[0-9]{6}")

/** 2.2.33: what is marked in the list, sent with one tap, and what came of each. */
@Composable
internal fun ApprovalBarHost(vm: AppViewModel, asks: List<AskRow>) {
    val batch = vm.waiting.batch
    val picked = batch.picked(asks)
    // Plain memory, and gone when the app goes behind.
    val codes = remember(vm.inFront) { mutableStateMapOf<String, String>() }
    var asking by remember(vm.inFront) { mutableStateOf<List<AskAnswer>?>(null) }
    fun send(answers: List<AskAnswer>) { val given = codes.toMap(); codes.clear(); batch.send(answers, given) }
    ApprovalBar(picked, batch.results, needsCode = vm.waiting::needsCode, codes, batch.busy, onCode = { s, c -> codes[s] = c },
        onSend = { if (picked.any { it.approve && askConfirmWhy(it.row.item) != null }) asking = picked else send(picked) },
        onClose = { batch.results.clear() })
    asking?.let { a -> BatchConfirmDialog(a, vm.waiting::wholeOf, onConfirm = { asking = null; send(a) }, onDismiss = { asking = null }) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ApprovalBar(
    picked: List<AskAnswer>, results: List<AskResult>, needsCode: (String) -> Boolean, codes: Map<String, String>, busy: Boolean,
    onCode: (String, String) -> Unit, onSend: () -> Unit, onClose: () -> Unit,
) {
    if (picked.isEmpty() && results.isEmpty()) return
    val coded = picked.map { it.row.serverId to it.row.serverLabel }.distinct().filter { needsCode(it.first) }
    val ready = coded.all { CODE.matches(codes[it.first].orEmpty()) }
    Surface(color = Palette.Card, border = BorderStroke(1.dp, Palette.Line), shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        modifier = Modifier.fillMaxWidth().imePadding().testTag("ask-bar")) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (results.isNotEmpty() || coded.isNotEmpty()) Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                coded.forEach { (server, label) -> key(server) {
                    Text("$label: $ASK_CODE_FIELD", color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.polite().testTag("ask-need"))
                    CodeField(codes[server].orEmpty(), { onCode(server, it) }, enabled = !busy)
                } }
                Column(Modifier.polite(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    results.forEach { r -> key(r.row.key) {
                        Text("${r.row.agentName} · ${r.row.serverLabel}: ${r.row.item.summary.ifBlank { "Run a command" }}\n${r.text}", color = Palette.Ink, fontSize = 13.sp, modifier = Modifier.testTag("ask-result"))
                    } }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (picked.isNotEmpty()) Button(onClick = onSend, enabled = ready && !busy, modifier = Modifier.testTag("ask-send")) {
                    Text(if (busy) "Sending…" else "Send ${picked.size} ${if (picked.size == 1) "answer" else "answers"}")
                }
                if (results.isNotEmpty() && !busy) TextButton(onClick = onClose, modifier = Modifier.testTag("ask-results-close")
                    .semantics { contentDescription = "Close the results" }) { Text("Close") }
            }
        }
    }
}

/** The second look, when a marked Approve is not plainly undoable: every answer, exactly as it was marked. */
@Composable
internal fun BatchConfirmDialog(answers: List<AskAnswer>, wholeOf: (AskRow) -> String?, onConfirm: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.testTag("ask-confirm"),
    title = { Text(if (answers.size == 1) "Send this answer?" else "Send these ${answers.size} answers?") },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("An approved command may run once. Nothing is sent until you confirm.", color = Palette.Ink, fontSize = 14.sp)
            answers.forEach { a -> key(a.row.key) {
                Column(Modifier.testTag("ask-confirm-row")) {
                    Text("${if (a.approve) "Approve" else "Deny"} · ${a.row.agentName} · ${a.row.serverLabel}", color = Palette.Muted, fontSize = 12.sp)
                    Text(a.row.item.summary.ifBlank { "Run a command" }, color = Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    if (a.approve) askConfirmWhy(a.row.item)?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp) }
                    if (a.approve) Text(commandText(inert(wholeOf(a.row) ?: a.row.item.command)), color = Palette.Ink, fontSize = 12.5.sp, fontFamily = Fonts.Mono)
                }
            } }
        }
    },
    confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.testTag("ask-confirm-send")) { Text(if (answers.size == 1) "Send" else "Send ${answers.size}") } },
    dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("ask-confirm-cancel")) { Text("Cancel") } },
)

/** For a server with a queue and no Approvals plugin: one tap shows what would run, a second one installs it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ApprovalsOffer(vm: AppViewModel) {
    val plugin = AppPlugin.APPROVALS
    val checks = vm.pluginChecks
    val batch = vm.waiting.batch
    val queues = vm.servers.filter { vm.waiting.fresh(it.id) }
    val ids = queues.map { it.id }
    LaunchedEffect(ids) { ids.filter { checks.state(it, plugin) == PluginState.Checking }.forEach { checks.check(it) } }
    var installing by remember { mutableStateOf<String?>(null) }
    val offers = batch.offers()
    queues.forEach { s -> key(s.id) {
        val work = checks.work(s.id, plugin)
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            if (s in offers) {
                Text("${s.label} has an approval queue but not the Approvals plugin, which tells the app at once when a request comes.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("ask-offer"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { installing = s.id }, enabled = work?.running != true, modifier = Modifier.testTag("ask-offer-install")) { Text("Install") }
                    TextButton(onClick = { batch.decline(s.id) }, modifier = Modifier.testTag("ask-offer-no")) { Text("Not now") }
                }
            }
            if (work != null && (work.running || work.failed)) Text("Approvals plugin: ${work.text}", color = if (work.failed) Palette.Red else Palette.Blue, fontSize = 13.sp, modifier = Modifier.polite().testTag("ask-offer-work"))
        }
        if (installing == s.id) PluginConfirm("Install: ${plugin.label}", "Install",
            pluginConfirmation(plugin, PluginAct.INSTALL, checks.state(s.id, plugin), s.label, s.user, checks.bundled(plugin)),
            onConfirm = { installing = null; checks.run(s.id, plugin, PluginAct.INSTALL) }, onDismiss = { installing = null })
    } }
}
