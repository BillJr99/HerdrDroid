package com.billmongan.herdrdroid.ui

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.billmongan.herdrdroid.diag.BenchMark
import com.billmongan.herdrdroid.diag.benchChecks
import com.billmongan.herdrdroid.diag.benchReport
import kotlinx.coroutines.delay

/**
 * 2.2.20 (Bill, Dec 19 item 5): the phone bench mode under Settings, Diagnostics. Every release
 * acceptance case and the two 2.2.20 phone checks are listed as manual checks. Each starts Untested;
 * the user taps Pass or Fail and the app records how long the check took. The report is plain text
 * with secrets taken out, and it leaves the phone only when the user taps Share. The screen never
 * reads a pane, sends a key, runs a command or reaches the network.
 */
@Composable
internal fun BenchScreen(vm: AppViewModel, back: Screen, clock: () -> Long = { System.currentTimeMillis() }) {
    val context = LocalContext.current
    val marks = remember { mutableStateMapOf<String, BenchMark>() }
    val started = remember { mutableStateMapOf<String, Long>() }
    val seconds = remember { mutableStateMapOf<String, Long>() }
    var now by remember { mutableLongStateOf(clock()) }
    var note by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            now = clock()
            delay(1_000)
        }
    }
    val version = BuildConfig.VERSION_NAME
    val localSafe = remember(context) {
        (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }
    val count = { m: BenchMark -> benchChecks.count { (marks[it.id] ?: BenchMark.Untested) == m } }
    val total = seconds.values.sum()

    Column(Modifier.fillMaxSize().background(Palette.Ground)) {
        Surface(color = Palette.Card, border = BorderStroke(1.dp, Palette.Line)) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.screen = back }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Palette.Ink)
                }
                Text("Bench mode", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                "Manual phone checks for a release. Mark each check Untested, Pass or Fail, and Start the timer while " +
                    "you do it. The report is plain text with secrets taken out, and it goes only when you share it.",
                color = Palette.Muted, fontSize = 13.sp,
            )
            Text(
                "Build: $version · ${if (localSafe) "local safe build" else "release build"}",
                color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
            )
            Text(
                "Pass ${count(BenchMark.Pass)} · Fail ${count(BenchMark.Fail)} · Untested ${count(BenchMark.Untested)} · Time ${total}s",
                color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                modifier = Modifier.testTag("bench-summary"),
            )
            benchChecks.forEach { c -> key(c.id) {
                val mark = marks[c.id] ?: BenchMark.Untested
                val running = started[c.id]
                val shown = if (running != null) (now - running) / 1_000 else (seconds[c.id] ?: 0L)
                Surface(
                    shape = RoundedCornerShape(16.dp), color = Palette.Card,
                    border = BorderStroke(1.dp, Palette.Line), modifier = Modifier.fillMaxWidth().testTag("bench-${c.id}"),
                ) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${c.id} · ${c.title}", fontWeight = FontWeight.SemiBold, fontSize = 17.sp, color = Palette.Ink)
                        Text(
                            "Screen: ${c.screen}", color = Palette.Muted, fontSize = 13.sp,
                            modifier = Modifier.testTag("bench-${c.id}-screen"),
                        )
                        Text(c.steps, color = Palette.Ink, fontSize = 14.sp)
                        Text(
                            "Pass: ${c.pass}", color = Palette.Muted, fontSize = 13.sp,
                            modifier = Modifier.testTag("bench-${c.id}-pass"),
                        )
                        Text(
                            if (running != null) "Running: ${shown}s" else "Time: ${shown}s",
                            color = Palette.Blue, fontSize = 13.sp, modifier = Modifier.testTag("bench-${c.id}-time"),
                        )
                        Text(
                            "Mark: ${mark.word}", fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                            color = if (mark == BenchMark.Fail) Palette.Red else if (mark == BenchMark.Pass) Palette.Green else Palette.Ink,
                            modifier = Modifier.testTag("bench-${c.id}-mark"),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (running != null) {
                                OutlinedButton(onClick = {
                                    started[c.id]?.let { seconds[c.id] = (clock() - it) / 1_000 }
                                    started.remove(c.id)
                                }, modifier = Modifier.testTag("bench-${c.id}-stop")) { Text("Stop") }
                            } else {
                                OutlinedButton(
                                    onClick = { started[c.id] = clock() },
                                    modifier = Modifier.testTag("bench-${c.id}-start"),
                                ) { Text("Start") }
                            }
                            BenchMark.entries.forEach { m -> key(m.word) {
                                OutlinedButton(
                                    onClick = {
                                        marks[c.id] = if (mark == m) BenchMark.Untested else m
                                        started[c.id]?.let { seconds[c.id] = (clock() - it) / 1_000 }
                                        started.remove(c.id)
                                    },
                                    modifier = Modifier.testTag("bench-${c.id}-${m.word}").semantics {
                                        contentDescription = "Mark ${c.id} ${c.title} as ${m.word.lowercase()}"
                                    },
                                ) { Text(m.label) }
                            } }
                        }
                    }
                }
            } }
            OutlinedButton(
                onClick = {
                    val text = benchReport(version, localSafe, marks.toMap(), seconds.toMap())
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, text)
                    runCatching { context.startActivity(Intent.createChooser(send, "Share bench report")) }
                    note = "Bench report shared (${text.length} characters, secrets redacted)"
                },
                modifier = Modifier.fillMaxWidth().testTag("bench-share"),
            ) { Text("Share report") }
            note?.let { Text(it, color = Palette.Blue, fontSize = 13.sp) }
        }
    }
}
