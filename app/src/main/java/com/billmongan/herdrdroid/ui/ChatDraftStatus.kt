package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.herdr.Status

/**
 * 2.2.15 (the user, 2026-12-05: "Herdrdroid should have a status color in the server list for when a
 * message draft is in the chat pane maybe a neon pink"): derived status kind for a server row.
 *
 * Precedence for the primary status light on a server row:
 * 1. [DOWN]: red when the server is unreachable, even when its last view showed a question.
 * 2. [NEEDS_YOU]: orange when an agent is waiting for an approval or answer.
 * 3. [CHAT_DRAFT]: neon pink whenever any pane on that server has an unsent chat draft
 *    (takes precedence over [UP], [AppViewModel.Health.CHECKING], [AppViewModel.Health.LOCKED], and unchecked).
 * 4. [WORKING]: a reachable server has an agent known to be working.
 * 5. [UP]: server is reachable with no higher-priority state.
 * 6. [UNCHECKED]: status not yet determined.
 *
 * Whenever a chat draft is present alongside [NEEDS_YOU] or [DOWN], the non-color pencil badge and
 * accessibility description still report the unsent chat draft.
 */
enum class ServerStatusKind { DOWN, NEEDS_YOU, CHAT_DRAFT, WORKING, UP, UNCHECKED }

/**
 * Derives the server row's primary status from its health and whether any pane has an unsent chat draft.
 */
internal fun serverStatusKind(
    health: AppViewModel.Health?,
    hasChatDraft: Boolean,
    hasWorkingPane: Boolean = false,
): ServerStatusKind = when {
    health == AppViewModel.Health.DOWN -> ServerStatusKind.DOWN
    health == AppViewModel.Health.NEEDS_YOU -> ServerStatusKind.NEEDS_YOU
    hasChatDraft -> ServerStatusKind.CHAT_DRAFT
    health == AppViewModel.Health.UP && hasWorkingPane -> ServerStatusKind.WORKING
    health == AppViewModel.Health.UP -> ServerStatusKind.UP
    else -> ServerStatusKind.UNCHECKED
}

/**
 * Derives the drawer server row's primary status using [health], [reachable], and [hasChatDraft].
 */
internal fun drawerServerStatusKind(
    health: AppViewModel.Health?,
    reachable: Boolean?,
    hasChatDraft: Boolean,
    hasWorkingPane: Boolean = false,
): ServerStatusKind = when {
    reachable == false -> ServerStatusKind.DOWN
    reachable == true && health != AppViewModel.Health.DOWN && health != AppViewModel.Health.NEEDS_YOU ->
        serverStatusKind(AppViewModel.Health.UP, hasChatDraft, hasWorkingPane)
    else -> serverStatusKind(health, hasChatDraft, hasWorkingPane)
}

/** The last known panes on the live or watched server, without guessing an unchecked link is up. */
internal fun AppViewModel.serverHasWorkingPane(serverId: String): Boolean {
    val known = if (serverId == current?.id) panes
        else fleetStates[serverId]?.panes ?: serverPanes[serverId].orEmpty()
    return known.any { it.agent != null && shownStatus(it, serverId) == Status.WORKING }
}

/** One ordering for pane badges, lists, and their summaries. */
internal enum class PaneAttention { BLOCKED, DRAFT, QUESTION, PENDING, WORKING, DONE, IDLE, UNKNOWN }

internal fun paneAttention(status: Status, pending: Boolean = false, blocked: Boolean = false, command: Boolean = false, draft: Boolean = false): PaneAttention = when {
    blocked -> PaneAttention.BLOCKED
    draft -> PaneAttention.DRAFT
    status == Status.NEEDS_YOU -> PaneAttention.QUESTION
    command -> PaneAttention.QUESTION
    pending -> PaneAttention.PENDING
    status == Status.WORKING -> PaneAttention.WORKING
    status == Status.DONE -> PaneAttention.DONE
    status == Status.IDLE -> PaneAttention.IDLE
    else -> PaneAttention.UNKNOWN
}

internal fun showsChatDraft(status: Status, chatDraft: Boolean, command: Boolean = false): Boolean =
    !command && paneAttention(status, chatDraft) == PaneAttention.PENDING

internal fun serverDraftBadgeLabel(draftCount: Int): String =
    if (draftCount <= 1) "Draft" else "$draftCount drafts"

internal fun serverDraftDescription(serverLabel: String, draftCount: Int): String =
    if (draftCount <= 1) "$serverLabel: unsent chat draft"
    else "$serverLabel: $draftCount unsent chat drafts"

internal fun serverStatusDescription(
    serverLabel: String,
    kind: ServerStatusKind,
    draftCount: Int,
): String {
    val draftPhrase = if (draftCount <= 1) "unsent chat draft" else "$draftCount unsent chat drafts"
    val primary = when (kind) {
        ServerStatusKind.NEEDS_YOU -> "needs you"
        ServerStatusKind.DOWN -> "unreachable"
        ServerStatusKind.CHAT_DRAFT -> draftPhrase
        ServerStatusKind.WORKING -> "working"
        ServerStatusKind.UP -> "up"
        ServerStatusKind.UNCHECKED -> "unchecked"
    }
    return if (draftCount > 0 && kind != ServerStatusKind.CHAT_DRAFT) {
        "$serverLabel: $primary, $draftPhrase"
    } else {
        "$serverLabel: $primary"
    }
}

internal fun paneChatDraftDescription(paneName: String): String =
    "$paneName: unsent chat draft"

