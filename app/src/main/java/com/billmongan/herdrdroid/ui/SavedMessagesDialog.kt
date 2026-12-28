package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.SavedMessage
import com.billmongan.herdrdroid.SavedMessages
import com.billmongan.herdrdroid.herdr.INSTALLED_AGENT_NAMES
import com.billmongan.herdrdroid.herdr.Occupant
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.canonicalAgent
import com.billmongan.herdrdroid.herdr.isTypedBangCommand

/** Shown when the pane's agent was replaced while a fill-in was being typed. */
internal const val SAVED_FOR_ANOTHER = "Another agent is in this pane now, so the saved message was not used."

internal const val SAVED_MESSAGES_ITEM = "Saved messages"

/** Shown while nothing is saved, and never saved itself. */
internal const val SAVED_MESSAGE_HINT = "Example: \"Summarize what changed in {folder} on {date}, then list what is left.\""

/** Where a message bubble's menu offers to save its text; null where nothing can be saved. */
internal val LocalSaveMessage = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** [content] is a chat whose messages can be saved. */
@Composable
internal fun WithSavedMessages(vm: AppViewModel, content: @Composable () -> Unit) {
    var adding by rememberSaveable { mutableStateOf<String?>(null) }
    CompositionLocalProvider(LocalSaveMessage provides { if (it.length > SavedMessages.MAX) vm.flashNote(SavedMessages.TOO_LONG) else adding = it }, content = content)
    adding?.let { text -> SavedMessageEditor(vm.savedMessages, SavedMessage(text, id = NEW), servers(vm)) { adding = null } }
}

@Composable
internal fun SaveMessageItem(text: String, onDismiss: () -> Unit) {
    val save = LocalSaveMessage.current ?: return
    DropdownMenuItem(text = { Text("Save message") }, onClick = { save(text); onDismiss() })
}

private const val NEW = "new"
private fun servers(vm: AppViewModel): List<Pair<String, String>> = vm.servers.map { it.id to it.label }

/** The composer's Saved messages for [pane], with [box] the text in the message box. [onSend] is the box's own Send, null while it holds an answer. */
@Composable
internal fun SavedMessagesDialog(vm: AppViewModel, pane: Pane?, box: String, onInsert: (String) -> Unit, onSend: (() -> Unit)?, onDismiss: () -> Unit) {
    SavedMessagesList(
        vm.savedMessages, servers(vm), pane?.agent, vm.current?.id, box, onDismiss,
        fill = { m, values -> m.fill(pane?.agentName, pane?.cwd, System.currentTimeMillis(), values) },
        onUse = { text, send ->
            val held = when {
                !send -> null
                box.isNotBlank() -> "The message box already had text, so the saved message was added to it and not sent."
                onSend == null -> "You are answering a question, so the saved message is in the answer box and was not sent."
                isTypedBangCommand(pane?.agent, text) -> "The saved message is a command, so it is in the message box and was not run."
                SavedMessage.unfilled(text) -> "The saved message has a fill-in with no value, so it is in the message box and was not sent."
                else -> null
            }
            onInsert(if (box.isBlank()) text else box.trimEnd() + "\n" + text)
            onDismiss()
            if (send && held == null) onSend?.invoke()
            held?.let(vm::flashNote)
        },
        drawnFor = recipient(vm, pane),
        target = { recipient(vm, pane?.let { vm.pane(it.id) }) },
        onReplaced = { onDismiss(); vm.flashNote(SAVED_FOR_ANOTHER) },
    )
}

/** Who gets a message: the open server, the pane and the agent session in it. */
private fun recipient(vm: AppViewModel, pane: Pane?): Any = listOf(vm.current?.id, pane?.id, pane?.let { Occupant.of(it) })

/** Settings' entry for the saved messages of every agent and server. */
@Composable
internal fun SavedMessagesSetting(vm: AppViewModel) {
    var open by rememberSaveable { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().testTag("saved-messages")) {
        Text("Saved messages (${vm.savedMessages.all.size})")
    }
    if (open) SavedMessagesList(vm.savedMessages, servers(vm), null, null, "", { open = false })
}

