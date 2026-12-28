package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.quotaOffline
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.sendRemotePromptUntil
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.arrangePanes
import com.billmongan.herdrdroid.quota.QuotaReport
import com.billmongan.herdrdroid.openNewTask
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.plugins.pluginChecks

/**
 * The drawer: every agent (and, since 2.2.18, every plain shell tab) on every server in one list, grouped by status and tagged with its
 * server, then the servers as a quiet status list, then the app's other places. A row opens its
 * agent; a long press renames, pins, or closes it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionDrawer(vm: AppViewModel, opening: Boolean = true, clock: () -> Long = { System.currentTimeMillis() }) {
    val listState = rememberLazyListState()
    LaunchedEffect(opening) {
        if (opening) listState.scrollToItem(0)
    }
    var filter by remember { mutableStateOf("") }
    var onlyServer by remember { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    // The server captured at tap time, not a Boolean over the live current server: the sheet's target
    // must not silently retarget if the current server changes while it is open.
    var creatingTmp by remember { mutableStateOf<Server?>(null) }
    // S3: the temporary-pane entry shows only on a server whose pinned probe says it is supported.
    LaunchedEffect(opening, vm.current?.id) {
        if (opening) vm.current?.id?.let { vm.refreshTmpProbe(it) }
    }
    var closing by remember { mutableStateOf<AppViewModel.Session?>(null) }
    var closingTmp by remember { mutableStateOf<AppViewModel.Session?>(null) }
    var fixtureSession by remember { mutableStateOf<AppViewModel.Session?>(null) }
    var renaming by remember { mutableStateOf<AppViewModel.Session?>(null) }
    var relaying by remember { mutableStateOf<AppViewModel.Session?>(null) }
    @Suppress("UNUSED_VARIABLE") val pins = vm.pinVersion
    @Suppress("UNUSED_VARIABLE") val models = vm.modelsVersion
    @Suppress("UNUSED_VARIABLE") val activity = vm.lastActivityVersion
    // 2.2.17 fix1: ages advance while the drawer stays open, even when nothing changes.
    // fix2/fix4: keying on opening refreshes activityNowMs during composition on reopen
    // (no stale first frame), and each tick advances with maxOf so sleep/close never drifts.
    var activityNowMs by remember(opening, clock) { mutableStateOf(clock()) }
    LaunchedEffect(opening, clock) {
        if (opening) {
            activityNowMs = maxOf(clock(), activityNowMs)
            while (true) {
                kotlinx.coroutines.delay(15_000)
                activityNowMs = maxOf(clock(), activityNowMs + 15_000)
            }
        }
    }
    // 2.2.18: plain shell tabs too, so a tab made with `herdr tab create` shows on the next poll.
    val all = vm.sessions(includeShells = true)
    val needsYou = { e: com.billmongan.herdrdroid.away.AwayEvent -> all.any { it.server.id == e.serverId && it.pane.id == e.paneId && it.status == Status.NEEDS_YOU } }
    val coordinators = all.groupBy { it.server.id }.mapValues { (id, rows) ->
        vm.coordinatorSync.markedPane(id, rows.map { it.pane })
    }
    val shown = all.filter { s ->
        (onlyServer == null || s.server.id == onlyServer) &&
            (filter.isBlank() || listOf(s.pane.agentName, s.pane.tabLabel, s.pane.folder, s.server.label).any { it.contains(filter, ignoreCase = true) })
    }
    val openId = (vm.screen as? Screen.Agent)?.paneId
    // 2.2.32: read again every minute while the drawer is open and the app is in front; the app's own check shares the read.
    val quotaReport by produceState(QuotaReport(), opening, vm.link, vm.current?.id, vm.showQuotas, vm.inFront) {
        if (!opening || !vm.showQuotas || vm.link != Link.CONNECTED || vm.current == null) value = QuotaReport()
        else while (vm.inFront) {
            value = vm.savedQuotaReport()
            kotlinx.coroutines.delay(60_000)
        }
    }
    Column(Modifier.fillMaxHeight().width(320.dp).background(Palette.Ground).systemBarsPadding().testTag("session-drawer")) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            BarTitle("HerdrDroid", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Palette.Ink, modifier = Modifier.weight(1f))
        }
        // One row for both, so the list below keeps its height; with large letters one under the other.
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val words = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
            Button(
                onClick = { creating = true },
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Palette.Blue, contentColor = Palette.OnBlue),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                modifier = Modifier.weight(labelShare("＋ New session", words, 18.dp)).width(IntrinsicSize.Max)
                    .heightIn(min = 48.dp).semantics { contentDescription = "New session" },
            ) { Text("＋ New session", fontWeight = FontWeight.SemiBold) }
            Button(
                onClick = vm::openNewTask,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Palette.BlueSoft, contentColor = Palette.Blue),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                modifier = Modifier.weight(labelShare("＋ New task", words, 18.dp)).width(IntrinsicSize.Max)
                    .heightIn(min = 48.dp).semantics { contentDescription = "New task" },
            ) { Text("＋ New task", fontWeight = FontWeight.SemiBold) }
        }
        WaitingBar(vm.openQuestionCount()) { vm.drawerOpen = false; vm.screen = Screen.Questions }
        val currentId = vm.current?.id
        val tmpSupported = currentId != null && (vm.tmpProbeFor(currentId) as? com.billmongan.herdrdroid.herdr.TmpProbeResult.Supported)?.probe?.launcher == true
        if (tmpSupported) {
            Button(
                onClick = { creatingTmp = vm.current },
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Palette.BlueSoft, contentColor = Palette.Blue),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            ) { Text("＋ New temporary pane", fontWeight = FontWeight.SemiBold) }
        }
        OutlinedTextField(
            filter, { filter = it }, singleLine = true,
            placeholder = { Text("Search sessions") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                .heightIn(min = 48.dp).semantics { contentDescription = "Search sessions" },
        )
        if (quotaReport.shown) QuotaReportNote(quotaReport, activityNowMs)
        vm.sessionBusy?.let { Text(it, color = Palette.Blue, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp)) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("session-drawer-list"), state = listState) {
            val row: @Composable (AppViewModel.Session) -> Unit = { s ->
                SessionRow(
                    vm, s, marked = coordinators[s.server.id] == s.pane.id, open = s.current && s.pane.id == openId, model = vm.modelFor(s.server.id, s.pane.id),
                    quota = vm.quotaFor(s.server.id, s.pane, s.current),
                    lastActivity = vm.lastActivityText(s.server.id, s.pane, activityNowMs, shownStatus = s.status),
                    warningCount = vm.warningFor(s.pane, s.server.id), draft = s.paneDraft,
                    chatDraft = s.pending,
                    // 2.3.7: whatever waits for the user shows as waiting, also when the agent works on.
                    commandPending = s.commandPending || s.asks != null,
                    onOpen = { vm.drawerOpen = false; vm.switchTo(s.server.id, s.pane.id) },
                    onRelay = if (!s.current) ({ relaying = s }) else null,
                    onRename = if (vm.canRename(s.server.id)) ({ renaming = s }) else null, onPin = {
                        // At the top, stay at the top: the list would otherwise keep its first row and hide the pinned one above it.
                        if (!listState.canScrollBackward) listState.requestScrollToItem(0)
                        vm.togglePin(s.server, s.pane)
                    }, onClose = { closing = s },
                    onCloseTmp = { closingTmp = s },
                    onCapture = { fixtureSession = s },
                )
            }
            @Suppress("UNUSED_VARIABLE") val redraw = vm.pinVersion
            // A search shows every match, so nothing is folded while one is typed.
            val arranged = arrangePanes(shown, vm.pins(), { it.server.id }, { it.pane },
                waits = { it.status == Status.NEEDS_YOU || it.commandPending || it.asks != null || it.paneDraft }, fold = filter.isBlank())
            if (arranged.pinned.isNotEmpty()) {
                item(key = "h:Pinned") { GroupLabel("Pinned") }
                items(arranged.pinned, key = { it.server.id + "|" + it.pane.id }) { row(it) }
            }
            val groups = listOf(
                "Unavailable" to setOf(PaneAttention.BLOCKED),
                "Draft in pane" to setOf(PaneAttention.DRAFT),
                "Needs you" to setOf(PaneAttention.QUESTION),
                "Messages waiting" to setOf(PaneAttention.PENDING),
                "Working" to setOf(PaneAttention.WORKING),
                "Done and idle" to setOf(PaneAttention.DONE, PaneAttention.IDLE, PaneAttention.UNKNOWN),
            )
            for ((title, statuses) in groups) {
                val rows = arranged.rest.filter { paneAttention(it.status, it.pending, it.blocked, it.commandPending || it.asks != null, it.paneDraft) in statuses }
                if (rows.isEmpty()) continue
                item(key = "h:$title") { GroupLabel(title) }
                items(rows, key = { it.server.id + "|" + it.pane.id }) { row(it) }
            }
            for ((serverId, rows) in arranged.temporary.entries.sortedBy { it.value.first().server.label.lowercase() }) {
                val unfolded = serverId in vm.prefs.openTemporary
                item(key = "tmp:$serverId") { TemporaryLine(serverId, rows.size, unfolded) { vm.toggleTemporary(serverId) } }
                if (unfolded) items(rows, key = { it.server.id + "|" + it.pane.id }) { row(it) }
            }
            if (shown.isEmpty()) item { Text(if (all.isEmpty()) "No agents yet. Start one with New session." else "Nothing matches.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.padding(16.dp)) }
            item(key = "servers") {
                HorizontalDivider(color = Palette.Line, modifier = Modifier.padding(top = 8.dp))
                GroupLabel("Servers")
            }
            items(vm.serverStates(), key = { "s:" + it.server.id }) { st ->
                val on = onlyServer == st.server.id
                val draftCount = vm.pendingMessagePaneIds(st.server.id).size
                val kind = drawerServerStatusKind(
                    vm.healthFor(st.server.id)?.health, st.reachable, draftCount > 0, vm.serverHasWorkingPane(st.server.id),
                )
                val dot = when (kind) {
                    ServerStatusKind.NEEDS_YOU -> Palette.Orange
                    ServerStatusKind.DOWN -> Palette.Red
                    ServerStatusKind.CHAT_DRAFT -> Palette.DraftPink
                    ServerStatusKind.WORKING -> Palette.Blue
                    ServerStatusKind.UP -> Palette.Green
                    ServerStatusKind.UNCHECKED -> Palette.Line
                }
                Row(
                    Modifier.fillMaxWidth().background(if (on) Palette.BlueSoft else Palette.Ground)
                        .clickable { onlyServer = if (on) null else st.server.id }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(8.dp).background(dot, CircleShape)
                            .semantics { contentDescription = serverStatusDescription(st.server.label, kind, draftCount) }
                            .testTag("drawer-server-status-${st.server.id}"),
                    )
                    Text("  " + st.server.label, color = Palette.Ink, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (draftCount > 0) {
                        ChatDraftBadge(
                            serverDraftBadgeLabel(draftCount),
                            serverDraftDescription(st.server.label, draftCount),
                            modifier = Modifier.padding(end = 6.dp).testTag("drawer-server-draft-${st.server.id}"),
                        )
                    }
                    Text(
                        when (st.reachable) {
                            false -> "unreachable" + (st.seenAt?.let { " " + com.billmongan.herdrdroid.herdr.ago(it).removeSuffix(" ago") } ?: "")
                            else -> "${st.sessions}"
                        },
                        color = Palette.Muted, fontSize = 12.5.sp,
                    )
                }
            }
            item(key = "links") {
                HorizontalDivider(color = Palette.Line, modifier = Modifier.padding(top = 8.dp))
            }
            // 2.3.5 (the user): first what you work with, then the app itself, Settings last.
            item(key = "questions") {
                QuestionsDrawerItem(vm.openQuestionCount(), selected = vm.screen == Screen.Questions) {
                    vm.drawerOpen = false
                    vm.screen = Screen.Questions
                }
            }
            if (vm.boardPageAvailable) item(key = "board") {
                BoardDrawerItem(selected = vm.screen == Screen.Board, onClick = vm::openBoard)
            }
            fun link(label: String, open: () -> Unit) = item(key = if (label == "Settings") "settings" else "link-$label") {
                DrawerLink(label) { vm.drawerOpen = false; vm.cameFrom = emptyList(); vm.seek = null; open() }
            }
            link("Coordinator") { vm.screen = Screen.Cogload }
            link("Release dashboard") { vm.screen = Screen.ReleaseDashboard }
            link("Usage") { vm.screen = Screen.Usage }
            item(key = "links-app") { HorizontalDivider(color = Palette.Line, modifier = Modifier.padding(vertical = 4.dp)) }
            link("Servers") { vm.openServers() }
            // The plugins entry counts the ones a server has an update for, so an outdated server plugin is seen
            // from the drawer instead of a dialog on app start.
            item(key = "link-Plugins") {
                val outdated = vm.pluginChecks.updates.ready.size
                Row(Modifier.fillMaxWidth().clickable {
                    vm.drawerOpen = false; vm.cameFrom = emptyList(); vm.seek = null; vm.screen = Screen.Plugins(vm.screen)
                }.padding(horizontal = 16.dp, vertical = 11.dp).testTag("drawer-plugins")
                    .semantics { contentDescription = if (outdated == 0) "Plugins" else "Plugins, $outdated to update" },
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Plugins", color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    if (outdated > 0) Text(
                        outdated.toString(), color = Palette.OnBlue, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("drawer-plugins-badge").background(Palette.OrangeInk, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            link("Voice Control") { vm.openPart(SettingsPart.VOICE) }
            link("Notifications") { vm.openPart(SettingsPart.NOTIFICATIONS) }
            link("Diagnostics") { vm.openPart(SettingsPart.DIAGNOSTICS) }
            link("Settings") { vm.settingsFind = ""; vm.screen = Screen.Settings(vm.screen) }
            item(key = "bottom") { Spacer(Modifier.height(24.dp)) }
        }
    }
    relaying?.let { session ->
        var target by remember(session.server.id, session.pane.id) { mutableStateOf<AppViewModel.RemotePromptTarget?>(null) }
        var checking by remember(session.server.id, session.pane.id) { mutableStateOf(true) }
        LaunchedEffect(session.server.id, session.pane.id) {
            target = vm.bindRemotePrompt(session)
            checking = false
        }
        var waiting by remember(session.server.id, session.pane.id) { mutableStateOf<String?>(null) }
        val bound = target
        val available = bound != null && vm.remotePromptCurrent(bound)
        ReportScope(vm, session.server.id, session.pane.id) { PromptRelayDialog(
            destination = "${sessionName(session.pane)} on ${session.server.label}",
            checking = checking, available = available,
            onDismiss = { relaying = null },
            onSend = { text ->
                if (bound == null) com.billmongan.herdrdroid.herdr.RelayResult.REFUSED
                else try { vm.sendRemotePromptUntil(session, bound, text, { waiting = it }) { vm.inFront } } finally { waiting = null }
            },
            waiting = waiting,
            onSent = {
                relaying = null
                android.widget.Toast.makeText(vm.getApplication(), "Message sent to ${sessionName(session.pane)} on ${session.server.label}.",
                    android.widget.Toast.LENGTH_SHORT).show()
            },
        ) }
    }
    if (creating) NewSessionDialog(vm) { creating = false }
    if (vm.newTask.open) NewTaskSheet(vm)
    creatingTmp?.let { snap -> NewTmpPaneDialog(vm, snap.id, snap.label) { creatingTmp = null } }
    closing?.let { s -> CloseSessionDialog(s, onDismiss = { closing = null }) { closing = null; vm.closeSession(s.server.id, s.pane) } }
    fixtureSession?.let { ScreenFixtureDialog(vm, it) { fixtureSession = null } }
    closingTmp?.let { s -> CloseSessionDialog(s, temporary = true, onDismiss = { closingTmp = null }) { closingTmp = null; vm.closeTmpSession(s.server.id, s.pane) } }
    renaming?.let { s -> RenameDialog(s, onDismiss = { renaming = null }) { name -> renaming = null; vm.renameSession(s.server.id, s.pane, name) } }
}

@Composable
private fun GroupLabel(text: String) {
    Text(text.uppercase(), color = Palette.Muted, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))
}

@Composable
internal fun QuotaReportNote(report: QuotaReport, nowMs: Long) {
    report.note(nowMs)?.let {
        Text(it, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    }
}

@Composable
private fun DrawerLink(text: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = Palette.Ink, fontSize = 15.sp)
    }
}

/** The session's name: the tab's label when it says more than the agent's own name. */
internal fun sessionName(p: Pane): String {
    val label = p.tabLabel.trim()
    return if (label.isBlank() || label.equals(p.agent, ignoreCase = true) || label.equals(p.agentName, ignoreCase = true)) p.agentName else "${p.agentName} · $label"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
// Keeps both release-base lastActivity and guarded tmp-pane close (vm + onCloseTmp).
private fun SessionRow(vm: AppViewModel, s: AppViewModel.Session, marked: Boolean, open: Boolean, model: String?, quota: QuotaReading? = null, warningCount: Int?, draft: Boolean, chatDraft: Boolean = false, commandPending: Boolean = false, lastActivity: String? = null, onOpen: () -> Unit, onRelay: (() -> Unit)?, onRename: (() -> Unit)?, onPin: () -> Unit, onClose: () -> Unit, onCloseTmp: (() -> Unit)?, onCapture: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    // The temporary close is offered only after a fresh pinned status match on this row's exact
    // label and tab id; anything less (unknown registry, unregistered pair) offers nothing.
    var tmpOffered by remember(s.pane.id) { mutableStateOf(false) }
    LaunchedEffect(menu, s.pane.id) {
        tmpOffered = false
        if (menu && onCloseTmp != null) {
            tmpOffered = vm.refreshTmpClose(s.server.id, s.pane)
        }
    }
    val paneName = (if (marked) "◆ " else "") + sessionName(s.pane)
    val status = look(s.status, draft = draft, chatDraft = chatDraft, blocked = s.blocked, command = commandPending)
    val pink = paneAttention(s.status, chatDraft, s.blocked, commandPending, draft) == PaneAttention.PENDING
    val statusDot = if (pink) Palette.DraftPink else status.ink
    val statusDesc = if (pink) "$paneName: message waiting" else status.label
    Box {
        Row(
            Modifier.fillMaxWidth().background(if (open) Palette.BlueSoft else Palette.Ground)
                .combinedClickable(onClick = onOpen, onLongClick = { menu = true })
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(9.dp).background(statusDot, CircleShape)
                    .semantics { contentDescription = statusDesc },
            ) { HeldAnswerMark(vm.heldAnswers[s.server.id to s.pane.id], s.pane.id, asking = s.status == Status.NEEDS_YOU || commandPending) }
            Column(Modifier.weight(1f).padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                NameAndBadges({
                    Text(
                        (if (s.status == Status.NEEDS_YOU || s.asks != null) "! " else "") + paneName + (if (s.pinned) "  ★" else ""),
                        color = Palette.Ink, fontSize = 14.5.sp, fontWeight = if (open) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }) {
                    if (chatDraft) {
                        ChatDraftBadge(
                            "Draft",
                            paneChatDraftDescription(paneName),
                            modifier = Modifier.testTag("drawer-pane-draft-${s.server.id}-${s.pane.id}"),
                        )
                    }
                    warningCount?.let { PaneWarningBadge(it) }
                    // The session on screen now (the user asked what the old blue check meant: it read as "done").
                    if (open) Text("open", color = Palette.Blue, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                Text(
                    listOfNotNull(s.server.label, s.pane.folder).filter { it.isNotBlank() }.joinToString(" · "),
                    color = Palette.Muted, fontSize = 12.sp,
                    maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1f) 1 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis,
                )
                s.pane.telegramHeading?.let { ProseLine(it) }
                s.asks?.let { ProseLine(it) }
                // 2.2.32: a line of its own, as on the cards, wrapped and never cut.
                model?.let { Text(it, color = Palette.Blue, fontSize = 12.sp) }
                // Both lines read the app's usage reading, so the percent and the badge cannot
                // disagree about the same pane; the pane's own reading is the fallback when the
                // app has none.
                val paneQuota = com.billmongan.herdrdroid.herdr.shownPaneQuota(quota, s.pane, model, vm.quotaOffline(s.server.id))
                if (vm.showQuotas && (s.pane.agent != null || paneQuota != null)) {
                    AgentQuota(paneQuota, quota, model, vm.holdFor(s.server.id, s.pane), s.pane.agent, withServer = false)
                }
                if (s.pane.stale) StaleBadge(Modifier.padding(top = 2.dp).testTag("drawer-pane-stale-${s.server.id}-${s.pane.id}"))
                lastActivity?.let { Text(it, color = Palette.Muted, fontSize = 11.sp) }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Report how this screen is read") }, onClick = { menu = false; onCapture() })
            if (onRelay != null) DropdownMenuItem(text = { Text("Send prompt…") }, onClick = { menu = false; onRelay() })
            // herdr-core can't rename, so the item is only there where it works.
            if (onRename != null) DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; onRename() })
            DropdownMenuItem(text = { Text(if (s.pinned) "Unpin" else "Pin to the top") }, onClick = { menu = false; onPin() })
            if (s.pane.agent != null) FollowItem(vm.watching, s.server.id, s.pane) { menu = false }
            if (tmpOffered && onCloseTmp != null) {
                DropdownMenuItem(
                    text = { Text("Close temporary pane…", color = Palette.OrangeInk) },
                    modifier = Modifier.testTag("drawer-close-tmp-${s.pane.id}"),
                    onClick = { menu = false; onCloseTmp() },
                )
            }
            DropdownMenuItem(text = { Text("Close session…", color = Palette.OrangeInk) }, onClick = { menu = false; onClose() })
        }
    }
}

/** Closing ends the agent in that tab. Its folder is never touched. Busy sessions ask twice. */
@Composable
internal fun CloseSessionDialog(s: AppViewModel.Session, temporary: Boolean = false, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    var step by remember { mutableStateOf(0) }
    val busy = s.status == Status.WORKING || s.status == Status.NEEDS_YOU
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (step == 0) "Close \"${s.pane.tabLabel.ifBlank { s.pane.agentName }}\" on ${s.server.label}?" else "It is ${if (s.status == Status.WORKING) "still working" else "waiting on you"}. Close it anyway?") },
        text = {
            Text(
                if (step == 0) {
                    if (temporary) {
                        "This ends its agent. Its folder is not touched and its row in the temporary panes list is removed."
                    } else {
                        "This ends the ${s.pane.agentName} session in that tab. Files in ${s.pane.cwd.ifBlank { "its folder" }} are not touched."
                    }
                } else "Whatever it is doing now stops, and its unsaved work in the conversation is gone. The folder is still not touched.",
            )
        },
        confirmButton = {
            Button(onClick = { if (step == 0 && busy) step = 1 else onConfirm() }, colors = ButtonDefaults.buttonColors(containerColor = Palette.Orange)) {
                Text(if (step == 0) "Close session" else "Close it anyway")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Keep") } },
    )
}

