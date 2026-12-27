package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.PhoneReport

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.BuildConfig
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.diag.BenchCheck
import com.billmongan.herdrdroid.diag.BenchFailure
import com.billmongan.herdrdroid.diag.BenchMark
import com.billmongan.herdrdroid.diag.benchChecks
import com.billmongan.herdrdroid.diag.benchReport
import com.billmongan.herdrdroid.diag.runSafeBenchDiagnostics
import com.billmongan.herdrdroid.diag.safeBenchEvidence

internal data class BenchRunState(
    val mark: BenchMark = BenchMark.Unrun,
    val seconds: Long = 0L,
    val startedAt: Long? = null,
    val evidence: String = "",
)

/**
 * Phone bench mode (2.2.20, hd2220-bench-report): preloaded release-acceptance/manual checks plus safe
 * automated diagnostics. No pane reads, no commands, no approvals, no network. Report is redacted and
 * leaves the phone only when the user shares or sends it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BenchScreen(
    vm: AppViewModel,
    back: Screen,
    clock: () -> Long = { System.currentTimeMillis() },
    server: String? = null,
) {
    val context = LocalContext.current
    val state = rememberSaveable(saver = benchStateSaver()) {
        androidx.compose.runtime.mutableStateMapOf<String, BenchRunState>().also { map -> benchChecks.forEach { map[it.id] = BenchRunState() } }
    }
    var elapsed by rememberSaveable { mutableLongStateOf(0L) }
    var running by rememberSaveable { mutableStateOf(false) }
    var runStartedAt by remember { mutableStateOf<Long?>(null) }
    var note by rememberSaveable { mutableStateOf("Pending checks are preloaded. Run safe diagnostics, then complete manual checks.") }

    fun finishRun() {
        val started = runStartedAt ?: return
        elapsed += ((clock() - started) / 1000L).coerceAtLeast(0L)
        runStartedAt = null
        running = false
    }

    fun setMark(id: String, mark: BenchMark, evidence: String? = null) {
        val current = state[id] ?: BenchRunState()
        val now = clock()
        val recorded = current.startedAt?.let { ((now - it) / 1000L).coerceAtLeast(0L) } ?: current.seconds
        val next = if (current.mark == mark) BenchMark.Unrun else mark
        state[id] = current.copy(
            mark = next,
            seconds = recorded,
            startedAt = null,
            evidence = when {
                evidence != null -> safeBenchEvidence(evidence)
                next == BenchMark.Unrun -> ""
                else -> current.evidence
            },
        )
    }

    fun startCase(id: String) {
        val current = state[id] ?: BenchRunState()
        if (current.startedAt != null) return
        state[id] = current.copy(startedAt = clock(), evidence = current.evidence.ifBlank { "manual check started" })
        note = "Manual check started. Mark Pass, Fail, or Unavailable when done."
    }

    fun runBench() {
        if (running) return
        running = true
        runStartedAt = clock()
        val result = runSafeBenchDiagnostics { BuildConfig.VERSION_NAME }
        for ((id, mark) in result.marks) {
            val current = state[id] ?: BenchRunState()
            val check = benchChecks.firstOrNull { it.id == id }
            // Never overwrite a manual result; automated diagnostics refresh on every run.
            if (check?.manual == true && (current.mark == BenchMark.Passed || current.mark == BenchMark.Failed || current.mark == BenchMark.Unavailable)) continue
            state[id] = current.copy(mark = mark, evidence = safeBenchEvidence(result.evidence[id].orEmpty()), startedAt = null)
        }
        // Manual pending checks remain Unrun unless user records them.
        for (c in benchChecks) {
            val current = state[c.id] ?: BenchRunState()
            if (current.mark == BenchMark.Unrun && c.manual) {
                state[c.id] = current.copy(evidence = current.evidence.ifBlank { "manual check pending" })
            }
        }
        finishRun()
        note = "Safe diagnostics finished. No pane reads, commands, approvals, or network actions were run."
    }

    fun reportText(): String {
        val marks = benchChecks.associate { it.id to (state[it.id]?.mark ?: BenchMark.Unrun) }
        val seconds = benchChecks.associate { it.id to (state[it.id]?.seconds ?: 0L) }
        val evidence = benchChecks.associate { it.id to (state[it.id]?.evidence.orEmpty()) }
        val totalElapsed = elapsed + ((runStartedAt?.let { ((clock() - it) / 1000L).coerceAtLeast(0L) }) ?: 0L)
        return benchReport(BuildConfig.VERSION_NAME, BuildConfig.DEBUG, marks, seconds, evidence, totalElapsed)
    }

    fun shareReport() {
        val report = reportText()
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "HerdrDroid bench report ${BuildConfig.VERSION_NAME}")
            putExtra(Intent.EXTRA_TEXT, report)
        }
        context.startActivity(Intent.createChooser(send, "Share bench report"))
    }

    val pass = benchChecks.count { (state[it.id]?.mark ?: BenchMark.Unrun) == BenchMark.Passed }
    val fail = benchChecks.count { (state[it.id]?.mark ?: BenchMark.Unrun) == BenchMark.Failed }
    val unavailable = benchChecks.count { (state[it.id]?.mark ?: BenchMark.Unrun) == BenchMark.Unavailable }
    val unrun = benchChecks.count { (state[it.id]?.mark ?: BenchMark.Unrun) == BenchMark.Unrun }
    val totalSeconds = benchChecks.sumOf { (state[it.id]?.seconds ?: 0L) }

    Column(Modifier.fillMaxSize().background(Palette.Ground).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.screen = back }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Palette.Ink) }
            Text("Bench mode", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)
        }
        ScreenToast()
        // 2.3.5: all of it scrolls. In the largest letters what stands above the checks filled the screen, and no check could be reached.
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Pending release checks are preloaded. Safe diagnostics run only local checks. Manual checks need device interaction; the app never drives approvals/commands and never sends data by itself.", color = Palette.Muted, fontSize = 14.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = ::runBench, enabled = !running, modifier = Modifier.testTag("bench-run")) { Text(if (running) "Running..." else "Run bench tests") }
                OutlinedButton(onClick = ::shareReport, modifier = Modifier.testTag("bench-share")) { Text("Share report") }
            }
            ReportActions(vm, server, share = false) { PhoneReport("bench", reportText(), server) }
            Text("Build: ${if (BuildConfig.DEBUG) "local safe build" else "release build"} ${BuildConfig.VERSION_NAME}", color = Palette.Muted, fontSize = 13.sp)
            Text(note, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("bench-note"))
            Text("Pass $pass · Fail $fail · Unavailable $unavailable · Unrun $unrun · Time ${totalSeconds}s · Elapsed ${elapsed}s", color = Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("bench-summary"))
            for (c in benchChecks) {
                val s = state[c.id] ?: BenchRunState()
                key(c.id) {
                    BenchCaseRow(
                        c, s,
                        onStart = { startCase(c.id) },
                        onMark = { mark, ev -> setMark(c.id, mark, ev) },
                        onFile = if (s.mark == BenchMark.Failed && server != null) {
                            { vm.fileBenchCheck(server, c, s.seconds, s.evidence) }
                        } else null,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BenchCaseRow(
    c: BenchCheck,
    s: BenchRunState,
    onStart: () -> Unit,
    onMark: (BenchMark, String?) -> Unit,
    onFile: (() -> Unit)? = null,
) {
    val border = when (s.mark) {
        BenchMark.Passed -> Palette.Green
        BenchMark.Failed -> Palette.OrangeInk
        BenchMark.Unavailable -> Palette.Orange
        BenchMark.Unrun -> Palette.Line
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Palette.Card,
        border = BorderStroke(1.dp, border),
        modifier = Modifier.fillMaxWidth().testTag("bench-${c.id}"),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${c.id} ${c.title}", color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text("Screen: ${c.screen}", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("bench-${c.id}-screen"))
            Text("Steps: ${c.steps}", color = Palette.Ink, fontSize = 13.sp)
            Text("Pass: ${c.pass}", color = Palette.Ink, fontSize = 13.sp, modifier = Modifier.testTag("bench-${c.id}-pass"))
            Text("Mark: ${s.mark.word}", color = Palette.Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("bench-${c.id}-mark"))
            Text("Time: ${s.seconds}s", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("bench-${c.id}-time"))
            val evidence = s.evidence.ifBlank {
                when {
                    c.manual && s.mark == BenchMark.Unrun -> "manual check pending"
                    s.mark == BenchMark.Unrun -> "not run"
                    else -> ""
                }
            }
            if (evidence.isNotBlank()) Text("Evidence: $evidence", color = Palette.Muted, fontSize = 12.sp, modifier = Modifier.testTag("bench-${c.id}-evidence"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (c.manual) {
                    OutlinedButton(onClick = onStart, modifier = Modifier.testTag("bench-${c.id}-start")) { Text(if (s.startedAt == null) "Start" else "Started") }
                }
                if (onFile != null) {
                    OutlinedButton(onClick = onFile, modifier = Modifier.testTag("bench-${c.id}-file")) { Text("File card") }
                }
                MarkButton(c, "Pass", BenchMark.Passed, s.mark == BenchMark.Passed) { onMark(BenchMark.Passed, "manual pass") }
                MarkButton(c, "Fail", BenchMark.Failed, s.mark == BenchMark.Failed) { onMark(BenchMark.Failed, "manual fail") }
                MarkButton(c, "Unavailable", BenchMark.Unavailable, s.mark == BenchMark.Unavailable) { onMark(BenchMark.Unavailable, "unavailable on this device/build") }
            }
        }
    }
}

@Composable
private fun MarkButton(c: BenchCheck, label: String, mark: BenchMark, selected: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        border = BorderStroke(1.dp, if (selected) Palette.Blue else Palette.Line),
        modifier = Modifier.testTag("bench-${c.id}-${mark.word}").semantics { contentDescription = "Mark ${c.id} ${c.title} as ${label.lowercase()}" },
    ) { Text(label, color = if (selected) Palette.Blue else Palette.Ink) }
}

/**
 * 2.2.20 (hd2220-bench-filing): a shared bench report offers its failed rows as Board card drafts.
 * The user picks a server and a case; the existing editor opens prefilled and only Save files it.
 */
