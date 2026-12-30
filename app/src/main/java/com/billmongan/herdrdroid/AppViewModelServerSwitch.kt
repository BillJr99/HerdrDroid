package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.diag.LinkDiag
import com.billmongan.herdrdroid.fleet.ServerLinks
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.ContextReading
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.HerdrError
import com.billmongan.herdrdroid.herdr.detectBackend
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.ssh.LinkDown
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PendingPane
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * 2.3.6: per-server non-secret state kept in memory across server switches so returning to a
 * server restores its metadata, last open pane and detected backend without redundant probes.
 */
internal class ServerSwitchCache {
    data class RememberedBackend(
        val hostDigest: String,
        val herdrPath: String,
        val backend: Backend,
        val hcPath: String?,
    )

    var inventory: CompletableDeferred<List<Pane>?>? = null

    fun finishInventory(panes: List<Pane>? = null) {
        val pending = inventory ?: return
        inventory = null
        pending.complete(panes)
    }

    val efforts = HashMap<String, Map<String, String>>()
    val contextUse = HashMap<String, Map<String, ContextReading>>()
    val contextTry = HashMap<String, Long>()
    val agentVersions = HashMap<String, Map<String, String>>()
    val lastPane = HashMap<String, String>()
    val backends = HashMap<String, RememberedBackend>()

    fun dropServer(serverId: String) {
        efforts.remove(serverId)
        contextUse.remove(serverId)
        contextTry.remove(serverId)
        agentVersions.remove(serverId)
        lastPane.remove(serverId)
        backends.remove(serverId)
    }

    fun clearAll() {
        efforts.clear()
        contextUse.clear()
        contextTry.clear()
        agentVersions.clear()
        lastPane.clear()
        backends.clear()
    }
}

/** Saves the leaving server's per-server metadata and screens before closing its session. */
internal fun AppViewModel.stashServerState(serverId: String) {
    if (serverId in deletedServers) return
    if (efforts.isNotEmpty()) switchCache.efforts[serverId] = efforts
    if (contextUse.isNotEmpty()) {
        switchCache.contextUse[serverId] = contextUse
        switchCache.contextTry[serverId] = lastContextTry
    }
    if (agentVersions.isNotEmpty()) switchCache.agentVersions[serverId] = agentVersions
    (screen as? Screen.Agent)?.paneId?.let { switchCache.lastPane[serverId] = it }
    keepScreens(now = true)
}

/** Restores per-server metadata kept from an earlier visit to [serverId]. */
internal fun AppViewModel.restoreServerState(serverId: String) {
    efforts = switchCache.efforts[serverId].orEmpty()
    contextUse = switchCache.contextUse[serverId].orEmpty()
    lastContextTry = switchCache.contextTry[serverId] ?: 0L
    agentVersions = switchCache.agentVersions[serverId].orEmpty()
}

/** Keep the last versions visible while a new connection reads its own. */
internal fun AppViewModel.refreshAgentVersionsIfNeeded(saved: Server, h: Herdr, reused: Boolean) {
    if (reused && agentVersions.isNotEmpty()) return
    val connection = h.connectionIdentity
    viewModelScope.launch {
        quietly { it.agentVersions() }?.let { v ->
            if (herdr === h && current?.id == saved.id && h.connectionIdentity === connection) {
                agentVersions = v
                switchCache.agentVersions[saved.id] = v
            }
        }
    }
}

/**
 * The pane to reopen when switching to [serverId] without an explicit pane id (e.g. from the
 * machine menu): the last pane visited on that server, falling back to its saved lastAgent entry
 * when it still belongs to the known panes for that server.
 */
internal fun AppViewModel.rememberedServerPane(serverId: String): String? {
    val known = (serverPanes[serverId] ?: fleetStates[serverId]?.panes).orEmpty().filter { it.agent != null }
    val last = switchCache.lastPane[serverId]
        ?: prefs.lastAgent?.split("|", limit = 2)?.takeIf { it.getOrNull(0) == serverId }?.getOrNull(1)
    return last?.takeIf { known.isEmpty() || known.any { p -> p.id == it } }
}

/** How long a parked connection stays open after last use. */
internal fun AppViewModel.serverParkDelayMs(server: Server): Long = when {
    server.overWebSocket -> ServerLinks.DEFAULT_PARK_MS
    keepConnected && !locked && (foreground || watching) -> ServerLinks.EXTENDED_PARK_MS
    else -> ServerLinks.DEFAULT_PARK_MS
}

private fun parseRememberedBackend(raw: String): ServerSwitchCache.RememberedBackend? = runCatching {
    val o = JSONObject(raw)
    val backend = Backend.valueOf(o.getString("backend"))
    ServerSwitchCache.RememberedBackend(
        hostDigest = o.getString("host"),
        herdrPath = o.optString("herdrPath", "herdr"),
        backend = backend,
        hcPath = o.optString("hcPath").ifBlank { null },
    )
}.getOrNull()

