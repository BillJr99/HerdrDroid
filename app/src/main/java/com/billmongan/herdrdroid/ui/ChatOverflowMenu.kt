package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.Status
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp

/**
 * 2.2.15 (the user, 2026-12-04: "the 3 dot menu in the top right in chat view is kind of a mess"): the Chat and
 * Terminal views' top-right menu, short and in four groups with a divider between them, most used first:
 *  1. this chat: switch view, find, history, files, changes, challenge;
 *  2. the agent's settings: change model (every agent pane, also with a model in the header), sessions, thinking, modes;
 *  3. the rest: export as Markdown, warning details, usage history.
 *  4. Summary.
 * Moved out: the debug bundle (copy and share), Export pane screen and Pane reads are in Diagnostics (left menu);
 * Background and Ctrl+Enter are in the running pill's view (sh / sub); Close session is on the session's
 * long-press menu in the left drawer. The temporary-pane close (S2, PLAN 3.2) is here in group 3 as well
 * as in the drawer, offered only for a verified registered temporary pane and never as a generic close.
 */
internal data class ChatMenuItem(val key: String, val label: String, val group: Int, val enabled: Boolean = true,
    /** A plain line under the label. */
    val note: String? = null)

/**
 * A verified temporary-close offer: the exact session a fresh pinned status read matched.
 * Rendered and clickable only while it still equals the session on screen, so a stale offer
 * from a previous server or pane can never be shown or tapped for the new one.
 */
internal data class TmpCloseOffer(
    val serverId: String,
    val paneId: String,
    val tabId: String,
    val tabLabel: String,
    val occupant: com.billmongan.herdrdroid.herdr.Occupant,
) {
    /** True only when [serverId] and [pane] are still the session this offer was verified for. */
    fun matches(serverId: String?, pane: com.billmongan.herdrdroid.herdr.Pane?): Boolean =
        serverId == this.serverId && pane != null &&
            pane.id == paneId && pane.tabId == tabId && pane.tabLabel == tabLabel &&
            com.billmongan.herdrdroid.herdr.Occupant.of(pane) == occupant
}

internal object ChatMenuKeys {
    const val VIEW = "view"
    const val FIND = "find"
    const val HISTORY = "history"
    const val FILES = "files"
    const val ASK_TWO = "ask-two"
    const val SUMMARY = "summary"
    const val CHANGES = "changes"
    const val CHALLENGE = "challenge"
    const val MODEL = "model"
    const val SESSIONS = "sessions"
    const val THINKING = "thinking"
    const val MODE_INFO = "mode-info"
    const val MODE_PREFIX = "mode:"
    const val EXPORT_MARKDOWN = "export-markdown"
    const val WARNINGS = "warnings"
    const val USAGE = "usage"
    const val TMP_CLOSE = "tmp-close"
    const val QUOTA_LIMIT = "quota-limit"
}

/** What the menu needs to know about the open pane; [modeMenus] is each mode menu's title and its shown label. */
internal data class ChatMenuState(
    val live: Boolean,
    val fullTerminal: Boolean,
    val hasPane: Boolean,
    val hasAgent: Boolean,
    val canFind: Boolean,
    val hasHistory: Boolean,
    val headerShowsModel: Boolean,
    val sessions: Boolean,
    val thinking: Boolean,
    val modeInfo: String?,
    val modeMenus: List<Pair<String, String>>,
    val warningDetails: Boolean,
    /** 2.2.20: the pane's warnings are hidden by hand, so the menu offers Show warnings. */
    val warningsHidden: Boolean = false,
    /** The verified temporary offer for the open pane, or null (not offered). */
    val registeredTmp: TmpCloseOffer? = null,
    /** The agent's name when it has no model change in [com.billmongan.herdrdroid.herdr.ModelSwitch]; null when it has one. */
    val noModelChange: String? = null,
    /** 2.3.2: the pane's agent can have a quota limit; [quotaLimitBlocked] is why it can't just now. */
    val quotaLimit: Boolean = false,
    val quotaLimitBlocked: String? = null,
)

