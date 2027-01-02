package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.questions.adviceReady
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.board.BoardEndpoint
import com.billmongan.herdrdroid.board.BoardFailure
import com.billmongan.herdrdroid.board.BoardProbeRetry
import com.billmongan.herdrdroid.board.BoardSetup
import com.billmongan.herdrdroid.board.BoardSetupKind
import com.billmongan.herdrdroid.board.BoardSetupStatus
import com.billmongan.herdrdroid.board.boardSetupStillOffered
import com.billmongan.herdrdroid.board.boardSetupBundle
import com.billmongan.herdrdroid.herdr.Occupant
import com.billmongan.herdrdroid.herdr.PromptRelay
import com.billmongan.herdrdroid.board.BoardDetail
import android.app.Application
import com.billmongan.herdrdroid.herdr.forPhone
import com.billmongan.herdrdroid.herdr.clippedDialogReview
import com.billmongan.herdrdroid.herdr.completeClippedDialog
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.VOICE_QUEUED
import com.billmongan.herdrdroid.herdr.VOICE_REFUSED
import com.billmongan.herdrdroid.herdr.VOICE_DRAFT
import com.billmongan.herdrdroid.herdr.VOICE_NO_IDENTITY
import com.billmongan.herdrdroid.herdr.LocalPromptSend
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.HerdrError
import com.billmongan.herdrdroid.herdr.isMissingPane
import com.billmongan.herdrdroid.herdr.terminalUnavailable
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.recoverPaneRead
import com.billmongan.herdrdroid.herdr.QuotaProfiles
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.current
import com.billmongan.herdrdroid.herdr.lastKnown
import com.billmongan.herdrdroid.herdr.supersedes
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.RelayResult
import com.billmongan.herdrdroid.herdr.RelayRefusal
import com.billmongan.herdrdroid.herdr.idleForRelay
import com.billmongan.herdrdroid.herdr.takesInputDuringBackgroundWork
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.hasStableOccupant
import com.billmongan.herdrdroid.herdr.sameOccupant
import com.billmongan.herdrdroid.ssh.LinkDown
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.billmongan.herdrdroid.AppViewModel.BoardConnection
import com.billmongan.herdrdroid.AppViewModel.BoardSetupTarget
import com.billmongan.herdrdroid.AppViewModel.CardTarget
import com.billmongan.herdrdroid.AppViewModel.CrossServerApproval
import com.billmongan.herdrdroid.AppViewModel.CrossServerCard
import com.billmongan.herdrdroid.AppViewModel.CrossServerState
import com.billmongan.herdrdroid.AppViewModel.NoticeDelivery
import com.billmongan.herdrdroid.AppViewModel.NoticeOutcome
import com.billmongan.herdrdroid.AppViewModel.NoticeSummary
import com.billmongan.herdrdroid.AppViewModel.RemotePromptTarget
import com.billmongan.herdrdroid.AppViewModel.Session
import com.billmongan.herdrdroid.AppViewModel.VoiceCardRead
import com.billmongan.herdrdroid.AppViewModel.VoiceTarget

private const val PANE_READ_SEND_TRIES = 8

internal suspend fun AppViewModel.readPaneScreen(h: Herdr, paneId: String, lines: Int,
                                   scrollOffset: Int? = pane(paneId)?.scrollOffset, connection: Any? = null): String =
    recoverPaneRead(
        recent = { h.read(paneId, lines, preserveGlyphs = true, expectedConnection = connection) },
        visible = {
            // A viewport scrolled back can show an old approval. Only read it at the bottom.
            if ((scrollOffset ?: 0) > 0) "" else h.readVisible(paneId, preserveGlyphs = true, expectedConnection = connection)
        },
        shortRecent = { h.read(paneId, 40, preserveGlyphs = true, expectedConnection = connection) },
        stopOnMissing = paneId,
    )

internal suspend fun AppViewModel.readOpenPaneScreen(h: Herdr, paneId: String, lines: Int, shown: Pane?,
                                       connection: Any?, stillOpen: () -> Boolean): Pair<String, Boolean> =
    try {
        readPaneScreen(h, paneId, lines, connection = connection) to true
    } catch (e: HerdrError) {
        if (h.backend != Backend.TUI || !e.isMissingPane(paneId)) throw e
        if (shown == null || connection == null || !stillOpen()) throw terminalUnavailable()
        val live = h.resolveTerminalPane(shown, connection)
        if (!stillOpen()) throw terminalUnavailable()
        try {
            readPaneScreen(h, live.id, lines, live.scrollOffset, connection) to (live.id == paneId)
        } catch (again: HerdrError) {
            if (!again.isMissingPane(live.id)) throw again
            throw terminalUnavailable()
        }
    }

/** Read fresh output for the card before accepting an answer. */
private suspend fun AppViewModel.readForCard(h: Herdr, paneId: String, lines: Int = 80): String? =
    try { readPaneScreen(h, paneId, lines) } catch (_: HerdrError) { null }

internal fun AppViewModel.answerInFlightImpl(paneId: String): Boolean = (current?.id to paneId) in answeringCards

internal fun AppViewModel.answerInFlightImpl(serverId: String, paneId: String): Boolean = (serverId to paneId) in answeringCards

internal fun AppViewModel.voiceTargetImpl(): VoiceTarget? {
    if (locked || link != Link.CONNECTED || (!foreground && current?.overWebSocket == true)) return null
    val pane = (screen as? Screen.Agent)?.paneId?.let(::pane) ?: return null
    val client = herdr ?: return null
    return VoiceTarget(current?.id ?: return null, client, client.connectionIdentity ?: return null,
        paneVisit, pane.id, pane.agent ?: return null, pane.cwd, Occupant.of(pane))
}

internal fun AppViewModel.noteVoiceComposerDraftImpl(server: String, pane: String, hasDraft: Boolean) {
    if (hasDraft) voiceComposerDrafts.add(server to pane) else voiceComposerDrafts.remove(server to pane)
}

/** 2.2.20: a queued row holds the pane only while it is being typed, and never for its own write ([queuedId]). */
internal fun AppViewModel.promptLaneClear(serverId: String, paneId: String, allowComposerDraft: Boolean = false, queuedId: Long? = null): Boolean =
    (serverId to paneId) !in answeringCards &&
        queued.none { it.serverId == serverId && it.paneId == paneId && it.id != queuedId && it.inFlight() } &&
        (allowComposerDraft || (serverId to paneId) !in voiceComposerDrafts) &&
        // Pending sends belong to the foreground server; pane IDs alone are not global.
        // A waiting message waits for the "!" of this very command to leave the box, so it does not hold that command.
        (queued.any { it.id == queuedId && it.ownBang } ||
            pendingSends.none { it.isFor(serverId, paneId) && (it.waiting || it.awaitingLink) }) &&
        prefills[prefillKey(serverId, paneId)].isNullOrBlank()

/** [promptLaneClear] for a message or notice of the app's own (2.2.20): it never passes a row that waits there. */
internal fun AppViewModel.promptTurnClear(serverId: String, paneId: String): Boolean =
    promptLaneClear(serverId, paneId) && queued.none { it.serverId == serverId && it.paneId == paneId }

internal fun AppViewModel.relayPort(serverId: String): com.billmongan.herdrdroid.herdr.PromptRelayPort? {
    if (locked || serverId == current?.id) return null
    val saved = servers.firstOrNull { it.id == serverId } ?: return null
    val watched = fleetStates[serverId] ?: return null
    if (watched.error != null || watched.server != saved || (!foreground && saved.overWebSocket)) return null
    return fleet?.herdr(serverId)?.takeUnless { it.backend == com.billmongan.herdrdroid.herdr.Backend.CORE }
        ?.relayPort(transcriptScript)
}

internal fun AppViewModel.boardSetupTargetImpl(server: Server): BoardSetupTarget? {
    if (boardSetupStatus[server.id]?.running == true || server !in servers) return null
    val source = boardConnections[server.id]?.takeIf { it.setupOffered } ?: return null
    return BoardSetupTarget(server, source.client, source.identity, source.offer!!).takeIf(::boardSetupConnectionCurrent)
}

internal fun AppViewModel.boardSetupRowImpl(server: Server): com.billmongan.herdrdroid.ui.BoardSetupRow {
    val source = boardConnections[server.id]
    val raw = rawBoardClient(server.id)
    val kind = when {
        raw?.backend == Backend.CORE -> BoardSetupKind.CORE
        raw == null -> BoardSetupKind.OFFLINE
        source != null && source.client === raw && raw.connectionIdentity === source.identity ->
            source.offer ?: BoardSetupKind.CHECKING
        else -> BoardSetupKind.CHECKING
    }
    return com.billmongan.herdrdroid.ui.BoardSetupRow(
        server.id, server.label, server.user, kind, boardSetupStatus[server.id],
        actionable = boardSetupTarget(server) != null,
        connection = boardSetupTarget(server)?.identity,
    )
}

internal fun AppViewModel.boardSetupRowsImpl(): List<com.billmongan.herdrdroid.ui.BoardSetupRow> =
    servers.filter { !boardAvailable(it.id) || boardConnections[it.id]?.offer != null || boardSetupStatus[it.id] != null }
        .map(::boardSetupRow)

internal fun AppViewModel.confirmBoardSetupImpl(row: com.billmongan.herdrdroid.ui.BoardSetupRow) {
    val server = servers.firstOrNull { it.id == row.id } ?: return
    val target = boardSetupTarget(server)
    if (boardSetupStillOffered(row.kind, row.connection, target?.kind, target?.identity)) {
        setUpBoard(target!!)
        return
    }
    if (boardSetupStatus[server.id]?.running != true) {
        boardSetupStatus[server.id] = BoardSetupStatus("The server's Board offer changed. Nothing was set up. Review the new offer.")
    }
    boardConnections[server.id]?.let { boardProbeRetry[server.id]?.invalidate(it.identity) }
    discoverBoard(server.id, manual = true)
}

private suspend fun AppViewModel.boardSetupScript(): String = boardSetupScriptText ?: withContext(Dispatchers.IO) {
    getApplication<Application>().assets.open("board_setup.py").bufferedReader().use { it.readText() }
}.also { boardSetupScriptText = it }

private fun AppViewModel.boardSetupConnectionCurrent(target: BoardSetupTarget): Boolean =
    target.server in servers && boardClient(target.server.id) === target.client &&
        target.client.connectionIdentity === target.identity

