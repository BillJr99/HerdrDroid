package com.billmongan.herdrdroid

import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.LoggedAsk
import com.billmongan.herdrdroid.herdr.Occupant
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.transcript.ToolItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Main thread only. Never merge these isolated calls into the chat or move its cursor. */
internal class ClaudeAskTail {
    class Entry(val occupant: Occupant, val session: String?, val connection: Any) {
        var misses = 0
        var reading = false
        var retryAt = 0L
        var ask: LoggedAsk? = null
        var callId: String? = null

        fun matches(pane: Pane?, active: Any?) = connection === active && pane != null &&
            occupant == Occupant.of(pane) && session == pane.namedSession
    }

    val entries = mutableMapOf<Pair<String, String>, Entry>()
}

internal fun AppViewModel.pendingClaudeAsk(serverId: String?, paneId: String): LoggedAsk? {
    cachedClaudeAskTail(serverId, paneId)?.let { return it }
    val items = cardItems(serverId, paneId) ?: return null
    val call = items.lastOrNull { it is ToolItem && it.name == "AskUserQuestion" }
        as? ToolItem ?: return null
    if (call.state != com.billmongan.herdrdroid.transcript.ToolState.RUNNING) return null
    return LoggedAsk.parse(call.input)
}

internal fun AppViewModel.clearClaudeAskTail(serverId: String?, paneId: String) {
    claudeAskTail.entries.remove((serverId ?: current?.id ?: return) to paneId)
}

internal fun AppViewModel.cachedClaudeAskTail(serverId: String?, paneId: String): LoggedAsk? {
    val server = serverId ?: current?.id ?: return null
    val entry = claudeAskTail.entries[server to paneId] ?: return null
    return entry.ask?.takeIf { entry.matches(paneOn(server, paneId), clientFor(server)?.connectionIdentity) }
}

internal fun AppViewModel.clippedClaudeAsk(serverId: String?, paneId: String): Boolean {
    val server = serverId ?: return false
    val entry = claudeAskTail.entries[server to paneId] ?: return false
    return entry.misses >= 3 && entry.matches(paneOn(server, paneId), clientFor(server)?.connectionIdentity)
}

/** Call on each screen read while Claude is asking. A failed read leaves the screen card in place. */
internal fun AppViewModel.refreshClaudeAskTail(serverId: String, paneId: String, onLoaded: () -> Unit) {
    val pane = paneOn(serverId, paneId)?.takeIf { it.agent == "claude" } ?: return
    val client = clientFor(serverId) ?: return
    val connection = client.connectionIdentity ?: return
    val key = serverId to paneId
    val entries = claudeAskTail.entries
    val entry = entries[key]?.takeIf { it.matches(pane, connection) }
        ?: ClaudeAskTail.Entry(Occupant.of(pane), pane.namedSession, connection).also { fresh ->
            entries[key] = fresh
            viewModelScope.launch {
                delay(10_000)
                if (entries[key] === fresh && fresh.ask == null && fresh.misses < 3 &&
                    fresh.matches(paneOn(serverId, paneId), clientFor(serverId)?.connectionIdentity)) {
                    fresh.misses = 3
                    onLoaded()
                }
            }
        }
    if (entry.reading || SystemClock.elapsedRealtime() < entry.retryAt) return
    entry.reading = true
    viewModelScope.launch {
        val read = try {
            withTimeoutOrNull(4_000) {
                client.noticeHistory(pane, """{"askOnly":true}""", transcriptScript, connection)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            entry.reading = false
            entry.retryAt = SystemClock.elapsedRealtime() + 2_000
        }
        if (entries[key] !== entry ||
            !entry.matches(paneOn(serverId, paneId), clientFor(serverId)?.connectionIdentity)) return@launch
        val call = read?.takeIf { it.ok }?.items?.singleOrNull()?.takeIf {
            it.optString("name") == "AskUserQuestion" && it.optString("state") == "run"
        }
        val ask = LoggedAsk.parse(call?.optString("input"))
        if (ask == null && entry.ask == null) {
            if (++entry.misses == 3) onLoaded()
            return@launch
        }
        if (read?.ok != true) return@launch
        entry.misses = 0
        val callId = call?.opt("id") as? String
        if (entry.ask != ask || entry.callId != callId) {
            entry.callId = callId
            entry.ask = ask
            onLoaded()
        }
    }
}

internal fun AppViewModel.trackClaudeAsk(serverId: String, paneId: String, open: Boolean,
    shown: com.billmongan.herdrdroid.herdr.Prompt? = null, screenText: String = "") {
    // A full tab or the review can follow a compact tab in the same call.
    if (!open) {
        val ask = cachedClaudeAskTail(serverId, paneId)
        val card = shown?.takeIf { it.claudeAsk && it.shownParts().tabs.isNotEmpty() }
            ?: com.billmongan.herdrdroid.herdr.ClaudeCompactAsk.card(screenText, ask)
        val tabs = card?.shownParts()?.tabs.orEmpty()
        if (ask == null || tabs.lastOrNull()?.submit != true ||
            tabs.dropLast(1).map { it.title } != ask.questions.map { it.header })
            return clearClaudeAskTail(serverId, paneId)
    }
    if (pendingClaudeAsk(serverId, paneId) != null && cachedClaudeAskTail(serverId, paneId) == null) return
    refreshClaudeAskTail(serverId, paneId) {
        questionsFeed.reread("$serverId|$paneId")
        if (current?.id == serverId && paneTextPane == paneId && (screen as? Screen.Agent)?.paneId == paneId) {
            val (parsed, shows) = offerQuestionRead(serverId, paneId, paneText)
            rememberOpenCard(serverId, paneId, parsed, shows, paneText)
        }
    }
}