private fun encodeRememberedBackend(b: ServerSwitchCache.RememberedBackend): String =
    JSONObject()
        .put("host", b.hostDigest)
        .put("herdrPath", b.herdrPath)
        .put("backend", b.backend.name)
        .put("hcPath", b.hcPath.orEmpty())
        .toString()

internal fun AppViewModel.rememberBackend(server: Server, backend: Backend, hcPath: String?) {
    if (server.id in deletedServers) return
    val entry = ServerSwitchCache.RememberedBackend(hostDigest(server), server.herdrPath, backend, hcPath)
    switchCache.backends[server.id] = entry
    prefs.saveRememberedBackend(server.id, encodeRememberedBackend(entry))
}

internal fun AppViewModel.forgetBackend(serverId: String) {
    switchCache.backends.remove(serverId)
    prefs.saveRememberedBackend(serverId, null)
}

internal fun AppViewModel.rememberedBackendFor(server: Server): Pair<Backend, String?>? {
    val digest = hostDigest(server)
    val cached = (switchCache.backends[server.id]
        ?: prefs.rememberedBackend(server.id)?.let(::parseRememberedBackend)?.also { switchCache.backends[server.id] = it })
        ?.takeIf { it.hostDigest == digest && it.herdrPath == server.herdrPath }
    return when (server.backend) {
        "tui" -> Backend.TUI to null
        "core" -> Backend.CORE to cached?.takeIf { it.backend == Backend.CORE }?.hcPath
        else -> cached?.let { it.backend to it.hcPath }
    }
}

/** Only read-only sign-in probes may retry while a WebSocket server wakes. */
internal suspend fun <T> AppViewModel.withWakeRetry(server: Server, run: Int, probe: suspend () -> T): T {
    var wait = 2_000L
    var tries = 0
    while (true) {
        try {
            return probe()
        } catch (e: LinkDown) {
            if (!currentCoroutineContext().isActive || run != connectRun || !server.overWebSocket || ++tries > 4) throw e
            connectNote = "The server didn't answer yet (it may be waking up). Trying again in ${wait / 1000} s…"
            delay(wait)
            wait *= 2
        }
    }
}

/**
 * Resolves and verifies a fresh [Herdr] client on [s]. Uses the remembered backend when available
 * to skip [detectBackend], falling back to full detection if the remembered backend fails [Herdr.check].
 * Returns null when cancelled, superseded, or awaiting the user's backend choice.
 */
internal suspend fun AppViewModel.connectClient(
    s: HerdrSsh,
    server: Server,
    password: String?,
    remember: Boolean,
    run: Int,
    t0: Long,
    onGuess: () -> Unit,
    onStage: (LinkDiag.Stage) -> Unit,
): Herdr? {
    val guessed = rememberedBackendFor(server)
    if (guessed != null) {
        onStage(LinkDiag.Stage.CHANNEL)
        val (guessBackend, guessHcPath) = guessed
        val candidate = Herdr(s, server.herdrPath, guessBackend, guessHcPath)
        try {
            withWakeRetry(server, run) { candidate.check() }
            if (!currentCoroutineContext().isActive || run != connectRun) return null
            LinkDiag.stage(run.toLong(), server.id, LinkDiag.Stage.LOGIN, "ok", System.currentTimeMillis() - t0,
                mapOf("transport" to s.transportName, "algs" to s.negotiated?.let { "[" + it + "]" }))
            activeBackend = guessBackend
            LinkDiag.stage(run.toLong(), server.id, LinkDiag.Stage.PROBE, "ok", System.currentTimeMillis() - t0,
                mapOf("backend" to guessBackend.name.lowercase(), "remembered" to true))
            if (server.backend != "tui" && server.backend != "core") onGuess()
            return candidate
        } catch (c: CancellationException) {
            throw c
        } catch (e: HerdrError) {
            // Remembered backend did not work on this server: forget it and fall back to full detection.
            DiagLog.log("connect", "remembered backend ${guessBackend.name.lowercase()} failed (${e.exit}); falling back to detection")
            forgetBackend(server.id)
        }
    }
    onStage(LinkDiag.Stage.PROBE)
    val found = withWakeRetry(server, run) { detectBackend(s, server.herdrPath) }
    if (!currentCoroutineContext().isActive || run != connectRun) return null
    LinkDiag.stage(run.toLong(), server.id, LinkDiag.Stage.LOGIN, "ok", System.currentTimeMillis() - t0,
        mapOf("transport" to s.transportName, "algs" to s.negotiated?.let { "[" + it + "]" }))
    val backend = when (server.backend) {
        "tui" -> Backend.TUI
        "core" -> Backend.CORE
        else -> when {
            found.tuiRunning && found.coreRunning -> {
                pendingBackendChoice = AppViewModel.PendingBackend(server, password, remember)
                return null
            }
            found.coreRunning -> Backend.CORE
            found.tuiRunning -> Backend.TUI
            found.tuiInstalled -> Backend.TUI
            found.coreInstalled -> Backend.CORE
            else -> Backend.TUI
        }
    }
    DiagLog.log("connect", "herdr on this computer: TUI ${if (found.tuiRunning) "running" else if (found.tuiInstalled) "installed" else "absent"}, " +
        "herdr-core ${if (found.coreRunning) "running" else if (found.coreInstalled) "installed" else "absent"}; using ${if (backend == Backend.CORE) "herdr-core" else "herdr"}")
    activeBackend = backend
    LinkDiag.stage(run.toLong(), server.id, LinkDiag.Stage.PROBE, "ok", System.currentTimeMillis() - t0,
        mapOf("backend" to backend.name.lowercase(), "tui" to (if (found.tuiRunning) "running" else if (found.tuiInstalled) "installed" else "absent"),
            "core" to (if (found.coreRunning) "running" else if (found.coreInstalled) "installed" else "absent")))
    onStage(LinkDiag.Stage.CHANNEL)
    val h = Herdr(s, server.herdrPath, backend, found.hcPath)
    withWakeRetry(server, run) { h.check() }
    if (!currentCoroutineContext().isActive || run != connectRun) return null
    rememberBackend(server, backend, found.hcPath)
    return h
}