/**
 * The saved messages. With [onUse], a tap puts one in the box and a long press sends it, and only those for [agent] and
 * [server] show; without it (Settings) all of them show and a tap edits. The list is drawn for the recipient [drawnFor].
 * Once [target], the recipient now, is another one, no message is used ([onReplaced]).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SavedMessagesList(
    store: SavedMessages, servers: List<Pair<String, String>>, agent: String?, server: String?, box: String, onDismiss: () -> Unit,
    fill: (SavedMessage, Map<String, String>) -> String = { m, _ -> m.text },
    drawnFor: Any? = null, target: () -> Any? = { drawnFor }, onReplaced: () -> Unit = {}, onUse: ((String, Boolean) -> Unit)? = null,
) {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var filling by remember { mutableStateOf<Triple<SavedMessage, Boolean, Any?>?>(null) }
    val shown = if (onUse == null) store.all else store.all.filter { it.fits(agent, server) }
    editing?.let { id ->
        SavedMessageEditor(store, store.all.firstOrNull { it.id == id } ?: SavedMessage(box, id = NEW), servers) { editing = null }
        return
    }
    filling?.let { (m, send, picked) ->
        val values = remember(m) { mutableStateMapOf<String, String>() }
        FieldDialog(
            onDismissRequest = { filling = null },
            title = { Text(m.name) },
            text = { m.blanks.forEach { b -> OutlinedTextField(values[b] ?: "", { values[b] = it }, label = { Text(b) }, modifier = Modifier.fillMaxWidth()) } },
            confirmButton = { TextButton(onClick = { filling = null; if (target() == picked) onUse?.invoke(fill(m, values), send) else onReplaced() }) { Text(if (send) "Send" else "Insert") } },
            dismissButton = { TextButton(onClick = { filling = null }) { Text("Cancel") } },
        )
        return
    }
    fun use(m: SavedMessage, send: Boolean) {
        when {
            target() != drawnFor -> onReplaced()
            m.blanks.isEmpty() -> onUse?.invoke(fill(m, emptyMap()), send)
            else -> filling = Triple(m, send, drawnFor)
        }
    }
    val close = { store.forgetDeleted(); onDismiss() }
    FieldDialog(
        onDismissRequest = close,
        title = { Text("Saved messages") },
        text = {
            if (onUse != null && shown.isNotEmpty()) Text("Tap one to put it in the message box. Hold it to send it now.", color = Palette.Muted, fontSize = 13.sp)
            if (shown.isEmpty()) {
                Text(if (store.all.isEmpty()) "Nothing saved yet." else "Nothing saved for this agent and server.", color = Palette.Muted, fontSize = 14.sp)
                if (store.all.isEmpty()) Text(SAVED_MESSAGE_HINT, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("saved-hint"))
            }
            store.deleted?.let { (m, _) ->
                Row(Modifier.fillMaxWidth().testTag("saved-undo"), verticalAlignment = Alignment.CenterVertically) {
                    Text("Deleted \"${m.name}\".", Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, color = Palette.Ink, fontSize = 14.sp)
                    TextButton(onClick = store::undo) { Text("Undo") }
                }
            }
            // Keyed by who it is for too, so a press that began for one recipient ends when another takes its place.
            shown.forEachIndexed { i, m -> key(drawnFor, m.id) {
                Surface(shape = RoundedCornerShape(12.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line), modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            Modifier.weight(1f).testTag("saved-${m.id}").combinedClickable(
                                onClickLabel = if (onUse == null) "Edit" else "Put in the message box",
                                onLongClickLabel = if (onUse == null) null else "Send now",
                                onLongClick = if (onUse == null) null else ({ use(m, true) }),
                                onClick = { if (onUse == null) editing = m.id else use(m, false) },
                            ).padding(horizontal = 12.dp, vertical = 9.dp),
                        ) {
                            Text(m.name, color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (m.text != m.name) Text(m.text, color = Palette.Muted, fontSize = 12.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val only = listOfNotNull(m.agent, m.server?.let { id -> servers.firstOrNull { it.first == id }?.second ?: "a server that was deleted" })
                            if (only.isNotEmpty()) Text("Only for " + only.joinToString(" on "), color = Palette.Muted, fontSize = 12.sp)
                        }
                        SavedMessageMenu(
                            m, onEdit = { editing = m.id }, onDelete = { store.delete(m.id) },
                            onUp = shown.getOrNull(i - 1)?.let { above -> { store.swap(m.id, above.id) } },
                            onDown = shown.getOrNull(i + 1)?.let { below -> { store.swap(m.id, below.id) } },
                        )
                    }
                }
            } }
        },
        confirmButton = { TextButton(onClick = { editing = NEW }) { Text(if (box.isBlank()) "New message" else "Save box text") } },
        dismissButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

@Composable
private fun SavedMessageMenu(m: SavedMessage, onEdit: () -> Unit, onDelete: () -> Unit, onUp: (() -> Unit)?, onDown: (() -> Unit)?) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.semantics { contentDescription = "Options for ${m.name}" }) { Text("⋮", fontSize = 18.sp) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Edit") }, onClick = { open = false; onEdit() })
            if (onUp != null) DropdownMenuItem(text = { Text("Move up") }, onClick = { open = false; onUp() })
            if (onDown != null) DropdownMenuItem(text = { Text("Move down") }, onClick = { open = false; onDown() })
            DropdownMenuItem(text = { Text("Delete") }, onClick = { open = false; onDelete() })
        }
    }
}

/**
 * Writes or changes one message; [start] with the id [NEW] is a new one. A secret is refused here, with the reason. The
 * fields take no more than their limits, because Android stops an app that keeps too much text over a restart.
 */
