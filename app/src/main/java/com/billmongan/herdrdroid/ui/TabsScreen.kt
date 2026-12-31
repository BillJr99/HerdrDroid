package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.sendShareTo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.remember
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.panePaceFor
import com.billmongan.herdrdroid.quotaOffline
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.agentUseSummary
import com.billmongan.herdrdroid.openContextParts
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.arrangePanes
import com.billmongan.herdrdroid.store.Pins
import androidx.compose.foundation.combinedClickable
import com.billmongan.herdrdroid.herdr.sameOccupant
import com.billmongan.herdrdroid.questions.waitingBangCard
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Filter(val label: String) { ALL("All"), NEEDS("Needs you"), WORKING("Working"), IDLE("Idle") }

private fun Filter.matches(p: Pane, command: Boolean = false) = when (this) {
    Filter.ALL -> true
    Filter.NEEDS -> p.status == Status.NEEDS_YOU || command
    Filter.WORKING -> p.status == Status.WORKING
    Filter.IDLE -> p.status == Status.IDLE || p.status == Status.DONE || p.status == Status.UNKNOWN
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun TabsScreen(vm: AppViewModel) {
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    val scope = rememberCoroutineScope()

    // Coming back to the card list checks any usage reading that is due, without waiting for the timer.
    LaunchedEffect(Unit) { vm.refreshQuotasSoon(force = false) }

    // Panes every 3 seconds; the one-line previews every 9.
    LaunchedEffect(vm.current?.id) {
        var tick = 0
        while (true) {
            vm.refreshPanes()
            if (tick % 3 == 0) vm.refreshPreviews()
            tick++
            delay(3_000)
        }
    }

    // Agents with subagents or background shells still running show as working.
    // Done turns idle once opened here or after 30 minutes.
    val serverId = vm.current?.id
    val pending = serverId?.let { vm.pendingMessagePaneIds(it) }.orEmpty()
    val drafts = serverId?.let { vm.stuckPaneDraftIds(it) }.orEmpty()
    val commands = serverId?.let { sid -> commandPaneIds(vm.panes) { vm.waitingBangCard(sid, it) } }.orEmpty()
    val blocked = serverId?.let(vm::paneBadgesBlocked) == true
    val panes0 = vm.panes.map { p -> vm.shownStatus(p).let { s -> (if (s != p.status) p.copy(status = s) else p).copy(stale = "${vm.current?.id}|${p.id}" in vm.stalePanes) } }
    // 2.2.33: done, but its message asks you something.
    // 2.3.7: or it has a request in the approval queue. Either shows as waiting, also when the agent works on.
    val asking = panes0.mapNotNull { p -> serverId?.let { vm.prose.of(it, p)?.line() ?: vm.waiting.lineOf(it, p, panes0) }?.let { p.id to it } }.toMap()
    val commandPending = commands + asking.keys
    val panes = panes0.sortedWith(compareBy({ paneAttention(it.status, it.id in pending, blocked, it.id in commandPending, it.id in drafts) }, { it.id }))
    // 2.2.20: the agents "Stop everything…" listed when it was tapped, for this server; null while it is closed.
    var stopAll by remember(serverId) { mutableStateOf<List<Pane>?>(null) }
    var boardSetupConfirmation by remember { mutableStateOf<AppViewModel.BoardSetupTarget?>(null) }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        Surface(color = Palette.Card, border = BorderStroke(1.dp, Palette.Line)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 14.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Back to the list of machines (disconnects, like the back gesture).
                IconButton(onClick = { vm.disconnect() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to servers", tint = Palette.Ink)
                }
                Column(Modifier.weight(1f)) {
                    // The machine's name opens a menu of the other machines, to switch quickly.
                    Box {
                        var machines by remember { mutableStateOf(false) }
                        Row(Modifier.clickable { machines = true }, verticalAlignment = Alignment.CenterVertically) {
                            Text(vm.current?.label ?: "", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Palette.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            Text(" ▾", fontSize = 18.sp, color = Palette.Muted)
                        }
                        DropdownMenu(expanded = machines, onDismissRequest = { machines = false }) {
                            rememberSteadyRows(vm.servers.filter { it.id != vm.current?.id }, id = { it.id }).forEach { (s, here) -> key(s.id) {
                                val h = vm.healthFor(s.id)
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(s.label)
                                            // Always one line (an empty text is lower than a line), so a check that comes in does not move the rows below.
                                            Text(if (here) h?.line?.ifBlank { null } ?: " " else "No longer in the list", fontSize = 12.sp, color = Palette.Muted,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    },
                                    enabled = here,
                                    onClick = { machines = false; vm.switchServer(s) },
                                )
                            } }
                            // 2.2.5: the list opens over this server, so Back returns here instead of leaving the app.
                            DropdownMenuItem(text = { Text("Servers") }, onClick = { machines = false; vm.showAllServers() })
                        }
                    }
                    LinkLabel(vm, " · ${panes.size} tabs · v${com.billmongan.herdrdroid.BuildConfig.VERSION_NAME}")
                }
                IconButton(onClick = { scope.launch { vm.refreshPanes(); vm.refreshPreviews() }; vm.refreshQuotasSoon() }) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = Palette.Ink)
                }
                Box {
                    var menu by remember { mutableStateOf(false) }
                    ChatMoreButton { menu = true }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Files") }, onClick = { menu = false; vm.openFiles("~") })
                        DropdownMenuItem(text = { Text("Past conversations") }, onClick = { menu = false; vm.screen = Screen.Search })
                        DropdownMenuItem(text = { Text("Usage") }, onClick = { menu = false; vm.screen = Screen.Usage })
                        // 2.2.20: the open menu keeps the items it opened with; one that no longer applies is grey.
                        val setup = vm.servers.firstOrNull { it.id == vm.current?.id }?.let(vm::boardSetupTarget)
                        val board = remember { vm.boardPageAvailable }
                        remember { setup }?.let { target ->
                            DropdownMenuItem(
                                text = { Text((target.kind.action ?: "Set up a board") + " on this server") },
                                enabled = setup != null,
                                onClick = { menu = false; boardSetupConfirmation = target },
                            )
                        }
                        // Greyed and saying why when nothing is working (1.2.7: it stayed orange while
                        // disabled, so it looked like a button that did nothing).
                        val anyWorking = panes.any(::stopsWithEverything)
                        DropdownMenuItem(
                            text = { Text(if (anyWorking) "Stop everything…" else "Stop everything (nothing is working)", color = if (anyWorking) Palette.OrangeInk else Palette.Muted,
                                maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            enabled = anyWorking,
                            onClick = { menu = false; stopAll = panes.filter(::stopsWithEverything) },
                        )
                        // 2.3.5: in the order of the left menu.
                        if (board) DropdownMenuItem(text = { Text("Board") }, enabled = vm.boardPageAvailable, onClick = { menu = false; vm.openBoard() })
                        DropdownMenuItem(text = { Text("Waiting on you") }, onClick = { menu = false; vm.screen = Screen.Questions })
                        DropdownMenuItem(text = { Text("Plugins") }, onClick = { menu = false; vm.screen = Screen.Plugins(Screen.Tabs) })
                        DropdownMenuItem(text = { Text("Settings") }, onClick = { menu = false; vm.screen = Screen.Settings(Screen.Tabs) })
                        ChatTools(vm) { menu = false }
                    }
                }

            }
        }
        ScreenToast()
        WhatsNewLine(vm, com.billmongan.herdrdroid.BuildConfig.VERSION_NAME)
        ServerBanners(vm)
        WaitingBar(vm.openQuestionCount()) { vm.screen = Screen.Questions }
        FlowRow(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Filter.entries.forEach { f ->
                val n = panes.count { f.matches(it, it.id in commandPending) }
                val needs = f == Filter.NEEDS && n > 0
                FilterChip(
                    selected = filter == f,
                    onClick = { filter = f },
                    label = { Text("${f.label} $n", fontWeight = FontWeight.SemiBold) },
                    border = FilterChipDefaults.filterChipBorder(enabled = true, selected = filter == f, borderColor = Palette.Line),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = if (needs) Palette.OrangeSoft else Palette.Card,
                        labelColor = if (needs) Palette.OrangeInk else Palette.Ink,
                        selectedContainerColor = Palette.Ink,
                        selectedLabelColor = Palette.Ground,
                    ),
                )
            }
        }
        val list = androidx.compose.foundation.lazy.rememberLazyListState()
        PullRefresh({ vm.refreshPanes(); vm.refreshPreviews(); vm.refreshQuotasSoon() }, Modifier.weight(1f)) {
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Something shared from another app, waiting for an agent.
            vm.pendingShare?.let { sh ->
                item(key = "_share") {
                    var picking by remember { mutableStateOf(false) }
                    Surface(shape = RoundedCornerShape(16.dp), color = Palette.BlueSoft, border = BorderStroke(1.dp, Palette.Blue)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Shared with HerdrDroid", color = Palette.Blue, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(
                                listOfNotNull(sh.text?.takeIf { it.isNotBlank() }, sh.uri?.let { "A file (it will be uploaded to ~/.herdrdroid/inbox)" }).joinToString("\n"),
                                color = Palette.Ink, fontSize = 13.5.sp, maxLines = 4, overflow = TextOverflow.Ellipsis,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { picking = true }) { Text("Send to an agent…") }
                                TextButton(onClick = { vm.discardShare() }) { Text("Discard") }
                            }
                        }
                    }
                    if (picking) ForwardPicker(vm, exclude = null, onPick = { to -> picking = false; vm.sendShareTo(to) }, onDismiss = { picking = false })
                }
            }
            // Agents on the other watched servers that are waiting on you.
            val elsewhere = vm.fleetStates.values.flatMap { st -> st.panes.filter { it.status == Status.NEEDS_YOU || vm.prose.of(st.server.id, it) != null || vm.waiting.lineOf(st.server.id, it, st.panes) != null }.map { st.server to it } }
            if (elsewhere.isNotEmpty() && filter != Filter.IDLE && filter != Filter.WORKING) {
                item(key = "_elsewhere") {
                    Text("Needs you on other servers", color = Palette.OrangeInk, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
                }
                items(elsewhere, key = { "x:" + it.first.id + it.second.id }) { (server, p) ->
                    Surface(
                        shape = RoundedCornerShape(16.dp), color = Palette.Card, border = BorderStroke(2.dp, Palette.Orange),
                        modifier = Modifier.fillMaxWidth().clickable { vm.switchTo(server.id, p.id) },
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            val asks = vm.prose.of(server.id, p)?.line() ?: vm.waiting.lineOf(server.id, p, vm.fleetStates[server.id]?.panes.orEmpty())
                            AgentTile(p.initial, p.status, size = 36, command = asks != null)
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text(sessionName(p), color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                p.telegramHeading?.let { ProseLine(it) }
                                asks?.let { ProseLine(it) }
                                Text("on ${server.label} · tap to switch", color = Palette.Muted, fontSize = 12.5.sp)
                                val model = vm.modelFor(server.id, p.id)
                                model?.let { Text(it, color = Palette.Blue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                                val saved = vm.servers.firstOrNull { it.id == server.id }
                                if (vm.showQuotas && saved?.paneQuotaCommand == server.paneQuotaCommand && saved != null) {
                                    val usage = vm.panePaceFor(server.id, p, false)
                                    AgentQuota(com.billmongan.herdrdroid.herdr.shownPaneQuota(usage, p, model, vm.quotaOffline(server.id)), usage, model, vm.holdFor(server.id, p), p.agent, withServer = false)
                                }
                            }
                        }
                    }
                }
            }
            val shown = panes.filter { filter.matches(it, it.id in commandPending) }
            @Suppress("UNUSED_VARIABLE") val redraw = vm.pinVersion
            val here = vm.current?.id.orEmpty()
            val pins = vm.pins()
            val arranged = arrangePanes(shown, pins, { here }, { it },
                waits = { it.status == Status.NEEDS_YOU || it.id in commandPending || it.id in drafts })
            val card: @Composable (Pane) -> Unit = { p ->
                var menu by remember { mutableStateOf(false) }
                var useOpen by remember { mutableStateOf(false) }
                val usage = vm.panePaceFor(here, p, true)
                val pinned = Pins.isPinned(pins, here, p)
                Box {
                    PaneCard(
                        p.copy(quotaHold = vm.holdFor(here, p)),
                        vm.previews[p.id].orEmpty(), model = vm.modelLine(p.id), quota = usage,
                        showQuotas = vm.showQuotas,
                        paneQuota = com.billmongan.herdrdroid.herdr.shownPaneQuota(usage, p, vm.modelLine(p.id), vm.quotaOffline(here)),
                        agentUse = p.agent?.let { vm.agentUseSummary(here, it, p.cwd) },
                        onUseTap = p.agent?.let { a -> {
                            vm.openContextParts(here, a, p.cwd, p.namedSession ?: p.sessionLog)
                            useOpen = true
                        } },
                        checking = false, warningCount = vm.warningFor(p),
                        underneath = vm.workCounts[p.id] ?: 0,
                        git = vm.gitInfo[p.cwd], draft = p.id in drafts,
                        chatDraft = p.id in pending, blocked = blocked, commandPending = p.id in commandPending, asks = asking[p.id],
                        answer = vm.heldAnswers[here to p.id], pinned = pinned,
                        onLongClick = { menu = true },
                    ) { vm.openPane(p.id) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(if (pinned) "Unpin" else "Pin to the top") },
                            onClick = {
                                menu = false
                                // The list keeps its first card in view, so at the top a card pinned above it would be out of sight.
                                if (!list.canScrollBackward) list.requestScrollToItem(0)
                                vm.current?.let { vm.togglePin(it, p) }
                            })
                    }
                    val useKey = "$here|${p.agent.orEmpty()}|${p.cwd}"
                    if (useOpen) when {
                        shouldShowPartsSheet(true, vm.contextParts.parts[useKey]) ->
                            ContextPartsSheet(vm.contextParts.parts[useKey]!!) { useOpen = false }
                        useKey in vm.contextParts.loading -> AlertDialog(
                            onDismissRequest = { useOpen = false },
                            confirmButton = { TextButton(onClick = { useOpen = false }) { Text("Close") } },
                            text = { Text("Reading the log…") },
                        )
                        vm.contextParts.failed[useKey] == true -> AlertDialog(
                            onDismissRequest = { useOpen = false },
                            confirmButton = { TextButton(onClick = {
                                vm.openContextParts(here, p.agent.orEmpty(), p.cwd, p.namedSession ?: p.sessionLog)
                            }) { Text("Try again") } },
                            text = { Text("Could not read the log.") },
                        )
                    }
                }
            }
            items(arranged.pinned, key = { it.id }) { card(it) }
            val byWorkspace = arranged.rest.groupBy { it.workspaceId }
            byWorkspace.forEach { (ws, list) ->
                if (byWorkspace.size > 1) {
                    item(key = "_ws:$ws") {
                        // Each workspace rolls up to its most urgent agent state.
                        val urgent = list.first()
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                            Text("Workspace $ws  ", color = Palette.Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            StatusPill(urgent.status, draft = urgent.id in drafts, chatDraft = urgent.id in pending, blocked = blocked, command = urgent.id in commandPending)
                        }
                    }
                }
                items(list, key = { it.id }) { card(it) }
            }
            arranged.temporary[here]?.let { folded ->
                val unfolded = here in vm.prefs.openTemporary
                item(key = "_temporary") { TemporaryLine(here, folded.size, unfolded) { vm.toggleTemporary(here) } }
                if (unfolded) items(folded, key = { it.id }) { card(it) }
            }
            item { Spacer(Modifier.height(96.dp)) }
        }
        }
    }
    }
    boardSetupConfirmation?.let { target ->
        AlertDialog(
            onDismissRequest = { boardSetupConfirmation = null },
            title = { Text((target.kind.action ?: "Set up a board") + "?") },
            text = {
                Text(com.billmongan.herdrdroid.board.boardSetupConfirmation(target.kind, target.server.label, target.server.user))
            },
            confirmButton = {
                TextButton(onClick = { boardSetupConfirmation = null; vm.setUpBoard(target) }) { Text(target.kind.action ?: "Set up board") }
            },
            dismissButton = { TextButton(onClick = { boardSetupConfirmation = null }) { Text("Cancel") } },
        )
    }
    vm.current?.id?.let { server ->
        vm.boardSetupStatus[server]?.let { status ->
            AlertDialog(
                onDismissRequest = { vm.dismissBoardSetupStatus(server) },
                title = { Text("Board setup") },
                text = { Text(status.message) },
                confirmButton = {
                    if (!status.running) TextButton(onClick = { vm.dismissBoardSetupStatus(server) }) { Text("Close") }
                },
            )
        }
    }

    stopAll?.let { listed ->
        // What has finished once stays left out: its next turn began after this question.
        val left = remember(listed) { listed.toMutableList() }
        val still = stillToStop(left, panes).also { s -> left.retainAll { l -> s.any { it.id == l.id } } }
        AlertDialog(
            onDismissRequest = { stopAll = null },
            title = { Text("Stop every working agent?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Each of these gets its own stop key (Esc, or Ctrl+C for Hermes), which ends its current turn. " +
                        "One that finishes, or that starts after this opened, is not stopped.")
                    Text("${still.size} of ${listed.size} will be stopped.", color = Palette.Ink)
                    // One line each, whatever happens to the agent, so the buttons stay where they are.
                    Column {
                        listed.forEach { p ->
                            Text(if (still.any { it.id == p.id }) "• ${sessionName(p)}" else "Left out: ${sessionName(p)}",
                                color = if (still.any { it.id == p.id }) Palette.Ink else Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = still.isNotEmpty(), onClick = { stopAll = null; still.forEach { vm.stopPane(it) } }) {
                    Text("Stop", color = if (still.isEmpty()) Palette.Muted else Palette.OrangeInk)
                }
            },
            dismissButton = { TextButton(onClick = { stopAll = null }) { Text("Cancel") } },
        )
    }
}

private fun stopsWithEverything(p: Pane) = p.status == Status.WORKING && p.agent != null

/** 2.2.20: of the agents "Stop everything" [listed], those [now] shows still at work, with the same session in the pane. */
internal fun stillToStop(listed: List<Pane>, now: List<Pane>): List<Pane> =
    now.filter { p -> stopsWithEverything(p) && listed.any { sameOccupant(it, p) } }

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun PaneCard(
    p: Pane, preview: String, model: String?, quota: QuotaReading?, checking: Boolean,
    warningCount: Int? = null,
    underneath: Int = 0,
    git: com.billmongan.herdrdroid.herdr.GitInfo? = null,
    onClose: (() -> Unit)? = null,
    paneQuota: com.billmongan.herdrdroid.herdr.PaneQuotaReading? = null,
    agentUse: com.billmongan.herdrdroid.herdr.AgentUseSummary? = null,
    onUseTap: (() -> Unit)? = null,
    draft: Boolean = false,
    chatDraft: Boolean = false,
    blocked: Boolean = false,
    commandPending: Boolean = false,
    asks: String? = null,
    answer: com.billmongan.herdrdroid.HeldAnswer? = null,
    showQuotas: Boolean = true,
    pinned: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val attention = paneAttention(p.status, chatDraft, blocked, commandPending, draft)
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Palette.Card,
        border = when (attention) {
            PaneAttention.BLOCKED -> BorderStroke(2.dp, Palette.Red)
            PaneAttention.QUESTION -> BorderStroke(2.dp, Palette.Orange)
            else -> BorderStroke(1.dp, Palette.Line)
        },
        modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        // Just what matters at a glance: who and where (the title), how it is (the status), its
        // model and reasoning (blue), and its usage limits, one per line.
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.Top) {
            Box {
                AgentTile(p.initial, p.status, size = 40, draft = draft, chatDraft = chatDraft, blocked = blocked, command = commandPending)
                HeldAnswerMark(answer, p.id, asking = p.status == Status.NEEDS_YOU || commandPending, at = Alignment.TopEnd)
            }
            Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                // 2.2.32: badges with no room beside the name go under it, so neither is cut at a large font size.
                NameAndBadges({
                    Text(
                        sessionName(p) + (if (pinned) "  ★" else ""),
                        fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Palette.Ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }) {
                    warningCount?.let { PaneWarningBadge(it) }
                    if (chatDraft) {
                        ChatDraftBadge(
                            "Draft",
                            paneChatDraftDescription(p.agentName),
                            modifier = Modifier.testTag("pane-draft-badge-${p.id}"),
                        )
                    }
                    if (attention != PaneAttention.PENDING && attention != PaneAttention.DRAFT) StatusPill(p.status, p.backgroundBusy, p.updatePrompt, draft, blocked = blocked, command = commandPending)
                    if (p.stale) StaleBadge(Modifier.testTag("pane-stale-${p.id}"))
                    if (onClose != null && p.status != Status.WORKING) {
                        Text("✕", color = Palette.Muted, fontSize = 15.sp, modifier = Modifier.clickable { onClose() }.padding(start = 2.dp))
                    }
                }
                if (p.folder.isNotBlank()) Text(p.folder, color = Palette.Muted, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                p.telegramHeading?.let { ProseLine(it) }
                asks?.let { ProseLine(it) }
                model?.let { Text(it, color = Palette.Blue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                quota?.takeIf { it.own }?.let { QuotaChips(it, Modifier.padding(top = 2.dp)) }
                if (showQuotas && p.agent != null) {
                    AgentQuota(paneQuota, quota, model, p.quotaHold, p.agent, withServer = false)
                    agentUse?.let { AgentUseLine(it, onTap = onUseTap) }
                } else if (showQuotas) paneQuota?.let { PaneQuotaText(it, withServer = false) }
            }
        }
    }
}

/** An agent's name with its badges at the right, or under it when they don't fit on one line. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun NameAndBadges(name: @Composable () -> Unit, badges: @Composable () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Box(Modifier.padding(end = 6.dp)) { name() }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) { badges() }
    }
}

@Composable
private fun Badge(text: String, ink: androidx.compose.ui.graphics.Color, bg: androidx.compose.ui.graphics.Color) {
    Text(text, color = ink, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
        modifier = Modifier.background(bg, RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
}

/**
 * The card's one line of the agent's latest output, without the status chrome agents draw at the
 * bottom of their screens (spinners, "esc to interrupt", key hints, mode lines), which the status
 * pill already says. Empty when only chrome is left.
 */
fun cardLine(preview: String): String {
    val t = preview.trim()
    if (t.isEmpty()) return ""
    val chrome = listOf(
        Regex("""^[✶✳✻✽✢✺✹✸✷·*•◐◓◑◒⠋⠙⠹⠸⠼⠴⠦⠧⠇⠏⎿⏺]\s*\S+…"""),
        Regex("""(?i)esc to (interrupt|cancel)|for shortcuts|ctrl\+[a-z] to|shift\+tab|auto mode|bypass permissions|accept edits on|plan mode"""),
        Regex("""(?i)update installed|/restart|restart to (apply|update)|remote control|tip:|press .* to|tab to |context left|auto-compact|tokens\b|↓ ?[\d.]+k?"""),
        Regex("""(?i)^\(?\d+s\s*·"""),
        Regex("""^[»›‖■❯>$%#]\s*$"""),
        Regex("""^[»›‖■⏵]"""),
        Regex("""^[\s─━═│┃╭╮╰╯┌┐└┘├┤┬┴┼\-_|]+(\S{0,20})?[\s─━═│┃╭╮╰╯┌┐└┘\-_|]*$"""),
        // Status lines: context bars and percentages, update notices, agents' own footers.
        Regex("""[█▓▒░▏▎▍▌▋▊▉■□▪▫]{2,}"""),
        Regex("""(?i)\b(context|ctx)\b\s*[:=]?\s*[\d~\-]|\d+(\.\d+)?%\s*(context|ctx|used|left|of)|~?\d+(\.\d+)?[kKmM]\s*/\s*\d+(\.\d+)?[kKmM]|\d+(\.\d+)?%/\d"""),
        Regex("""(?i)update available|new version|version \d+\.\d+.* available|upgrade (available|to)|run .*update|\bv\d+\.\d+\.\d+\b"""),
        Regex("""^\s*(π\s*>|☤|⬢|\?\s)"""),
        Regex("""(?i)/ commands|@ files|! shell|\(auto\)\s*$"""),
    )
    // A line made of three or more "·"-separated short parts is a status bar, not output.
    if (t.count { it == '·' } >= 2 && t.split('·').all { it.trim().length <= 28 }) return ""
    // Box-drawn frames ("│ text │") keep only the text.
    val inner = t.trim('│', '┃', '|', ' ').trim()
    if (inner.isEmpty()) return ""
    return if (chrome.any { it.containsMatchIn(inner) } || inner.count { it.isLetterOrDigit() } < 3) "" else inner
}

internal fun commandPaneIds(panes: List<Pane>, waiting: (Pane) -> Boolean): Set<String> =
    panes.filter(waiting).map { it.id }.toSet()
