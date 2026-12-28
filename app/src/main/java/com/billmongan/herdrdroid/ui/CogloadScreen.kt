package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.cogload.COGLOAD_INSTALL_DIR
import com.billmongan.herdrdroid.cogload.CogloadAction
import com.billmongan.herdrdroid.cogload.CogloadCommand
import com.billmongan.herdrdroid.cogload.CogloadPluginInfo
import com.billmongan.herdrdroid.cogload.CogloadPluginStatus
import com.billmongan.herdrdroid.cogload.CogloadPrefs
import com.billmongan.herdrdroid.cogload.CoordinatorFile
import com.billmongan.herdrdroid.cogload.TypingHold
import com.billmongan.herdrdroid.cogload.cardsForSummary
import com.billmongan.herdrdroid.cogload.classifyCogloadPlugin
import com.billmongan.herdrdroid.cogload.cogloadAccepts
import com.billmongan.herdrdroid.cogload.cogloadFailure
import com.billmongan.herdrdroid.cogload.cogloadInstallConfirmation
import com.billmongan.herdrdroid.cogload.cogloadSession
import com.billmongan.herdrdroid.cogload.coordinatorCandidates
import com.billmongan.herdrdroid.cogload.coordinatorChoiceValue
import com.billmongan.herdrdroid.cogload.coordinatorLabel
import com.billmongan.herdrdroid.cogload.coordinatorOptionLabel
import com.billmongan.herdrdroid.cogload.coordinatorOutcome
import com.billmongan.herdrdroid.cogload.coordinatorSend
import com.billmongan.herdrdroid.cogload.coordinatorTab
import com.billmongan.herdrdroid.cogload.coordinatorTarget
import com.billmongan.herdrdroid.cogload.parseBundledCogloadVersion
import com.billmongan.herdrdroid.cogload.parseCards
import com.billmongan.herdrdroid.cogload.parseDecisions
import com.billmongan.herdrdroid.cogload.parseHealth
import com.billmongan.herdrdroid.cogload.parseQueue
import com.billmongan.herdrdroid.cogload.queueActions
import com.billmongan.herdrdroid.cogload.summarizeBoard
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.sameOccupant
import com.billmongan.herdrdroid.plugins.PluginInstallResult
import com.billmongan.herdrdroid.store.Server
import org.json.JSONObject

internal val cogloadSections = listOf("Health", "Queue", "Decisions", "Message")

/** A successful poll clears the note, except the Since follow-up after a failed Needs (races-17ff53439e). */
internal fun cogloadSuccessNote(previous: String?, which: String): String? = if (which == "Since") previous else null

internal fun cogloadSectionSubtitle(section: String): String = when (section) {
    "Status" -> "Counts board cards cached on this phone; no model call and no plugin needed."
    "Needs you" -> "Cards waiting on you plus work finished since your last Mark seen."
    "Health" -> "Pane model, context use, quota, active skills and queued message counts."
    "Queue" -> "Messages waiting for panes (bodies hidden). Cancel drops one; Merge combines a tab's queue."
    "Decisions" -> "Recent rules and quotes recorded in this server's decisions log."
    "Message" -> "It goes to the agent that coordinates on this server."
    else -> ""
}