@Composable
internal fun SavedMessageEditor(store: SavedMessages, start: SavedMessage, servers: List<Pair<String, String>>, onDone: () -> Unit) {
    val new = start.id == NEW
    var name by rememberSaveable { mutableStateOf(if (new) "" else start.name.take(SavedMessages.MAX_NAME)) }
    var text by rememberSaveable { mutableStateOf(start.text.take(SavedMessages.MAX)) }
    // An old name can be longer than the field holds: it stays whole unless the user changes it.
    var renamed by rememberSaveable { mutableStateOf(new) }
    var agent by rememberSaveable { mutableStateOf(start.agent) }
    var server by rememberSaveable { mutableStateOf(start.server) }
    var problem by rememberSaveable { mutableStateOf(SavedMessages.CUT.takeIf { start.text.length > SavedMessages.MAX }) }
    FieldDialog(
        onDismissRequest = onDone,
        title = { Text(if (new) "New saved message" else "Edit saved message") },
        text = {
            problem?.let { Text(it, Modifier.testTag("saved-problem").semantics { liveRegion = LiveRegionMode.Assertive }, color = Palette.OrangeInk, fontSize = 14.sp) }
            OutlinedTextField(text, { if (it.length > SavedMessages.MAX) problem = SavedMessages.TOO_LONG else { text = it; problem = null } }, label = { Text("Message") }, minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth().testTag("saved-text"))
            OutlinedTextField(name, { if (it.length > SavedMessages.MAX_NAME) problem = SavedMessages.NAME_TOO_LONG else { renamed = renamed || it != name; name = it; problem = null } }, label = { Text("Name (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("saved-name"))
            if (!renamed && start.name.length > SavedMessages.MAX_NAME) Text(SavedMessages.NAME_KEPT, Modifier.testTag("saved-name-kept"), color = Palette.OrangeInk, fontSize = 13.sp)
            Text("{agent}, {folder} and {date} are filled in when you use the message. Write {{file}}, or any other words in double braces, for a blank to fill in each time.",
                color = Palette.Muted, fontSize = 12.5.sp)
            Choices("Agent", "Any agent", (INSTALLED_AGENT_NAMES.map(::canonicalAgent) + listOfNotNull(agent)).distinct().map { it to it }, agent) { agent = it }
            if (servers.size > 1 || server != null) Choices("Server", "Any server",
                servers + listOfNotNull(server?.takeIf { id -> servers.none { it.first == id } }?.let { it to "Deleted server" }), server) { server = it }
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = {
                val m = SavedMessage(text, if (renamed) name else start.name, agent, server)
                problem = store.save(if (new) m else m.copy(id = start.id))
                if (problem == null) onDone()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

@Composable
private fun Choices(title: String, any: String, options: List<Pair<String, String>>, picked: String?, onPick: (String?) -> Unit) {
    Text(title, color = Palette.Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        (listOf<Pair<String?, String>>(null to any) + options).forEach { (id, label) ->
            key(id) { FilterChip(selected = picked == id, onClick = { onPick(id) }, label = { Text(label) }) }
        }
    }
}