internal fun AppViewModel.setUpBoardImpl(target: BoardSetupTarget) {
    val server = target.server.id
    if (boardSetupTarget(target.server) != target) {
        if (boardSetupStatus[server]?.running != true) {
            boardSetupStatus[server] = BoardSetupStatus("The server connection or plugin inventory changed. Reopen its menu.")
        }
        return
    }
    boardSetupStatus[server] = BoardSetupStatus("Checking Herdr and its plugin inventory", running = true)
    val mode = checkNotNull(target.kind.mode)
    viewModelScope.launch {
        val client = target.client
        val identity = target.identity
        val status = BoardSetup(
            current = { boardSetupConnectionCurrent(target) },
            allowDisabledRetry = boardDisabledRetry[server] === identity ||
                target.kind == BoardSetupKind.RETRY,
            mode = mode,
            inventory = { client.boardInventory(identity) },
            install = {
                val script = boardSetupScript()
                val bundle = withContext(Dispatchers.IO) {
                    val assets = getApplication<Application>().assets
                    boardSetupBundle { name -> assets.open("board-plugin/$name").use { it.readBytes() } }
                }
                check(boardSetupConnectionCurrent(target))
                client.installBoardPlugin(identity, script, bundle, mode)
            },
            verify = { root ->
                val endpoint = client.boardEndpoint(root, identity)
                endpoint.locate(root)
                check(boardSetupConnectionCurrent(target))
                val storeId = endpoint.info()
                check(boardSetupConnectionCurrent(target))
                val matchingStore = boardStore.connected(server, storeId)
                boardConnections[server] = BoardConnection(client, identity, root, endpoint.takeIf { matchingStore })
                boardProbeRetry[server]?.record(identity, android.os.SystemClock.elapsedRealtime(), success = true)
                if (matchingStore) boardErrors.remove(server)
                else boardErrors[server] = "The server's board has changed. Pending edits were kept on this device."
            },
        ).run { boardSetupStatus[server] = it }
        boardSetupStatus[server] = status
        if (status.retryDisabled && boardSetupConnectionCurrent(target)) boardDisabledRetry[server] = identity
        else boardDisabledRetry.remove(server)
        // A partially completed install can now be registered. Refresh the menu's proof.
        if (boardSetupConnectionCurrent(target) && boardConnections[server]?.setupOffered == true) {
            boardConnections[server] = boardConnections.getValue(server).copy(offer = null)
            boardProbeRetry[server]?.invalidate(identity)
            discoverBoard(server)
        }
    }
}

internal fun AppViewModel.dismissBoardSetupStatusImpl(server: String) {
    if (boardSetupStatus[server]?.running != true) boardSetupStatus.remove(server)
}

internal fun AppViewModel.boardAvailableImpl(server: String): Boolean {
    val cached = boardStore.state.value[server]?.available == true
    return boardConnections[server]?.present ?: cached
}

internal fun AppViewModel.openBoardImpl(server: String? = null) {
    // Remember which board was asked for even when the page cannot open now, so the next Summary tap is still that one.
    boardTab = server
    if (!boardPageAvailable) return
    if (screen != Screen.Board) boardBack = screen
    drawerOpen = false
    screen = Screen.Board
}

internal fun AppViewModel.leaveBoardImpl() { screen = boardBack }

private fun AppViewModel.boardClient(server: String): Herdr? = rawBoardClient(server)?.takeIf { it.backend != Backend.CORE }

/** The connected client for [server], whatever its backend (2.2.13: the Board page explains herdr-core). */
private fun AppViewModel.rawBoardClient(server: String): Herdr? {
    if (locked || !foreground) return null
    if (server == current?.id) return herdr?.takeIf { link == Link.CONNECTED }
    val saved = servers.firstOrNull { it.id == server } ?: return null
    val watched = fleetStates[server] ?: return null
    if (watched.error != null || watched.server != saved) return null
    return clientFor(server)
}

internal fun AppViewModel.readyBoardEndpointImpl(server: String): BoardEndpoint? {
    val source = boardConnections[server] ?: return null
    return source.endpoint?.takeIf {
        boardClient(server) === source.client && source.client.connectionIdentity === source.identity
    }
}

internal fun AppViewModel.terminalLaneClear(server: String, pane: String): Boolean =
    promptLaneClear(server, pane) &&
        composerDrafts[draftKey(server, pane)].isNullOrEmpty() &&
        draftsInFlight[draftKey(server, pane)].isNullOrEmpty()

/** Revalidate when pulled or reconnected. Only a successful inventory can confirm absence. */
internal fun AppViewModel.discoverBoard(server: String, manual: Boolean = false): Job? {
    if (boardSetupStatus[server]?.running == true) return null
    val client = boardClient(server) ?: return null
    val identity = client.connectionIdentity ?: return null
    boardProbeJobs[server]?.takeIf { it.isActive }?.let { return it }
    val retry = boardProbeRetry.getOrPut(server, ::BoardProbeRetry)
    if (!retry.due(identity, android.os.SystemClock.elapsedRealtime(), manual)) return null
    fun currentConnection() = boardClient(server) === client && client.connectionIdentity === identity
    return viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        try {
            val inventory = client.boardInventory(identity)
            val root = inventory.root
            if (!currentConnection()) return@launch
            if (root == null) {
                val ownRetry = boardDisabledRetry[server] === identity
                // 2.2.13: a read-only probe tells a fresh server from one with a store already on disk.
                val offer = try {
                    com.billmongan.herdrdroid.board.boardSetupKind(
                        com.billmongan.herdrdroid.board.parseBoardProbe(client.probeBoardSetup(identity, boardSetupScript())),
                        ownRetry,
                    )
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    if (ownRetry) BoardSetupKind.RETRY
                    else if (!inventory.installed) BoardSetupKind.NO_PLUGIN else null
                }
                if (!currentConnection()) return@launch
                boardStore.markUnavailable(server)
                boardConnections[server] = BoardConnection(client, identity, null, null, offer = offer)
                retry.record(identity, android.os.SystemClock.elapsedRealtime(), success = true)
                boardErrors.remove(server)
                return@launch
            }
            val prior = boardConnections[server]
            if (prior?.identity === identity && prior.root == root && prior.endpoint != null) {
                retry.record(identity, android.os.SystemClock.elapsedRealtime(), success = true)
                return@launch
            }
            val endpoint = client.boardEndpoint(root, identity)
            val storeId = endpoint.info()
            if (!currentConnection()) return@launch
            val matchingStore = boardStore.connected(server, storeId)
            retry.record(identity, android.os.SystemClock.elapsedRealtime(), success = true)
            if (!matchingStore) {
                boardConnections[server] = BoardConnection(client, identity, root, null)
                boardErrors[server] = "The server's board has changed. Pending edits were kept on this device."
                return@launch
            }
            boardConnections[server] = BoardConnection(client, identity, root, endpoint)
            boardErrors.remove(server)
            if (!manual && screen != Screen.Board && boardStore.state.value[server]?.edits?.isNotEmpty() == true)
                refreshBoard(server, read = screen == Screen.Board)
        } catch (c: CancellationException) {
            throw c
        } catch (failure: Exception) {
            if (currentConnection()) {
                retry.record(identity, android.os.SystemClock.elapsedRealtime(), success = false)
                // 2.2.13: an enabled plugin whose board was never initialized offers "Create board".
                val unready = failure is com.billmongan.herdrdroid.board.BoardFailure && failure.code == "unavailable"
                if (unready) boardErrors.remove(server)
                else boardErrors[server] = "Could not connect to the Board plugin. Showing the saved board."
                boardConnections[server] = BoardConnection(
                    client, identity, null, null, present = boardAvailable(server),
                    offer = BoardSetupKind.PLUGIN_NO_BOARD.takeIf { unready },
                )
            }
        } finally {
            if (boardProbeJobs[server] === coroutineContext[Job]) boardProbeJobs.remove(server)
        }
    }.also { job -> boardProbeJobs[server] = job; job.start() }
}

private fun AppViewModel.boardOperationFailed(server: String, endpoint: BoardEndpoint, failure: Exception, message: String) {
    val source = boardConnections[server]?.takeIf { it.endpoint === endpoint } ?: return
    if (failure is BoardFailure && failure.code == "store_changed") {
        boardConnections[server] = source.copy(endpoint = null)
        boardProbeRetry[server]?.invalidate(source.identity)
        boardStore.markReplaced(server)
        boardErrors[server] = "The server's board has changed. The saved board and pending edits were kept on this device."
    } else boardErrors[server] = message
}

internal fun AppViewModel.refreshBoardsImpl(ids: List<String>) {
    for (id in ids) viewModelScope.launch {
        discoverBoard(id, manual = true)?.join()
        refreshBoard(id)
    }
}

internal fun AppViewModel.replayBoardEditsImpl(server: String) {
    viewModelScope.launch {
        val board = boardStore.state.value[server]
        if (board?.replaced == true && board.edits.isEmpty()) {
            boardConnections[server]?.identity?.let { boardProbeRetry[server]?.invalidate(it) }
            discoverBoard(server, manual = true)?.join()
        }
        refreshBoard(server, read = screen == Screen.Board)
    }
}

internal suspend fun AppViewModel.refreshBoardImpl(server: String, read: Boolean = true) {
    val lock = boardLocks.getOrPut(server) { Mutex() }
    lock.withLock {
        val endpoint = readyBoardEndpoint(server) ?: return@withLock
        boardRefreshing[server] = true
        try {
            boardStore.flush(server, endpoint) { readyBoardEndpoint(server) === endpoint }
            if (readyBoardEndpoint(server) !== endpoint) return@withLock
            if (read && screen == Screen.Board && inFront && !locked) {
                val cached = boardStore.state.value[server]
                val delta = cached?.takeIf { it.loaded }?.let { endpoint.changes(it.rev) }
                if (delta == null || delta.resync) {
                    val snapshot = endpoint.snapshot()
                    if (readyBoardEndpoint(server) === endpoint) boardStore.snapshot(server, snapshot, System.currentTimeMillis())
                } else if (readyBoardEndpoint(server) === endpoint) {
                    val now = System.currentTimeMillis()
                    if (delta.unchanged) boardStore.markSynced(server, now) else boardStore.changes(server, delta, now)
                }
            }
            if (readyBoardEndpoint(server) === endpoint) boardErrors.remove(server)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            boardOperationFailed(server, endpoint, e, "Could not refresh. Showing the saved board.")
        } finally {
            boardRefreshing.remove(server)
        }
    }
}

internal suspend fun AppViewModel.watchBoardImpl(server: String, endpoint: BoardEndpoint) {
    refreshBoard(server)
    var lastReplayAt = android.os.SystemClock.elapsedRealtime()
    while (screen == Screen.Board && readyBoardEndpoint(server) === endpoint) {
        try {
            val cached = boardStore.state.value[server]
            if (cached?.loaded != true) {
                delay(5_000)
                refreshBoard(server)
                lastReplayAt = android.os.SystemClock.elapsedRealtime()
                continue
            }
            val since = cached.rev
            val delta = endpoint.changes(since, wait = true)
            if (readyBoardEndpoint(server) !== endpoint || screen != Screen.Board) return
            if (delta.resync) {
                refreshBoard(server)
                lastReplayAt = android.os.SystemClock.elapsedRealtime()
            } else if (!delta.unchanged) boardLocks.getOrPut(server) { Mutex() }.withLock {
                if (screen == Screen.Board && readyBoardEndpoint(server) === endpoint &&
                    boardStore.state.value[server]?.rev == since) {
                    boardStore.changes(server, delta, System.currentTimeMillis())
                }
            }
            if (readyBoardEndpoint(server) !== endpoint || screen != Screen.Board) return
            boardErrors.remove(server)
            // Thawing the Board does not change its revision. Retry queued work after
            // the existing wait returns, with a floor even when changes arrive rapidly.
            if (boardStore.replayDueAfterWatch(server, android.os.SystemClock.elapsedRealtime(), lastReplayAt)) {
                refreshBoard(server, read = false)
                lastReplayAt = android.os.SystemClock.elapsedRealtime()
            }
            if (delta.unchanged) delay(250)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            // 2.3.4: the wait gave its place to another command, or found none. Nothing is wrong with the board.
            if (e is com.billmongan.herdrdroid.herdr.HerdrError && e.exit == com.billmongan.herdrdroid.herdr.NO_CHANNEL) { delay(5_000); continue }
            boardOperationFailed(server, endpoint, e, "Could not follow changes. Showing the saved board.")
            if (readyBoardEndpoint(server) !== endpoint) return
            delay(5_000)
        }
    }
}

