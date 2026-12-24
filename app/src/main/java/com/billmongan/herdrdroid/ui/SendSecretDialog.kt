package com.billmongan.herdrdroid.ui

import android.app.Activity
import android.content.Context
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.net.Uri
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.SecretTarget
import kotlinx.coroutines.delay

/** The open pane's "⋯" menu item that opens [SendSecretDialog]. */
const val SEND_SECRET_ITEM = "Send a secret…"

/** 2.2.7 Send a secret, wired to the view model: the open pane is the default target. */
@Composable
internal fun SendSecretDialog(vm: AppViewModel, paneId: String, draft: SecretDraft, onDismiss: () -> Unit) {
    // 2.2.17 (the user, 2026-12-08: "one secret upload went to Claude instead of hermes even though I was on hermes"):
    // the dialog belongs to the pane and server it was opened on; a different pane or server starts a fresh dialog.
    val serverId = vm.current?.id
    androidx.compose.runtime.key(serverId, paneId) {
    // 2.2.13: the list is read again while the dialog is open, so Hermes's conversations appear once they load.
    var targets by remember { mutableStateOf(vm.secretTargets()) }
    var hermesNote by remember { mutableStateOf(vm.secretHermesNote()) }
    // 2.2.17: only the open pane is preselected. When it is not listed yet (a reconnect in progress), nothing is,
    // never another server's or agent's first pane; it is pinned once it appears, or the user picks one.
    val initial = remember { secretOpenTarget(targets, serverId, paneId) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_500)
            targets = vm.secretTargets()
            hermesNote = vm.secretHermesNote()
        }
    }
    SecretForm(
        draft = draft,
        targets = targets,
        initial = initial,
        hermesNote = hermesNote,
        busy = vm.secretBusy,
        onSendText = { t, label, bytes -> vm.sendSecret(t, label, bytes) },
        onSendFile = { t, label, uri -> vm.sendSecretFile(t, label, uri) },
        onDismiss = onDismiss,
        openPane = { secretOpenTarget(it, serverId, paneId) },
    )
    }
}

/** 2.2.17: the target for the pane the dialog was opened on ([paneId] on [serverId]), or null; never another pane. */
internal fun secretOpenTarget(targets: List<SecretTarget>, serverId: String?, paneId: String): SecretTarget? =
    if (serverId == null) null else targets.firstOrNull { it.serverId == serverId && it.paneId == paneId && it.hermesId == null }

/**
 * 2.3.2: what the open dialog holds. The view model has it while the dialog is open, so a turn of the phone keeps it.
 * Memory only: never saved instance state, never disk, never a log. It has no toString of its own.
 */
internal class SecretDraft {
    var asFile by mutableStateOf(false)
    var secret by mutableStateOf("")
    var label by mutableStateOf("")
    var file by mutableStateOf<Pair<Uri, String>?>(null)
    var agentChoice by mutableStateOf<String?>(null)
    var chosen by mutableStateOf<SecretTarget?>(null)
    var hidden by mutableStateOf(false)
}

/**
 * 2.2.7 Send a secret: a masked text box (no suggestions, no autocorrect, no autofill) or a
 * picked file, a neutral label, and the pane its path goes to. The dialog and the screen behind it
 * are FLAG_SECURE while it is open, so neither a screenshot nor the recents view shows it. The
 * secret is handed over as bytes once and the text box cleared; nothing else keeps it.
 */
@Composable
fun SendSecretDialog(
    targets: List<SecretTarget>,
    initial: SecretTarget?,
    /** True when the secret was taken; false keeps the dialog open with what was typed. */
    onSendText: (SecretTarget, String?, ByteArray) -> Boolean,
    onSendFile: (SecretTarget, String?, Uri) -> Boolean,
    onDismiss: () -> Unit,
    /** Another secret is still being saved: Save waits, and the dialog says why (nothing is dropped). */
    busy: Boolean = false,
    /** 2.2.13: why "Hermes (Telegram)" is not an Agent choice, shown under the drop-downs; null when it is or needs no note. */
    hermesNote: String? = null,
    /**
     * 2.2.17: the open pane's target in a listing, when the dialog was opened from a pane. Then nothing is chosen for
     * the user but that pane: until it is listed (or the user picks a destination), Save stays off.
     */
    openPane: ((List<SecretTarget>) -> SecretTarget?)? = null,
) = SecretForm(remember { SecretDraft() }, targets, initial, onSendText, onSendFile, onDismiss, busy, hermesNote, openPane)

