package com.billmongan.herdrdroid.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import com.billmongan.herdrdroid.board.BoardGraphConfig
import com.billmongan.herdrdroid.board.BoardTextMetrics
import com.billmongan.herdrdroid.board.layoutBoardGraph
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.boardColumnDescription
import com.billmongan.herdrdroid.board.boardCountLabel
import com.billmongan.herdrdroid.board.boardStatusLabel
import com.billmongan.herdrdroid.board.BoardDetail
import com.billmongan.herdrdroid.board.BoardEdit
import com.billmongan.herdrdroid.board.BoardServer
import com.billmongan.herdrdroid.board.BoardSetupKind
import com.billmongan.herdrdroid.board.BoardSetupStatus
import com.billmongan.herdrdroid.board.boardSetupConfirmation
import com.billmongan.herdrdroid.board.boardStatuses
import com.billmongan.herdrdroid.board.dependencyIds
import com.billmongan.herdrdroid.board.waitingChipText
import com.billmongan.herdrdroid.board.string
import com.billmongan.herdrdroid.board.stringArray
import com.billmongan.herdrdroid.board.strings
import java.text.DateFormat
import org.json.JSONArray
import org.json.JSONObject

internal data class BoardSource(
    val id: String, val label: String, val online: Boolean = false, val refreshing: Boolean = false,
    val lastSync: Long? = null, val error: String? = null,
)

/** 2.2.13: a saved server with no ready board, its state ([kind]) and the setup it offers. */
internal data class BoardSetupRow(
    val id: String, val label: String, val user: String, val kind: BoardSetupKind,
    val status: BoardSetupStatus? = null, val actionable: Boolean = kind.mode != null,
    /** The connection this offer was made over; a confirmation runs only while it is still the current one. */
    val connection: Any? = null,
)

private data class BoardSelection(val server: String, val id: String)
private data class BoardEditor(val server: String, val storeId: String?, val card: BoardCard? = null, val initial: JSONObject? = null)
/** The open cards, as saved state: server and card id in turn. */
private val SELECTIONS = listSaver<List<BoardSelection>, String>(
    save = { all -> all.flatMap { listOf(it.server, it.id) } },
    restore = { flat -> flat.chunked(2).map { BoardSelection(it[0], it[1]) } },
)