/** 2.3.5: every setting of the coordinator is here, with or without its plugin, and with or without a coordinator. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CogloadScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val server = vm.current
    val serverId = server?.id
    val serverLabel = server?.label.orEmpty()
    val serverIds = vm.servers.map { it.id }

    LaunchedEffect(serverIds) {
        CogloadPrefs.migratePerServer(context, serverIds)
    }

    var coordinator by remember(serverId) { mutableStateOf(CogloadPrefs.coordinator(context, serverId)) }
    var section by remember { mutableStateOf("Message") }
    val sync = vm.coordinatorSync
    val id = serverId.orEmpty()
    val file = sync.files[id]
    var draft by remember(serverId) { mutableStateOf("") }
    var notice by remember(serverId) { mutableStateOf<String?>(null) }
    var pluginNote by remember(serverId) { mutableStateOf<String?>(null) }
    var lines by remember(serverId) { mutableStateOf<List<String>>(emptyList()) }
    var actions by remember(serverId) { mutableStateOf<List<CogloadAction>>(emptyList()) }
    var sinceMarker by remember(serverId) { mutableStateOf("") }
    var pluginInfo by remember(serverId) { mutableStateOf<CogloadPluginInfo?>(null) }
    var installing by remember(serverId) { mutableStateOf(false) }
    var installProgress by remember(serverId) { mutableStateOf<String?>(null) }
    var installError by remember(serverId) { mutableStateOf<String?>(null) }
    var confirmInstall by remember(serverId) { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }

    val bundledVersion by androidx.compose.runtime.produceState<String?>(null, context) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                context.assets.open("cogload-plugin/herdr-plugin.toml").bufferedReader().use {
                    parseBundledCogloadVersion(it.readText())
                }
            }.getOrNull()
        }
    }

    val herdr = vm.cogloadHerdr()
    val connected = vm.link == Link.CONNECTED && herdr != null
    val isCore = herdr?.backend == Backend.CORE
    val pluginStatus = classifyCogloadPlugin(pluginInfo, bundledVersion, connected, isCore)

    val board by vm.boardStore.state.collectAsState()
    val summary = summarizeBoard(cardsForSummary(board, serverId))
    val generation = remember { intArrayOf(0) }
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
        // races-17ff53439e: a successful Since must not erase a Needs error shown just before it.
        pluginNote = cogloadSuccessNote(pluginNote, which)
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
        if (!cogloadAccepts(ticket, generation[0], askedServer, vm.current?.id, viewOf(which), section)) return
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
                if (!cogloadAccepts(ticket, generation[0], asked, vm.current?.id, "Needs you", section)) return@cogload
                lines = emptyList()
                actions = emptyList()
                show(reply, error, "Needs")
                vm.cogloadSession.cogload(CogloadCommand.Since) { since, sinceError -> accept(ticket, asked, "Since", since, sinceError) }
            }
        }
    }

    fun checkPlugin() {
        val askedServer = vm.current?.id
        if (!connected || isCore) return
        vm.cogloadSession.forgetRoot()
        vm.cogloadSession.inspectPlugin { info, error ->
            if (askedServer != vm.current?.id) return@inspectPlugin
            if (info != null) {
                pluginInfo = info
                if (!info.installed || !info.enabled) {
                    pluginNote = if (!info.installed) "The coordinator plugin is not installed on this server."
                    else "The coordinator plugin is disabled on this server."
                } else {
                    pluginNote = null
                }
            } else if (error != null) {
                pluginNote = error
            }
        }
    }

    fun runInstall() {
        val askedServer = vm.current?.id
        confirmInstall = false
        installing = true
        installError = null
        installProgress = "Preparing coordinator plugin bundle..."
        vm.cogloadSession.installPlugin(
            onProgress = { step -> if (askedServer == vm.current?.id) installProgress = step },
            done = { result ->
                if (askedServer != vm.current?.id) return@installPlugin
                installing = false
                installProgress = null
                when (result) {
                    is PluginInstallResult.Success -> {
                        pluginInfo = result.info
                        pluginNote = null
                        installError = null
                        val ver = result.info.version?.let { "v$it" } ?: "ready"
                        val msg = if (result.initialized) {
                            "Coordinator plugin installed, initialized, and verified ($ver)."
                        } else {
                            "Coordinator plugin enabled and verified ($ver)."
                        }
                        notice = msg
                        vm.cogloadSession.syncTypingHold()
                        if (section != "Status" && section != "Message") load(section, keepNotice = msg)
                    }
                    is PluginInstallResult.Asks -> installError = "Nothing was changed. Something of your own is in the way. Tap Install on the Plugins screen to choose what stays."
                    is PluginInstallResult.Failure -> {
                        installError = "${result.step}: ${result.message}"
                    }
                }
            },
        )
    }

    fun keepQueueError(ticket: Int, asked: String?, reply: JSONObject?, error: String?) {
        if (!cogloadAccepts(ticket, generation[0], asked, vm.current?.id, "Queue", section)) return
        load("Queue", keepNotice = cogloadFailure(reply, error))
    }

    LaunchedEffect(serverId, vm.link, herdr) {
        coordinator = CogloadPrefs.coordinator(context, serverId)
        checkPlugin()
    }

    LaunchedEffect(section, serverId) {
        if (section != "Status" && section != "Message") load(section)
    }

    if (confirmInstall) {
        CogloadInstallConfirmDialog(
            isUpdate = pluginStatus == CogloadPluginStatus.UPDATE_AVAILABLE,
            serverLabel = serverLabel,
            user = server?.user.orEmpty(),
            installedVersion = pluginInfo?.version,
            bundledVersion = bundledVersion,
            onConfirm = ::runInstall,
            onDismiss = { confirmInstall = false },
        )
    }

    if (showHelp) {
        CogloadHelpDialog(onDismiss = { showHelp = false })
    }

    val pausePlace = remember { BringIntoViewRequester() }
    LaunchedEffect(vm.seek) {
        val seek = vm.seek ?: return@LaunchedEffect
        if (seek.startsWith(SEEK_ADVICE)) {
            vm.openAdviceSettings(seek.removePrefix(SEEK_ADVICE).trim().ifBlank { null })
            return@LaunchedEffect
        }
        if (seek != SEEK_PAUSE) return@LaunchedEffect
        // The page is laid out first.
        withFrameNanos { }
        pausePlace.bringIntoView()
        vm.seek = null
    }

    ServerSignInDialogs(vm)
    if (vm.connecting) {
        ServerConnecting(vm.connectNote, vm::cancelConnect)
        return
    }
    CogloadBody(
        coordinator = coordinator,
        candidates = coordinatorCandidates(vm.panes),
        settings = {
            key(id) {
                PluginSettingsButton(vm, com.billmongan.herdrdroid.plugins.AppPlugin.COGLOAD)
                PluginSettingsButton(vm, com.billmongan.herdrdroid.plugins.AppPlugin.ADVICE, "Recommendation settings")
                CoordinatorNow(file, coordinator, vm.panes) { field, value -> sync.edit(id, field, value) }
            }
        },
        serverLabel = serverLabel,
        servers = vm.servers,
        selectedServerId = serverId,
        onServer = { target ->
            if (target != serverId) vm.servers.firstOrNull { it.id == target }?.let { vm.startServer(it) }
        },
        section = section,
        summary = summary,
        lines = lines,
        actions = actions,
        draft = draft,
        notice = vm.error ?: notice,
        pluginNote = pluginNote,
        sendEnabled = id !in sync.queue && draft.isNotBlank() &&
            (file != null || coordinatorSend(vm.panes, coordinator, draft) != null),
        pluginStatus = pluginStatus,
        installedVersion = pluginInfo?.version,
        bundledVersion = bundledVersion,
        installing = installing,
        installProgress = installProgress,
        installError = installError,
        onSection = { section = it },
        onCoordinator = {
            TypingHold.pulse()
            coordinator = it
            if (CogloadPrefs.valid(it)) CogloadPrefs.setCoordinator(context, serverId, it)
        },
        onDraft = { TypingHold.pulse(); draft = it },
        onSend = send@{
            if (file != null) {
                if (file.name != null && !file.paused && file.target(vm.panes) == null && !vm.linkDown) {
                    notice = "The coordinator pane is gone. Your draft is here."
                } else {
                    sync.enqueue(id, draft)
                    draft = ""
                    notice = null
                }
                return@send
            }
            val ready = coordinatorSend(vm.panes, coordinator, draft)
            if (ready == null) {
                notice = if (draft.isBlank()) "Type a message first." else "No single agent pane matches $coordinator."
            } else {
                val name = ready.first.agentName
                var settled = false
                vm.sendMessage(ready.first, ready.second, failed = { why, _ ->
                    settled = true
                    val view = coordinatorOutcome(draft, name, why, false)
                    draft = view.draft
                    notice = view.notice
                }, delivered = {
                    settled = true
                    val view = coordinatorOutcome(draft, name, null, true)
                    draft = view.draft
                    notice = view.notice
                })
                if (!settled) notice = coordinatorOutcome(draft, name, null, false).notice
            }
        },
        onRefresh = {
            checkPlugin()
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
        onInstallPlugin = { confirmInstall = true },
        onRetryInstall = ::runInstall,
        onHelp = { showHelp = true },
        onMenu = { vm.drawerOpen = true },
        sent = {
            sync.queue[id]?.let { Text("Queued: $it", color = Palette.Ink, fontSize = 14.sp) }
            sync.notes[id]?.let { Text(it, color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.polite().testTag("coordinator-sent")) }
        },
        advice = {
            // 2.3.6: the recommendations are the ADVICE plugin's settings, so this page keeps only the link to them.
            Column(Modifier.testTag("coordinator-settings-advice")) {
                Section("Recommendations") {
                    val large = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1f
                    OutlinedButton(onClick = { vm.openAdviceSettings(serverId) },
                        contentPadding = if (large) PaddingValues(8.dp) else androidx.compose.material3.ButtonDefaults.ContentPadding,
                        modifier = Modifier.testTag("coordinator-recommendations-link")) { Text("Recommendations settings") }
                }
            }
        },
        under = {
            key(id) { CoordinatorHandOff(file, vm.panes, sync.notes[id]) { field, value -> sync.edit(id, field, value) } }
            Column(Modifier.bringIntoViewRequester(pausePlace).testTag("coordinator-settings-pause")) { Section("Pause messages") { MessagePauseSettings(vm) } }
        },
    )
}

@Composable
internal fun CoordinatorSections(active: String, onSection: (String) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("coordinator-sections")) {
        val columns = if (maxWidth >= 520.dp) 4 else 2
        val padding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (names in cogloadSections.chunked(columns)) {
                key(names) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (name in names) {
                            key(name) {
                                val cell = Modifier.weight(1f).testTag("coordinator-section-$name")
                                    .semantics { selected = name == active }
                                if (name == active) {
                                    Button(onClick = { onSection(name) }, modifier = cell, contentPadding = padding) { Text(name) }
                                } else {
                                    OutlinedButton(onClick = { onSection(name) }, modifier = cell, contentPadding = padding) { Text(name) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CogloadBody(
    coordinator: String,
    servers: List<Server> = emptyList(),
    selectedServerId: String? = null,
    onServer: (String) -> Unit = {},
    section: String,
    summary: String,
    lines: List<String>,
    actions: List<CogloadAction>,
    draft: String,
    notice: String?,
    pluginNote: String?,
    sendEnabled: Boolean,
    candidates: List<Pane> = emptyList(),
    serverLabel: String = "",
    pluginStatus: CogloadPluginStatus = CogloadPluginStatus.READY,
    installedVersion: String? = null,
    bundledVersion: String? = null,
    installing: Boolean = false,
    installProgress: String? = null,
    installError: String? = null,
    onSection: (String) -> Unit,
    onCoordinator: (String) -> Unit,
    onDraft: (String) -> Unit,
    onSend: () -> Unit,
    onRefresh: () -> Unit,
    onMark: () -> Unit,
    onCancel: (String) -> Unit,
    onMerge: (String) -> Unit,
    onInstallPlugin: () -> Unit = {},
    onRetryInstall: () -> Unit = {},
    onHelp: () -> Unit = {},
    onMenu: () -> Unit,
    settings: (@Composable () -> Unit)? = null,
    advice: @Composable () -> Unit = {},
    /** Under Send: what became of the message. */
    sent: @Composable () -> Unit = {},
    under: @Composable () -> Unit = {},
) {
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        Surface(color = Palette.Card) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onMenu) { Icon(Icons.Filled.Menu, contentDescription = "Menu", tint = Palette.Ink) }
                BarTitle("Coordinator", color = Palette.Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton(onClick = onHelp, modifier = Modifier.testTag("cogload-help-button")) {
                    Icon(Icons.Filled.Info, contentDescription = "Coordinator help", tint = Palette.Ink)
                }
                IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = Palette.Ink) }
            }
        }
        ScreenToast()
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (servers.isNotEmpty()) {
                ServerPicker(servers, selectedServerId, onServer)
            }
            CogloadPluginCard(
                status = pluginStatus,
                installedVersion = installedVersion,
                bundledVersion = bundledVersion,
                installing = installing,
                progress = installProgress,
                error = installError,
                onInstall = onInstallPlugin,
                onRetry = onRetryInstall,
            )
            if (settings != null) settings() else CoordinatorPanePicker(
                coordinator = coordinator,
                candidates = candidates,
                serverLabel = serverLabel,
                onSelect = onCoordinator,
            )
            advice()
            CoordinatorSections(section, onSection)
            Text(
                cogloadSectionSubtitle(section),
                color = Palette.Muted, fontSize = 12.5.sp,
                modifier = Modifier.testTag("cogload-section-help"),
            )
            pluginNote?.let { Text(it, color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.testTag("cogload-plugin")) }
            notice?.let { Text(it, color = Palette.Muted, fontSize = 14.sp, modifier = Modifier.testTag("cogload-notice")); ReportButton(it) }
            when (section) {
                "Status" -> Text(summary, color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.testTag("cogload-summary"))
                "Message" -> {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = onDraft,
                        label = { Text("Your message") },
                        modifier = Modifier.fillMaxWidth().testTag("cogload-draft"),
                        minLines = 3,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onSend, enabled = sendEnabled, modifier = Modifier.testTag("cogload-send")) {
                            Text("Send")
                        }
                    }
                    sent()
                    Text(
                        "Send checks delivery and keeps the draft until the message arrives.",
                        color = Palette.Muted, fontSize = 12.5.sp,
                    )
                }
                else -> {
                    lines.forEach { Text(it, color = Palette.Ink, fontSize = 15.sp) }
                    if (section == "Needs you") {
                        TextButton(onClick = onMark) { Text("Mark seen") }
                        Text(
                            "Moves your last-look mark to now so finished items clear.",
                            color = Palette.Muted, fontSize = 12.5.sp,
                        )
                    }
                    if (section == "Queue" && actions.isNotEmpty()) {
                        actions.forEach { action ->
                            key(action.kind, action.id, action.tab) {
                                OutlinedButton(onClick = {
                                    if (action.kind == "cancel") onCancel(action.id) else onMerge(action.tab)
                                }) { Text(action.label) }
                            }
                        }
                        Text(
                            "Cancel drops one waiting message; Merge combines everything queued for a tab into one send.",
                            color = Palette.Muted, fontSize = 12.5.sp,
                        )
                    }
                }
            }
            under()
        }
    }
}