@Composable
private fun SecretForm(
    draft: SecretDraft,
    targets: List<SecretTarget>,
    initial: SecretTarget?,
    onSendText: (SecretTarget, String?, ByteArray) -> Boolean,
    onSendFile: (SecretTarget, String?, Uri) -> Boolean,
    onDismiss: () -> Unit,
    busy: Boolean,
    hermesNote: String?,
    openPane: ((List<SecretTarget>) -> SecretTarget?)?,
) {
    var shown by remember { mutableStateOf(false) }
    // 2.2.13: two drop-downs, Agent then Session. The destination the user chose is kept as that exact target (its
    // connection and occupant). A refreshed list never retargets it: when it vanishes or is replaced (a reconnect, a
    // reused pane id) Save is off and the user must choose again (codex REVIEW2213SD BLOCK 1).
    remember(draft) { draft.apply { if (chosen == null && agentChoice == null) { agentChoice = initial?.agentLabel; chosen = initial } } }
    val picks = secretPicks(targets, draft.agentChoice, draft.chosen)
    // 2.2.17: opened from a pane, nothing but that pane (or the user's own pick) is ever the destination.
    val target = picks.target.takeIf { draft.chosen != null || openPane == null }
    // The first listing with nothing chosen yet pins its destination, once: the open pane when opened from one.
    LaunchedEffect(targets, picks.target) {
        if (draft.chosen != null) return@LaunchedEffect
        val pin = if (openPane != null) openPane(targets) else picks.target
        if (pin != null) { draft.chosen = pin; draft.agentChoice = pin.agentLabel }
    }
    var choosingAgent by remember { mutableStateOf(false) }
    var choosingSession by remember { mutableStateOf(false) }
    var noPicker by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) draft.file = uri to (displayName(context, uri) ?: "the chosen file")
    }
    // The screen behind is secured too (the recents thumbnail is the whole task), and set back after.
    DisposableEffect(Unit) {
        val window = context.activity()?.window
        val had = window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (window != null && !had) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (window != null && !had) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    val close = { draft.secret = ""; onDismiss() }
    // 2.2.17 (the user, 2026-12-08: scroll the window behind while the sheet is open): Hide folds the dialog into a small
    // bar that does not take touches outside it, so the chat or terminal behind scrolls; Show brings the dialog back
    // with everything entered kept. The screen stays FLAG_SECURE while hidden; the bar shows nothing entered.
    if (draft.hidden) {
        androidx.compose.ui.window.Popup(
            alignment = androidx.compose.ui.Alignment.BottomCenter,
            properties = androidx.compose.ui.window.PopupProperties(focusable = false),
        ) {
            androidx.compose.material3.Surface(
                tonalElevation = 6.dp, shadowElevation = 6.dp, shape = MaterialTheme.shapes.medium,
                modifier = Modifier.semantics { contentDescription = "Send a secret, hidden" },
            ) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp)) {
                    Text(SECRET_HIDDEN_TEXT, fontSize = 13.sp)
                    TextButton(onClick = { draft.hidden = false }) { Text("Show") }
                    TextButton(onClick = close) { Text("Cancel") }
                }
            }
        }
        return
    }
    FieldDialog(
        onDismissRequest = close,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        modifier = Modifier.semantics { contentDescription = "Send a secret" },
        title = { Text("Send a secret") },
        text = {
            // No autofill service sees or offers to save anything in this dialog.
            val view = LocalView.current
            DisposableEffect(view) {
                val before = view.importantForAutofill
                view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                onDispose { view.importantForAutofill = before }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Saved in ~/.herdrdroid/secrets on the computer, readable only by your account. Only its path is sent, as one message to the pane (or, for Hermes (Telegram), as a reply).",
                    color = Palette.Muted, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !draft.asFile, onClick = { draft.asFile = false }, label = { Text("Text") })
                    FilterChip(selected = draft.asFile, onClick = { draft.asFile = true; draft.secret = "" }, label = { Text("File") })
                }
                if (!draft.asFile) {
                    val (value, change) = atEnd(draft.secret) { draft.secret = it }
                    OutlinedTextField(
                        value = value,
                        onValueChange = change,
                        label = { Text("Secret") },
                        singleLine = false,
                        maxLines = 4,
                        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        trailingIcon = { TextButton(onClick = { shown = !shown }) { Text(if (shown) "Hide" else "Show") } },
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Secret text" },
                    )
                } else {
                    Row {
                        TextButton(onClick = {
                            noPicker = try { picker.launch(arrayOf("*/*")); false } catch (_: ActivityNotFoundException) { true }
                        }) { Text(if (draft.file == null) "Choose a file" else "Choose another") }
                    }
                    if (noPicker) Text(NO_FILE_PICKER_TEXT, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    draft.file?.let { Text("Chosen: ${it.second}", color = Palette.Ink, fontSize = 13.sp) }
                }
                val (named, rename) = atEnd(draft.label) { draft.label = it.take(60) }
                OutlinedTextField(
                    value = named,
                    onValueChange = rename,
                    label = { Text("Label (optional)") },
                    supportingText = { Text("Used in the file name, not the secret.") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (busy) Text(SECRET_BUSY_TEXT, color = MaterialTheme.colorScheme.error)
                // Both lists open in place, inside this secure dialog, not as separate popup windows.
                Text("Send it to", color = Palette.Muted, fontSize = 13.sp)
                TextButton(
                    onClick = { choosingAgent = !choosingAgent; choosingSession = false }, enabled = picks.agents.size > 1,
                    modifier = Modifier.semantics { contentDescription = "Agent" },
                ) {
                    Text("Agent: " + (picks.agent ?: "none available") + if (picks.agents.size > 1) (if (choosingAgent) "  \u25b4" else "  \u25be") else "")
                }
                // 2.2.20: an open list keeps the rows it opened with, each in its place; one that has gone is grey.
                if (choosingAgent) rememberSteadyRows(picks.agents.filter { it != picks.agent }, id = { it }).forEach { (a, here) -> key(a) {
                    TextButton(enabled = here, onClick = {
                        draft.agentChoice = a; draft.chosen = targets.firstOrNull { it.agentLabel == a }; choosingAgent = false
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (here) a else "$a (no longer available)", modifier = Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } }
                TextButton(
                    onClick = { choosingSession = !choosingSession; choosingAgent = false }, enabled = secretSessionMenuEnabled(picks),
                    modifier = Modifier.semantics { contentDescription = "Session" },
                ) {
                    Text("Session: " + (target?.let { secretSessionLine(it) } ?: if (picks.lost) "no longer available" else "none open") + if (secretSessionMenuEnabled(picks)) (if (choosingSession) "  \u25b4" else "  \u25be") else "")
                }
                if (choosingSession) rememberSteadyRows(picks.sessions.filter { it.key != target?.key }, id = { it.key }) { a, b -> a.isSameDestination(b) }.forEach { (t, here) -> key(t.key) {
                    TextButton(enabled = here, onClick = { draft.chosen = t; choosingSession = false }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (here) secretSessionLine(t) else "No longer available: ${secretSessionLine(t)}", modifier = Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } }
                if (openPane != null && draft.chosen == null && picks.agents.isNotEmpty()) Text(SECRET_OPEN_PANE_WAIT_TEXT, color = Palette.Muted, fontSize = 13.sp)
                if (picks.lost) Text(SECRET_DESTINATION_LOST_TEXT, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                if (picks.agents.isEmpty()) Text(NO_SECRET_DESTINATION_TEXT, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                hermesNote?.let { Text(it, color = Palette.Muted, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            val t = target
            TextButton(
                enabled = t != null && !busy && (if (draft.asFile) draft.file != null else draft.secret.isNotEmpty()),
                onClick = {
                    if (t == null) return@TextButton
                    val l = draft.label.trim().ifBlank { null }
                    val taken = if (draft.asFile) draft.file?.let { onSendFile(t, l, it.first) } == true
                    else onSendText(t, l, draft.secret.toByteArray(Charsets.UTF_8)).also { if (it) draft.secret = "" }
                    if (taken) onDismiss()
                },
            ) { Text(if (busy) SECRET_BUSY_BUTTON else "Save on server") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { draft.hidden = true }) { Text("Hide to scroll") }
                TextButton(onClick = close) { Text("Cancel") }
            }
        },
    )
}

/**
 * 2.2.13 (codex rereview BLOCK 3): the Session menu opens when there is more than one session, and also when the pinned
 * destination was lost and even one session remains under the agent: that one is offered for the user to pick explicitly
 * (never selected for them), so the choice can be made again without dismissing the secret entry.
 */
internal fun secretSessionMenuEnabled(picks: SecretPicks): Boolean =
    picks.sessions.size > 1 || (picks.lost && picks.sessions.isNotEmpty())

/** 2.2.13: shown when no agent session is open anywhere, so there is nowhere to send the path. */
const val NO_SECRET_DESTINATION_TEXT = "No agent session is open to send the path to."

/** 2.2.17: the bar shown while the dialog is hidden so the screen behind can scroll. */
const val SECRET_HIDDEN_TEXT = "Send a secret is hidden; what you entered is kept."

/** 2.2.17: opened from a pane that is not listed yet (a reconnect): it is never swapped for another pane. */
const val SECRET_OPEN_PANE_WAIT_TEXT = "This pane is not listed yet (it may be reconnecting). Wait for it, or choose a destination above."

/** 2.2.13: shown when the destination the user chose went away or changed (it is never swapped for another). */
const val SECRET_DESTINATION_LOST_TEXT = "The session you chose is no longer available, or it reconnected. Choose it again; nothing was saved."

/** What the two drop-downs show: the agents, the chosen agent's sessions, and the target that Save uses ([lost]: the chosen one is gone). */
internal data class SecretPicks(
    val agents: List<String>, val agent: String?, val sessions: List<SecretTarget>, val target: SecretTarget?, val lost: Boolean = false,
)

/**
 * 2.2.13: the Agent and Session choices for [targets]. With nothing [chosen] yet, the agent is [agentChoice]
 * (else the first) and the target its first session. Once [chosen], that exact target is kept for as long as
 * the refreshed list still holds the same destination (same connection and occupant); if not, [SecretPicks.target]
 * is null and [SecretPicks.lost] is set. It never falls back to another session.
 */
internal fun secretPicks(targets: List<SecretTarget>, agentChoice: String?, chosen: SecretTarget?): SecretPicks {
    val listed = targets.map { it.agentLabel }.distinct()
    if (chosen == null) {
        val agent = agentChoice?.takeIf { it in listed } ?: listed.firstOrNull()
        val sessions = targets.filter { it.agentLabel == agent }
        return SecretPicks(listed, agent, sessions, sessions.firstOrNull())
    }
    val agent = chosen.agentLabel
    val agents = if (agent in listed) listed else listed + agent
    val same = targets.firstOrNull { it.key == chosen.key }?.let { chosen.isSameDestination(it) } == true
    return SecretPicks(agents, agent, targets.filter { it.agentLabel == agent }, chosen.takeIf { same }, lost = !same)
}

/** A session's line: a pane's name on its server, or a Hermes conversation on the server that runs Hermes. */
internal fun secretSessionLine(t: SecretTarget): String = "${t.paneLabel} on ${t.serverLabel}"

/** 2.2.7: shown while another secret is still being saved; Save waits, nothing is dropped. */
const val SECRET_BUSY_TEXT = "Another secret is still being saved. Save becomes available when it is done; what you typed stays here."
const val SECRET_BUSY_BUTTON = "Waiting for the last secret"

/** Shown when no app on the phone can pick a document (OpenDocument has no handler). */
const val NO_FILE_PICKER_TEXT = "No file picker on this phone."

private fun Context.activity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return null
}

private fun displayName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}.getOrNull()