@Composable
internal fun BoardDrawerItem(selected: Boolean, onClick: () -> Unit) {
    Text(
        "Board", color = Palette.Ink, fontSize = 15.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier.fillMaxWidth().background(if (selected) Palette.BlueSoft else Palette.Ground)
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp).testTag("drawer-board"),
    )
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun BoardScreen(
    servers: List<BoardSource>,
    state: Map<String, BoardServer>,
    onMenu: () -> Unit,
    onBack: () -> Unit,
    onRefresh: (List<String>) -> Unit,
    onDetail: suspend (String, String) -> BoardDetail?,
    onCreate: (String, JSONObject) -> Unit,
    onEdit: (String, BoardCard, JSONObject) -> Unit,
    onNote: (String, BoardCard, String) -> Unit,
    onResolve: (String, String, Boolean) -> Unit,
    handleBack: Boolean = true,
    setupRows: List<BoardSetupRow> = emptyList(),
    onSetup: (BoardSetupRow) -> Unit = {},
    onDismissSetup: (String) -> Unit = {},
    columns: Boolean = true,
    onColumns: (Boolean) -> Unit = {},
    /** 2.2.20 (hd2220-bench-filing): a prefilled new-card draft, opened in the existing editor. */
    draft: com.billmongan.herdrdroid.diag.BenchDraft? = null,
    onDraftDone: () -> Unit = {},
    /** The server tab to show first, e.g. the board a handoff line came from; null is the All boards view. */
    initialTab: String? = null,
    onTab: (String?) -> Unit = {},
    /** A card to open at once, e.g. the duplicate found by a bench filing. */
    initialCard: Pair<String, String>? = null,
    pluginSettings: (@Composable () -> Unit)? = null,
) {
    var showColumns by remember(columns) { mutableStateOf(columns) }
    var confirmingSetup by remember { mutableStateOf<BoardSetupRow?>(null) }
    var tab by rememberSaveable(initialTab) { mutableStateOf(initialTab) }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    var selectingStatus by remember { mutableStateOf(false) }
    var selectingServer by remember { mutableStateOf(false) }
    // 2.3.2: saved, so a turn of the phone stays on the card (and on the note being written there).
    var navigation by rememberSaveable(initialCard, stateSaver = SELECTIONS) {
        mutableStateOf(initialCard?.let { listOf(BoardSelection(it.first, it.second)) } ?: emptyList())
    }
    var chartVisible by remember { mutableStateOf(false) }
    var editor by remember { mutableStateOf<BoardEditor?>(null) }
    val active = navigation.lastOrNull()
    val sources = servers.filter { tab == null || it.id == tab }.ifEmpty { servers }
    val ids = sources.map { it.id }
    // Keep an existing board visible while the server's setup probe catches up.
    val boardIds = servers.mapTo(mutableSetOf()) { it.id }
    val visibleSetupRows = setupRows.filter { it.id !in boardIds || it.status != null }
    val refreshIds = (ids + visibleSetupRows.map { it.id }).distinct()
    val destinations = sources.filter { state[it.id]?.replaced != true }
    val index = (servers.indexOfFirst { it.id == tab } + 1)
    val selectedBoard = active?.let { state[it.server] }
    val cached = active?.let { selectedBoard?.cards?.get(it.id) }
    val online = active?.let { target -> servers.firstOrNull { it.id == target.server }?.online } == true
    var detail by remember(active, cached?.incarnation) { mutableStateOf<BoardDetail?>(null) }
    LaunchedEffect(active, cached?.rev, cached?.incarnation, online) {
        if (active != null && online) {
            val refreshed = onDetail(active.server, active.id)
            if (refreshed != null || cached == null) detail = refreshed
        }
    }
    val card = detail?.card?.takeIf { cached == null || it.rev == cached.rev && it.incarnation == cached.incarnation } ?: cached
    fun back() {
        when {
            navigation.isNotEmpty() -> navigation = navigation.dropLast(1)
            else -> onBack()
        }
    }
    BackHandler(enabled = handleBack, onBack = ::back)

    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        val toolbar: @Composable (Modifier) -> Unit = { titleModifier ->
            IconButton(onClick = onMenu) { Icon(Icons.Filled.Menu, "Open menu", tint = Palette.Muted) }
            Text("Board", color = Palette.Ink, fontWeight = FontWeight.Bold, modifier = titleModifier)
            if (active != null) TextButton(onClick = ::back) {
                Text(if (navigation.size > 1) "Back to card" else "Back to boards")
            }
            else {
                if (destinations.isNotEmpty()) {
                    TextButton(onClick = {
                        if (destinations.size == 1) {
                            val server = destinations.single().id
                            editor = BoardEditor(server, state[server]?.storeId)
                        } else selectingServer = true
                    }) { Text("New card") }
                    DropdownMenu(expanded = selectingServer, onDismissRequest = { selectingServer = false }) {
                        destinations.forEach { server ->
                            androidx.compose.runtime.key(server.id) {
                                DropdownMenuItem(text = { Text(server.label) }, onClick = {
                                    selectingServer = false
                                    editor = BoardEditor(server.id, state[server.id]?.storeId)
                                })
                            }
                        }
                    }
                }
                IconButton(onClick = { onRefresh(refreshIds) }, enabled = refreshIds.isNotEmpty(), modifier = Modifier.testTag("board-refresh")) {
                    Icon(Icons.Filled.Refresh, "Refresh boards", tint = Palette.Muted)
                }
                TextButton(onClick = { chartVisible = true }, enabled = sources.any { state[it.id]?.loaded == true },
                    modifier = Modifier.testTag("board-chart")) { Text("Chart") }
            }
        }

        val bar = Modifier.fillMaxWidth().padding(horizontal = 6.dp)
        if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1f) {
            androidx.compose.foundation.layout.FlowRow(bar) { toolbar(Modifier.align(Alignment.CenterVertically)) }
        } else {
            Row(bar, verticalAlignment = Alignment.CenterVertically) { toolbar(Modifier.weight(1f)) }
        }
        ScreenToast()
        if (active == null) pluginSettings?.invoke()
        if (active != null) {
            BoardCardDetail(
                card = card, detail = detail, board = selectedBoard, online = online, id = active.id,
                onOpen = { id ->
                    val destination = BoardSelection(active.server, id)
                    if (destination != active) navigation = navigation + destination
                },
                onEdit = { editor = BoardEditor(active.server, selectedBoard?.storeId, it) },
                onNote = { original, text -> onNote(active.server, original, text) },
                onResolve = { token, keep -> onResolve(active.server, token, keep) },
            )
        } else {
            if (servers.isNotEmpty()) ScrollableTabRow(selectedTabIndex = index, edgePadding = 8.dp) {
                Tab(index == 0, onClick = { tab = null; onTab(null) }, text = { Text("All") }, modifier = Modifier.testTag("board-server-all"))
                servers.forEach { source ->
                    androidx.compose.runtime.key(source.id) {
                        Tab(tab == source.id, onClick = { tab = source.id; onTab(source.id) }, text = { Text(source.label) },
                            modifier = Modifier.testTag("board-server-${source.id}"))
                    }
                }
            }
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { selectingStatus = true }, modifier = Modifier.testTag("board-status-filter")) { Text(filter?.let(::statusLabel) ?: "All states") }
                DropdownMenu(expanded = selectingStatus, onDismissRequest = { selectingStatus = false }) {
                    listOf<String?>(null).plus(boardStatuses).forEach { status ->
                        DropdownMenuItem(text = { Text(status?.let(::statusLabel) ?: "All states") }, onClick = {
                            filter = status
                            selectingStatus = false
                        })
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = { showColumns = !showColumns; onColumns(showColumns) },
                    modifier = Modifier.testTag("board-view-toggle"),
                ) { Text(if (showColumns) "List view" else "Column view") }
            }
            PullToRefreshBox(
                isRefreshing = sources.any { it.refreshing },
                onRefresh = { if (refreshIds.isNotEmpty()) onRefresh(refreshIds) },
                modifier = Modifier.fillMaxSize(),
            ) {
                LazyColumn(Modifier.fillMaxSize().testTag("board-list")) {
                    if (sources.isEmpty() && visibleSetupRows.isEmpty()) item { BoardText("No servers have the Board plugin.") }
                    sources.forEach { source ->
                        val board = state[source.id]
                        item(key = source.id + ":heading") {
                            BoardText(source.label, bold = true)
                            val status = source.error ?: if (!source.online) "Offline" else if (source.refreshing) "Refreshing…" else null
                            status?.let { BoardText(it) }
                            source.lastSync?.let { BoardText("Last refreshed: " + DateFormat.getDateTimeInstance().format(java.util.Date(it))) }
                        }
                        items(board?.edits.orEmpty().filter { board?.replaced == true || it.id == null || it.id !in board?.cards.orEmpty() },
                            key = { source.id + ":edit:" + it.token }) { edit ->
                            PendingBoardEdit(edit, discardOnly = board?.replaced == true) { keep -> onResolve(source.id, edit.token, keep) }
                        }
                        if (!showColumns) {
                            val issues = board?.pendingIssueIds().orEmpty()
                            val cards = board?.cards?.values.orEmpty()
                                .filter { filter == null || it.status == filter }
                                .sortedWith(compareBy<BoardCard> { boardStatuses.indexOf(it.status) }.thenBy { it.title.lowercase() })
                            if (cards.isEmpty()) item { BoardText("No cards in this view.") }
                            items(cards, key = { source.id + ":card:" + it.id }) { row ->
                                Column(Modifier.fillMaxWidth().clickable { navigation = listOf(BoardSelection(source.id, row.id)) }) {
                                    BoardText(row.title, bold = true)
                                    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Text(statusLabel(row.status), color = statusColor(row.status))
                                        if (row.owner.isNotBlank()) Text(row.owner, color = Palette.Muted)
                                        if (row.id in issues)
                                            Text("Review pending edit", color = Palette.OrangeInk)
                                    }
                                    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                                        BoardProgress(row)
                                    }
                                    HorizontalDivider()
                                }
                            }
                        }
                    }
                    if (showColumns && sources.isNotEmpty()) {
                        val entries = sources.flatMap { source ->
                            val board = state[source.id]
                            val issues = board?.pendingIssueIds().orEmpty()
                            board?.cards?.values.orEmpty().filter { filter == null || it.status == filter }.map {
                                BoardColumnEntry(source.id, source.label.takeIf { sources.size > 1 }, it,
                                    it.id in issues)
                            }
                        }
                        item(key = "columns") {
                            val cardsById = sources.flatMap { source -> state[source.id]?.cards?.values.orEmpty() }
                                .associateBy { it.id }
                            BoardColumns(entries, Modifier.fillParentMaxHeight(0.92f).fillMaxWidth(), cardsById) { server, id ->
                                navigation = listOf(BoardSelection(server, id))
                            }
                        }
                    }
                    if (tab == null || servers.isEmpty()) {
                        if (visibleSetupRows.isNotEmpty()) item(key = "setup:heading") {
                            BoardText("Servers without a board", bold = true)
                        }
                        items(visibleSetupRows, key = { "setup:" + it.id }) { row ->
                            BoardSetupItem(row, onAction = { confirmingSetup = row }, onDismiss = { onDismissSetup(row.id) })
                        }
                    }
                }
            }
        }
    }
    if (chartVisible) {
        val loaded = sources.mapNotNull { source ->
            state[source.id]?.takeIf { it.loaded }?.let { source to it }
        }
        BoardDependencyChart(loaded, scopeLabel = servers.firstOrNull { it.id == tab }?.label ?: "All servers", onOpen = { server, id ->
            chartVisible = false
            navigation = listOf(BoardSelection(server, id))
        }, onDismiss = { chartVisible = false })
    }
    confirmingSetup?.let { row ->
        AlertDialog(
            onDismissRequest = { confirmingSetup = null },
            title = { Text((row.kind.action ?: "Set up a board") + "?") },
            text = { Text(boardSetupConfirmation(row.kind, row.label, row.user)) },
            confirmButton = {
                TextButton(onClick = { confirmingSetup = null; onSetup(row) }, modifier = Modifier.testTag("board-setup-confirm")) {
                    Text(row.kind.action ?: "Set up board")
                }
            },
            dismissButton = { TextButton(onClick = { confirmingSetup = null }) { Text("Cancel") } },
        )
    }
    LaunchedEffect(draft) {
        if (draft != null) editor = BoardEditor(draft.server, state[draft.server]?.storeId, initial = draft.fields)
    }
    // A "New card" tap captured before its store loaded keeps a null storeId; bind that one initial
    // store once it arrives. A non-null editor/draft is never rebound to a different store; the
    // replaced-store guard below still closes it.
    LaunchedEffect(editor?.server, state[editor?.server]?.storeId) {
        val open = editor ?: return@LaunchedEffect
        val current = state[open.server]?.storeId
        if (open.storeId == null && current != null) editor = open.copy(storeId = current)
    }
    editor?.takeIf { state[it.server]?.storeId != null && state[it.server]?.replaced != true && state[it.server]?.storeId == it.storeId }?.let { target ->
        val pendingDraft = draft
        BoardCardEditor(target.card, target.initial, onDismiss = { editor = null; if (pendingDraft != null) onDraftDone() }) { fields ->
            val original = target.card
            if (original == null) onCreate(target.server, fields)
            else if (fields.length() != 0) onEdit(target.server, original, fields)
            editor = null
            if (pendingDraft != null) onDraftDone()
        }
    }
}