@Composable
private fun ServerPicker(servers: List<Server>, selectedServerId: String?, onServer: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val selected = servers.firstOrNull { it.id == selectedServerId }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Server", color = Palette.Muted, fontSize = 12.5.sp)
        Box(Modifier.fillMaxWidth()) {
            Surface(
                color = Palette.Card,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, Palette.Line),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = true }
                    .testTag("cogload-server-picker"),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        selected?.name?.ifBlank { selected.id } ?: "No server",
                        color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.weight(1f),
                    )
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Choose server", tint = Palette.Muted)
                }
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                servers.forEach { s ->
                    key(s.id) {
                        DropdownMenuItem(
                            text = { Text(s.name.ifBlank { s.id }) },
                            onClick = { expanded = false; onServer(s.id) },
                            modifier = Modifier.testTag("cogload-server-option-${s.id}"),
                        )
                    }
                }
            }
        }
        Text(
            "Everything on this page is about this server, except the pause at the end.",
            color = Palette.Muted, fontSize = 12.5.sp,
        )
    }
}

@Composable
private fun CoordinatorPanePicker(
    coordinator: String,
    candidates: List<Pane>,
    serverLabel: String,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val matched = coordinatorTarget(candidates, coordinator)
    val selectedText = when {
        matched != null -> coordinatorOptionLabel(matched)
        coordinator.isNotBlank() -> "$coordinator (not open)"
        else -> "Choose an agent pane"
    }
    val heading = if (serverLabel.isNotBlank()) "Coordinator pane ($serverLabel)" else "Coordinator pane"
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(heading, color = Palette.Muted, fontSize = 12.5.sp)
        Box(Modifier.fillMaxWidth()) {
            Surface(
                color = Palette.Card,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, Palette.Line),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = true }
                    .testTag("cogload-coordinator-dropdown"),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(selectedText, color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Choose coordinator pane", tint = Palette.Muted)
                }
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                val rows = rememberSteadyRows(candidates, id = { it.id }, same = ::sameOccupant)
                if (rows.isEmpty()) {
                    DropdownMenuItem(
                        text = { Text("No open agent panes on this server") },
                        onClick = { expanded = false },
                        enabled = false,
                    )
                } else {
                    rows.forEach { (pane, here) -> key(pane.id) {
                        val value = coordinatorChoiceValue(pane, candidates)
                        DropdownMenuItem(
                            text = { Text(coordinatorOptionLabel(pane) + if (here) "" else " (no longer open)") },
                            enabled = here,
                            onClick = {
                                expanded = false
                                onSelect(value)
                            },
                            modifier = Modifier.testTag("cogload-coordinator-option-${pane.id}"),
                        )
                    } }
                }
            }
        }
        Text(
            "Open agent pane on this server that receives your messages. Saved per server.",
            color = Palette.Muted, fontSize = 12.5.sp,
        )
        if (!CogloadPrefs.valid(coordinator)) {
            Text("Use an agent pane such as claude. Copilot cannot be the coordinator.", color = Palette.Muted, fontSize = 12.5.sp)
        }
    }
}