internal suspend fun AppViewModel.boardDetailImpl(server: String, id: String): BoardDetail? {
    val endpoint = readyBoardEndpoint(server) ?: return null
    return try {
        endpoint.get(id).takeIf { readyBoardEndpoint(server) === endpoint }
    } catch (c: CancellationException) {
        throw c
    } catch (e: Exception) {
        if (e is BoardFailure && e.code == "store_changed")
            boardOperationFailed(server, endpoint, e, "Could not read the card.")
        null
    }
}

internal fun AppViewModel.boardEditFailedImpl() = flash("The board change could not be saved.")

internal suspend fun AppViewModel.bindRemotePromptImpl(session: Session): RemotePromptTarget? {
    val origin = current?.id
    val visit = paneVisit
    val source = screen
    val route = promptRelay.bind(session.server.id, session.pane) ?: return null
    return RemotePromptTarget(route, origin, visit, source).takeIf(::remotePromptCurrent)
}

internal fun AppViewModel.remotePromptCurrentImpl(target: RemotePromptTarget): Boolean =
    target.origin == current?.id && target.visit == paneVisit && target.screen == screen && promptRelay.isCurrent(target.route)

internal suspend fun AppViewModel.sendRemotePromptImpl(target: RemotePromptTarget, text: String, allowed: () -> Boolean) =
    promptRelay.send(target.route, text) { allowed() && remotePromptCurrent(target) }

/**
 * 2.2.2: Force Send may pass only one refusal, WORKING (herdr says working, or the footer shows
 * "esc to interrupt"), and only for an agent that queues text typed during a turn: Claude Code
 * ([takesForcedInput]). Everything else (background work, a question, a draft, a panel, no
 * input line, scrolled back, unreachable, the link, a replaced session, the lane) and every
 * other agent, OpenCode included, get Retry and Cancel only.
 */
internal fun AppViewModel.crossServerForceable(why: RelayRefusal?, agent: String?): Boolean =
    why == RelayRefusal.WORKING && com.billmongan.herdrdroid.herdr.takesForcedInput(agent)

/** Background, lock, a lost link or messaging turned off: every card goes. Unspent codes may show again on the next read. */
internal fun AppViewModel.clearCrossServerCards() {
    paneReads.clear()
    crossServerPermit?.revoke()
    crossServerPermit = null
    crossServerCards = emptyList()
    crossServerDeferred = emptySet()
    crossServerExpiry?.cancel()
    crossServerExpiry = null
}

private fun AppViewModel.crossServerSourceNow(paneId: String): CardTarget? =
    if (!agentMessagingEnabled || !agentMessagingForeground || locked) null
    else cardTarget(paneId)?.takeIf { it.client.backend == Backend.TUI &&
        it.pane.scrollOffset == 0 && hasStableOccupant(it.pane) }

/** The card's pane is open now, on the same server, client, connection and occupant. */
internal fun AppViewModel.crossServerSourceCurrent(source: CardTarget): Boolean =
    crossServerSourceNow(source.pane.id)?.let { now ->
        now.server == source.server && now.client === source.client && now.connection === source.connection &&
            sameOccupant(now.pane, source.pane)
    } == true

private fun AppViewModel.deliveryBinding(card: CrossServerCard, destination: Server): String {
    fun endpoint(s: Server?) = s?.let {
        listOf(it.id, it.name, it.host, it.port, it.user, it.herdrPath, it.fingerprint, it.backend, it.wsUrl)
    }
    val source = Occupant.of(card.source.pane)
    val identity = listOf(endpoint(servers.singleOrNull { it.id == card.source.server }), endpoint(destination),
        source.pane, source.tab, source.workspace, source.agent, source.cwd, source.terminalId, source.sessionId)
    return com.billmongan.herdrdroid.herdr.sha256Hex(org.json.JSONArray(identity).toString().toByteArray())
}

private fun CrossServerCard.askAgain(deadline: Long) = copy(
    deadline = deadline, queuedServer = null, tapped = false, forced = false, refusal = null,
    hold = hold ?: AppViewModel.RelayHold.EXPIRED,
    note = "Delivery approval expired. Nothing was sent. Review the message before approving again." +
        if (hold == AppViewModel.RelayHold.SECRET) " Part of this message is hidden." else "",
)

/** Called with each good read of the open pane. Spent, expired or malformed codes raise no card. */
internal fun AppViewModel.noteCrossServerFrames(owner: CardTarget?, recent: String) {
    if (owner == null || !crossServerSourceCurrent(owner)) return
    val items = if (transcriptPane == owner.pane.id && transcriptState == TranscriptMode.ON) liveItems else emptyList()
    val frames = com.billmongan.herdrdroid.herdr.crossServerProposalFrames(recent, owner.pane.agent, items)
    val now = crossServerClock()
    var added = false
    for (f in frames) {
        val id = "${owner.server}|${owner.pane.id}|${f.code}"
        val standalone = com.billmongan.herdrdroid.herdr.standaloneFrame(f, items)
        val existing = crossServerCards.firstOrNull { it.id == id }
        if (existing != null) {
            if (existing.queuedServer != null && existing.state == CrossServerState.PENDING &&
                (existing.text != f.text || existing.requested != f.destination)) {
                crossServerCodes.spend(id, now)
                updateCrossServerCard(id) { it.copy(state = CrossServerState.REFUSED, tapped = false,
                    note = "The proposal changed. Nothing was sent. Ask for a new proposal.") }
                continue
            }
            // 2.2.19: the chat log can load after the screen; a card held only for that then goes by itself.
            if (standalone) updateCrossServerCard(id) {
                if (it.hold == AppViewModel.RelayHold.NOT_STANDALONE && it.state == CrossServerState.PENDING) it.copy(standalone = true, hold = null, note = null)
                else it.copy(standalone = true)
            }
            continue
        }
        val deadline = crossServerCodes.admit(id, now, f) ?: continue
        var card = CrossServerCard(id, owner, f.code, f.destination, f.text, deadline, standalone = standalone,
            autoAt = crossServerFlood.lastTry("${owner.server}|${owner.pane.id}", f.code))
        // 2.2.19: a message that may hold a secret is never sent by itself, and neither the card nor the notice shows the secret.
        if (com.billmongan.herdrdroid.herdr.RelaySecretScan.found(f.text)) {
            card = card.copy(hold = AppViewModel.RelayHold.SECRET, shown = com.billmongan.herdrdroid.herdr.RelaySecretScan.hidden(f.text),
                note = "Held: this message looks like it holds a secret (a key, token or password), so part of it is hidden here. Deliver sends it as the agent wrote it, secret included. Cancel drops it.")
            com.billmongan.herdrdroid.diag.DiagLog.log("xserver", "${owner.pane.id}: proposal held (looks like a secret)")
            flash("Held an agent message to another server: it looks like it holds a secret.")
        }
        val binding = crossServerCodes.binding(id)
        if (binding != null) {
            val saved = namedServer(card)
            if (saved != null && deliveryBinding(card, saved) == binding) {
                card = card.copy(queuedServer = saved, tapped = true, refusal = RelayRefusal.UNREACHABLE)
            } else {
                crossServerCodes.spend(id, now)
                card = card.copy(state = CrossServerState.REFUSED, note = "Server or source changed. Ask for a new proposal.")
            }
        } else if (crossServerCodes.expired(id)) card = card.askAgain(deadline)
        crossServerCards = crossServerCards + card
        added = true
    }
    resolveCrossServerDestinations()
    if (added) scheduleCrossServerExpiry()
    autoDeliverCrossServer(frames.mapTo(mutableSetOf()) { it.code })
}

/**
 * 2.2.19: unless "Ask before
 * delivering agent messages" is on, a pending card whose destination is one known agent goes
 * through the same confirm path as Yes, with every relay check, when the frame is the agent's own
 * whole message in its latest turn. At most [RelayFloodLimit.MAX] per source pane in ten minutes.
 * Any other waits on its card for Deliver and is never asked about in a dialog. A passing refusal (the destination busy) is tried again every 30 seconds until the
 * proposal expires.
 */
private fun AppViewModel.autoDeliverCrossServer(visibleCodes: Set<String>) {
    if (crossServerCards.isEmpty()) return
    expireCrossServerCards()
    val now = crossServerClock()
    for (card in crossServerCards) {
        if (card.queuedServer != null && card.code !in visibleCodes) continue
        // 2.2.32: approved by a tap, then refused for something that passes: the approval stands until it expires.
        if (card.tapped && card.state == CrossServerState.PENDING && card.refusal?.transient == true && now < card.deadline) {
            if (card.choice == null || now - card.autoAt < TAPPED_RETRY_MS || !crossServerSourceCurrent(card.source)) continue
            confirmCrossServerCode(card.source.pane.id, card.code, force = card.forced, tapped = true)
            continue
        }
        if (askBeforeAgentMessages) continue
        if (card.state != CrossServerState.PENDING || card.choice == null || card.held || now >= card.deadline) continue
        // Tried by hand (Approve, or before the setting changed): left to the card.
        if (card.autoAt == 0L && card.refusal != null) continue
        if (card.refusal?.transient == false) continue
        if (card.autoAt != 0L && (now - card.autoAt < com.billmongan.herdrdroid.herdr.RelayFloodLimit.RETRY_MS)) continue
        if (!crossServerSourceCurrent(card.source)) continue
        if (!card.standalone) {
            updateCrossServerCard(card.id) { it.copy(hold = AppViewModel.RelayHold.NOT_STANDALONE,
                note = "Held: the app can't tell that the agent itself is sending this. It may be quoted from a file or be an old reply. Deliver sends it, Cancel drops it.") }
            continue
        }
        val from = "${card.source.server}|${card.source.pane.id}"
        if (!crossServerFlood.take(from, card.code, now)) {
            val max = com.billmongan.herdrdroid.herdr.RelayFloodLimit.MAX
            updateCrossServerCard(card.id) { it.copy(hold = AppViewModel.RelayHold.FLOOD,
                note = "Held: this agent proposed more than $max messages in 10 minutes. Deliver sends it, Cancel drops it.") }
            com.billmongan.herdrdroid.diag.DiagLog.log("xserver", "${card.source.pane.id}: proposal held (flood limit)")
            flash("An agent is sending many messages to other servers. The newest wait on their cards.")
            continue
        }
        crossServerFlood.tried(from, card.code, now)
        updateCrossServerCard(card.id) { it.copy(autoAt = now) }
        confirmCrossServerCode(card.source.pane.id, card.code, auto = true)
    }
}

/** 2.2.19: the app tries this card again by itself after a passing refusal, whoever started the last try. */
private fun AppViewModel.retriedWithoutAsking(card: CrossServerCard) = card.tapped || !askBeforeAgentMessages && card.autoAt != 0L && !card.held

/** 2.2.32: how soon an approved proposal is tried again after a refusal that passes. */
private const val TAPPED_RETRY_MS = 5_000L

/**
 * 2.2.0 step 1: a card read before the other server's watcher had its panes kept no destination,
 * and once the name matched exactly one agent the card offered no choice either (one match means
 * no choices), so the typed code only ever said "Choose a destination". A pending card with no
 * destination now takes the single match as soon as there is one.
 */
private fun AppViewModel.namedServer(card: CrossServerCard): Server? {
    val name = destinationKey(card.requested)
    return servers.singleOrNull {
        val suffix = " on " + destinationKey(com.billmongan.herdrdroid.store.agentServerLabel(it, servers))
        name.length > suffix.length && name.endsWith(suffix)
    }?.takeUnless { it.id == card.source.server }
}