/**
 * Picks a pane that can open right away from the kept pane list before fresh inventory arrives.
 * Returns null on a cold server (empty kept list) or when the wanted pane is not in the kept list.
 */
internal fun AppViewModel.earlyOpenTarget(openAgent: Boolean, want: String?): String? = when {
    want != null && panes.any { it.id == want } -> want
    want == null && openAgent -> bestAgent()
    else -> null
}

/** Reads fresh inventory behind an early-opened pane, correcting the screen if that pane is gone. */
internal fun AppViewModel.launchBackgroundInventory(
    saved: Server,
    h: Herdr,
    run: Int,
    voice: Boolean,
    openAgent: Boolean,
    openedEarly: String,
) {
    viewModelScope.launch {
        readInventory(allowBackground = voice, deferQuota = true)
        if (run != connectRun || herdr !== h || current?.id != saved.id || !panesComplete) return@launch
        if ((screen as? Screen.Agent)?.paneId == openedEarly && panes.none { it.id == openedEarly }) {
            if (openAgent) bestAgent()?.let { openPane(it, "after connecting") } ?: run { screen = Screen.Tabs; drawerOpen = true }
            else screen = Screen.Tabs
        }
    }
}

/** A successful version check proves installation only. Check the running service off the chat path. */
internal fun AppViewModel.verifyRunningBackend(server: Server, h: Herdr, lease: ServerLinks.Lease, run: Int, openAgent: Boolean, voice: Boolean) {
    val connection = h.connectionIdentity
    viewModelScope.launch {
        val found = try {
            detectBackend(h.transport, server.herdrPath)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@launch
        }
        if (run != connectRun || locked || herdr !== h || h.connectionIdentity !== connection ||
            !lease.current || lease.client !== h || current?.id != server.id) return@launch
        if (found.tuiRunning == found.coreRunning || found.coreRunning == (h.backend == Backend.CORE)) return@launch
        forgetBackend(server.id)
        lease.client = null
        pendingOpen = (screen as? Screen.Agent)?.let { PendingPane(server.id, it.paneId) }
        connect(server, null, false, openAgent, voice)
    }
}

/** Bind taps on kept panes to the first complete list from this same visit and transport. */
internal fun AppViewModel.inventoryCheck(expected: Pane?, retryRead: Boolean = false): (suspend () -> String?)? {
    val inventory = switchCache.inventory ?: return null
    val h = herdr
    val connection = h?.connectionIdentity
    val run = connectRun
    val server = current?.id
    fun sameVisit() = !locked && server != null && current?.id == server && run == connectRun &&
        h != null && h === herdr && connection != null && h.connectionIdentity === connection && link == Link.CONNECTED
    return {
        var fresh = inventory.await()
        if (retryRead && fresh == null && sameVisit() && expected != null &&
            pane(expected.id)?.sameCardOccupant(expected) == true) {
            // Share one new list read with other taps. Never retry a write or a changed occupant.
            val next = if (switchCache.inventory === inventory) {
                val retry = CompletableDeferred<List<Pane>?>()
                switchCache.inventory = retry
                viewModelScope.launch {
                    try {
                        readInventory(allowBackground = false, deferQuota = true)
                    } finally {
                        retry.complete(null)
                    }
                }
                retry
            } else switchCache.inventory
            fresh = next?.await()
        }
        when {
            fresh == null || !sameVisit() ->
                "Not sent. Couldn't verify the agent in this pane."
            expected == null || fresh.singleOrNull { it.id == expected.id }?.sameCardOccupant(expected) != true ||
                pane(expected.id)?.sameCardOccupant(expected) != true -> OCCUPANT_REFUSAL
            else -> null
        }
    }
}

internal fun AppViewModel.waitForInventory(
    expected: Pane?, denied: (String) -> Unit = ::flash, retryRead: Boolean = false, proceed: () -> Unit,
): Boolean {
    val check = inventoryCheck(expected, retryRead) ?: return false
    viewModelScope.launch {
        val problem = check()
        if (problem == null) proceed() else denied(problem)
    }
    return true
}
