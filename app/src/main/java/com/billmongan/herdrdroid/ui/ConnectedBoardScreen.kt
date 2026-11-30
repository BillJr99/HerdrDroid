package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalContext
import com.billmongan.herdrdroid.AppViewModel

@Composable
internal fun ConnectedBoardScreen(vm: AppViewModel) {
    val store = vm.boardStore
    val context = LocalContext.current
    val state by store.state.collectAsState()
    val sources = vm.servers.filter { vm.boardAvailable(it.id) }.map { server ->
        val endpoint = vm.readyBoardEndpoint(server.id)
        if (endpoint != null) key(server.id) {
            LaunchedEffect(server.id, endpoint) { vm.watchBoard(server.id, endpoint) }
        }
        BoardSource(
            server.id, server.label, endpoint != null, vm.boardRefreshing[server.id] == true,
            state[server.id]?.lastSync, vm.boardErrors[server.id],
        )
    }
    val renderedBoardState = state
    fun edit(server: String, change: () -> Unit) {
        val renderedStore = renderedBoardState[server]?.storeId ?: return
        if (store.state.value[server]?.storeId != renderedStore) return
        runCatching(change).onSuccess { vm.replayBoardEdits(server) }.onFailure { vm.boardEditFailed() }
    }
    BoardScreen(
        servers = sources, state = state, onMenu = { vm.drawerOpen = true }, onBack = vm::leaveBoard,
        onRefresh = vm::refreshBoards, onDetail = vm::boardDetail,
        onCreate = { server, fields -> edit(server) { store.queueCreate(server, fields) } },
        onEdit = { server, card, fields -> edit(server) { store.queueUpdate(server, card, fields) } },
        onNote = { server, card, text -> edit(server) { store.queueNote(server, card, text) } },
        onResolve = { server, token, keep -> edit(server) { store.resolve(server, token, keep) } },
        handleBack = !vm.drawerOpen,
        setupRows = vm.boardSetupRows(),
        onSetup = vm::confirmBoardSetup,
        onDismissSetup = vm::dismissBoardSetupStatus,
        columns = BoardViewPrefs.columns(context),
        onColumns = { BoardViewPrefs.setColumns(context, it) },
    )
}