private fun AppViewModel.matchesQueuedEndpoint(card: CrossServerCard, server: Server?): Boolean =
    server != null && server.id == card.queuedServer?.id &&
        deliveryBinding(card, server) == crossServerCodes.binding(card.id)

private fun AppViewModel.resolveCrossServerDestinations() {
    crossServerCards = crossServerCards.map { card ->
        if (card.state != CrossServerState.PENDING) return@map card
        val pinned = card.queuedServer
        if (pinned == null) {
            if (card.choice != null) card else crossServerMatches(card).singleOrNull()?.let { card.copy(choice = it) } ?: card
        } else {
            val matches = crossServerReachable(card).filter { destinationKey(agentFacingName(it)) == destinationKey(card.requested) }
            when {
                !matchesQueuedEndpoint(card, namedServer(card)) || matches.size > 1 ||
                    matches.any { !matchesQueuedEndpoint(card, it.server) } -> {
                    crossServerCodes.spend(card.id, crossServerClock())
                    card.copy(state = CrossServerState.REFUSED, note = "Destination changed or became ambiguous. Nothing was sent.")
                }
                card.choice != null || matches.isEmpty() -> card
                else -> card.copy(choice = matches.single(), autoAt = crossServerClock() - TAPPED_RETRY_MS)
            }
        }
    }
}

private fun AppViewModel.scheduleCrossServerExpiry() {
    crossServerExpiry?.cancel()
    val next = crossServerCards.filter { it.state == CrossServerState.PENDING }.minOfOrNull { it.deadline } ?: return
    crossServerExpiry = viewModelScope.launch {
        delay((next - crossServerClock()).coerceAtLeast(0))
        expireCrossServerCards()
    }
}

internal fun AppViewModel.expireCrossServerCardsImpl() {
    val now = crossServerClock()
    var changed = false
    crossServerCards = crossServerCards.map {
        if (it.state == CrossServerState.PENDING && now >= it.deadline) {
            changed = true
            if (it.queuedServer != null) return@map it.askAgain(crossServerCodes.renew(it.id, now))
            crossServerCodes.spend(it.id, now)
            it.copy(state = CrossServerState.EXPIRED, note = "Expired after 10 minutes. Nothing was sent.")
        } else it
    }
    if (changed) scheduleCrossServerExpiry()
}

internal fun AppViewModel.crossServerCardsForImpl(paneId: String): List<CrossServerCard> {
    val server = current?.id ?: return emptyList()
    return crossServerCards.filter { it.source.server == server && it.source.pane.id == paneId }
}

internal fun AppViewModel.crossServerReachableImpl(card: CrossServerCard): List<Session> =
    if (!crossServerSourceCurrent(card.source)) emptyList()
    else sessions().filter { it.server.id != card.source.server && relayPort(it.server.id)?.connectionIdentity != null &&
        hasStableOccupant(it.pane) }

private fun AppViewModel.destinationKey(s: String) = s.trim().replace(Regex("\\s+"), " ").lowercase()

internal fun AppViewModel.crossServerMatchesImpl(card: CrossServerCard): List<Session> {
    val reachable = crossServerReachable(card)
    val wanted = destinationKey(card.requested)
    val exact = reachable.filter { destinationKey(agentFacingName(it)) == wanted }
    if (exact.isNotEmpty()) return exact
    return reachable.filter { destinationKey(com.billmongan.herdrdroid.ui.sessionName(it.pane)) == wanted }
}

internal fun AppViewModel.crossServerChoicesImpl(card: CrossServerCard): List<Session> {
    val matches = crossServerMatches(card)
    return when (matches.size) {
        1 -> emptyList()
        0 -> crossServerReachable(card)
        else -> matches
    }
}

private fun AppViewModel.updateCrossServerCard(id: String, change: (CrossServerCard) -> CrossServerCard) {
    crossServerCards = crossServerCards.map { if (it.id == id) change(it) else it }
}

internal fun AppViewModel.chooseCrossServerDestinationImpl(card: CrossServerCard, choice: Session) {
    val now = crossServerCards.firstOrNull { it.id == card.id } ?: return
    if (now.queuedServer != null || now.state != CrossServerState.PENDING || choice !in crossServerChoices(now)) return
    // Another destination has not been tried: the card shows Approve again, not Retry or Force Send.
    updateCrossServerCard(card.id) { it.copy(choice = choice, note = it.note.takeIf { _ -> it.held }, refusal = null, tapped = false, forced = false) }
    // A destination picked on the card is then asked about in the dialog, with the whole message.
    crossServerDeferred = crossServerDeferred - card.id
}

internal fun AppViewModel.cancelCrossServerCardImpl(card: CrossServerCard) {
    val now = crossServerCards.firstOrNull { it.id == card.id } ?: return
    if (now.state != CrossServerState.PENDING) return
    crossServerCodes.spend(card.id, crossServerClock())
    updateCrossServerCard(card.id) { it.copy(state = CrossServerState.CANCELLED, note = "Cancelled. Nothing was sent.") }
    scheduleCrossServerExpiry()
}

internal fun AppViewModel.closeCrossServerCardImpl(card: CrossServerCard) {
    if (crossServerCards.firstOrNull { it.id == card.id }?.state in setOf(CrossServerState.PENDING, CrossServerState.SENDING)) return
    crossServerCards = crossServerCards.filter { it.id != card.id }
}

internal fun AppViewModel.crossServerApprovalOfImpl(card: CrossServerCard): CrossServerApproval? {
    val live = crossServerCards.firstOrNull { it.id == card.id } ?: return null
    if (live.state != CrossServerState.PENDING || live.code != card.code) return null
    if (live.queuedServer != null || crossServerClock() >= live.deadline || !crossServerSourceCurrent(live.source)) return null
    val to = live.choice ?: run {
        if (crossServerMatches(live).isNotEmpty()) return null
        val server = namedServer(live) ?: return null
        return CrossServerApproval(live.id, live.code, server.id, "", server)
    }
    return CrossServerApproval(live.id, live.code, to.server.id, to.pane.id)
}

internal fun AppViewModel.crossServerDialogForImpl(paneId: String, keep: String?): CrossServerCard? {
    // 2.2.19: no Yes/No question unless "Ask before delivering agent messages" is on.
    if (!askBeforeAgentMessages) return null
    val now = crossServerClock()
    val open = crossServerCardsFor(paneId).filter {
        it.state == CrossServerState.PENDING && it.choice != null && !it.tapped && !it.held && it.id !in crossServerDeferred &&
            now < it.deadline && crossServerSourceCurrent(it.source)
    }
    return open.firstOrNull { it.id == keep } ?: open.lastOrNull()
}

internal fun AppViewModel.deferCrossServerDialogImpl(card: CrossServerCard) {
    crossServerDeferred = crossServerDeferred + card.id
}

internal fun AppViewModel.approveCrossServerImpl(approval: CrossServerApproval): Boolean {
    expireCrossServerCards()
    val card = crossServerCards.firstOrNull { it.id == approval.id } ?: return false
    if (card.code != approval.code || card.state != CrossServerState.PENDING) return false
    if (card.queuedServer != null) return false
    if (approval.offline != null) {
        if (crossServerApprovalOf(card) != approval) return false
        val until = crossServerCodes.queue(card.id, crossServerClock(), deliveryBinding(card, approval.offline))
        updateCrossServerCard(card.id) { it.copy(queuedServer = approval.offline, deadline = until,
            tapped = true, refusal = RelayRefusal.UNREACHABLE) }
        scheduleCrossServerExpiry()
        crossServerDeferred = crossServerDeferred + card.id
        flash("Approved. Waiting for ${card.requested}.")
        return true
    }
    val to = card.choice ?: return false
    if (to.server.id != approval.server || to.pane.id != approval.pane) return false
    if (!crossServerSourceCurrent(card.source)) return false
    return confirmCrossServerCode(card.source.pane.id, approval.code, tapped = true)
}

internal fun AppViewModel.crossServerForceOfferedImpl(card: CrossServerCard): Boolean {
    val live = crossServerCards.firstOrNull { it.id == card.id } ?: return false
    return live.state == CrossServerState.PENDING && live.choice != null && crossServerForceable(live.refusal, live.choice.pane.agent)
}

internal fun AppViewModel.forceCrossServerImpl(approval: CrossServerApproval): Boolean {
    expireCrossServerCards()
    val card = crossServerCards.firstOrNull { it.id == approval.id } ?: return false
    if (card.code != approval.code || card.state != CrossServerState.PENDING || !crossServerForceOffered(card)) return false
    val to = card.choice ?: return false
    if (to.server.id != approval.server || to.pane.id != approval.pane) return false
    if (!crossServerSourceCurrent(card.source)) return false
    return confirmCrossServerCode(card.source.pane.id, approval.code, force = true, tapped = true)
}

/**
 * The confirm path (2.1.5's, no longer reachable from the composer): [code] is a pending card's
 * code in this pane's chat. The code is spent before anything is sent, so a card delivers at
 * most once, and its message goes through the guarded relay. [auto]: this try was started by the
 * app, not by a tap (2.2.19), so the card may say it was delivered automatically.
 */
private fun AppViewModel.confirmCrossServerCode(paneId: String, code: String, force: Boolean = false, auto: Boolean = false, tapped: Boolean = false): Boolean {
    if (!com.billmongan.herdrdroid.herdr.CrossServerCode.valid(code)) return false
    expireCrossServerCards()
    val card = crossServerCardsFor(paneId).firstOrNull { it.code == code } ?: return false
    if (card.state != CrossServerState.PENDING || card.choice == null) return false
    updateCrossServerCard(card.id) { it.copy(state = CrossServerState.SENDING, note = "Checking and sending…",
        tapped = tapped, forced = force, autoAt = if (tapped) crossServerClock() else it.autoAt) }
    crossServerCodes.spend(card.id, crossServerClock())
    if (force) com.billmongan.herdrdroid.diag.DiagLog.log("xserver",
        "${card.source.pane.id}: proposal forced to ${card.choice.server.id}/${card.choice.pane.id} (idle and background checks skipped)")
    viewModelScope.launch {
        var why: RelayRefusal? = null
        val result = try { deliverCrossServer(card, force) { why = it } } catch (c: kotlinx.coroutines.CancellationException) { throw c }
            catch (_: Exception) { RelayResult.REFUSED }
        finishCrossServer(card, result, why ?: RelayRefusal.FAILED.takeIf { result == RelayResult.REFUSED || result == RelayResult.DRAFT }, force, auto)
    }
    return true
}

/**
 * 2.2.1: the card says which check stopped the message, on which server and pane. A refusal
 * typed nothing (every refusal is decided before the write's permit is claimed), so a transient
 * one (busy, a draft, a question, the link) leaves the proposal pending with its code unspent
 * and its ten minutes unchanged: Approve on the card tries once more. Its dialog does not pop
 * up again by itself. Sent or uncertain keeps the code spent, so nothing can go twice; so does
 * a refusal that can't pass for this proposal (a different session in either pane).
 */