private val searchChats = ChatMenuItem(ChatMenuKeys.FIND, "Search chats", 1)
private val askTwo = ChatMenuItem(ChatMenuKeys.ASK_TWO, "Ask two agents", 1)
private val summary = ChatMenuItem(ChatMenuKeys.SUMMARY, "Summary", 4)

internal fun AppViewModel.summaryUnread(): Boolean {
    if (!away.unread) return false
    val all = sessions(includeShells = true)
    return away.card.showing { e ->
        all.any { it.server.id == e.serverId && it.pane.id == e.paneId && it.status == Status.NEEDS_YOU }
    } != null
}

internal fun AppViewModel.openChatTool(key: String) {
    when (key) {
        ChatMenuKeys.FIND -> screen = Screen.SearchAll
        ChatMenuKeys.ASK_TWO -> screen = Screen.AskTwo
        ChatMenuKeys.SUMMARY -> {
            away.opened()
            screen = Screen.Away(screen)
        }
    }
}

@Composable
internal fun ChatMoreButton(unread: Boolean, open: () -> Unit) {
    IconButton(onClick = open) {
        BadgedBox(badge = { if (unread) Badge(Modifier.testTag("summary-unread")) }) {
            Icon(Icons.Filled.MoreVert, if (unread) "More, unread summary" else "More", tint = Palette.Ink)
        }
    }
}

@Composable
internal fun ChatTools(vm: AppViewModel, close: () -> Unit) {
    for (item in listOf(searchChats, askTwo, summary)) key(item.key) {
        if (item == summary) HorizontalDivider(color = Palette.Line)
        DropdownMenuItem(text = { MenuLabel(item, item == summary && vm.summaryUnread()) },
            modifier = Modifier.testTag("chat-menu-" + item.key),
            onClick = { close(); vm.openChatTool(item.key) })
    }
}

@Composable
internal fun HomeChatTools(vm: AppViewModel) {
    var open by remember { mutableStateOf(false) }
    Box {
        ChatMoreButton(vm.summaryUnread()) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) { ChatTools(vm) { open = false } }
    }
}

@Composable
private fun MenuLabel(item: ChatMenuItem, unread: Boolean) {
    Column {
        Text(item.label)
        if (unread) Text("Unread", color = Palette.Blue, fontSize = 12.sp)
        item.note?.let { Text(it, color = Palette.Muted, fontSize = 12.sp) }
    }
}

