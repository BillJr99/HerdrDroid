package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.board.buildReleasePlan
import com.billmongan.herdrdroid.board.releaseNames
import com.billmongan.herdrdroid.board.releaseNeedsYou
import java.text.DateFormat
import java.util.Date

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
    // hd237-release-page: the release named in card titles, the chosen one and its plan.
    var releaseSelected by rememberSaveable { mutableStateOf("") }
    val releases = releaseNames(state)
    val release = if (releaseSelected in releases) releaseSelected else releases.firstOrNull().orEmpty()
    val releasePlan = release.takeIf { it.isNotEmpty() }
        ?.let { name -> buildReleasePlan(name, state) { server, card -> vm.releaseNeedsYou(server, card) } }
    // The oldest of the boards this release is read from, so one fresh board never hides a stale one.
    val releaseAge = releasePlan?.rows?.map { it.serverId }?.distinct()?.mapNotNull { state[it]?.lastSync }?.minOrNull()
        ?.let { "Updated " + DateFormat.getDateTimeInstance().format(Date(it)) }
    val renderedBoardState = state
    fun edit(server: String, change: () -> Unit) {
        val renderedStore = renderedBoardState[server]?.storeId ?: return
        if (store.state.value[server]?.storeId != renderedStore) return
        runCatching(change).onSuccess { vm.replayBoardEdits(server) }.onFailure { vm.boardEditFailed() }
    }
    Box(Modifier.fillMaxSize()) {
        BoardScreen(
            pluginSettings = { PluginSettingsButton(vm, com.billmongan.herdrdroid.plugins.AppPlugin.BOARD) },
            servers = sources, state = state, onMenu = { vm.drawerOpen = true },
            onBack = { vm.clearBenchDraft(); vm.leaveBoard() },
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
            releaseNames = releases,
            releaseSelected = release,
            onReleaseSelect = { releaseSelected = it },
            releasePlan = releasePlan,
            releaseAge = releaseAge,
            draft = vm.benchDraft,
            onDraftDone = { vm.clearBenchDraft() },
            initialCard = vm.benchExisting,
            initialTab = vm.boardTab,
            onTab = { vm.boardTab = it },
        )
        vm.benchShare?.let { failures ->
            BenchShareDialog(
                failures = failures,
                servers = sources.map { it.id to it.label },
                onFile = { server, failure -> vm.fileSharedBenchFailure(server, failure) },
                onDismiss = { vm.dismissBenchShare() },
            )
        }
        vm.benchNotice?.let { notice ->
            Text(notice, color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.padding(12.dp))
        }
    }
}