private fun AppViewModel.finishCrossServer(card: CrossServerCard, result: RelayResult, why: RelayRefusal?, forced: Boolean = false, auto: Boolean = false) {
    val to = card.choice?.let { "${agentFacingName(it)} (pane ${it.pane.id})" } ?: "the destination"
    val how = if (forced) " (forced)" else ""
    if (why != null) com.billmongan.herdrdroid.diag.DiagLog.log("xserver",
        "${card.source.pane.id}: proposal$how not sent to ${card.choice?.server?.id}/${card.choice?.pane?.id}: ${why.name}")
    else com.billmongan.herdrdroid.diag.DiagLog.log("xserver", "${card.source.pane.id}: proposal$how ${result.name.lowercase()}")
    val retry = why != null && why.transient && crossServerCardsFor(card.source.pane.id).any { it.id == card.id }
    if (retry) crossServerCodes.release(card.id, crossServerClock())
    if (why == null && result == RelayResult.SENT) crossServerCodes.delivered(card.id, to, crossServerClock())
    updateCrossServerCard(card.id) {
        when {
            why == null -> it.copy(state = when (result) {
                RelayResult.SENT -> CrossServerState.SENT
                RelayResult.UNCERTAIN -> CrossServerState.FAILED
                RelayResult.REFUSED -> CrossServerState.REFUSED
                RelayResult.DRAFT -> CrossServerState.DRAFT
            }, note = if (auto && result == RelayResult.SENT) "Delivered automatically to $to. No action needed." else result.feedback)
            retry && retriedWithoutAsking(it) -> it.copy(state = CrossServerState.PENDING, refusal = why,
                note = "Waiting to send to $to: ${why.why}. It goes by itself once that clears, until the proposal expires." +
                    if (crossServerForceable(why, card.choice?.pane?.agent)) " Force Send types it in now." else "")
            retry -> it.copy(state = CrossServerState.PENDING, refusal = why,
                note = "Waiting on this card for $to: ${why.why}. Nothing was typed. Retry sends it.")
            else -> it.copy(state = if (result == RelayResult.DRAFT) CrossServerState.DRAFT else CrossServerState.REFUSED,
                note = "Not sent to $to: ${why.why}. Nothing was typed. This proposal can't be sent; ask the agent for a new one.")
        }
    }
    if (result == RelayResult.SENT && !crossServerCodes.waiting(card.id) && crossServerCards.any { it.id == card.id && it.tapped }) flash("Delivered to $to.")
    if (retry) crossServerDeferred = crossServerDeferred + card.id
    scheduleCrossServerExpiry()
}

/** The relay with all its checks: the source unchanged, the destination the same occupant and idle, then PromptRelay's own (no draft, size and content). */
private suspend fun AppViewModel.deliverCrossServer(card: CrossServerCard, force: Boolean, refused: (RelayRefusal) -> Unit): RelayResult {
    fun refuse(why: RelayRefusal): RelayResult { refused(why); return RelayResult.REFUSED }
    val chosen = card.choice ?: return refuse(RelayRefusal.UNREACHABLE)
    if (!crossServerSourceCurrent(card.source)) return refuse(RelayRefusal.SOURCE_CHANGED)
    val there = crossServerReachable(card).filter { it.server.id == chosen.server.id && it.pane.id == chosen.pane.id }
    val destination = there.singleOrNull { sameOccupant(it.pane, chosen.pane) }
        ?: return refuse(if (there.isNotEmpty()) RelayRefusal.REPLACED else RelayRefusal.UNREACHABLE)
    destinationRefusal(destination.server.id, destination.pane, force)?.let { return refuse(it) }
    val target = bindRemotePrompt(destination) ?: return refuse(RelayRefusal.LINK)
    val job = kotlinx.coroutines.currentCoroutineContext()[Job]
    fun admitted() = job?.isActive != false && crossServerSourceCurrent(card.source) &&
        (card.queuedServer == null || (crossServerClock() < card.deadline && matchesQueuedEndpoint(card, namedServer(card)) &&
            matchesQueuedEndpoint(card, destination.server) && destinationKey(agentFacingName(destination)) == destinationKey(card.requested))) &&
        agentMessageDestinationCurrent(target.route.server, target.route.pane, force)
    val permit = WritePermit(::admitted)
    crossServerPermit = permit
    try {
        if (!crossServerSourceCurrent(card.source)) return refuse(RelayRefusal.SOURCE_CHANGED)
        destinationRefusal(target.route.server, target.route.pane, force)?.let { return refuse(it) }
        if (!admitted() || !remotePromptCurrent(target)) return refuse(RelayRefusal.STOPPED)
        val source = card.source
        val fresh = source.client.cardPane(source.pane.id, source.connection) ?: return refuse(RelayRefusal.SOURCE_CHANGED)
        if (!sameOccupant(fresh, source.pane)) return refuse(RelayRefusal.SOURCE_REPLACED)
        return promptRelay.send(target.route, card.text, authorizedWrite = permit, refused = refused, force = force,
            queued = { pane, typed -> crossServerCodes.queued(card.id, destination.server.id, pane, typed, crossServerClock()) },
            from = agentFacingName(AppViewModel.Session(servers.firstOrNull { it.id == source.server } ?: return refuse(RelayRefusal.SOURCE_CHANGED),
                source.pane, source.pane.status, pinned = false, current = true))) {
            admitted() && remotePromptCurrent(target)
        }
    } finally {
        permit.revoke()
        if (crossServerPermit === permit) crossServerPermit = null
    }
}

private fun AppViewModel.agentMessageDestinationCurrent(serverId: String, expected: Pane, force: Boolean = false): Boolean =
    destinationRefusal(serverId, expected, force) == null

/**
 * Why the watched destination may not be written to now, or null when it may (2.2.1: Claude's
 * background work alone does not hold it). 2.2.2: each reason on its own, and [force] (Claude
 * Code only) skips only WORKING; the pane must still be there with the same occupant.
 */
private fun AppViewModel.destinationRefusal(serverId: String, expected: Pane, force: Boolean = false): RelayRefusal? {
    val now = fleetStates[serverId]?.panes?.singleOrNull { it.id == expected.id } ?: return RelayRefusal.UNREACHABLE
    val forced = force && com.billmongan.herdrdroid.herdr.takesForcedInput(now.agent)
    return when {
        !sameOccupant(now, expected) -> RelayRefusal.REPLACED
        now.status == Status.NEEDS_YOU -> RelayRefusal.QUESTION
        now.backgroundBusy && !takesInputDuringBackgroundWork(now.agent) -> RelayRefusal.BACKGROUND
        now.status == Status.WORKING && !now.backgroundBusy -> if (forced) null else RelayRefusal.WORKING
        !idleForRelay(now) -> RelayRefusal.NOT_IDLE
        else -> null
    }
}

/** Another server's client, as the relay would reach it; null for this chat's own server, or when it is not connected. */
internal fun AppViewModel.paneReadClient(serverId: String): Herdr? {
    if (locked || serverId == current?.id) return null
    val saved = servers.firstOrNull { it.id == serverId } ?: return null
    val watched = fleetStates[serverId] ?: return null
    if (watched.error != null || watched.server != saved || (!foreground && saved.overWebSocket)) return null
    return fleet?.herdr(serverId)?.takeIf { it.connectionIdentity != null }
}

/**
 * 2.2.7 review: the attachment goes on the requesting server's own client and pane ([source]),
 * never "the server open now". [allowed] (the setting, foreground, unlock, the chat still open
 * as it was) and the client's connection are checked right before the upload and right before
 * each try of the send. The send is the guarded one (no draft, question, panel or queued message
 * there); a busy pane is tried a few times over about 20 seconds, then it gives up.
 */
internal suspend fun AppViewModel.deliverPaneRead(
    source: CardTarget, capture: com.billmongan.herdrdroid.herdr.PaneCapture, message: String, allowed: () -> Boolean,
): String? {
    val h = source.client
    fun ok() = allowed() && h.connectionIdentity === source.connection && promptTurnClear(source.server, source.pane.id)
    if (source.server == current?.id && hermesUnconfirmed(source.pane.id)) return hermesUnconfirmedNote
    if (!ok()) return "this chat changed before the attachment went"
    // The message box's own attachment path: the file goes to ~/.herdrdroid/inbox there, its path in the message,
    // checked by size and SHA-256 first, so the message never points at a missing or partial capture.
    val receipt = try {
        h.uploadVerified(capture.name, capture.text.toByteArray(Charsets.UTF_8))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return "the capture couldn't be put on that computer whole (${com.billmongan.herdrdroid.diag.DiagLog.describe(e)})"
    }
    val text = "$message ${receipt.path}"
    val port = object : LocalPromptSend.Port {
        override suspend fun pane(id: String) =
            quietly(allowBackground = true) { if (it === h) it.cardPane(id, source.connection) else null }
        override suspend fun viewport(id: String) =
            quietScreen(id, quietly(allowBackground = true) { if (it === h) it.readStyled(id, sendReadLines(source.pane.agent)) else null }, source.server) { quietly(allowBackground = true) { if (it === h) it.readStyled(id, sendReadLines(source.pane.agent)) else null } }
        override suspend fun settled(fresh: Pane, viewport: String, allowed: () -> Boolean) =
            withoutProvenSuggestion(h, fresh, viewport, source.connection, allowed)
        override fun blocked(fresh: Pane, viewport: String): Boolean {
            if ((fresh.backgroundBusy && !takesInputDuringBackgroundWork(fresh.agent)) || blocksNormalSend(fresh, viewport)) return true
            if (com.billmongan.herdrdroid.herdr.composerFooterSaysWorking(viewport, fresh.agent)) return true
            // 2.2.7: a blank Oh My Pi or Copilot box is empty for a prompt, which clears it first.
            val line = com.billmongan.herdrdroid.herdr.inputLineOf(viewport, fresh.agent, menuWrite = true)
            if (line != "" || com.billmongan.herdrdroid.herdr.composerDraftOf(viewport, fresh.agent) != null) return true
            return holdReasonForPaneRead(fresh.id, viewport) != null
        }
        override suspend fun send(fresh: Pane, text: String, permit: WritePermit) =
            h.sendPermitted(fresh, text, source.connection, permit)
    }
    repeat(PANE_READ_SEND_TRIES) { n ->
        if (n > 0) delay(2_500)
        if (!ok()) return "this chat changed before the message went (the file is in ~/.herdrdroid/inbox there)"
        val result = localPromptSend.send(source.server, Occupant.of(source.pane), text, ::ok, port)
        (result.failure as? LinkDown)?.let { if (herdr === h) linkLostForPaneRead(it) }
        when (result.outcome) {
            LocalPromptSend.Outcome.SENT -> return null
            LocalPromptSend.Outcome.REFUSED -> {}
            LocalPromptSend.Outcome.UNCERTAIN -> return "HerdrDroid couldn't confirm it went; check the chat"
            LocalPromptSend.Outcome.NO_IDENTITY -> return "this server doesn't report which session is in the pane"
            LocalPromptSend.Outcome.CONNECTION_CHANGED -> return "the connection changed"
        }
    }
    return "the pane stayed busy (a draft, question, panel or turn was in the way)"
}

/** A read frame in the open pane, at its live bottom, while the app is in front and unlocked; refused on its card when the setting is off. */
internal fun AppViewModel.notePaneReadFrames(owner: CardTarget?, recent: String) {
    if (owner == null || !agentMessagingForeground || locked || owner.client.backend != Backend.TUI) return
    val now = cardTarget(owner.pane.id) ?: return
    if (now.client !== owner.client || now.connection !== owner.connection || now.server != owner.server ||
        !sameOccupant(now.pane, owner.pane) || now.pane.scrollOffset != 0 || !hasStableOccupant(now.pane)) return
    val label = current?.let { com.billmongan.herdrdroid.store.agentServerLabel(it, servers) }.orEmpty()
    // Oh My Pi and pi mark no reply on screen: a frame from them counts only when their own chat log
    // shows it in their reply after your latest message (Codex's review); with no log, never.
    val agent = owner.pane.agent?.lowercase()
    val fromLog = agent in setOf("omp", "pi")
    val logged = fromLog && transcriptPane == owner.pane.id && transcriptState == TranscriptMode.ON
    val items = if (logged) liveItems else emptyList()
    paneReads.noteFrames(owner, owner.server, owner.pane.id, "${com.billmongan.herdrdroid.ui.sessionName(owner.pane)} on $label", recent, owner.pane.agent,
        trusted = { f -> !fromLog || (logged && com.billmongan.herdrdroid.herdr.replyHasReadFrame(items, f)) })
}

