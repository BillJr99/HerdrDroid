package com.billmongan.herdrdroid.ui

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.cogload.CogloadAction
import com.billmongan.herdrdroid.cogload.CogloadCommand
import com.billmongan.herdrdroid.cogload.CogloadPrefs
import com.billmongan.herdrdroid.cogload.cogloadSession
import com.billmongan.herdrdroid.cogload.TypingHold
import com.billmongan.herdrdroid.cogload.cardsForSummary
import com.billmongan.herdrdroid.cogload.coordinatorSend
import com.billmongan.herdrdroid.cogload.parseCards
import com.billmongan.herdrdroid.cogload.parseDecisions
import com.billmongan.herdrdroid.cogload.parseHealth
import com.billmongan.herdrdroid.cogload.parseQueue
import com.billmongan.herdrdroid.cogload.queueActions
import com.billmongan.herdrdroid.cogload.summarizeBoard
import org.json.JSONObject

internal val cogloadSections = listOf("Status", "Needs you", "Health", "Queue", "Decisions", "To coordinator")

@Composable
internal fun CogloadScreen(vm: AppViewModel) {
    val context = LocalContext.current
    var coordinator by remember { mutableStateOf(CogloadPrefs.coordinator(context)) }
    var quiet by remember { mutableStateOf(CogloadPrefs.quiet(context)) }
    var section by remember { mutableStateOf("Status") }
    var draft by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf<String?>(null) }
    var pluginNote by remember { mutableStateOf<String?>(null) }
    var lines by remember { mutableStateOf<List<String>>(emptyList()) }
    var actions by remember { mutableStateOf<List<CogloadAction>>(emptyList()) }
    var sinceMarker by remember { mutableStateOf("") }
    val board by vm.boardStore.state.collectAsState()
    val serverId = vm.current?.id
    val summary = summarizeBoard(cardsForSummary(board, serverId))
    val generation = remember { intArrayOf(0) }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val said = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
        if (said.isNotEmpty()) {
            TypingHold.pulse()
            draft = if (draft.isBlank()) said else draft.trimEnd() + " " + said
        }
    }

    fun viewOf(which: String) = if (which == "Needs" || which == "Since") "Needs you" else which

    fun show(reply: JSONObject?, error: String?, which: String) {
        if (reply == null || reply.opt("ok") != true) {
            pluginNote = error ?: reply?.optJSONObject("error")?.optString("message")?.ifBlank { null }
                ?: "The coordinator plugin did not answer."
            if (which != "Needs you" && which != "Needs" && which != "Since") {
                lines = emptyList()
                actions = emptyList()
            }
            return
        }
        pluginNote = null
        when (which) {
            "Health" -> lines = parseHealth(reply).map { it.line() }.ifEmpty { listOf("No panes reported.") }
            "Queue" -> {
                val (worker, entries) = parseQueue(reply)
                lines = listOf(if (worker) "Queue worker: running" else "Queue worker: not running") +
                    entries.map { it.line() }.ifEmpty { listOf("Nothing queued.") }
                actions = if (section == "Queue") queueActions(entries) else emptyList()
            }
            "Decisions" -> lines = parseDecisions(reply).map { it.line() }.ifEmpty { listOf("No decisions yet.") }
            "Needs" -> lines = parseCards(reply).map { it.line() }.ifEmpty { listOf("Nothing needs you.") }
            "Since" -> {
                sinceMarker = reply.optString("marker")
                val extra = parseCards(reply).map { it.line() }
                lines = lines + listOf(if (sinceMarker.isBlank()) "Since you looked" else "Since $sinceMarker") +
                    extra.ifEmpty { listOf("Nothing new.") }
            }
        }
    }

    fun accept(ticket: Int, askedServer: String?, which: String, reply: JSONObject?, error: String?) {
        if (!com.billmongan.herdrdroid.cogload.cogloadAccepts(
                ticket, generation[0], askedServer, vm.current?.id, viewOf(which), section)) return
        show(reply, error, which)
    }

    fun load(which: String, keepNotice: String? = null) {
        notice = keepNotice
        val ticket = ++generation[0]
        val asked = vm.current?.id
        lines = emptyList()
        actions = emptyList()
        when (which) {
            "Health" -> vm.cogloadSession.cogload(CogloadCommand.Health) { reply, error -> accept(ticket, asked, "Health", reply, error) }
            "Queue" -> vm.cogloadSession.cogload(CogloadCommand.Queue) { reply, error -> accept(ticket, asked, "Queue", reply, error) }
            "Decisions" -> vm.cogloadSession.cogload(CogloadCommand.Decisions) { reply, error -> accept(ticket, asked, "Decisions", reply, error) }
            "Needs you" -> vm.cogloadSession.cogload(CogloadCommand.Needs) { reply, error ->
                if (!com.billmongan.herdrdroid.cogload.cogloadAccepts(
                        ticket, generation[0], asked, vm.current?.id, "Needs you", section)) return@cogload
                lines = emptyList()
                actions = emptyList()
                show(reply, error, "Needs")
                vm.cogloadSession.cogload(CogloadCommand.Since) { since, sinceError -> accept(ticket, asked, "Since", since, sinceError) }
            }
        }
    }

    fun keepQueueError(ticket: Int, asked: String?, reply: JSONObject?, error: String?) {
        if (!com.billmongan.herdrdroid.cogload.cogloadAccepts(
                ticket, generation[0], asked, vm.current?.id, "Queue", section)) return
        load("Queue", keepNotice = com.billmongan.herdrdroid.cogload.cogloadFailure(reply, error))
    }

    LaunchedEffect(section, serverId) {
        if (section != "Status" && section != "To coordinator") load(section)
    }

    CogloadBody(
        coordinator = coordinator,
        quiet = quiet,
        section = section,
        summary = summary,
        lines = lines,
        actions = actions,
        draft = draft,
        notice = notice,
        pluginNote = pluginNote,
        sendEnabled = coordinatorSend(vm.panes, coordinator, draft) != null,
        onSection = { section = it },
        onQuiet = {
            quiet = it
            CogloadPrefs.setQuiet(context, it)
            vm.cogloadSession.syncTypingHold()
        },
        onCoordinator = {
            TypingHold.pulse()
            coordinator = it
            if (CogloadPrefs.valid(it)) CogloadPrefs.setCoordinator(context, it)
        },
        onDraft = { TypingHold.pulse(); draft = it },
        onSend = {
            val ready = coordinatorSend(vm.panes, coordinator, draft)
            if (ready == null) {
                notice = if (draft.isBlank()) "Type a message first." else "No single agent pane is named $coordinator."
            } else {
                val name = ready.first.agentName
                var settled = false
                vm.sendMessage(ready.first, ready.second, failed = { why, _ ->
                    settled = true
                    val view = com.billmongan.herdrdroid.cogload.coordinatorOutcome(draft, name, why, false)
                    draft = view.draft
                    notice = view.notice
                }, delivered = {
                    settled = true
                    val view = com.billmongan.herdrdroid.cogload.coordinatorOutcome(draft, name, null, true)
                    draft = view.draft
                    notice = view.notice
                })
                if (!settled) notice = com.billmongan.herdrdroid.cogload.coordinatorOutcome(draft, name, null, false).notice
            }
        },
        onDictate = {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say your message")
            runCatching { speech.launch(intent) }
        },
        onRefresh = {
            vm.cogloadSession.forgetRoot()
            if (section == "Status") notice = null else load(section)
        },
        onMark = {
            val ticket = generation[0]
            val asked = vm.current?.id
            vm.cogloadSession.cogload(CogloadCommand.Since, JSONObject().put("mark", true)) { reply, error ->
                accept(ticket, asked, "Since", reply, error)
            }
        },
        onCancel = { id ->
            val ticket = generation[0]
            val asked = vm.current?.id
            vm.cogloadSession.cogload(CogloadCommand.Cancel, JSONObject().put("id", id)) { reply, error ->
                keepQueueError(ticket, asked, reply, error)
            }
        },
        onMerge = { tab ->
            val ticket = generation[0]
            val asked = vm.current?.id
            vm.cogloadSession.cogload(CogloadCommand.Merge, JSONObject().put("tab", tab)) { reply, error ->
                keepQueueError(ticket, asked, reply, error)
            }
        },
        onMenu = { vm.drawerOpen = true },
        onBack = vm::goHome,
    )
}