@Composable
private fun BoardCardDetail(
    card: BoardCard?, detail: BoardDetail?, board: BoardServer?, online: Boolean, id: String,
    onOpen: (String) -> Unit, onEdit: (BoardCard) -> Unit, onNote: (BoardCard, String) -> Unit, onResolve: (String, Boolean) -> Unit,
) {
    var noting by rememberSaveable(id, board?.storeId, board?.replaced) { mutableStateOf(false) }
    val replaced = board?.replaced == true
    LazyColumn(Modifier.fillMaxSize()) {
        items(board?.edits.orEmpty().filter { it.id == id }, key = { it.token }) { edit ->
            PendingBoardEdit(edit, discardOnly = replaced) { keep -> onResolve(edit.token, keep) }
        }
        if (card == null) item { BoardText("This card is unavailable.") }
        else {
            item {
                BoardText(card.title, bold = true)
                BoardText(statusLabel(card.status))
                if (replaced) BoardText("This board was replaced. Pending changes belong to the original board.")
                else if (!online) BoardText("Offline. Changes will be saved to this board when it reconnects.")
                for (field in listOf("owner", "requested", "created", "updated", "state", "resume_notes")) {
                    card.data.string(field)?.takeIf(String::isNotBlank)?.let { BoardText("${fieldLabel(field)}: $it") }
                }
                BoardProgress(card, full = true)
                card.data.optJSONObject("extra")?.let { extra ->
                    val rest = JSONObject()
                    for (key in extra.keys()) if (key !in progressLabels) rest.put(key, extra.get(key))
                    if (rest.length() > 0) BoardText("Additional fields: $rest")
                }
                val links = card.data.strings("links")
                links.forEach { BoardText(it) }
                Row {
                    TextButton(onClick = { onEdit(card) }, enabled = card.rev != null && !replaced) { Text("Edit card") }
                    TextButton(onClick = { noting = true }, enabled = !replaced) { Text("Add note") }
                }
            }
            item { BoardText("Waiting on", bold = true) }
            val waitingTargets = (card.dependsOn + card.waitingOn).distinct()
            if (waitingTargets.isEmpty()) {
                item { BoardText("None", color = Palette.Muted) }
            } else {
                items(waitingTargets, key = { "waiting:" + it }) { target ->
                    val targetCard = board?.cards?.get(target) ?: detail?.dependents?.find { it.id == target }
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { onOpen(target) }) {
                                Text(targetCard?.title ?: target, fontWeight = FontWeight.Medium)
                            }
                            targetCard?.let { card ->
                                Row {
                                    if (card.owner.isNotBlank()) BoardChip(card.owner, Palette.Blue)
                                    BoardChip(statusLabel(card.status), statusColor(card.status))
                                }
                            }
                        }
                        targetCard?.let { card ->
                            if (card.status == "waiting" || card.status == "waiting-on-user") {
                                val waitingText = if (card.waitingOn.isNotEmpty()) {
                                    "Waiting on ${boardCountLabel(card.waitingOn.size, "item")}"
                                } else {
                                    "Waiting (no specific dependencies)"
                                }
                                BoardText(waitingText, color = Palette.Muted, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
            item { BoardText("Blocking", bold = true) }
            val blocking = if (board?.loaded == true) {
                board.cards.values.filter { card.id in it.dependsOn || card.id in it.waitingOn }
            } else {
                detail?.dependents.orEmpty()
            }
            if (blocking.isEmpty()) {
                item { BoardText("None", color = Palette.Muted) }
            } else {
                items(blocking, key = { "blocking:" + it.id }) { dependentCard ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { onOpen(dependentCard.id) }) {
                                Text(dependentCard.title, fontWeight = FontWeight.Medium)
                            }
                            Row {
                                if (dependentCard.owner.isNotBlank()) BoardChip(dependentCard.owner, Palette.Blue)
                                BoardChip(statusLabel(dependentCard.status), statusColor(dependentCard.status))
                            }
                        }
                        val dependencyType = when {
                            card.id in dependentCard.dependsOn -> "depends on"
                            card.id in dependentCard.waitingOn -> "waiting on"
                            else -> "related to"
                        }
                        BoardText("This card is ${dependencyType} this task", color = Palette.Muted, fontSize = 12.sp)
                    }
                }
            }
            item { BoardText("Notes", bold = true) }
            val notes = card.notes.ifEmpty { detail?.card?.notes.orEmpty() }
            val lastNote = card.data.optJSONObject("last_note")
            val visibleNotes = if (lastNote != null && notes.none { it.similar(lastNote) }) notes + lastNote else notes
            items(visibleNotes) { note ->
                BoardText(listOfNotNull(note.string("at"), note.string("by")).joinToString(" · "))
                BoardText(note.string("text").orEmpty())
            }
            item { BoardText("History", bold = true) }
            items(detail?.history.orEmpty()) { entry ->
                BoardText(listOfNotNull(entry.string("at"), entry.string("subject")).joinToString(" · "))
            }
            if (detail == null) item { BoardText("Connect to read the full history.") }
        }
    }
    val original = card?.takeIf { noting }
    if (original != null && !replaced) {
        var text by rememberSaveable(original.id) { mutableStateOf("") }
        val (value, change) = atEnd(text) { text = it }
        FieldDialog(
            onDismissRequest = { noting = false }, title = { Text("Add note") },
            text = { OutlinedTextField(value, change, label = { Text("Note") }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onClick = { onNote(original, text); noting = false }, enabled = text.isNotBlank()) { Text("Save") } },
            dismissButton = { TextButton(onClick = { noting = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun PendingBoardEdit(edit: BoardEdit, discardOnly: Boolean = false, onResolve: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        val heading = when {
            discardOnly -> "Change for the original board"
            edit.hardConflict -> "Change for an earlier card"
            edit.conflict -> "Conflicting edit"
            else -> edit.issue ?: "Queued change"
        }
        BoardText(heading, bold = true)
        if (edit.issue != null || discardOnly) {
            if (discardOnly) BoardText("Discard this change or reconnect to the original board.")
            else if (edit.hardConflict) BoardText("This card was recreated on the server.")
            else if (edit.conflict && edit.issue != null) BoardText(edit.issue)
            for (key in edit.fields.keys().asSequence().sorted()) {
                val label = fieldLabel(key)
                BoardText("Phone $label: ${edit.fields.displayField(key)}")
                edit.current?.let { BoardText("Server $label: ${it.data.displayField(key)}") }
                edit.base?.let { BoardText("Original $label: ${it.data.displayField(key)}") }
            }
            Row {
                TextButton(onClick = { onResolve(false) }) { Text("Discard change") }
                if (!discardOnly && !edit.hardConflict && (!edit.conflict || edit.current?.rev != null))
                    TextButton(onClick = { onResolve(true) }) { Text(if (edit.conflict) "Keep phone change" else "Retry change") }
            }
        } else {
            edit.fields.string("title")?.let { BoardText(it) }
        }
    }
}

private fun JSONObject.similar(other: JSONObject) =
    listOf("at", "by", "text").all { string(it) == other.string(it) }

private fun JSONObject.displayField(key: String): String = when (val value = opt(key)) {
    null, JSONObject.NULL -> "(empty)"
    is JSONArray -> (0 until value.length()).joinToString(", ") { value.optString(it) }.ifBlank { "(empty)" }
    is String -> value.ifBlank { "(empty)" }
    else -> value.toString()
}

@Composable
private fun BoardCardEditor(card: BoardCard?, initial: JSONObject? = null, onDismiss: () -> Unit, onSave: (JSONObject) -> Unit) {
    val texts = listOf("title", "owner", "requested", "goal", "next", "state", "resume_notes")
    val lists = listOf("depends_on", "waiting_on", "links")
    val seed = remember(card, initial) { seedBoardFields(card, initial) }
    val values = remember(card, initial) { mutableStateMapOf<String, String>().apply { putAll(seed) } }
    var status by remember(card) { mutableStateOf(card?.status ?: "backlog") }
    var selecting by remember { mutableStateOf(false) }
    FieldDialog(
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.padding(horizontal = 20.dp),
        onDismissRequest = onDismiss,
        title = { Text(if (card == null) "New card" else "Edit card") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { selecting = true }) { Text(statusLabel(status)) }
                DropdownMenu(expanded = selecting, onDismissRequest = { selecting = false }) {
                    boardStatuses.forEach { state ->
                        DropdownMenuItem(text = { Text(statusLabel(state)) }, onClick = { status = state; selecting = false })
                    }
                }
                (texts + lists).forEach { field ->
                    OutlinedTextField(
                        values[field].orEmpty(), { values[field] = it }, label = { Text(fieldLabel(field)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !values["title"].isNullOrBlank(), onClick = {
                val fields = JSONObject()
                for ((key, value) in values) {
                    // An edit sends only what changed; a prefilled new card sends its draft fields.
                    if (card != null) {
                        if (value == seed[key]) continue
                    } else if (value.isBlank()) {
                        continue
                    }
                    if (key in lists) fields.put(key, stringArray(value.lineSequence().map(String::trim).filter(String::isNotBlank).toList()))
                    else fields.put(key, value)
                }
                if (card?.status != status) fields.put("status", status)
                onSave(fields)
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The editor's starting values: the card's own, overridden by a prefilled [initial] draft. */
private fun seedBoardFields(card: BoardCard?, initial: JSONObject?): Map<String, String> {
    val texts = listOf("title", "owner", "requested", "goal", "next", "state", "resume_notes")
    val lists = listOf("depends_on", "waiting_on", "links")
    val base = texts.associateWith { card?.data?.string(it).orEmpty() } +
        lists.associateWith { card?.data?.strings(it).orEmpty().joinToString("\n") }
    if (initial == null) return base
    return base.mapValues { (key, value) ->
        if (key in lists) initial.strings(key).orEmpty().joinToString("\n").ifBlank { value }
        else initial.string(key)?.takeIf { it.isNotBlank() } ?: value
    }
}

private fun fieldLabel(key: String) = key.replace('_', ' ').replaceFirstChar { it.uppercase() }
private fun statusLabel(key: String) = boardStatusLabel(key)

@Composable
private fun statusColor(status: String) = when (status) {
    "doing", "review" -> Palette.Blue
    "waiting", "waiting-on-user" -> Palette.OrangeInk
    "blocked" -> Palette.Red
    "done" -> Palette.Green
    else -> Palette.Muted
}

@Composable
private fun BoardSetupItem(row: BoardSetupRow, onAction: () -> Unit, onDismiss: () -> Unit) {
    Column(Modifier.fillMaxWidth().testTag("board-setup-row-${row.id}")) {
        BoardText(row.label, bold = true)
        Text(row.kind.label, color = Palette.Muted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
            .testTag("board-setup-state-${row.id}"))
        val status = row.status
        if (status != null) {
            BoardText(status.message)
            if (!status.running) TextButton(onClick = onDismiss, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Dismiss") }
        } else if (row.actionable && row.kind.action != null) {
            TextButton(onClick = onAction, modifier = Modifier.padding(horizontal = 8.dp).testTag("board-setup-${row.id}")) {
                Text(row.kind.action)
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun BoardText(value: String, bold: Boolean = false, color: androidx.compose.ui.graphics.Color = Palette.Ink, fontSize: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified) {
    Text(value, color = color, fontSize = fontSize, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp))
}

private val progressLabels = linkedMapOf(
    "goal" to "Goal", "next" to "Next", "coordinator" to "Card coordinator",
    "reason" to "Reason", "release_criteria" to "Release criteria",
    "review_due" to "Review due", "done_test" to "Done when", "evidence" to "Evidence",
)

@Composable
private fun BoardProgress(card: BoardCard, full: Boolean = false) {
    val extra = card.data.optJSONObject("extra")
    val open = card.status != "done"
    val lines = buildList {
        if (open && card.owner.isBlank()) add("Owner: Unassigned")
        for ((key, label) in progressLabels) {
            val raw = (card.data.string(key)?.takeIf(String::isNotBlank) ?: extra?.string(key))?.trim().orEmpty()
            if (raw.isEmpty()) {
                if (open && (key == "goal" || key == "next")) add("$label: Not set")
                continue
            }
            val due = if (key == "review_due") runCatching { java.time.Instant.parse(raw) }.getOrNull() else null
            if (due != null) {
                val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(java.util.Date.from(due))
                add(if (open && due.isBefore(java.time.Instant.now())) "Review overdue: $time" else "$label: $time")
            } else add("$label: $raw")
        }
        val note = card.data.optJSONObject("last_note") ?: card.notes.lastOrNull()
        note?.string("text")?.takeIf(String::isNotBlank)?.let { add("Latest note: $it") }
        if (!full) card.data.strings("links").forEach { add(it.removePrefix("https://github.com/")) }
    }
    for (text in lines) {
        val color = if (text.startsWith("Review overdue:") || text == "Owner: Unassigned" ||
            text == "Goal: Not set" || text == "Next: Not set") Palette.OrangeInk else Palette.Muted
        if (full) BoardText(text, color = color)
        else Text(text, color = color, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** One card as the column view needs it: where it lives, an optional server label, and its pending-edit flag. */
internal data class BoardColumnEntry(val server: String, val serverLabel: String?, val card: BoardCard, val reviewPending: Boolean)

/** Statuses to show as columns: the plugin's order first, then any unknown status that has cards. */
internal fun boardColumnStatuses(entries: List<BoardColumnEntry>): List<String> {
    val present = entries.mapTo(mutableSetOf()) { it.card.status }
    return boardStatuses.filter { it in present } + present.filter { it !in boardStatuses }.sorted()
}

/** 2.2.13: one column per status, side by side; the next column peeks in so it is clear the row scrolls. */
@Composable
internal fun BoardColumns(entries: List<BoardColumnEntry>, modifier: Modifier = Modifier, cardsById: Map<String, BoardCard> = emptyMap(), onOpen: (String, String) -> Unit) {
    val statuses = boardColumnStatuses(entries)
    if (statuses.isEmpty()) {
        BoardText("No cards in this view.")
        return
    }
    BoxWithConstraints(modifier) {
        val width = (maxWidth / 1.2f).coerceAtLeast(240.dp)
        LazyRow(
            Modifier.fillMaxSize().testTag("board-columns")
                .semantics { contentDescription = "Board columns, ${statuses.size} states, scroll sideways" },
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(statuses, key = { it }) { status ->
                val cards = entries.filter { it.card.status == status }
                    .sortedWith(compareByDescending<BoardColumnEntry> { it.card.data.string("updated").orEmpty() }
                        .thenBy { it.card.title.lowercase() })
                Column(
                    Modifier.width(width).fillMaxHeight().background(Palette.BlueSoft, RoundedCornerShape(12.dp))
                        .padding(8.dp).testTag("board-column-$status")
                        .semantics { contentDescription = boardColumnDescription(statusLabel(status), cards.size) },
                ) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(statusLabel(status), color = statusColor(status), fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text(boardCountLabel(cards.size, "card"), color = Palette.Muted, modifier = Modifier.testTag("board-column-count-$status"))
                    }
                    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(cards, key = { it.server + ":" + it.card.id }) { entry -> BoardCardTile(entry, onOpen, cardsById) }
                    }
                }
            }
        }
    }
}

@Composable
private fun BoardCardTile(entry: BoardColumnEntry, onOpen: (String, String) -> Unit, cardsById: Map<String, BoardCard>) {
    val card = entry.card
    val updated = card.data.string("updated").orEmpty().replace('T', ' ').take(16)
    var expanded by remember(card.id) { mutableStateOf(false) }
    val waitingChip = if (card.status.startsWith("waiting") || card.waitingOn.isNotEmpty()) waitingChipText(card, cardsById) else null
    Card(
        onClick = { onOpen(entry.server, card.id) },
        colors = CardDefaults.cardColors(containerColor = Palette.Card),
        border = BorderStroke(1.dp, Palette.Line),
        modifier = Modifier.fillMaxWidth().testTag("board-card-${card.id}")
            .semantics { contentDescription = "${card.title}, ${statusLabel(card.status)}" + (if (card.owner.isNotBlank()) ", owner ${card.owner}" else "") + (entry.serverLabel?.let { ", on $it" } ?: "") },
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(card.title, color = Palette.Ink, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (card.owner.isNotBlank()) BoardChip(card.owner, Palette.Blue)
                entry.serverLabel?.let { BoardChip(it, Palette.Muted) }
            }
            BoardProgress(card)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (card.status == "blocked") BoardChip("Blocked", Palette.Red)
                else if (waitingChip != null) BoardChip(waitingChip, Palette.OrangeInk)
                if (entry.reviewPending) BoardChip("Review pending edit", Palette.OrangeInk)
                if (updated.isNotBlank()) Text(updated, color = Palette.Muted, fontSize = 12.sp)
            }
            if (card.waitingOn.isNotEmpty()) {
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "Hide dependencies" else "Show dependencies")
                }
                if (expanded) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        card.waitingOn.forEach { depId ->
                            androidx.compose.runtime.key(entry.server, card.id, depId) {
                                val targetCard = cardsById[depId]
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(onClick = { onOpen(entry.server, depId) }) {
                                        Text(depId, fontSize = 11.sp, color = Palette.Blue)
                                    }
                                    targetCard?.let { target ->
                                        Row {
                                            if (target.owner.isNotBlank()) BoardChip(target.owner, Palette.Blue)
                                            BoardChip(statusLabel(target.status), statusColor(target.status))
                                        }
                                    }
                                }
                                if (targetCard != null && (targetCard.status == "waiting" || targetCard.status == "waiting-on-user")) {
                                    val itsWaits = dependencyIds(targetCard)
                                    if (itsWaits.isNotEmpty()) {
                                        BoardText("It waits on: " + itsWaits.joinToString(", ") { dep -> cardsById[dep]?.title ?: dep },
                                            color = Palette.Muted)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 2.2.17: the dependency chart as a left-to-right layered graph (like a Mermaid flowchart LR). Boxes
 * are sized from their measured text, so nothing is cut off; the canvas scrolls both ways and a tap
 * on a box opens the card. */
@Composable
internal fun BoardDependencyChart(
    loaded: List<Pair<BoardSource, BoardServer>>,
    scopeLabel: String = "All servers",
    onOpen: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding().padding(12.dp).testTag("board-graph")) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Dependency chart · $scopeLabel", color = Palette.Ink, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Close") }
            }
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).testTag("board-graph-scroll"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                loaded.forEach { (source, board) ->
                    if (loaded.size > 1) BoardText(source.label, bold = true)
                    val open = board.cards.values.filterNot { it.status == "done" }
                    if (open.isEmpty()) BoardText("No open cards.", color = Palette.Muted)
                    else BoardGraphCanvas(source, open, onOpen)
                }
            }
        }
    }
}

@Composable
internal fun BoardGraphCanvas(source: BoardSource, cards: List<BoardCard>, onOpen: (String, String) -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    // Same style the Text below draws, including the theme font. A bare font size would ignore the theme line height.
    val style = androidx.compose.material3.LocalTextStyle.current.merge(
        androidx.compose.ui.text.TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal),
    )
    val bold = style.copy(fontWeight = FontWeight.Bold)
    // The id line is drawn bold, and the border sits inside the box, so both belong in the measured size.
    val border = 1.5.dp
    val textPadX = 10.dp
    val textPadY = 8.dp
    val ids = cards.map { it.id }.toSet()
    val graph = remember(cards, density, style) {
        with(density) {
            val metrics = BoardTextMetrics { text ->
                measurer.measure(text, if (text in ids) bold else style, softWrap = false).size.width.toFloat()
            }
            val lineHeight = maxOf(
                measurer.measure("Ag", style).size.height,
                measurer.measure("Ag", bold).size.height,
            ).toFloat()
            layoutBoardGraph(
                cards, metrics,
                BoardGraphConfig(padX = (textPadX + border).toPx(), padY = (textPadY + border).toPx(), lineHeight = lineHeight,
                    maxTextWidth = 200.dp.toPx(), layerGap = 56.dp.toPx(), rowGap = 14.dp.toPx(), margin = 16.dp.toPx()),
                ::boardStatusLabel,
            )
        }
    }
    fun px(n: Float) = with(density) { kotlin.math.ceil(n).toDp() }
    val edgeColor = Palette.Muted
    val cycleColor = Palette.Red
    Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("board-graph-canvas")) {
        Box(Modifier.size(px(graph.width), px(graph.height))) {
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                val strokeWidth = 1.5.dp.toPx()
                val a = 6.dp.toPx()
                graph.routes.forEach { route ->
                    val pts = route.points
                    if (pts.size < 2) return@forEach
                    val color = if (route.edge.cyclic) cycleColor else edgeColor
                    val dash = if (route.edge.cyclic) androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 8f)) else null
                    val path = androidx.compose.ui.graphics.Path()
                    if (route.curved) {
                        val start = pts.first()
                        val end = pts.last()
                        val (c1, c2) = route.curveControls()
                        path.moveTo(start.x, start.y)
                        path.cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y)
                    } else {
                        path.moveTo(pts.first().x, pts.first().y)
                        for (i in 1 until pts.size) path.lineTo(pts[i].x, pts[i].y)
                    }
                    drawPath(path, color, style = androidx.compose.ui.graphics.drawscope.Stroke(width = strokeWidth, pathEffect = dash))
                    val tangent = route.endTangent()
                    val p1 = pts.last()
                    val head = androidx.compose.ui.graphics.Path()
                    if (kotlin.math.abs(tangent.y) > kotlin.math.abs(tangent.x)) {
                        val dir = if (tangent.y >= 0f) 1f else -1f
                        head.moveTo(p1.x, p1.y)
                        head.lineTo(p1.x - a, p1.y - dir * a * 1.6f)
                        head.lineTo(p1.x + a, p1.y - dir * a * 1.6f)
                        head.close()
                    } else {
                        val dir = if (tangent.x >= 0f) 1f else -1f
                        head.moveTo(p1.x, p1.y)
                        head.lineTo(p1.x - dir * a * 1.6f, p1.y - a)
                        head.lineTo(p1.x - dir * a * 1.6f, p1.y + a)
                        head.close()
                    }
                    drawPath(head, color)
                }
            }
            graph.nodes.forEach { node ->
                androidx.compose.runtime.key(source.id, node.id) {
                    val color = statusColor(node.status)
                    Column(
                        Modifier
                            .offset { androidx.compose.ui.unit.IntOffset(node.x.toInt(), node.y.toInt()) }
                            .size(px(node.width), px(node.height))
                            .background(Palette.Card, RoundedCornerShape(4.dp))
                            .border(border, color, RoundedCornerShape(4.dp))
                            .clickable { onOpen(source.id, node.id) }
                            .testTag("board-graph-node-${node.id}")
                            .padding(horizontal = textPadX, vertical = textPadY),
                    ) {
                        node.lines.forEachIndexed { i, line ->
                            Text(
                                line,
                                color = if (i == 0) color else Palette.Ink,
                                style = if (i == 0) bold else style,
                                softWrap = false,
                                maxLines = 1,
                                overflow = TextOverflow.Clip,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BoardChip(text: String, color: androidx.compose.ui.graphics.Color) {
    Text(text, color = color, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.border(1.dp, color, RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 4.dp))
}

/** 2.2.13: the remembered Board view (columns by default). */
internal object BoardViewPrefs {
    private const val FILE = "board_view"
    fun columns(context: android.content.Context): Boolean =
        context.getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE).getBoolean("columns", true)
    fun setColumns(context: android.content.Context, value: Boolean) {
        context.getSharedPreferences(FILE, android.content.Context.MODE_PRIVATE).edit().putBoolean("columns", value).apply()
    }
}