/**
 * Whether the cross-server notice may go now, or with [cards] the one about questions and approvals (to [server]): that one
 * belongs to the Approvals plugin, and its text depends on whether the server has a queue.
 */
private fun AppViewModel.noticeActive(cards: Boolean, server: String? = null) = agentMessagingForeground && !locked &&
    if (cards) servers.any { (server == null || it.id == server) && it.id in approvalNoticeServers &&
        pluginChecks.has(it.id, com.billmongan.herdrdroid.plugins.AppPlugin.APPROVALS) && waiting.hasQueue(it.id) != null } else agentMessagingEnabled && crossServerNotice
private fun AppViewModel.anyNoticeActive() = noticeActive(false) || noticeActive(true)

/**
 * The notice loop runs only while one of the two notices is on and has a use, the app is
 * in the foreground and unlocked; any change away from that cancels it. Each pass reads Compose
 * state, so the pass itself runs on the main thread, but nothing runs between passes.
 */
internal fun AppViewModel.updateNoticeLoop() {
    if (!anyNoticeActive()) {
        noticeLoop?.cancel()
        noticeLoop = null
        synchronized(noticeForced) { noticeForced.clear() }
        return
    }
    if (!noticeLoopAllowed || noticeLoop?.isActive == true) return
    // The first pass is posted at once, so turning the feature on tells the agents, but it
    // never runs inside the call (a settings tap or a lifecycle callback) that started it.
    noticeLoop = viewModelScope.launch(Dispatchers.Main) {
        while (isActive && anyNoticeActive()) {
            noticeTick()
            noticeTicker()
        }
    }
}

internal fun AppViewModel.tellAgentsNowImpl(cards: Boolean = false) {
    if (!noticeActive(cards)) return
    if (cards) approvalNoticeSummary = emptyMap() else noticeSummary = emptyMap()
    val kind = if (cards) com.billmongan.herdrdroid.herdr.ApprovalNotice.KIND else ""
    synchronized(noticeForced) { noticeForced += noticeRecipients().filter { noticeActive(cards, it.server.id) }.map { "$kind${it.server.id}|${it.pane.id}" } }
    viewModelScope.launch { noticeTick() }
}

/** Whether the notice can reach [s]: an identifiable agent on a connected server. */
private fun AppViewModel.noticeReachable(s: Session): Boolean = hasStableOccupant(s.pane) && if (s.current)
    s.server.id == current?.id && link == Link.CONNECTED && herdr?.let { it.backend != Backend.CORE && it.connectionIdentity != null } == true
else relayPort(s.server.id)?.connectionIdentity != null

private fun AppViewModel.noticeRecipients(): List<Session> =
    sessions().filter { !it.pane.isProbe && noticeReachable(it) }

/** [pane]'s account is held, or used up to the limit from which the app sends it no notices. */
internal fun AppViewModel.adviceQuotaHold(server: String, pane: Pane): Boolean = pane.quotaHold?.active(java.time.Instant.now()) == true ||
    com.billmongan.herdrdroid.herdr.CrossServerNotice.quotaSkips(quotaFor(server, pane, server == current?.id), crossServerNoticeQuota)

private fun AppViewModel.noticeQuota(s: Session): QuotaReading? =
    quotaFor(s.server.id, s.pane, s.current)

internal fun List<Server>.accountLink(owner: String, target: String?): String? =
    target?.takeIf { id -> id != owner && any { it.id == id } }

/**
 * What is known now of the account [pane]'s agent uses on [serverId]: the live reading when that server is the
 * open one, else its stored copy. Null when the agent has no profile. 2.2.20: on a server with the saved quota
 * report, an agent nobody could read has an empty reading, so no other figure stands in for it; and none does
 * before the first check of the open server is done, so a figure never changes its meaning on screen.
 */
internal fun AppViewModel.accountQuota(serverId: String, pane: Pane?, isCurrent: Boolean, quotasAsked: String?): SourcedQuota? {
    val profile = QuotaProfiles.forAgent(pane?.agent)?.takeIf { showQuotas } ?: return null
    val now = System.currentTimeMillis()
    val all = if (isCurrent) quotas else serverQuotas[serverId].orEmpty()
    effectiveReadings(serverId, all, now)[profile.agents.first()]?.let { return if (quotaOffline(it.serverId)) it.copy(reading = it.reading.copy(offline = true)) else it }
    return SourcedQuota(serverId, QuotaReading(now, emptyList())).takeIf {
        (isCurrent && quotasAsked != serverId) || all.any { (key, r) -> QuotaProfiles.forAgent(key)?.reportOnly == true && r.current(now) != null }
    }
}

// A linked server may run the only pane for an account in this server's report.
internal fun AppViewModel.linkedReportDue(id: String, now: Long, backgroundTry: MutableMap<String, Long>): Boolean = synchronized(backgroundTry) {
    if (!showQuotas || servers.none { it.id != id && it.sameAccountsAs == id }) return@synchronized false
    val key = "$id/linked-report"
    if (now - (backgroundTry[key] ?: 0L) < 2 * 60_000L) return@synchronized false
    backgroundTry[key] = now
    true
}

internal data class SourcedQuota(val serverId: String, val reading: QuotaReading)

/**
 * The readings that stand for [serverId]'s accounts at [now]: the server's [own], each current or
 * else the last known, plus, when it is set to share another saved server's accounts, the newest usable plan per
 * agent kind. Only the linked server's own readings are read, never a server it shares with, so a
 * chain or a loop cannot pass a figure on; a link to a server that is gone is treated as none.
 */
internal fun AppViewModel.effectiveReadings(
    serverId: String,
    own: Map<String, QuotaReading>,
    now: Long,
): Map<String, SourcedQuota> {
    val readings = own.lastKnown(now).mapValuesTo(mutableMapOf()) { SourcedQuota(serverId, it.value) }
    val target = servers.firstOrNull { it.id == serverId }?.sameAccountsAs
    val linkedId = servers.accountLink(serverId, target) ?: return readings
    val linked = if (linkedId == current?.id) quotas else serverQuotas[linkedId].orEmpty()
    for ((key, reading) in linked.current(now)) {
        if (reading.supersedes(readings[key]?.reading, now)) {
            readings[key] = SourcedQuota(linkedId, reading)
        }
    }
    return readings
}

internal fun AppViewModel.agentFacingNameImpl(s: Session): String =
    "${com.billmongan.herdrdroid.ui.sessionName(s.pane)} on ${com.billmongan.herdrdroid.store.agentServerLabel(s.server, servers)}"

internal fun AppViewModel.noticeCandidatesImpl(): List<Pair<Session, com.billmongan.herdrdroid.herdr.CrossServerNotifier.Candidate>> {
    val all = noticeRecipients()
    fun candidate(s: Session, text: String, kind: String): Pair<Session, com.billmongan.herdrdroid.herdr.CrossServerNotifier.Candidate> {
        val raw = if (s.current) pane(s.pane.id) ?: s.pane else s.pane
        val hold = !idleForRelay(raw) ||
            !promptTurnClear(s.server.id, s.pane.id) ||
            com.billmongan.herdrdroid.herdr.CrossServerNotice.quotaSkips(noticeQuota(s), crossServerNoticeQuota)
        return s to com.billmongan.herdrdroid.herdr.CrossServerNotifier.Candidate(s.server.id, s.pane, text, hold, kind,
            (if (kind.isEmpty()) crossServerNoticeHours else approvalNoticeHours) * 3_600_000L)
    }
    val messaging = if (!noticeActive(false)) emptyList() else all.mapNotNull { s ->
        val others = all.filter { it.server.id != s.server.id }
            .map(::agentFacingName)
        com.billmongan.herdrdroid.herdr.CrossServerNotice.text(others, askBeforeAgentMessages)?.let { candidate(s, it, "") }
    }
    val cards = if (!noticeActive(true)) emptyList() else all.filter { noticeActive(true, it.server.id) && paneIsPrivateForReport(it.server.id, it.pane) != true }
        .map { candidate(it, com.billmongan.herdrdroid.herdr.ApprovalNotice.forServer(waiting.hasQueue(it.server.id) == true), com.billmongan.herdrdroid.herdr.ApprovalNotice.KIND) }
    return messaging + cards
}

internal suspend fun AppViewModel.noticeTickImpl() {
    if (!anyNoticeActive() || !noticeLock.tryLock()) return
    // 2.2.15: "Include agents that are out of usage" counts for the one forced pass it was set for, then clears.
    val forcedPass = synchronized(noticeForced) { noticeForced.isNotEmpty() }
    noticeIncludeNow = noticeIncludeLimited && forcedPass
    try {
        // One notice a pane in each pass: the agent may still be reading the first.
        val told = HashSet<Pair<String, String>>()
        for ((s, c) in noticeCandidates()) {
            val cards = c.kind.isNotEmpty()
            if (!noticeActive(cards, s.server.id) || (s.server.id to s.pane.id) in told) continue
            fun tally(f: (NoticeSummary) -> NoticeSummary) {
                if (cards) approvalNoticeSummary = approvalNoticeSummary + (s.server.id to f(approvalNoticeSummary[s.server.id] ?: NoticeSummary()))
                else noticeSummary = noticeSummary + (s.server.id to f(noticeSummary[s.server.id] ?: NoticeSummary()))
            }
            val forced = synchronized(noticeForced) { c.key in noticeForced }
            val decision = notifier.decide(c, forced)
            if (decision == com.billmongan.herdrdroid.herdr.CrossServerNotifier.Decision.HOLD && s.pane.status == Status.NEEDS_YOU) {
                // A pane herdr calls blocked is either out of usage (its dialog or status says so) or waiting on a question.
                val screen = noticeScreen(s)
                val who = com.billmongan.herdrdroid.ui.sessionName(s.pane)
                val limit = screen?.let { com.billmongan.herdrdroid.herdr.usageLimitScreen(it) }
                tally {
                    if (limit != null && !noticeIncludeNow) it.copy(limited = (it.limited + who).distinct())
                    else it.copy(waiting = (it.waiting + who).distinct())
                }
                continue
            }
            if (decision != com.billmongan.herdrdroid.herdr.CrossServerNotifier.Decision.SEND) {
                // Already sent: the forced tap has nothing left to do for this agent.
                if (decision == com.billmongan.herdrdroid.herdr.CrossServerNotifier.Decision.ALREADY_SENT)
                    synchronized(noticeForced) { noticeForced -= c.key }
                continue
            }
            synchronized(noticeForced) { noticeForced -= c.key }
            val result = sendNotice(s, c.text, cards)
            val who = com.billmongan.herdrdroid.ui.sessionName(s.pane)
            when (result.outcome) {
                NoticeOutcome.HELD -> if (result.limited != null) tally { it.copy(limited = (it.limited + who).distinct()) }
                    else if (result.waiting) tally { it.copy(waiting = (it.waiting + who).distinct()) }
                    else if (result.unread) tally { it.copy(unread = (it.unread + who).distinct()) }
                else -> Unit
            }
            when (result.outcome) {
                NoticeOutcome.POSSIBLY_SENT -> {
                    told += s.server.id to s.pane.id
                    tally { it.copy(sent = it.sent + 1, limited = it.limited - who, waiting = it.waiting - who, unread = it.unread - who) }
                    // Persist before waiting for a receipt. Cancellation must not cause a replay.
                    notifier.sent(c)
                    if (result.confirm?.invoke() == true) notifier.sent(c, confirmed = true)
                }
                NoticeOutcome.HELD -> Unit
                NoticeOutcome.REFUSED -> if (notifier.refused(c, forced)) noteSendProblem(s.server.id, s.pane.id,
                    "${if (cards) "The notice about questions and approvals" else "Cross-server notice"} was not sent to ${agentFacingName(s)}: ${result.why}. " +
                        "Tap ${if (cards) "Tell them now" else "Tell agents now"} in Plugins to try again.")
            }
        }
    } finally {
        if (forcedPass) noticeIncludeLimited = false
        noticeIncludeNow = false
        noticeLock.unlock()
    }
}