/**
 * Live pane ids known for [serverId], or null when this server's pane list has not been loaded yet.
 * Used to drop drafts belonging to closed panes without losing persisted drafts before connecting.
 */
private fun AppViewModel.knownLivePaneIds(serverId: String): Set<String>? {
    if (serverId.isBlank()) return null
    if (serverId == current?.id && (herdr != null && link == Link.CONNECTED || panes.isNotEmpty())) {
        return panes.mapTo(HashSet()) { it.id }
    }
    fleetStates[serverId]?.takeIf { it.error == null }?.let { return it.panes.mapTo(HashSet()) { p -> p.id } }
    serverPanes[serverId]?.let { return it.mapTo(HashSet()) { p -> p.id } }
    return null
}

/** 2.2.15: clears stored composer, in-flight, and chat-answer drafts for closed panes (no send-path edits). */
internal fun clearClosedDrafts(vm: AppViewModel, closed: Collection<Pair<String, String>>) {
    var clearedComposer = false
    for ((sid, pid) in closed) {
        val key = "$sid|$pid"
        if (vm.composerDrafts.remove(key) != null) clearedComposer = true
        if (vm.draftsInFlight.remove(key) != null) clearedComposer = true
        if (vm.draftsInFlightWire.remove(key) != null) clearedComposer = true
        vm.chatAnswerDrafts.remove(sid to pid)
    }
    if (clearedComposer) vm.saveDrafts()
}

/** 2.2.16: live pane ids on [serverId] holding a stuck unsent composer draft. */
internal fun AppViewModel.stuckPaneDraftIds(serverId: String): Set<String> {
    if (serverId.isBlank()) return emptySet()
    val live = knownLivePaneIds(serverId)
    val raw = if (serverId == current?.id && paneDrafts.isNotEmpty()) paneDrafts else serverPaneDrafts[serverId].orEmpty()
    if (raw.isEmpty()) return emptySet()
    return if (live == null) raw else raw.filterTo(LinkedHashSet()) { it in live }
}

/** 2.2.16: whether any live pane on [serverId] has a stuck unsent composer draft. */
internal fun AppViewModel.hasStuckPaneDraft(serverId: String): Boolean =
    stuckPaneDraftIds(serverId).isNotEmpty()

/** 2.2.15: live panes on [serverId] with an unsent chat or stuck composer draft (ignoring closed panes); read-only. */
internal fun AppViewModel.chatDraftPaneIds(serverId: String): Set<String> {
    if (serverId.isBlank()) return emptySet()
    val live = knownLivePaneIds(serverId)
    val prefix = "$serverId|"
    val out = LinkedHashSet<String>()
    composerDrafts.forEach { (k, v) ->
        if (k.startsWith(prefix) && v.isNotBlank()) {
            val pane = k.substring(prefix.length)
            if (pane.isNotBlank() && (live == null || pane in live)) out.add(pane)
        }
    }
    chatAnswerDrafts.forEach { (k, v) ->
        if (k.first == serverId && k.second.isNotBlank() && v.text.isNotBlank() && (live == null || k.second in live)) {
            out.add(k.second)
        }
    }
    out.addAll(stuckPaneDraftIds(serverId))
    return out
}

/** 2.2.15: whether any live pane on [serverId] has an unsent chat draft; read-only. */
internal fun AppViewModel.hasChatDraft(serverId: String): Boolean =
    chatDraftPaneIds(serverId).isNotEmpty()

/** 2.2.15: whether [paneId] on [serverId] has an unsent chat or stuck composer draft (ignoring closed panes); read-only. */
internal fun AppViewModel.hasChatDraft(serverId: String, paneId: String): Boolean {
    if (serverId.isBlank() || paneId.isBlank()) return false
    val live = knownLivePaneIds(serverId)
    if (live != null && paneId !in live) return false
    if (composerDrafts["$serverId|$paneId"]?.isNotBlank() == true) return true
    if (chatAnswerDrafts[serverId to paneId]?.text?.isNotBlank() == true) return true
    return paneId in stuckPaneDraftIds(serverId)
}

/** Pending work includes the app's send queue as well as chat and pane composer drafts. */
internal fun AppViewModel.pendingMessagePaneIds(serverId: String): Set<String> {
    val live = knownLivePaneIds(serverId)
    return chatDraftPaneIds(serverId) + queued.asSequence()
        .filter { it.serverId == serverId && (live == null || it.paneId in live) }
        .map { it.paneId }
        .toSet()
}

/**
 * 2.2.17: a working pane whose screen has not changed for 10 minutes. The herdr status is unchanged;
 * this marker only says the screen looks stuck.
 */
@Composable
internal fun StaleBadge(modifier: Modifier = Modifier) {
    Text(
        "10m+",
        color = Palette.Muted,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        softWrap = false,
        modifier = modifier
            .background(Palette.OrangeSoft, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .semantics { contentDescription = "Screen unchanged for at least 10 minutes" },
    )
}

/**
 * Non-color badge (pencil icon + label) with accessible [contentDescription] for unsent chat drafts.
 */
@Composable
internal fun ChatDraftBadge(
    label: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .background(Palette.DraftPinkSoft, RoundedCornerShape(10.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp)
            .semantics(mergeDescendants = true) { this.contentDescription = contentDescription },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            Icons.Filled.Edit,
            contentDescription = null,
            tint = Palette.DraftPinkInk,
            modifier = Modifier.size(12.dp),
        )
        Text(
            label,
            color = Palette.DraftPinkInk,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
    }
}