@Composable
private fun RenameDialog(s: AppViewModel.Session, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(s.pane.tabLabel) }
    FieldDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename session") },
        text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { Button(enabled = name.isNotBlank(), onClick = { onSave(name.trim()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * New session: a name, a server, one of the agents installed there, a folder (recent ones offered),
 * and an optional first message.
 */
@Composable
internal fun NewSessionDialog(vm: AppViewModel, installed: suspend (String) -> List<String> = vm::installedAgents, onDismiss: () -> Unit) {
    val reachable = vm.serverStates().filter { it.reachable == true }.map { it.server }
    // The first one that is there is kept, also one that connects while this is open. It never changes to another by itself.
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val offered = reachable.firstOrNull { it.id == vm.current?.id } ?: reachable.firstOrNull()
    LaunchedEffect(offered?.id) { if (picked == null) picked = offered?.id }
    val server = reachable.firstOrNull { it.id == picked }
    var agents by remember { mutableStateOf<List<String>?>(null) }
    var kind by remember { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var folder by rememberSaveable { mutableStateOf("~") }
    var first by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(server?.id) {
        agents = null
        // One that dropped and came back keeps the agent that was picked.
        server?.let { s -> agents = installed(s.id).also { found -> kind = kind?.takeIf { it in found } ?: found.firstOrNull() } }
    }
    FieldDialog(
        onDismissRequest = onDismiss,
        title = { Text("New session") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }, placeholder = { Text("course-tutorial") }, modifier = Modifier.fillMaxWidth())
                ServerAndAgentFields(reachable, server, { picked = it.id; kind = null }, agents, kind, vm.waitsForServer(picked)) { kind = it }
                FolderField(vm, server?.id, folder) { folder = it }
                OutlinedTextField(first, { first = it }, label = { Text("First message (optional)") }, maxLines = 4, modifier = Modifier.fillMaxWidth())
                Text("A new tab on that server. Closing the session later never deletes the folder.", color = Palette.Muted, fontSize = 12.sp)
            }
        },
        confirmButton = {
            Button(enabled = server != null && agents != null && kind != null && name.isNotBlank() && vm.sessionBusy == null, onClick = {
                vm.newSession(checkNotNull(server).id, kind!!, folder.trim(), name.trim(), first.trim().ifBlank { null })
                onDismiss()
            }) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** What the server field says while the server [wanted], or the open one, can't be used yet. */
internal fun AppViewModel.waitsForServer(wanted: String?): String {
    val s = servers.firstOrNull { it.id == wanted } ?: current ?: servers.firstOrNull() ?: return "Add a server first"
    return if (s.id == current?.id && link == com.billmongan.herdrdroid.Link.RECONNECTING) "Reconnecting to ${s.label}…" else "${s.label} isn't connected"
}

/** The server and agent fields of New session and New task. With no [server], [waits] says why. */
@Composable
internal fun ServerAndAgentFields(
    reachable: List<Server>, server: Server?, onServer: (Server) -> Unit, agents: List<String>?, kind: String?, waits: String, onKind: (String) -> Unit,
) {
    var pickServer by remember { mutableStateOf(false) }
    var pickAgent by remember { mutableStateOf(false) }
    Box {
        OutlinedTextField(server?.label ?: waits, {}, readOnly = true, label = { Text("Server") }, modifier = Modifier.fillMaxWidth(),
            trailingIcon = { if (reachable.isNotEmpty()) TextButton(onClick = { pickServer = true }) { Text("Change") } },
            supportingText = if (server != null) null else ({ Text("This goes on by itself when it connects.", modifier = Modifier.polite().testTag("server-waits")) }))
        DropdownMenu(expanded = pickServer, onDismissRequest = { pickServer = false }) {
            reachable.forEach { s ->
                androidx.compose.runtime.key(s.id) {
                    DropdownMenuItem(text = { Text(s.label) }, onClick = { pickServer = false; if (s.id != server?.id) onServer(s) })
                }
            }
        }
    }
    Box {
        OutlinedTextField(
            if (server == null) kind ?: "Known once it connects" else if (agents == null) "Checking what's installed…" else kind ?: "No agents found there", {}, readOnly = true, label = { Text("Agent") }, modifier = Modifier.fillMaxWidth(),
            trailingIcon = { if (!agents.isNullOrEmpty()) TextButton(onClick = { pickAgent = true }) { Text("Change") } },
        )
        DropdownMenu(expanded = pickAgent, onDismissRequest = { pickAgent = false }) {
            agents.orEmpty().forEach { a ->
                androidx.compose.runtime.key(server?.id, a) {
                    DropdownMenuItem(text = { Text(a) }, onClick = { pickAgent = false; onKind(a) })
                }
            }
        }
    }
}

/** The folder field of New session and New task, with the server's recent folders. */
@Composable
internal fun FolderField(vm: AppViewModel, serverId: String?, folder: String, onFolder: (String) -> Unit) {
    val recent = vm.sessions().filter { it.server.id == serverId }.map { it.pane.cwd }.filter { it.isNotBlank() }.distinct().take(3)
    OutlinedTextField(folder, onFolder, singleLine = true, label = { Text("Folder") }, modifier = Modifier.fillMaxWidth())
    if (recent.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        recent.forEach { r ->
            androidx.compose.runtime.key(serverId, r) {
                ComposerChip(r.substringAfterLast('/').ifBlank { r }, folder == r) { onFolder(r) }
            }
        }
    }
}