@Composable
private fun CogloadPluginCard(
    status: CogloadPluginStatus,
    installedVersion: String?,
    bundledVersion: String?,
    installing: Boolean,
    progress: String?,
    error: String?,
    onInstall: () -> Unit,
    onRetry: () -> Unit,
) {
    val showCard = installing || error != null ||
        status == CogloadPluginStatus.NOT_INSTALLED ||
        status == CogloadPluginStatus.DISABLED ||
        status == CogloadPluginStatus.UPDATE_AVAILABLE ||
        status == CogloadPluginStatus.UNSUPPORTED_CORE
    if (!showCard) return

    Surface(
        color = Palette.Card,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, Palette.Line),
        modifier = Modifier.fillMaxWidth().testTag("cogload-plugin-card"),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (status) {
                CogloadPluginStatus.UNSUPPORTED_CORE -> Text(
                    "herdr-core cannot run Herdr plugins. Switch this server to the herdr backend in server settings to install the coordinator plugin.",
                    color = Palette.Ink, fontSize = 13.5.sp,
                )
                CogloadPluginStatus.NOT_INSTALLED, CogloadPluginStatus.DISABLED -> {
                    val stateLabel = if (status == CogloadPluginStatus.DISABLED) {
                        "The coordinator plugin is installed on this server but disabled."
                    } else {
                        "The coordinator plugin is not installed on this server yet."
                    }
                    Text(stateLabel, color = Palette.Ink, fontSize = 14.sp)
                    Button(
                        onClick = onInstall,
                        enabled = !installing,
                        modifier = Modifier.testTag("cogload-install-plugin"),
                    ) {
                        Text("Install coordinator plugin")
                    }
                    Text(
                        "Copies the bundled plugin to $COGLOAD_INSTALL_DIR, enables it in Herdr, and verifies with plugin list.",
                        color = Palette.Muted, fontSize = 12.5.sp,
                    )
                }
                CogloadPluginStatus.UPDATE_AVAILABLE -> {
                    Text(
                        "Coordinator plugin update available (installed v${installedVersion ?: "?"}, bundled v${bundledVersion ?: "?"}).",
                        color = Palette.Ink, fontSize = 14.sp,
                    )
                    OutlinedButton(
                        onClick = onInstall,
                        enabled = !installing,
                        modifier = Modifier.testTag("cogload-update-plugin"),
                    ) {
                        Text("Update plugin")
                    }
                    Text(
                        "Overwrites only $COGLOAD_INSTALL_DIR with the bundled plugin files and verifies the version.",
                        color = Palette.Muted, fontSize = 12.5.sp,
                    )
                }
                else -> {}
            }
            progress?.let {
                Text(it, color = Palette.Blue, fontSize = 13.5.sp, modifier = Modifier.testTag("cogload-install-progress"))
            }
            error?.let {
                Text(it, color = Palette.Red, fontSize = 13.5.sp, modifier = Modifier.testTag("cogload-install-error"))
                OutlinedButton(
                    onClick = onRetry,
                    enabled = !installing,
                    modifier = Modifier.testTag("cogload-install-retry"),
                ) {
                    Text("Retry")
                }
            }
        }
    }
}

