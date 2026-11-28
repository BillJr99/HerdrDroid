package com.billmongan.herdrdroid.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardConflict
import com.billmongan.herdrdroid.board.BoardNote
import com.billmongan.herdrdroid.board.BoardState
import com.billmongan.herdrdroid.board.BoardStatus
import com.billmongan.herdrdroid.board.BoardSyncProgress
import com.billmongan.herdrdroid.board.ServerBoard
import java.text.DateFormat
import java.time.Instant
import java.util.Date
import java.util.UUID

internal data class BoardSource(
    val id: String, val label: String, val availability: String? = null, val syncEnabled: Boolean = true,
)

private data class BoardTab(val label: String, val serverId: String? = null, val isAll: Boolean = false) {
    val selectionKey: String get() = when {
        isAll -> "all"
        serverId == null -> "phone"
        else -> "server:$serverId"
    }
}
private data class BoardSelection(val serverId: String?, val cardId: String)

@Composable
internal fun BoardDrawerItem(selected: Boolean, onClick: () -> Unit) {
    Text(
        "Board",
        color = Palette.Ink,
        fontSize = 15.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier.fillMaxWidth().background(if (selected) Palette.BlueSoft else Palette.Ground)
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp).testTag("drawer-board"),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BoardScreen(
    state: BoardState,
    servers: List<BoardSource>,
    onMenu: () -> Unit,
    onBack: () -> Unit,
    onRefresh: (List<String>) -> Unit,
    onSync: (List<String>) -> Unit,
    onRetry: (String) -> Unit,
    onSave: (String?, BoardCard, String?) -> Unit,
    onAddNote: (String?, String, BoardNote) -> Unit,
    onResolve: (String, String, String, Boolean) -> Unit,
    onResolveDuplicate: (String, String, String?) -> Unit,
    handleBack: Boolean = true,
) {
    val destinations = servers.filter(BoardSource::syncEnabled)
    val serverIds = destinations.map(BoardSource::id)
    val tabs = listOf(BoardTab("All", isAll = true), BoardTab("Phone only")) +
        servers.map { BoardTab(it.label, it.id) }
    // Earlier builds saved the default Phone view as two values. Start those upgrades on All.
    var selectionKey by key("board-tab-selection-v2") { rememberSaveable { mutableStateOf(tabs.first().selectionKey) } }
    val index = tabs.indexOfFirst { it.selectionKey == selectionKey }.coerceAtLeast(0)
    val tab = tabs[index]
    val syncIds = if (tab.isAll) serverIds else serverIds.filter { it == tab.serverId }
    var mineOnly by rememberSaveable { mutableStateOf(false) }
    var waitingOnly by rememberSaveable { mutableStateOf(false) }
    var ownerName by rememberSaveable { mutableStateOf("") }
    var selectingOwner by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<BoardSelection?>(null) }
    var editor by remember { mutableStateOf<Pair<String?, BoardCard>?>(null) }
    val active = detail
    val activeCard = active?.let {
        val cards = if (it.serverId == null) state.phone else state.servers[it.serverId]?.cards.orEmpty()
        cards[it.cardId]
    }
    val targetId = active?.takeIf { it.serverId == null }?.let { state.phoneTargets[it.cardId] }
    val activeConflicts = active?.let { selection ->
        selection.serverId?.let(state.servers::get)?.conflicts.orEmpty().filter { it.cardId == selection.cardId }
    }.orEmpty()

    LaunchedEffect(serverIds) { if (serverIds.isNotEmpty()) onRefresh(serverIds) }
    BackHandler(enabled = handleBack) {
        if (detail != null) detail = null else onBack()
    }
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onMenu) { Icon(Icons.Filled.Menu, "All agents", tint = Palette.Ink) }
            Text("Board", Modifier.weight(1f).padding(start = 10.dp), color = Palette.Ink, fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold)
            if (activeCard == null && activeConflicts.isEmpty() && syncIds.isNotEmpty()) {
                IconButton(onClick = { onSync(syncIds) }) {
                    Icon(Icons.Filled.Refresh, "Sync board", tint = Palette.Ink)
                }
            }
        }
        if (active != null && (activeCard != null || activeConflicts.isNotEmpty())) {
            BoardCardDetail(
                card = activeCard,
                conflicts = activeConflicts,
                target = if (active.serverId == null) {
                    if (targetId == null) "Phone only" else servers.firstOrNull { it.id == targetId }?.label ?: "Unavailable"
                } else null,
                author = ownerName.ifBlank { "Phone" },
                onBack = { detail = null },
                onEdit = { card -> editor = active.serverId to card },
                onStatus = { card, status -> onSave(active.serverId, card.moveStatus(status, active.serverId == null), targetId) },
                onNote = { onAddNote(active.serverId, active.cardId, it) },
                onResolve = { field, keepPhone ->
                    active.serverId?.let { onResolve(it, active.cardId, field, keepPhone) }
                },
            )
        } else {
            ScrollableTabRow(selectedTabIndex = index, edgePadding = 10.dp, containerColor = Palette.Ground) {
                tabs.forEach { target ->
                    Tab(
                        selected = target == tab,
                        onClick = { selectionKey = target.selectionKey; detail = null },
                        modifier = Modifier.testTag(
                            when {
                                target.isAll -> "board-tab-all"
                                target.serverId == null -> "board-tab-phone"
                                else -> "board-tab-server-${target.serverId}"
                            },
                        ),
                        text = { Text(target.label, color = Palette.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(mineOnly, onClick = {
                    if (mineOnly) mineOnly = false
                    else if (ownerName.isBlank()) selectingOwner = true
                    else mineOnly = true
                }, label = { Text("Mine") })
                FilterChip(waitingOnly, onClick = { waitingOnly = !waitingOnly }, label = { Text("Waiting") },
                    modifier = Modifier.testTag("board-filter-waiting"))
                if (mineOnly) {
                    TextButton(onClick = { selectingOwner = true }) {
                        Text(ownerName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (tab.serverId == null || syncIds.isNotEmpty()) {
                TextButton(onClick = {
                    editor = tab.serverId to BoardCard(id = UUID.randomUUID().toString(), title = "",
                        owner = ownerName.takeIf(String::isNotBlank))
                }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("New card") }
            }
            val body: @Composable () -> Unit = {
                BoardList(state, servers, tab, waitingOnly, ownerName.takeIf { mineOnly }, onRetry, onResolveDuplicate) { detail = it }
            }
            if (syncIds.isEmpty()) body()
            else PullToRefreshBox(
                isRefreshing = syncIds.all { id ->
                    when (state.servers[id]?.syncProgress) {
                        BoardSyncProgress.APPLYING, BoardSyncProgress.EXPORTING -> true
                        else -> false
                    }
                },
                onRefresh = { onSync(syncIds) },
                modifier = Modifier.fillMaxSize(),
            ) { body() }
        }
    }

    if (selectingOwner) {
        var input by remember { mutableStateOf(ownerName) }
        AlertDialog(
            onDismissRequest = { selectingOwner = false },
            title = { Text("Filter by owner") },
            text = {
                OutlinedTextField(input, { input = it }, label = { Text("Your board owner name") }, singleLine = true)
            },
            confirmButton = {
                TextButton(enabled = input.isNotBlank(), onClick = {
                    ownerName = input.trim()
                    mineOnly = true
                    selectingOwner = false
                }) { Text("Show mine") }
            },
            dismissButton = { TextButton(onClick = { selectingOwner = false }) { Text("Cancel") } },
        )
    }
    editor?.let { (serverId, card) ->
        val board = serverId?.let(state.servers::get)
        val cards = if (serverId == null) state.phone else board?.cards.orEmpty()
        val blockedReason = when {
            board?.conflicts.orEmpty().any { it.cardId == card.id } -> "Resolve the conflict before editing this card."
            card.title.isNotBlank() && cards[card.id] != card ->
                "This card updated while you were editing. Reopen it to see the latest values."
            else -> null
        }
        BoardEditor(card, serverId == null, blockedReason, destinations, state.phoneTargets[card.id],
            onDismiss = { editor = null }) { changed, target ->
            onSave(serverId, changed, target)
            editor = null
            detail = BoardSelection(serverId, changed.id)
        }
    }
}

private fun BoardCard.moveStatus(status: BoardStatus, phone: Boolean): BoardCard = copy(
    status = status,
    nativeStatus = if (phone && nativeStatus == this.status.wire) status.wire else nativeStatus,
)

@Composable
private fun BoardList(
    state: BoardState,
    servers: List<BoardSource>,
    tab: BoardTab,
    waitingOnly: Boolean,
    owner: String?,
    retry: (String) -> Unit,
    resolveDuplicate: (String, String, String?) -> Unit,
    open: (BoardSelection) -> Unit,
) {
    val boards = when {
        tab.isAll -> listOf(null) + servers
        tab.serverId == null -> listOf(null)
        else -> servers.filter { it.id == tab.serverId }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("board-cards")) {
        boards.forEach { source ->
            val sourceId = source?.id
            val serverBoard = sourceId?.let(state.servers::get)
            val cards = serverBoard?.cards.orEmpty()
            val phoneCards = state.phone.values.filter { card ->
                val target = state.phoneTargets[card.id]
                if (sourceId == null) target == null || tab.isAll && servers.none { it.id == target }
                else target == sourceId && card.id !in cards
            }
            val conflicts = serverBoard?.conflicts.orEmpty().groupBy(BoardConflict::cardId)
            val openCards = (cards.values.map { it to sourceId } + phoneCards.map { it to null }).filter { (card, _) ->
                (!waitingOnly || card.status == BoardStatus.WAITING) &&
                    (owner == null || card.owner.equals(owner, ignoreCase = true))
            }.sortedWith(compareBy({ it.first.status.ordinal }, { it.first.title.lowercase() }, { it.first.id }))
            if (tab.isAll) item {
                Text(source?.label ?: "Phone", color = Palette.Ink, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))
            }
            source?.availability?.let { message ->
                item { Text(message, color = Palette.Muted, modifier = Modifier.padding(horizontal = 16.dp)) }
            }
            if (sourceId != null) {
                item { BoardSyncStatus(serverBoard) { retry(sourceId) } }
                items(serverBoard?.duplicates.orEmpty()) { duplicate ->
                    val phone = state.phone[duplicate.phoneId]
                    val matches = duplicate.remoteIds.mapNotNull(cards::get)
                    if (phone != null && matches.isNotEmpty()) {
                        BoardDuplicateCard(phone, matches) { remote -> resolveDuplicate(sourceId, phone.id, remote) }
                    }
                }
            }
            if (openCards.isEmpty() && conflicts.isEmpty()) item {
                Text("No cards", color = Palette.Muted, modifier = Modifier.padding(16.dp))
            }
            items(openCards) { (card, ownerServer) ->
                BoardListCard(card.title, card.status, card.owner, conflicts[card.id].orEmpty().isNotEmpty()) {
                    open(BoardSelection(ownerServer, card.id))
                }
            }
            items(conflicts.keys.filterNot(cards::containsKey)) { id ->
                BoardListCard(id, null, null, true) { open(BoardSelection(sourceId, id)) }
            }
        }
    }
}

@Composable
private fun BoardSyncStatus(board: ServerBoard?, retry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        val lastSync = remember(board?.lastSyncedAt, board?.asOf) {
            val time = board?.lastSyncedAt ?: board?.asOf?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
            time?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) }
        }
        Text(lastSync?.let { "Last synced $it" } ?: "Never synced", fontSize = 12.sp, color = Palette.Muted)
        if (board == null) return@Column
        val status = when {
            board.noAnswer || board.syncProgress == BoardSyncProgress.NO_ANSWER -> "No answer. Showing the cached board."
            board.syncProgress == BoardSyncProgress.APPLYING -> "Sending phone changes"
            board.syncProgress == BoardSyncProgress.EXPORTING -> "Getting server changes"
            board.syncProgress == BoardSyncProgress.SYNCED -> "Synced"
            board.syncProgress == BoardSyncProgress.CONFLICTS -> "Conflicts to resolve"
            board.requestSentAt != null -> "Waiting for the board agent"
            board.syncProgress == BoardSyncProgress.QUEUED -> "Sync queued for the board agent"
            board.request != null -> "Queued for the board agent"
            else -> null
        }
        status?.let { Text(it, color = if (board.noAnswer) Palette.OrangeInk else Palette.Muted, fontSize = 13.sp) }
        board.issue?.let { Text(it, color = Palette.OrangeInk, fontSize = 13.sp) }
        if (board.noAnswer || board.issue != null && board.request == null) TextButton(onClick = retry) { Text("Retry") }
    }
}

@Composable
private fun BoardListCard(title: String, status: BoardStatus?, owner: String?, conflict: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp), color = Palette.Card,
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = Palette.Ink)
            val subtitle = listOfNotNull(status?.label, owner, "Conflict".takeIf { conflict }).joinToString(" · ")
            if (subtitle.isNotBlank()) {
                Text(subtitle, color = if (conflict) Palette.OrangeInk else Palette.Muted, fontSize = 13.sp)
            }
        }
    }
}

