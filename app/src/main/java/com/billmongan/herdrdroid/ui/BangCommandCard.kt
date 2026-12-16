package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.runBangCommand

internal const val REDACTION_NOTICE = "Redacted for display. Running or copying uses the original text."

/** Why a "!" card offers Copy and not Approve, or null when it can run. */
internal fun bangCopyOnlyWhy(card: BangCard): String? = when {
    card.runnable -> null
    !BangCommands.runsInComposer(card.agent) -> "${card.agentName} has no \"!\" shell mode in its input box. Copy the command and run it yourself."
    card.request.multiLine -> "These are several commands, not one, so the app will not type them as one message. Copy them and run them yourself."
    else -> "The app will not type this command as one message. Copy it and run it yourself."
}

/**
 * 2.2.15: an agent asked you to run a "!" command. The card shows the exact command in monospace (never cut: long
 * lines scroll sideways, a tall block scrolls inside the card), Approve (it types "! " and the command into the
 * agent's own input box with Enter, one tap per command) and Dismiss (sends nothing). An agent with no "!" mode,
 * or a block of several commands, gets Copy instead of Approve.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BangCommandCard(
    card: BangCard,
    note: String?,
    sending: Boolean,
    onRun: () -> Unit,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.5.dp, Palette.Orange),
        modifier = modifier.fillMaxWidth().testTag("bang-card")) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(card.title, color = Palette.OrangeInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("bang-title"))
            Text("Proposed by ${card.paneId} · ${card.where}", color = Palette.Muted, fontSize = 13.sp)
            val displayed = Redact.text(card.displayed)
            if (displayed != card.displayed) Text(REDACTION_NOTICE, color = Palette.OrangeInk)
            Surface(shape = RoundedCornerShape(8.dp), color = Palette.Code, modifier = Modifier.fillMaxWidth()) {
                Text(displayed, color = Palette.Ink, fontSize = 13.sp,
                    fontFamily = Fonts.Mono, softWrap = false,
                    modifier = Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState()).padding(8.dp).testTag("bang-command"))
            }
            val copyOnly = bangCopyOnlyWhy(card)
            if (copyOnly != null) Text(copyOnly, color = Palette.Muted, fontSize = 12.5.sp, modifier = Modifier.testTag("bang-copy-why"))
            else if (card.composer) Text("Approve sends this into ${card.agentName}'s input box with Enter, which runs it in that pane's shell.",
                color = Palette.Muted, fontSize = 12.5.sp)
            note?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("bang-note")) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (copyOnly == null) {
                    Button(onClick = onRun, enabled = !sending, modifier = Modifier.testTag("bang-run")) {
                        Text(if (sending) "Sending…" else if (card.request.explicitBang) "Approve" else "Run")
                    }
                    TextButton(onClick = onCopy, modifier = Modifier.testTag("bang-copy")) { Text("Copy") }
                } else Button(onClick = onCopy, modifier = Modifier.testTag("bang-copy")) { Text("Copy") }
                OutlinedButton(onClick = onDismiss, enabled = !sending, modifier = Modifier.testTag("bang-dismiss")) { Text("Dismiss") }
            }
        }
    }
}

/** Puts [card]'s command on the clipboard as the card shows it, "!" and all, exactly as the agent wrote it. */
internal fun copyBangCommand(context: android.content.Context, card: BangCard) {
    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
    runCatching {
        val clip = android.content.ClipData.newPlainText("Command", card.displayed)
        if (android.os.Build.VERSION.SDK_INT >= 24) {
            clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        clipboard?.setPrimaryClip(clip)
    }
}

/** A "!" card wired to the view model: Approve, Copy and Dismiss. */
@Composable
internal fun BangCommandCardFor(vm: AppViewModel, card: BangCard, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    BangCommandCard(card, vm.bangCards.notes[card.key], card.key in vm.bangCards.sending,
        onRun = { vm.runBangCommand(card) },
        onCopy = { copyBangCommand(context, card); vm.flashNote("Copied the command.") },
        onDismiss = { vm.bangCards.settle(card) },
        modifier = modifier)
}

/**
 * 2.2.15: the open chat's "!" cards. The pane's newest turn is read for them whenever the chat or the agent's status
 * changes; they show only while the agent is idle with no question card open, and only from this pane's own chat.
 */
@Composable
internal fun PaneBangCards(vm: AppViewModel, paneId: String, pane: Pane?, status: Status, questionOpen: Boolean) {
    val server = vm.current?.id
    val items = vm.transcriptItems
    val ownChat = vm.transcriptPaneId == paneId
    val idle = status == Status.IDLE || status == Status.DONE
    val show = idle && !questionOpen && ownChat && pane != null && server != null
    LaunchedEffect(server, paneId, items, show, ownChat, pane) {
        if (server == null || pane == null || !ownChat) return@LaunchedEffect
        val found = if (show) BangCommands.inNewestTurn(items) else emptyList()
        vm.bangCards.seen(server, pane, found, System.currentTimeMillis())
    }
    if (!show) return
    vm.bangCards.cards.filter { it.serverId == server && it.paneId == paneId && it.sameOccupant(pane!!) }.forEach { card ->
        BangCommandCardFor(vm, card, Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
    }
}