@Composable
internal fun CogloadInstallConfirmDialog(
    isUpdate: Boolean,
    serverLabel: String,
    user: String,
    installedVersion: String?,
    bundledVersion: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isUpdate) "Update coordinator plugin" else "Install coordinator plugin") },
        text = {
            Text(
                cogloadInstallConfirmation(isUpdate, serverLabel, user, installedVersion, bundledVersion),
                modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).testTag("cogload-install-confirm"),
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(if (isUpdate) "Update" else "Install") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun CogloadHelpDialog(onDismiss: () -> Unit) {
    val entries = listOf(
        "Who coordinates" to "Choose Automatic or an agent on this server. Under Hand-off, set who takes over and when.",
        "Install / Update plugin" to "Uploads the bundled coordinator plugin to $COGLOAD_INSTALL_DIR over SSH, links and enables it in Herdr, and verifies with plugin list. Requires confirmation first; never uses sudo or deletes files.",
        "Refresh" to "Re-checks whether the coordinator plugin is installed and reloads the open section.",
        "Health" to "Shows pane model, reasoning, context use, quota, skills, queued messages and quota holds from the server's health tool.",
        "Queue, Cancel & Merge" to "Lists pending inter-pane messages without their text. Cancel removes one queued entry; Merge folds everything queued for a tab into one send.",
        "Decisions" to "Shows recent entries from the server's decisions log (time, quoted words, rule, section and card).",
        "Message & Send" to "Type a message and tap Send to reach the coordinator of this server.",
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Coordinator help") },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()).testTag("cogload-help-dialog"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                entries.forEach { (term, explanation) ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(term, fontWeight = FontWeight.Bold, color = Palette.Ink, fontSize = 14.sp)
                        Text(explanation, color = Palette.Muted, fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
internal fun CoordinatorFallbackChain(
    order: List<String>,
    onMove: (Int, Int) -> Unit,
    onRemove: (String) -> Unit,
    publicOnly: Collection<String> = emptyList(),
    onPublicOnly: (String, Boolean) -> Unit = { _, _ -> },
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        order.forEachIndexed { index, label ->
            key(label) {
                Column(Modifier.fillMaxWidth()) {
                    Text(label, color = Palette.Ink, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        TextButton(enabled = index > 0, onClick = { onMove(index, index - 1) }) { Text("Up") }
                        TextButton(enabled = index < order.lastIndex, onClick = { onMove(index, index + 1) }) { Text("Down") }
                        TextButton(enabled = order.size > 1, onClick = { onRemove(label) }) { Text("Remove") }
                    }
                    val on = label in publicOnly
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(on, role = Role.Switch) { onPublicOnly(label, it) }
                        .semantics { contentDescription = "Public work only: $label" }.testTag("public-only-$label"),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("Public work only", Modifier.weight(1f), color = Palette.Ink, fontSize = 14.sp)
                        Switch(checked = on, onCheckedChange = null)
                    }
                }
            }
        }
    }
}

/** A button that opens a list: "Automatic" with [automatic], and [choices]. */
@Composable
private fun AgentPicker(title: String, choices: List<String>, automatic: Boolean, pick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text(title) }
        if (open) DropdownMenu(expanded = true, onDismissRequest = { open = false }) {
            if (automatic) DropdownMenuItem(text = { Text("Automatic") }, onClick = { open = false; pick(null) })
            if (choices.isEmpty()) DropdownMenuItem(text = { Text("No more open agents") }, enabled = false, onClick = {})
            rememberSteadyRows(choices, id = { it }).forEach { (label, here) ->
                key(label) {
                    DropdownMenuItem(text = { Text(label) }, enabled = here, onClick = { open = false; pick(label) })
                }
            }
        }
    }
}