private val BoardStatus.label: String get() = wire.replaceFirstChar { it.uppercase() }

@Composable
private fun BoardCardDetail(
    card: BoardCard?,
    conflicts: List<BoardConflict>,
    target: String?,
    author: String,
    onBack: () -> Unit,
    onEdit: (BoardCard) -> Unit,
    onStatus: (BoardCard, BoardStatus) -> Unit,
    onNote: (BoardNote) -> Unit,
    onResolve: (String, Boolean) -> Unit,
) {
    var note by rememberSaveable(card?.id) { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Back to cards") }
            if (card != null) {
                TextButton(enabled = conflicts.isEmpty(), onClick = { onEdit(card) }) { Text("Edit card") }
            }
        }
        Text(card?.title ?: "Card conflict", color = Palette.Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        conflicts.forEach { conflict ->
            Surface(shape = RoundedCornerShape(12.dp), color = Palette.Card) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${conflict.field} conflict", color = Palette.OrangeInk, fontWeight = FontWeight.Bold)
                    Text("Phone: ${conflict.phoneValue}", color = Palette.Ink)
                    Text("Server: ${conflict.serverValue}", color = Palette.Ink)
                    Row {
                        TextButton(onClick = { onResolve(conflict.field, true) }) { Text("Keep phone") }
                        TextButton(onClick = { onResolve(conflict.field, false) }) { Text("Keep server") }
                    }
                }
            }
        }
        if (card != null) {
            val statusConflict = conflicts.any { it.field == "status" || it.field == "deleted" }
            BoardStatusButton(card.status, enabled = !statusConflict) { onStatus(card, it) }
            if (card.nativeStatus.isNotBlank() && card.nativeStatus != card.status.wire) FieldText("Column", card.nativeStatus)
            card.owner?.let { FieldText("Owner", it) }
            card.next?.let { FieldText("Next", it) }
            if (card.waitingOn.isNotEmpty()) FieldText("Waiting on", card.waitingOn.joinToString(", "))
            card.updatedAt?.let { FieldText("Updated", it) }
            target?.let { FieldText("Board", it) }
            HorizontalDivider()
            Text("Notes", color = Palette.Ink, fontWeight = FontWeight.Bold)
            card.notes.forEach { entry ->
                Column {
                    Text("${entry.by} · ${entry.at}", color = Palette.Muted, fontSize = 12.sp)
                    Text(entry.text, color = Palette.Ink)
                }
            }
            OutlinedTextField(note, { note = it }, modifier = Modifier.fillMaxWidth(), label = { Text("New note") })
            TextButton(enabled = note.isNotBlank(), onClick = {
                onNote(BoardNote(at = Instant.now().toString(), by = author, text = note))
                note = ""
            }) { Text("Add note") }
        }
    }
}

