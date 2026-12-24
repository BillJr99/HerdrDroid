package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.questions.ShellAsk
import com.billmongan.herdrdroid.questions.ShellPart
import com.billmongan.herdrdroid.questions.ShellRun
import com.billmongan.herdrdroid.questions.marked
import com.billmongan.herdrdroid.questions.sixDigits

internal const val RUNS_AS_YOU = "Runs with your own login, outside the agent and its rules."

/**
 * 2.3.0: the whole of what "Run as me" would run and, under it, the place for the code: nothing is cut, and the code comes
 * after the last line. The typed code, [code], is in memory only; [onRun] gets it once.
 */
@Composable
internal fun ShellConfirm(ask: ShellAsk, onRun: (String) -> Unit, onCancel: () -> Unit,
                          code: MutableState<String> = remember(ask) { mutableStateOf("") }) {
    var typed by code
    fun send() { if (sixDigits(typed)) { val now = typed; typed = ""; onRun(now) } }
    KeepOffScreenshots()
    FieldDialog(onDismissRequest = onCancel, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn, dismissOnClickOutside = false),
        modifier = Modifier.semantics { contentDescription = "Run as me" },
        title = { Text("Run as me?") },
        text = {
            Column(Modifier.fillMaxWidth().testTag("shell-confirm"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ask.note?.let { Text(it, color = Palette.OrangeInk, fontWeight = FontWeight.SemiBold, modifier = Modifier.polite().testTag("shell-note")) }
                Text("${ask.card.agentName} proposed this, not you. ${ask.card.source}", fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("shell-by"))
                Text(RUNS_AS_YOU, fontSize = 13.sp)
                Text("Server ${ask.server} · login ${ask.login} · folder ${marked(ask.card.pane.cwd)}", fontSize = 13.sp, modifier = Modifier.testTag("shell-where"))
                if (ask.steps.size > 1) Text("${ask.steps.size} commands, one at a time, each in a new shell: a cd does not carry to the next. They stop at the first that fails.", fontSize = 13.sp)
                for (step in ask.steps) {
                    if (ask.steps.size > 1) Text("Command ${step.index + 1}", color = Palette.Muted, fontSize = 13.sp)
                    Text(commandText(marked(step.command)), color = Palette.Ink, fontSize = 13.sp, fontFamily = Fonts.Mono, modifier = Modifier.testTag("shell-command"))
                    BangCommands.warning(step.content ?: step.command)?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                    step.content?.let {
                        Text("What ${step.file?.path} holds. Exactly this runs:", color = Palette.Muted, fontSize = 13.sp)
                        Text(it, color = Palette.Ink, fontSize = 12.sp, fontFamily = Fonts.Mono, modifier = Modifier.testTag("shell-file"))
                    }
                }
                if (ask.odd.isNotEmpty()) {
                    Text("Not run from here: it has characters that can't be seen or that look like other ones. They are marked above:\n" + ask.odd.joinToString("\n"),
                        color = Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("shell-odd"))
                } else {
                    Text("Other files and programs that these call are not shown.", color = Palette.Muted, fontSize = 13.sp)
                    Text("${ask.tool} on the server checks the code. Without a right one nothing runs.", color = Palette.Muted, fontSize = 13.sp)
                    CodeField("6-digit code", typed, "shell-code", { typed = it }, ::send)
                }
            }
        },
        confirmButton = { if (ask.odd.isEmpty()) Button(onClick = ::send, enabled = sixDigits(typed), modifier = Modifier.testTag("shell-run")) { Text("Run as me") } },
        dismissButton = { TextButton(onClick = onCancel, modifier = Modifier.testTag("shell-cancel")) { Text(if (ask.odd.isEmpty()) "Cancel" else "Close") } })
}

private const val CARD_LINES = 12
private const val CARD_CHARS = 2_000
private const val PIECE = 1_000

/** How the run stands, and what each command printed: the end of it here, all of it on a page. */
@Composable
internal fun ShellResult(run: ShellRun, onCopy: (String) -> Unit) {
    var page by remember { mutableStateOf<Int?>(null) }
    Text(run.line, fontSize = 13.sp, color = if (run.running && !run.terminal) Palette.Muted else Palette.Ink, modifier = Modifier.polite().testTag("shell-state"))
    for (part in run.parts) key(part.index) {
        if (run.parts.size > 1 || part.index > 0) Text("${part.index + 1}. ${part.command.lineSequence().first().take(60)}: ${part.state}", color = Palette.Muted, fontSize = 13.sp,
            modifier = Modifier.testTag("shell-part"))
        val all = part.output.trimEnd('\n')
        val end = remember(all) { all.takeLast(CARD_CHARS).lines().takeLast(CARD_LINES).joinToString("\n") }
        if (all.isNotBlank()) Text(end, color = Palette.Ink, fontSize = 12.sp, fontFamily = Fonts.Mono, modifier = Modifier.fillMaxWidth().testTag("shell-output"))
        if (end.length < all.length) TextButton(onClick = { page = part.index }, modifier = Modifier.testTag("shell-all")) { Text("Show all output") }
    }
    if (run.output.isNotBlank()) TextButton(onClick = { onCopy(run.output) }) { Text("Copy output") }
    run.parts.firstOrNull { it.index == page }?.let { OutputPage(it) { page = null } }
}

@Composable
private fun OutputPage(part: ShellPart, onClose: () -> Unit) = Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn)) {
    // Drawn in pieces, so that a long output or one endless line does not hold up the screen.
    val pieces = remember(part.output) { part.output.lines().flatMap { l -> if (l.length <= PIECE) listOf(l) else l.chunked(PIECE) } }
    Surface(Modifier.fillMaxSize(), color = Palette.Ground) {
        Column(Modifier.padding(12.dp)) {
            TextButton(onClick = onClose, modifier = Modifier.testTag("shell-page-close")) { Text("Close") }
            LazyColumn(Modifier.fillMaxSize().testTag("shell-page")) { items(pieces) { Text(it, color = Palette.Ink, fontSize = 12.sp, fontFamily = Fonts.Mono) } }
        }
    }
}