private fun coordinatorAgents(panes: List<Pane>) = panes.filter { !it.isProbe && !it.agent.isNullOrBlank() && coordinatorLabel.matches(it.coordinatorTab) }
    .groupBy { it.coordinatorTab }.filterValues { it.size == 1 }.keys.toList()

/** Who coordinates, and the choice of it. */
@Composable
private fun CoordinatorNow(file: CoordinatorFile?, legacy: String, panes: List<Pane>, edit: (String, Any?) -> Unit) {
    Section("Who coordinates") {
        if (file != null) Text(if (file.paused || file.name == null) "No coordinator right now" else "${file.name} coordinates now", color = Palette.Ink)
        AgentPicker(if (file == null) legacy else file.selected ?: "Automatic", coordinatorAgents(panes), automatic = true) { edit("selected", it) }
    }
}

/** Who takes over, when, and which agents take only public work. */
@Composable
private fun CoordinatorHandOff(file: CoordinatorFile?, panes: List<Pane>, note: String?, edit: (String, Any?) -> Unit) {
    val current = file ?: CoordinatorFile()
    val order = current.order
    var percent by remember(current.percent) { mutableStateOf(current.percent.toString()) }
    Section("Hand-off") {
        SettingNote("At this much of its quota the coordinator hands over to the next agent in the list. The one you chose returns when its quota resets.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(percent, { percent = it.filter(Char::isDigit).take(2) }, Modifier.weight(1f),
                label = { Text("Hand off at (50 to 99%)") }, singleLine = true)
            TextButton(enabled = (percent.toIntOrNull() ?: 0) in 50..99,
                onClick = { edit("handoff_percent", percent.toInt()); percent = current.percent.toString() }) { Text("Save") }
        }
        CoordinatorFallbackChain(
            order = order,
            onMove = { from, to ->
                val updated = order.toMutableList()
                val label = updated.removeAt(from)
                updated.add(to, label)
                edit("order", org.json.JSONArray(updated))
            },
            onRemove = { edit("order", org.json.JSONArray(order - it)) },
            publicOnly = current.publicOnly,
            onPublicOnly = { label, on -> edit("public_only", org.json.JSONArray(if (on) current.publicOnly + label else current.publicOnly - label)) },
        )
        if (order.isNotEmpty()) SettingNote("An agent with Public work only is never asked about the coordinator's own questions.")
        AgentPicker("Add agent", coordinatorAgents(panes) - order.toSet(), automatic = false) { if (it != null) edit("order", org.json.JSONArray(order + it)) }
        if (note != null) SettingNote(note)
    }
}