@Composable
private fun FieldText(label: String, value: String) {
    Column {
        Text(label, color = Palette.Muted, fontSize = 12.sp)
        Text(value, color = Palette.Ink)
    }
}

@Composable
private fun BoardStatusButton(status: BoardStatus, enabled: Boolean = true, set: (BoardStatus) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Column {
        TextButton(enabled = enabled, onClick = { choosing = true }) { Text("Status: ${status.label}") }
        DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
            BoardStatus.entries.forEach { choice ->
                DropdownMenuItem(text = { Text(choice.label) }, onClick = { choosing = false; set(choice) })
            }
        }
    }
}

@Composable
private fun BoardEditor(
    card: BoardCard,
    phone: Boolean,
    blockedReason: String?,
    destinations: List<BoardSource>,
    initialTarget: String?,
    onDismiss: () -> Unit,
    onSave: (BoardCard, String?) -> Unit,
) {
    var input by remember(card.id) { mutableStateOf(card) }
    var target by remember(card.id) { mutableStateOf(initialTarget) }
    var waiting by remember(card.id) { mutableStateOf(card.waitingOn.joinToString("\n")) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (card.title.isBlank()) "New card" else "Edit card") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                blockedReason?.let { Text(it, color = Palette.OrangeInk) }
                BoardField("Title", input.title, Modifier.testTag("board-card-title")) { input = input.copy(title = it) }
                if (phone) BoardTargetButton(target, destinations) { target = it }
                BoardStatusButton(input.status) { input = input.moveStatus(it, phone) }
                BoardField("Native status", input.nativeStatus) { input = input.copy(nativeStatus = it) }
                BoardField("Owner", input.owner.orEmpty()) { input = input.copy(owner = it.takeIf(String::isNotEmpty)) }
                BoardField("Next", input.next.orEmpty()) { input = input.copy(next = it.takeIf(String::isNotEmpty)) }
                BoardField("Waiting on (one card ID per line)", waiting) { waiting = it }
                BoardField("Updated at", input.updatedAt.orEmpty()) {
                    input = input.copy(updatedAt = it.takeIf(String::isNotEmpty))
                }
                input.notes.forEachIndexed { index, entry ->
                    HorizontalDivider()
                    Text("Note ${index + 1}")
                    fun update(note: BoardNote) {
                        input = input.copy(notes = input.notes.toMutableList().apply { this[index] = note })
                    }
                    BoardField("Author", entry.by) { update(entry.copy(by = it)) }
                    BoardField("Time", entry.at) { update(entry.copy(at = it)) }
                    BoardField("Text", entry.text) { update(entry.copy(text = it)) }
                    TextButton(onClick = {
                        input = input.copy(notes = input.notes.toMutableList().apply { removeAt(index) })
                    }) { Text("Remove note") }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = input.title.isNotBlank() && blockedReason == null, onClick = {
                onSave(input.copy(waitingOn = waiting.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()), target)
            }) { Text("Save card") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun BoardTargetButton(target: String?, destinations: List<BoardSource>, select: (String?) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val name = if (target == null) "Phone only" else destinations.firstOrNull { it.id == target }?.label ?: "Unavailable"
    Column {
        TextButton(onClick = { choosing = true }, modifier = Modifier.testTag("board-target")) { Text("Board: $name") }
        DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
            DropdownMenuItem(text = { Text("Phone only") }, onClick = { choosing = false; select(null) })
            destinations.forEach { destination ->
                DropdownMenuItem(text = { Text(destination.label) }, modifier = Modifier.testTag("board-target-${destination.id}"), onClick = {
                    choosing = false
                    select(destination.id)
                })
            }
        }
    }
}

@Composable
private fun BoardDuplicateCard(phone: BoardCard, matches: List<BoardCard>, resolve: (String?) -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp), color = Palette.Card,
    ) {
        Column(Modifier.padding(12.dp)) {
            Text("${phone.title} matches an existing card", color = Palette.OrangeInk, fontWeight = FontWeight.Bold)
            matches.forEach { match ->
                val cardLabel = if (matches.size == 1) match.title else "${match.title} (${match.id})"
                TextButton(onClick = { resolve(match.id) }) { Text("Link to $cardLabel") }
            }
            TextButton(onClick = { resolve(null) }) { Text("Create separately") }
        }
    }
}

@Composable
private fun BoardField(label: String, value: String, modifier: Modifier = Modifier, onValue: (String) -> Unit) {
    OutlinedTextField(value, onValue, label = { Text(label) }, modifier = modifier.fillMaxWidth())
}