/** The pane's screen for the summary of a held notice, or null when it can't be read now. */
private suspend fun AppViewModel.noticeScreen(s: Session): String? = try {
    if (!s.current) promptRelay.bind(s.server.id, s.pane)?.let { it.port.viewport(it.pane.id, it.connection) }
    else herdr?.let { h -> quietly(allowBackground = true) { if (it === h) it.readStyled(s.pane.id, sendReadLines(s.pane.agent)) else null } }
} catch (e: CancellationException) { throw e } catch (_: Exception) { null }

private suspend fun AppViewModel.noticeConfirmation(
    pane: Pane,
    text: String,
    current: suspend () -> Boolean,
    read: suspend (String) -> com.billmongan.herdrdroid.transcript.TranscriptRead?,
): (suspend () -> Boolean)? {
    if (com.billmongan.herdrdroid.herdr.ruleAgent(pane.agent) !in readers ||
        com.billmongan.herdrdroid.herdr.LongText.plan(text) !is com.billmongan.herdrdroid.herdr.LongText.Plan.Single
    ) return null
    suspend fun <T> safely(action: suspend () -> T): T? = try {
        action()
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        null
    }
    val receipt = kotlinx.coroutines.withTimeoutOrNull(2_500) {
        com.billmongan.herdrdroid.herdr.NoticeReceipt.capture(pane.namedSession) { cursor ->
            if (safely(current) == true) safely { read(cursor) } else null
        }
    } ?: return null
    return {
        com.billmongan.herdrdroid.herdr.confirmNotice(receipt, text, { safely(current) == true }) { cursor ->
            safely { read(cursor) }
        }
    }
}

/** A user can choose Never after the last screen read while SSH waits to start the write. */
private fun AppViewModel.advicePermit(server: String) = WritePermit {
    waiting.batch.advice.beforeWriteForTest?.invoke()
    coordinatorAdviceEnabled(server)
}

/** Coordinator requests use the same occupant, draft and latest screen checks as other notices. */
internal suspend fun AppViewModel.sendAdvice(
    server: String, batch: com.billmongan.herdrdroid.questions.AdviceBatch, current: () -> Boolean,
): Boolean {
    if (!noticeLock.tryLock()) return false
    try {
        val s = noticeRecipients().singleOrNull { it.server.id == server && sameOccupant(it.pane, batch.target) } ?: return false
        fun allowed(): Boolean {
            val pane = paneOn(server, s.pane.id) ?: return false
            return current() && sameOccupant(pane, s.pane) &&
                paneIsPrivate(server, pane, pluginChecks.recommendations.probe(server)) == false &&
                adviceReady(server, pane, promptTurnClear(server, pane.id)) &&
                !com.billmongan.herdrdroid.herdr.CrossServerNotice.quotaSkips(noticeQuota(s), crossServerNoticeQuota)
        }
        if (!allowed()) return false
        val outgoing = if (coordinatorAdvice(server) == com.billmongan.herdrdroid.questions.AdviceMode.ALWAYS) batch.prioritized() else batch
        if (outgoing.notice.length > 8192) return false
        val sent = if (paneOn(server, s.pane.id)?.status != Status.WORKING)
            sendNotice(s, outgoing.notice, cards = true, advice = ::allowed).outcome == NoticeOutcome.POSSIBLY_SENT
        else adviceWhileItWorks(s, outgoing, ::allowed)
        if (sent) adviceSentAt[server to batch.requests] = android.os.SystemClock.elapsedRealtime()
        return sent
    } finally {
        noticeLock.unlock()
    }
}

/**
 * 2.3.4: into the message queue of a coordinator in a turn, by the checks of Force Send: its box is empty and no question is
 * open, read again right before typing. At most one a minute of each kind, so what came meanwhile goes in one message.
 */
private suspend fun AppViewModel.adviceWhileItWorks(s: Session, batch: com.billmongan.herdrdroid.questions.AdviceBatch, allowed: () -> Boolean): Boolean {
    val server = s.server.id
    val last = adviceSentAt[server to batch.requests]
    if (last != null && android.os.SystemClock.elapsedRealtime() - last < 10_000L) return false
    // The relay reaches the servers that are watched. The open one has the same port on its own connection.
    val relay = if (!s.current) promptRelay else com.billmongan.herdrdroid.herdr.PromptRelay(paneDispatch,
        { id -> herdr?.takeIf { id == current?.id && link == Link.CONNECTED && it.backend != Backend.CORE }?.relayPort(transcriptScript) },
        writeGate) { id, pane -> promptTurnClear(id, pane) }
    val route = relay.bind(server, s.pane) ?: return false
    return when (relay.send(route, batch.notice, authorizedWrite = advicePermit(server), force = true) { allowed() && relay.isCurrent(route) }) {
        RelayResult.SENT, RelayResult.UNCERTAIN -> true
        RelayResult.DRAFT, RelayResult.REFUSED -> false
    }
}

