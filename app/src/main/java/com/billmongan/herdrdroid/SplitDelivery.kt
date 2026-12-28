package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.tmpProbe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal suspend fun AppViewModel.splitRecipient(server: String, connection: Any, id: String, label: String, agent: String): Pane {
    val client = requireNotNull(newTaskLink(server)?.takeIf { it.second === connection }?.first)
    val policy = client.tmpProbe(connection, tmpScriptBytes(), privacyOnly = true) as? TmpProbeResult.Supported
        ?: error("Could not check privacy.")
    val list = client.tuiPaneList(withHolds = true, fresh = true)
    check(list.raw == list.panes.size)
    val pane = list.panes.single { (it.serverTabLabel ?: it.tabLabel) == label }
    check(pane.id == id && pane.agent == agent && !pane.isProbe && pane.holdsRead &&
        (!pane.terminalId.isNullOrBlank() || !pane.sessionId.isNullOrBlank()) &&
        list.panes.count { it.tabId == pane.tabId } == 1 && paneIsPrivateForReport(server, pane, policy) == false &&
        !adviceQuotaHold(server, pane) && newTaskLink(server)?.second === connection) {
        "Could not confirm the public agent and quota for $label."
    }
    return pane
}

internal fun AppViewModel.checkSplitDelivery(
    item: AppViewModel.QueuedPrompt, target: Pane, send: (AppViewModel.BoundSend) -> Unit,
) {
    fun hold(reason: String = "The assignment changed.") {
        updateQueued(item.id) { it.copy(leaving = false, sending = false, needsTap = true,
            note = "$reason Check the assignment before retrying.") }
    }
    viewModelScope.launch {
        val connection = newTaskLink(item.serverId)?.second ?: return@launch hold("Reconnect first.")
        val bound = item.bound() ?: return@launch hold()
        val recipient = try {
            splitRecipient(item.serverId, connection, target.id, requireNotNull(item.splitLabel), requireNotNull(target.agent))
        } catch (e: CancellationException) {
            hold()
            throw e
        } catch (_: Exception) {
            return@launch hold("Could not verify privacy or quota.")
        }
        if (!recipient.sameCardOccupant(bound.occupant) || !recipient.sameCardOccupant(target)) return@launch hold()
        fun current(): Boolean {
            val row = queuedById(item.id) ?: return false
            val live = paneOn(item.serverId, target.id) ?: return false
            return row.leaving && row.text == item.text && row.splitLabel == item.splitLabel &&
                newTaskLink(item.serverId)?.second === connection && live.sameCardOccupant(recipient) &&
                !adviceQuotaHold(item.serverId, live) && paneIsPrivate(item.serverId, live) != true
        }
        if (!current()) return@launch hold("The queue or pane changed.")
        send(bound.copy(connection = connection, admitted = ::current, keepRow = true, onDenied = { hold(); true }))
    }
}

internal fun AppViewModel.holdSplit(row: AppViewModel.QueuedPrompt): Boolean {
    if (row.splitLabel == null) return false
    if (!row.needsTap && !row.inFlight()) updateQueued(row.id) {
        it.copy(needsTap = true, note = "The assigned pane closed or changed. Check the assignment before retrying.")
    }
    return true
}
