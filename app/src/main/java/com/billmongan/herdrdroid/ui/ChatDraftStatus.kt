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
 * 2.2.15 (Bill, 2026-12-05: "Herdrdroid should have a status color in the server list for when a
 * message draft is in the chat pane maybe a neon pink"): derived status kind for a server row.
 *
 * Precedence for the primary status light on a server row:
 * 1. [NEEDS_YOU]: highest urgency (an agent is waiting for an approval or answer).
 * 2. [DOWN]: unreachable server stays red so lost connectivity is never masked.
 * 3. [CHAT_DRAFT]: neon pink whenever any pane on that server has an unsent chat draft
 *    (takes precedence over [UP], [AppViewModel.Health.CHECKING], [AppViewModel.Health.LOCKED], and unchecked).
 * 4. [UP]: server is reachable with no higher-urgency state or chat draft.
 * 5. [UNCHECKED]: status not yet determined.
 *
 * Whenever a chat draft is present alongside [NEEDS_YOU] or [DOWN], the non-color pencil badge and
 * accessibility description still report the unsent chat draft.
 */
enum class ServerStatusKind { NEEDS_YOU, DOWN, CHAT_DRAFT, UP, UNCHECKED }

/**
 * Derives the server row's primary status from its health and whether any pane has an unsent chat draft.
 */
internal fun serverStatusKind(health: AppViewModel.Health?, hasChatDraft: Boolean): ServerStatusKind = when {
    health == AppViewModel.Health.NEEDS_YOU -> ServerStatusKind.NEEDS_YOU
    health == AppViewModel.Health.DOWN -> ServerStatusKind.DOWN
    hasChatDraft -> ServerStatusKind.CHAT_DRAFT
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
): ServerStatusKind = when {
    health == AppViewModel.Health.NEEDS_YOU -> ServerStatusKind.NEEDS_YOU
    health == AppViewModel.Health.DOWN || reachable == false -> ServerStatusKind.DOWN
    hasChatDraft -> ServerStatusKind.CHAT_DRAFT
    health == AppViewModel.Health.UP || reachable == true -> ServerStatusKind.UP
    else -> ServerStatusKind.UNCHECKED
}

/**
 * Whether a pane row highlights neon pink for an unsent chat draft instead of its base color:
 * [Status.NEEDS_YOU] keeps orange urgency above chat draft; otherwise neon pink applies to the
 * tile and drawer dot while pane cards still show the agent's live [StatusPill] alongside the
 * pencil Draft badge so Working/Done state stays visible.
 */
internal fun showsChatDraft(status: Status, chatDraft: Boolean): Boolean =
    chatDraft && status != Status.NEEDS_YOU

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