@Composable
internal fun CogloadBody(
    coordinator: String,
    quiet: Boolean,
    section: String,
    summary: String,
    lines: List<String>,
    actions: List<CogloadAction>,
    draft: String,
    notice: String?,
    pluginNote: String?,
    sendEnabled: Boolean,
    onSection: (String) -> Unit,
    onQuiet: (Boolean) -> Unit,
    onCoordinator: (String) -> Unit,
    onDraft: (String) -> Unit,
    onSend: () -> Unit,
    onDictate: () -> Unit,
    onRefresh: () -> Unit,
    onMark: () -> Unit,
    onCancel: (String) -> Unit,
    onMerge: (String) -> Unit,
    onMenu: () -> Unit,
    onBack: () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        Surface(color = Palette.Card) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onMenu) { Icon(Icons.Filled.Menu, contentDescription = "Menu", tint = Palette.Ink) }
                Text("Coordinator", color = Palette.Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = onRefresh) { Text("Refresh") }
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Palette.Ink)
                }
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().testTag("cogload-quiet")) {
                Text("Quiet while I type", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
                Switch(checked = quiet, onCheckedChange = onQuiet, modifier = Modifier.testTag("cogload-quiet-switch"))
            }
            Text(
                "Nudges and kickoffs wait while this is on, and for a few seconds after you type anywhere in the app.",
                color = Palette.Muted, fontSize = 13.sp,
            )
            OutlinedTextField(
                value = coordinator,
                onValueChange = onCoordinator,
                label = { Text("Coordinator pane") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("cogload-coordinator"),
            )
            if (!CogloadPrefs.valid(coordinator)) {
                Text("Use a pane name such as claude. Copilot is not a coordinator.", color = Palette.Muted, fontSize = 13.sp)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                cogloadSections.forEach { name ->
                    if (name == section) Button(onClick = { onSection(name) }) { Text(name) }
                    else OutlinedButton(onClick = { onSection(name) }) { Text(name) }
                }
            }
            pluginNote?.let { Text(it, color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.testTag("cogload-plugin")) }
            notice?.let { Text(it, color = Palette.Muted, fontSize = 14.sp, modifier = Modifier.testTag("cogload-notice")) }
            when (section) {
                "Status" -> Text(summary, color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.testTag("cogload-summary"))
                "To coordinator" -> {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = onDraft,
                        label = { Text("To coordinator") },
                        modifier = Modifier.fillMaxWidth().testTag("cogload-draft"),
                        minLines = 3,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onDictate) { Text("Dictate") }
                        Button(onClick = onSend, enabled = sendEnabled, modifier = Modifier.testTag("cogload-send")) {
                            Text("Send")
                        }
                    }
                }
                else -> {
                    lines.forEach { Text(it, color = Palette.Ink, fontSize = 15.sp) }
                    if (section == "Needs you") TextButton(onClick = onMark) { Text("Mark seen") }
                    if (section == "Queue") actions.forEach { action ->
                        OutlinedButton(onClick = {
                            if (action.kind == "cancel") onCancel(action.id) else onMerge(action.tab)
                        }) { Text(action.label) }
                    }
                }
            }
        }
    }
}