/** Keep ambiguous writes deduplicated, and count only proven pre-input refusals against retry. */
private suspend fun AppViewModel.sendNotice(s: Session, text: String, cards: Boolean, advice: (() -> Boolean)? = null): NoticeDelivery {
    fun active() = advice?.invoke() ?: noticeActive(cards, s.server.id)
    val permit = if (advice != null) advicePermit(s.server.id) else WritePermit()
    val held = NoticeDelivery(NoticeOutcome.HELD)
    if (!s.current) {
        val route = promptRelay.bind(s.server.id, s.pane) ?: return held
        if (advice != null && !adviceReady(s.server.id, route.pane, true)) return held
        // 2.2.15: an agent out of usage, or with a question open, is told nothing (its screen is read first).
        val screen = try { route.port.viewport(route.pane.id, route.connection) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        // Fail closed: a screen that can't be read is not known to be free of a limit or a question.
        if (screen == null) return NoticeDelivery(NoticeOutcome.HELD, unread = true)
        run {
            if (advice != null || !noticeIncludeNow) com.billmongan.herdrdroid.herdr.usageLimitScreen(screen)?.let { return NoticeDelivery(NoticeOutcome.HELD, limited = it) }
            if (route.pane.status == Status.NEEDS_YOU ||
                detectPrompt(com.billmongan.herdrdroid.herdr.forPhone(screen), false, route.pane.agent, null) != null)
                return NoticeDelivery(NoticeOutcome.HELD, waiting = true)
        }
        val confirm = if (advice != null) null else noticeConfirmation(route.pane, text, {
            active() && promptRelay.isCurrent(route) &&
                route.port.pane(route.pane.id, route.connection)?.let { sameOccupant(it, route.pane) } == true
        }) { cursor -> route.port.noticeHistory(route.pane, cursor, route.connection) }
        var refusal: com.billmongan.herdrdroid.herdr.RelayRefusal? = null
        return when (promptRelay.send(route, text, authorizedWrite = permit, refused = { refusal = it }) {
            active() && promptRelay.isCurrent(route)
        }) {
            RelayResult.SENT, RelayResult.UNCERTAIN -> NoticeDelivery(NoticeOutcome.POSSIBLY_SENT, confirm = confirm)
            RelayResult.DRAFT, RelayResult.REFUSED ->
                refusal?.takeIf { it == com.billmongan.herdrdroid.herdr.RelayRefusal.AGENT_NOT_FOUND }
                    ?.let { NoticeDelivery(NoticeOutcome.REFUSED, it.why) } ?: held
        }
    }
    val h = herdr ?: return held
    val connection = h.connectionIdentity ?: return held
    if (hermesUnconfirmed(s.pane.id)) return held
    val server = s.server.id
    fun allowed() = active() && current?.id == server && herdr === h && h.connectionIdentity === connection &&
        link == Link.CONNECTED && promptTurnClear(server, s.pane.id)
    var limitedNow: String? = null
    var waitingNow = false
    val port = object : LocalPromptSend.Port {
        override suspend fun pane(id: String) =
            quietly(allowBackground = true) { if (it === h) it.panes().singleOrNull { p -> p.id == id } else null }
        override suspend fun viewport(id: String) =
            quietScreen(id, quietly(allowBackground = true) { if (it === h) it.readStyled(id, sendReadLines(s.pane.agent)) else null }) { quietly(allowBackground = true) { if (it === h) it.readStyled(id, sendReadLines(s.pane.agent)) else null } }
        override suspend fun settled(fresh: Pane, viewport: String, allowed: () -> Boolean) =
            withoutProvenSuggestion(h, fresh, viewport, connection, allowed)
        override fun blocked(fresh: Pane, viewport: String): Boolean {
            if (advice != null || !noticeIncludeNow) com.billmongan.herdrdroid.herdr.usageLimitScreen(viewport)?.let { limitedNow = it; return true }
            if (advice != null && !adviceReady(server, fresh, true)) return true
            if (blocksNormalSend(fresh, viewport)) { waitingNow = true; return true }
            if ((fresh.backgroundBusy && !takesInputDuringBackgroundWork(fresh.agent)) ||
                blocksNormalSend(fresh, viewport)) return true
            // 2.2.1 (Grok's review): background work no longer holds a Claude here, so a turn the
            // screen shows running ("esc to interrupt" under the box) is held, as the relay holds it.
            if (com.billmongan.herdrdroid.herdr.composerFooterSaysWorking(viewport, fresh.agent)) return true
            // 2.2.7: a blank Oh My Pi or Copilot box is empty for a prompt, which clears it first.
            val line = com.billmongan.herdrdroid.herdr.inputLineOf(viewport, fresh.agent, menuWrite = true)
            if (line != "" || com.billmongan.herdrdroid.herdr.composerDraftOf(viewport, fresh.agent) != null) return true
            return holdReasonForPaneRead(fresh.id, viewport) != null
        }
        override suspend fun send(fresh: Pane, text: String, permit: WritePermit) =
            h.sendPermitted(fresh, text, connection, permit)
        // 2.2.7: a notice too long to type goes as a checked file.
        override suspend fun upload(name: String, bytes: ByteArray) = h.uploadVerified(name, bytes)
    }
    val confirm = if (advice != null) null else noticeConfirmation(s.pane, text, {
        active() && current?.id == server && herdr === h && h.connectionIdentity === connection &&
            h.relayPane(s.pane.id, connection)?.let { sameOccupant(it, s.pane) } == true
    }) { cursor -> h.noticeHistory(s.pane, cursor, transcriptScript, connection) }
    val result = localPromptSend.send(server, Occupant.of(s.pane), text, ::allowed, port, authorizedWrite = permit)
    (result.failure as? LinkDown)?.let { if (herdr === h) linkLostForPaneRead(it) }
    if (result.failure?.let { com.billmongan.herdrdroid.herdr.promptTargetNotFound(it) } == true) {
        return NoticeDelivery(NoticeOutcome.REFUSED,
            com.billmongan.herdrdroid.herdr.RelayRefusal.AGENT_NOT_FOUND.why)
    }
    return when (result.outcome) {
        LocalPromptSend.Outcome.SENT,
        LocalPromptSend.Outcome.UNCERTAIN ->
            NoticeDelivery(NoticeOutcome.POSSIBLY_SENT, confirm = confirm)
        else -> NoticeDelivery(NoticeOutcome.HELD, limited = limitedNow, waiting = waitingNow)
    }
}

internal suspend fun AppViewModel.sendVoiceMessageImpl(target: VoiceTarget, text: String, allowed: () -> Boolean): String {
    if (hermesUnconfirmed(target.pane)) return hermesUnconfirmedNote
    val shown = pane(target.pane)
    if (shown != null && hasPendingQuestion(shown) && voiceTarget() == target && allowed()) {
        return if (enqueue(target.pane, text, behindQuestion = true, displayedPane = shown, displayedServer = target.server))
            VOICE_QUEUED else VOICE_REFUSED
    }
    fun allowedHere() = allowed() && voiceTarget() == target && promptTurnClear(target.server, target.pane)
    val h = target.client
    var draftSeen = false
    val port = object : LocalPromptSend.Port {
        override suspend fun pane(id: String) =
            quietly(allowBackground = true) { if (it === h) it.panes().singleOrNull { p -> p.id == id } else null }
        override suspend fun viewport(id: String) =
            quietScreen(id, quietly(allowBackground = true) { if (it === h) it.readStyled(id, sendReadLines(target.agent)) else null }) { quietly(allowBackground = true) { if (it === h) it.readStyled(id, sendReadLines(target.agent)) else null } }
        override suspend fun settled(fresh: Pane, viewport: String, allowed: () -> Boolean) =
            withoutProvenSuggestion(h, fresh, viewport, target.connection, allowed)
        override fun blocked(fresh: Pane, viewport: String): Boolean {
            if (blocksNormalSend(fresh, viewport)) return true
            // 2.2.7: a blank Oh My Pi or Copilot box is empty for a prompt, which clears it first.
            val line = com.billmongan.herdrdroid.herdr.inputLineOf(viewport, fresh.agent, menuWrite = true)
            if (!line.isNullOrEmpty() || com.billmongan.herdrdroid.herdr.composerDraftOf(viewport, fresh.agent) != null) {
                draftSeen = true
                return true
            }
            return line != "" || holdReasonForPaneRead(fresh.id, viewport) != null
        }
        override suspend fun send(fresh: Pane, text: String, permit: WritePermit) =
            h.sendPermitted(fresh, text, target.connection, permit)
        // 2.2.7: a dictated message too long to type goes as a checked file.
        override suspend fun upload(name: String, bytes: ByteArray) = h.uploadVerified(name, bytes)
    }
    val checkpoint = pane(target.pane)?.takeIf { target.server == current?.id }?.let { undoHere.before(h, target.server, it, text) }
    val result = localPromptSend.send(target.server, target.occupant, text, ::allowedHere, port)
    if (result.outcome == LocalPromptSend.Outcome.SENT) undoHere.sent(checkpoint)
    (result.failure as? LinkDown)?.let { if (herdr === h) linkLostForPaneRead(it) }
    val o = result.outcome
    // 2.2.15 (B): queued (it still holds for a draft), not dropped.
    if (o != LocalPromptSend.Outcome.SENT && o != LocalPromptSend.Outcome.UNCERTAIN && target.server == current?.id && enqueue(target.pane, text)) return VOICE_QUEUED
    return when (o) {
        LocalPromptSend.Outcome.SENT -> "Message sent."
        LocalPromptSend.Outcome.REFUSED -> if (draftSeen) VOICE_DRAFT else VOICE_REFUSED
        LocalPromptSend.Outcome.NO_IDENTITY -> VOICE_NO_IDENTITY
        LocalPromptSend.Outcome.CONNECTION_CHANGED -> "Not sent. The SSH connection changed."
        LocalPromptSend.Outcome.UNCERTAIN -> "Could not confirm delivery. Check the chat before trying again."
    }
}

internal suspend fun AppViewModel.voiceReplySnapshotImpl(target: VoiceTarget): com.billmongan.herdrdroid.voice.VoiceReplySnapshot? {
    if (voiceTarget() != target || !hasTranscriptReader(target.pane)) return null
    val result = quietly(allowBackground = true) { client ->
        com.billmongan.herdrdroid.voice.attributedReply(
            target.pane, target.agent, target.cwd,
            panes = { if (voiceTarget() == target) client.panes() else emptyList() },
            transcript = { if (voiceTarget() == target) client.transcript(it, "", transcriptScript) else null },
        )
    }
    return result?.takeIf { voiceTarget() == target }
}

internal fun AppViewModel.voiceCardTargetImpl(): CardTarget? = voiceTarget()?.let { cardTarget(it.pane) }

internal fun AppViewModel.voiceCardCurrentImpl(target: CardTarget): Boolean =
    voiceTarget() != null && target.isCurrent(target.client)

internal suspend fun AppViewModel.readVoiceCardImpl(target: CardTarget): VoiceCardRead? =
    readVoiceViewport(target.pane, target.client, target.connection, versionOf(target.pane.id)) {
        voiceCardCurrent(target)
    }

internal fun AppViewModel.voiceCardFitsChatImpl(target: CardTarget, live: Prompt): Boolean {
    if (!voiceCardCurrent(target) || voiceCardStillReading(target)) return false
    // 2.2.2: fails closed. The open pane's card must be confirmed and must mean the same as the
    // live read; with no confirmed, actionable card on the open pane, voice sends nothing.
    val displayed = openCardText(target.pane.id)?.let { cardParse(target.pane.id, it) }?.let { parsed ->
        val key = "${current?.id}|${target.pane.id}"
        val d = cardDecisions[key]
        parsed.takeIf { !com.billmongan.herdrdroid.herdr.needsConfirmation(it) ||
            (questionConfirm.seen(key) && d != null && d.parsed == it && d.verdict.shows == com.billmongan.herdrdroid.herdr.CardShows.CARD) }
    } ?: return false
    if (displayed.choices.isEmpty() || displayed.terminalReview) return false
    return cardAnswerStillFits(displayed, live)
}

internal suspend fun AppViewModel.readListedVoiceCardImpl(session: Session): VoiceCardRead? {
    val (server, pane) = session
    val client = clientFor(server.id) ?: return null
    val connection = client.connectionIdentity ?: return null
    return readVoiceViewport(pane, client, connection, versionOf(pane.id).takeIf { session.current }) {
        !locked && (foreground || !server.overWebSocket) && clientFor(server.id) === client &&
            client.connectionIdentity === connection &&
            if (session.current) current == server && link == Link.CONNECTED &&
                pane(pane.id)?.sameCardOccupant(pane) == true
            else fleetStates[server.id]?.let { it.server == server && it.error == null &&
                it.panes.singleOrNull { other -> other.id == pane.id }?.sameCardOccupant(pane) == true } == true
    }
}

private suspend fun AppViewModel.readVoiceViewport(pane: Pane, client: Herdr, connection: Any, version: String?,
    current: () -> Boolean,
): VoiceCardRead? {
    if (!current() || client.backend != Backend.TUI || (pane.terminalId == null && pane.sessionId == null)) return null
    return try {
        val fresh = client.cardPane(pane.id, connection) ?: return null
        if (!current() || !pane.sameCardOccupant(fresh)) return null
        // 2.2.2: voice reads, speaks and answers only a confirmed card: the viewport is read again
        // until the same dialog shows twice (or more, for one with no footer), never from one read.
        val gate = com.billmongan.herdrdroid.herdr.QuestionConfirm()
        var card: Prompt? = null
        for (n in 0..com.billmongan.herdrdroid.herdr.FALLBACK_READS) {
            if (n > 0) delay(VOICE_CONFIRM_PAUSE_MS)
            val text = client.readCardViewport(pane.id, connection)
            if (!current()) return null
            val parsed = if (text.isBlank()) null else detectPrompt(text, fresh.status == Status.NEEDS_YOU, fresh.agent, version)
                ?.takeIf { it.terminalReview || it.choices.isNotEmpty() }
            if (parsed == null) { if (n == 0) return VoiceCardRead(null); gate.decide("voice", null); continue }
            val v = gate.decide("voice", com.billmongan.herdrdroid.herdr.questionRead(text, parsed, fresh.agent, version, fresh.status == Status.NEEDS_YOU))
            if (v.shows == com.billmongan.herdrdroid.herdr.CardShows.CARD) { card = parsed; break }
        }
        VoiceCardRead(card)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

/** Scrollback may supplement only a still-live, pinned viewport. */
internal suspend fun AppViewModel.recoverClippedCard(
    client: Herdr, pane: Pane, connection: Any, viewport: String, agent: String?,
    blocked: Boolean, version: String?, current: () -> Boolean,
): Prompt? {
    if (!com.billmongan.herdrdroid.herdr.hasStableOccupant(pane) || !current()) return null
    val first = client.cardPane(pane.id, connection) ?: return null
    if (!first.sameCardOccupant(pane) || !current()) return null
    val rebuilt = completeClippedDialog(viewport, blocked, agent, version) { lines ->
        if (current()) client.readCardHistory(pane.id, lines, connection) else null
    }
    if (!current()) return null
    // A failed extension has no historical content to verify. The caller's original
    // live viewport already establishes the terminal-only fallback.
    if (rebuilt != viewport && client.readStyledViewport(pane.id, connection) != viewport) return null
    val last = client.cardPane(pane.id, connection) ?: return null
    if (!current() || !last.sameCardOccupant(first)) return null
    return if (rebuilt != viewport) detectPrompt(rebuilt, blocked, agent, version)
        ?.takeIf { (it.choices.isNotEmpty() && !it.terminalReview) || it.historyReviewOnly && it.terminalReview ||
            it.recoveredClippedApproval && client.backend == Backend.TUI && foreground &&
            first.scrollOffset == 0 && last.scrollOffset == 0 }
    else clippedDialogReview(viewport, agent)
}

/** True while visible in the queue, false once taken, null when the destination cannot confirm either. */
internal suspend fun AppViewModel.readRelayQueue(id: String): Boolean? {
    if (!crossServerCodes.waiting(id)) return false
    if (!inFront || locked || link != Link.CONNECTED) return null
    val destination = sessions().singleOrNull { crossServerCodes.tracks(id, it.server.id, it.pane) } ?: return null
    val target = bindRemotePrompt(destination) ?: return null
    val route = target.route
    if (route.pane.scrollOffset != 0) return null
    val view = try { route.port.viewport(route.pane.id, route.connection) }
        catch (c: CancellationException) { throw c } catch (_: Exception) { return null }
    if (!remotePromptCurrent(target)) return null
    val present = crossServerCodes.observe(route.server, route.pane, view, crossServerClock())
    return when {
        id in present -> true
        crossServerCodes.waiting(id) -> null
        else -> false
    }
}