@Composable
internal fun BenchShareDialog(
    failures: List<BenchFailure>,
    servers: List<Pair<String, String>>,
    onFile: (String, BenchFailure) -> Unit,
    onDismiss: () -> Unit,
) {
    var server by remember { mutableStateOf(servers.firstOrNull()?.first) }
    var picking by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("File ${failures.size} failed bench case${if (failures.size == 1) "" else "s"}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (servers.size > 1) {
                    TextButton(onClick = { picking = true }, modifier = Modifier.testTag("bench-share-server")) {
                        Text("Server: " + (servers.firstOrNull { it.first == server }?.second ?: "Choose"))
                    }
                    DropdownMenu(expanded = picking, onDismissRequest = { picking = false }) {
                        servers.forEach { (id, label) ->
                            key(id) {
                                DropdownMenuItem(text = { Text(label) }, onClick = { server = id; picking = false })
                            }
                        }
                    }
                }
                failures.forEach { failure ->
                    key(failure.source, failure.section, failure.id) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "${failure.source} ${failure.id} ${failure.evidence}",
                                Modifier.weight(1f), color = Palette.Ink, fontSize = 13.sp,
                            )
                            TextButton(
                                onClick = { server?.let { onFile(it, failure) } },
                                enabled = server != null,
                                modifier = Modifier.testTag("bench-share-file-${failure.source}-${failure.section}-${failure.id}"),
                            ) { Text("File") }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

internal fun benchStateSaver(): androidx.compose.runtime.saveable.Saver<androidx.compose.runtime.snapshots.SnapshotStateMap<String, BenchRunState>, ArrayList<String>> =
    androidx.compose.runtime.saveable.Saver(
        save = { map ->
            ArrayList(map.entries.map { (id, s) ->
                listOf(id, s.mark.name, s.seconds.toString(), s.startedAt?.toString() ?: "", s.evidence.replace("|", "/")).joinToString("|")
            })
        },
        restore = { list ->
            androidx.compose.runtime.mutableStateMapOf<String, BenchRunState>().also { map ->
                benchChecks.forEach { map[it.id] = BenchRunState() }
                for (row in list) {
                    val parts = row.split("|", limit = 5)
                    if (parts.size < 5) continue
                    val id = parts[0]
                    val mark = runCatching { BenchMark.valueOf(parts[1]) }.getOrDefault(BenchMark.Unrun)
                    val seconds = parts[2].toLongOrNull() ?: 0L
                    val startedAt = parts[3].toLongOrNull()
                    val evidence = parts[4]
                    if (id in map) map[id] = BenchRunState(mark, seconds, startedAt, evidence)
                }
            }
        },
    )
