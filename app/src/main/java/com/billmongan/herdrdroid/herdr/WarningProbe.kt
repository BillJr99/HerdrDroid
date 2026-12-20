package com.billmongan.herdrdroid.herdr

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Read startup warnings in a fresh Codex session. Never send keys to the busy session. */
internal suspend fun Herdr.readWarningProbe(
    original: Pane, connection: Any, script: ByteArray, current: () -> Boolean,
): PaneWarningResult {
    fun unavailable(reason: String) = PaneWarningResult.Unavailable(reason)
    fun active() = connectionIdentity === connection && current()
    val changed = unavailable("The original Codex pane or connection changed.")
    if (backend != Backend.TUI || original.agent != "codex" || !hasStableOccupant(original) || !active()) return changed
    fun present(panes: List<Pane>) =
        panes.singleOrNull { it.id == original.id }?.let { sameOccupant(original, it) } == true

    val owner = "warning-probe"
    val card = UUID.randomUUID().toString()
    var opened: TmpOpenResult? = null
    var observed: Pane? = null
    var closed = true
    val before = try {
        panesOn(connection)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return changed
    }
    if (!present(before) || !active()) return changed

    // Recheck the unique registry claim and the entire tab, including any new split, before cleanup.
    suspend fun locate(cleanup: Boolean): Pair<TmpPaneEntry, Pane>? {
        if (connectionIdentity !== connection) return null
        val rows = tmpStatus(connection, script) ?: return null
        val row = rows.singleOrNull { it.owner == owner && it.card == card && it.live } ?: return null
        if (!row.label.startsWith("codex-tmp") || rows.count { it.tabId == row.tabId || it.label == row.label } != 1) return null
        val panes = panesOn(connection)
        if (!cleanup && (!active() || !present(panes))) return null
        val pane = panes.singleOrNull { it.tabId == row.tabId || it.tabLabel == row.label } ?: return null
        if (pane.tabId != row.tabId || pane.tabLabel != row.label || pane.workspaceId != original.workspaceId ||
            pane.focused || pane.scrollOffset != 0 || pane.status in setOf(Status.WORKING, Status.NEEDS_YOU) ||
            before.any { it.id == pane.id || it.tabId == pane.tabId ||
                (pane.terminalId != null && it.terminalId == pane.terminalId) ||
                (pane.sessionId != null && it.sessionId == pane.sessionId) }) return null
        fun matches(label: String, tab: String, id: String) = label == row.label && tab == row.tabId && id == pane.id
        val identified = when (val result = opened) {
            is TmpOpenResult.Ready -> matches(result.label, result.tab, result.pane)
            is TmpOpenResult.Starting -> matches(result.label, result.tab, result.pane)
            is TmpOpenResult.AgentFailed -> matches(result.label, result.tab, result.pane)
            TmpOpenResult.Unknown -> cleanup && pane.agent == "codex"
            else -> false
        }
        if (!identified || observed?.let { !sameOccupant(it, pane) } == true) return null
        if (pane.agent != "codex" && !(cleanup && pane.agent == null && opened !is TmpOpenResult.Ready)) return null
        observed = pane
        return row to pane
    }

    suspend fun close(): Boolean {
        val (row, pane) = locate(cleanup = true) ?: return false
        val screen = readStyledViewport(pane.id, connection)
        val empty = when {
            opened is TmpOpenResult.AgentFailed && AgentUpdates.atShellPrompt(screen) -> true
            pane.agent != "codex" || !hasStableOccupant(pane) || codexWarningPaneBusy(screen) -> false
            else -> inputLineOf(screen, "codex") == "" && composerDraftOf(screen, "codex") == null
        }
        if (!empty || connectionIdentity !== connection) return false
        return when (tmpClose(listOf(row), row.label, row.tabId, connection, script)) {
            TmpCloseResult.CLOSED, TmpCloseResult.ALREADY_CLOSED -> true
            else -> false
        }
    }

    val result = try {
        // Keep the launch reply even if the user leaves while tmp_pane.py is waiting for startup.
        withContext(NonCancellable) {
            if (active()) opened = tmpOpen(connection, script, "codex", owner = owner, card = card, workspace = original.workspaceId)
        }
        currentCoroutineContext().ensureActive()
        when (opened) {
            null -> changed
            is TmpOpenResult.Ready -> withTimeoutOrNull(30_000) {
                val pane = locate(cleanup = false)?.second
                    ?: return@withTimeoutOrNull unavailable("Could not verify the temporary Codex pane.")
                val frame = readStyledViewport(pane.id, connection)
                if (warningComposerProblem(frame) == null && !codexWarningPaneBusy(frame) &&
                    paneWarningCount("codex", frame) == null && active() && present(panesOn(connection)))
                    return@withTimeoutOrNull PaneWarningResult.Ready(emptyList())
                when (val read = readPaneWarnings(pane, connection, ::active, ::active)) {
                    is PaneWarningResult.Ready -> if (active() && present(panesOn(connection))) read else changed
                    else -> unavailable("No warning details could be verified in the temporary Codex pane.")
                }
            } ?: unavailable("Reading the temporary Codex pane timed out.")
            is TmpOpenResult.Starting -> unavailable("The temporary Codex pane did not become ready in time.")
            is TmpOpenResult.AgentFailed -> unavailable("Codex stopped during startup.")
            else -> unavailable("Could not open a temporary Codex pane. Check temporary panes.")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        unavailable("Could not read the temporary Codex pane.")
    } finally {
        if (opened is TmpOpenResult.Ready || opened is TmpOpenResult.Starting || opened is TmpOpenResult.AgentFailed || opened == TmpOpenResult.Unknown) {
            closed = withContext(NonCancellable) {
                runCatching { withTimeoutOrNull(60_000) { close() } }.getOrNull() == true
            }
        }
    }
    if (!closed) return unavailable("Could not confirm the temporary Codex pane closed. Check temporary panes.")
    return if (active()) result else changed
}
