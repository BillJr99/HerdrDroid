package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.billmongan.herdrdroid.questions.ShellAsk
import com.billmongan.herdrdroid.questions.ShellRun

internal const val RUNS_AS_YOU = "Runs as you, outside the agent."

/** 2.2.33: the whole of what "Run in my shell" would run, before it runs. Run waits until the end was on screen. */
@Composable
internal fun ShellConfirm(ask: ShellAsk, onRun: () -> Unit, onCancel: () -> Unit) {
    val scroll = rememberScrollState()
    var seen by remember(ask) { mutableStateOf(false) }
    if (scroll.maxValue != Int.MAX_VALUE && !scroll.canScrollForward) LaunchedEffect(ask) { seen = true }
    AlertDialog(onDismissRequest = onCancel, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("Run in my shell?") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(scroll).testTag("shell-confirm"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ask.note?.let { Text(it, color = Palette.OrangeInk, fontWeight = FontWeight.SemiBold) }
                Text(RUNS_AS_YOU, fontWeight = FontWeight.SemiBold)
                Text("Server ${ask.server} · folder ${ask.card.pane.cwd}", fontSize = 13.sp)
                if (ask.steps.size > 1) Text("One at a time, each in a new shell: a cd does not carry to the next. They stop at the first that fails.", fontSize = 13.sp)
                for (step in ask.steps) {
                    Text(commandText(step.command), color = Palette.Ink, fontSize = 13.sp, fontFamily = Fonts.Mono)
                    com.billmongan.herdrdroid.herdr.BangCommands.warning(step.content ?: step.command)?.let {
                        Text(it, color = Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    step.content?.let {
                        Text("What ${step.file?.path} holds. Exactly this runs:", color = Palette.Muted, fontSize = 13.sp)
                        Text(it, color = Palette.Ink, fontSize = 12.sp, fontFamily = Fonts.Mono, modifier = Modifier.testTag("shell-file"))
                    }
                    if (step.cut) Text("The file is longer than this, so it can't be run from here.", color = Palette.OrangeInk, fontSize = 13.sp)
                }
                Text("Other files and programs that these call are not shown.", color = Palette.Muted, fontSize = 13.sp)
            }
        },
        confirmButton = { Button(onClick = onRun, enabled = seen && !ask.cut, modifier = Modifier.testTag("shell-run")) { Text("Run") } },
        dismissButton = { TextButton(onClick = onCancel, modifier = Modifier.testTag("shell-cancel")) { Text("Cancel") } })
}

/** How the run stands, and what it printed. */
@Composable
internal fun ShellResult(run: ShellRun, onCopy: (String) -> Unit) {
    Text(run.line, fontSize = 13.sp, color = if (run.running) Palette.Muted else Palette.Ink, modifier = Modifier.testTag("shell-state"))
    if (run.output.isBlank()) return
    Column(Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
        Text(run.output, color = Palette.Ink, fontSize = 12.sp, fontFamily = Fonts.Mono, modifier = Modifier.testTag("shell-output"))
    }
    TextButton(onClick = { onCopy(run.output) }) { Text("Copy output") }
}