internal fun chatMenuItems(s: ChatMenuState): List<ChatMenuItem> = buildList {
    // 1. This chat.
    if (!s.live) add(ChatMenuItem(ChatMenuKeys.VIEW, if (s.fullTerminal) "Chat view" else "Terminal view", 1))
    add(searchChats)
    if (s.hasHistory) add(ChatMenuItem(ChatMenuKeys.HISTORY, "History", 1))
    if (s.hasPane) add(ChatMenuItem(ChatMenuKeys.FILES, "Files", 1))
    if (s.hasPane) add(ChatMenuItem(ChatMenuKeys.CHANGES, "Changes", 1))
    if (!s.live && s.hasAgent) add(ChatMenuItem(ChatMenuKeys.CHALLENGE, SECOND_OPINION, 1, note = "Another agent checks this work"))
    add(askTwo)
    // 2. The agent's settings. Model… only where the header has no model line to tap (the same dialog).
    // 2.2.17 (the user: "model picker isn't in the three dot menu", "for all agents"): always there for an agent pane, also
    // when the header shows the model; where the agent has no model change it says so, greyed, never nothing.
    if (!s.live && s.hasAgent) add(
        if (s.noModelChange == null) ChatMenuItem(ChatMenuKeys.MODEL, "Change model…", 2)
        else ChatMenuItem(ChatMenuKeys.MODEL, com.billmongan.herdrdroid.herdr.ModelSwitch.unavailableReason(s.noModelChange), 2, enabled = false))
    if (!s.live && s.sessions) add(ChatMenuItem(ChatMenuKeys.SESSIONS, "Sessions…", 2))
    if (!s.live && s.thinking) add(ChatMenuItem(ChatMenuKeys.THINKING, "Thinking…", 2))
    if (!s.live && s.modeMenus.isEmpty()) s.modeInfo?.let { add(ChatMenuItem(ChatMenuKeys.MODE_INFO, "Mode: $it", 2, enabled = false)) }
    if (!s.live) s.modeMenus.forEach { (title, label) -> add(ChatMenuItem(ChatMenuKeys.MODE_PREFIX + title, label, 2)) }
    if (!s.live && s.quotaLimit) add(ChatMenuItem(ChatMenuKeys.QUOTA_LIMIT, "Quota limit", 2, enabled = s.quotaLimitBlocked == null, note = s.quotaLimitBlocked))
    // 3. The rest.
    if (s.canFind) add(ChatMenuItem(ChatMenuKeys.EXPORT_MARKDOWN, "Export as Markdown", 3))
    if (s.warningsHidden) add(ChatMenuItem(ChatMenuKeys.WARNINGS, "Show warnings", 3))
    else if (s.warningDetails) add(ChatMenuItem(ChatMenuKeys.WARNINGS, "Warning details", 3))
    add(ChatMenuItem(ChatMenuKeys.USAGE, "Usage", 3))
    // S2 (PLAN 3.2): the guarded temporary close, only for a verified registered temporary pane.
    // The guarded route re-checks the registry before any write; this item is only an offer.
    // A Hermes live session has no tab to close, so it stays out of the live menu's short list.
    if (!s.live && s.registeredTmp != null) add(ChatMenuItem(ChatMenuKeys.TMP_CLOSE, "Close temporary pane…", 3))
    add(summary)
}

/** The read-only mode line (agents with no mode menu) as the menu shows it, or null. */
internal fun chatMenuModeInfo(agent: String?, screen: String): String? =
    com.billmongan.herdrdroid.herdr.agentMode(agent, screen)?.let { if (it == "bypass") "bypass (approves every tool)" else it }

/**
 * The agent's mode menus (2.2.0/2.2.2) as (title, label) pairs, each shown where its current setting reads off the
 * screen or every switch sets it outright (Codex). A mode that approves every tool keeps its warning on the item.
 */
internal fun chatMenuModeMenus(agent: String?, screen: String): List<Pair<String, String>> =
    com.billmongan.herdrdroid.herdr.PaneControls.modeMenus(agent).mapNotNull { spec ->
        val mode = spec.read(screen)
        if (mode == null && !spec.absolute) return@mapNotNull null
        val option = spec.options.firstOrNull { it.name == mode }
        val label = when {
            option == null -> if (mode == "bypass") "bypass (approves every tool)" else mode
            option.approvesAll -> option.label
            else -> option.label.substringBefore(" (")
        }
        spec.title to (spec.title + (label?.let { ": $it" } ?: "") + "…")
    }

/** The menu itself: one item per entry, a divider wherever the group changes. */
@Composable
internal fun ChatOverflowMenu(expanded: Boolean, items: List<ChatMenuItem>, onDismiss: () -> Unit, unread: Boolean = false, onPick: (ChatMenuItem) -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        // 2.2.20: an open menu keeps its items in place: one that no longer applies is grey, and one that comes later
        // (the checked "Close temporary pane…") goes at the end.
        val rows = rememberSteadyRows(items, id = { it.key }, late = true)
        rows.forEachIndexed { k, (item, here) -> key(item.key) {
            if (k > 0 && rows[k - 1].item.group != item.group) HorizontalDivider(color = Palette.Line, modifier = Modifier.testTag("chat-menu-divider"))
            DropdownMenuItem(
                text = { MenuLabel(item, unread && item == summary) },
                enabled = here && item.enabled,
                modifier = Modifier.testTag("chat-menu-" + item.key),
                onClick = { if (here && item.enabled) onPick(item) },
            )
        } }
    }
}
