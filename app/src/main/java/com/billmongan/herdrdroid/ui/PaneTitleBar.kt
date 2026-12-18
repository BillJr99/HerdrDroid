package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.sameOccupant

/**
 * The pane screen's title (2.1.4, Bill 2026-11-21): the pane's name, the server under it in a
 * smaller style, and the model in use under that in the smallest style. Each line is one line,
 * cut with an ellipsis on a narrow phone; the model line is left off when the model is unknown.
 * [compact] (keyboard up) keeps the name and the chips only. [status] goes after the server, with its dot.
 * [nameAnchor] draws over the name (the Hermes menu hangs from it). [statusLine] replaces the
 * server's status part, for a link that is down.
 *
 * 2.2.20 (Bill, 2026-12-18): the name has a line of its own between the menu and More buttons, so nothing pushes it
 * into an ellipsis. [chips] sit under it at the right; they get `short` when the words in [chipTexts] would leave
 * the server line no room. [quota] shares the name's line only when both fit whole, so it never adds a line.
 */
@Composable
internal fun PaneTitleLines(
    name: String,
    server: String?,
    model: String?,
    modifier: Modifier = Modifier,
    status: String? = null,
    statusInk: Color? = null,
    compact: Boolean = false,
    onName: () -> Unit = {},
    onModel: (() -> Unit)? = null,
    nameAnchor: @Composable () -> Unit = {},
    statusLine: (@Composable () -> Unit)? = null,
    quota: com.billmongan.herdrdroid.herdr.PaneQuotaReading? = null,
    chipTexts: List<String> = emptyList(),
    chips: (@Composable RowScope.(short: Boolean) -> Unit)? = null,
) = BoxWithConstraints(modifier) {
    val measurer = rememberTextMeasurer()
    val base = LocalTextStyle.current
    val room = constraints.maxWidth
    fun width(text: String, style: TextStyle) = measurer.measure(text, base.merge(style), softWrap = false, maxLines = 1).size.width
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    Column(if (chips == null) Modifier else Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f, fill = chips != null)) {
                Text(
                    name, style = TITLE_NAME, color = Palette.Ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable(onClick = onName).semantics {
                        contentDescription = "Pane $name"
                        // The letter tile used to show the status; with the keyboard up nothing else says it.
                        status?.let { stateDescription = it }
                    },
                )
                nameAnchor()
            }
            quota?.let { paneQuotaText(it) }?.takeIf { width(name, TITLE_NAME) + gap + width(it, TITLE_QUOTA) <= room }
                ?.let { Text(it, style = TITLE_QUOTA, color = Palette.Muted, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 8.dp)) }
        }
        val lines: @Composable () -> Unit = { if (!compact) {
            val serverText = listOfNotNull(server?.trim()?.ifBlank { null }, status).joinToString(" · ")
            if (statusLine != null) {
                if (!server.isNullOrBlank()) ServerLine(server.trim(), null)
                statusLine()
            } else if (serverText.isNotEmpty()) {
                ServerLine(serverText, statusInk, server?.trim()?.ifBlank { null }, status)
            }
            if (statusLine == null && !model.isNullOrBlank()) {
                Text(
                    model.trim(),
                    style = MaterialTheme.typography.labelSmall, lineHeight = 14.sp, color = Palette.Muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .then(if (onModel != null) Modifier.clickable(onClick = onModel) else Modifier)
                        .semantics { contentDescription = "Model ${model.trim()}" + if (onModel != null) ", tap to change" else "" },
                )
            }
        } }
        if (chips == null) lines() else {
            val words = chipTexts.sumOf { width(it, TITLE_CHIP) + 2 * gap }
            val serverWidth = if (compact) 0 else width(listOfNotNull(server, status).joinToString(" · "), MaterialTheme.typography.bodySmall) + 3 * gap
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { lines() }
                chips(words + serverWidth > room)
            }
        }
    }
}

private val TITLE_NAME = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 19.sp, letterSpacing = 0.sp)
private val TITLE_QUOTA = TextStyle(fontSize = 11.5.sp, lineHeight = 19.sp, letterSpacing = 0.sp)
private val TITLE_CHIP = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 12.sp, letterSpacing = 0.sp)

/** The title bar's name: "claude-tmp12", not "Claude · claude-tmp12", when the tab's name already says the agent. */
internal fun paneTitleName(p: Pane): String =
    p.tabLabel.trim().takeIf { it.startsWith(p.agent.orEmpty().ifBlank { p.agentName }, ignoreCase = true) && !it.equals(p.agent, ignoreCase = true) } ?: sessionName(p)

/** One chip under the pane's name. Its tap area is wider than the drawing, down to the bar's edge. */
@Composable
internal fun TitleChip(
    text: String, description: String, ink: Color, modifier: Modifier = Modifier, fill: Color = Color.Transparent,
    onClickLabel: String? = null, onClick: () -> Unit,
) {
    Box(
        modifier.heightIn(min = 30.dp).clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
            .semantics { contentDescription = description }.padding(horizontal = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, style = TITLE_CHIP, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(fill).padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/** What the title bar's chips say, worked out once for the width check and the drawing. */
internal data class PaneTitleChipState(
    val warnings: Int?, val stale: Boolean, val views: List<com.billmongan.herdrdroid.herdr.ClaudeView>, val activeView: String?,
    val viewOwner: Pane?, val pill: RunningPill?, val context: com.billmongan.herdrdroid.herdr.ContextReading?,
) {
    /** The chips' full words; the context pie counts as one more. */
    val texts: List<String> get() = listOfNotNull(
        warnings?.let { "⚠ $it" }, "stale".takeIf { stale }, activeView?.let { "Input: $it" }, pill?.label, "⚠ 1".takeIf { context != null },
    )
}

/** [view]: the screen text and the pane it was read from, from one read. */
@Composable
internal fun paneTitleChips(vm: AppViewModel, paneId: String, pane: Pane?, frame: AppViewModel.TerminalFrame?, view: Pair<String, Pane>?): PaneTitleChipState {
    val viewText = view?.first?.takeIf { pane?.agent == "claude" }.orEmpty()
    val views = remember(viewText) { com.billmongan.herdrdroid.herdr.claudeViews(viewText) }
    val active = remember(viewText) { com.billmongan.herdrdroid.herdr.claudeActiveView(viewText) }
    return PaneTitleChipState(
        warnings = pane?.let { vm.warningFor(it) },
        stale = "${vm.current?.id}|$paneId" in vm.stalePanes,
        views = views, activeView = active?.takeIf { views.isNotEmpty() }, viewOwner = view?.second,
        pill = vm.work[paneId]?.takeUnless { pane?.isProbe == true }?.let { runningPill(it, pane?.agent, vm.endedProcs[paneId].orEmpty().size) },
        context = vm.contextFor(pane, frame),
    )
}

/**
 * The badges and chips of the chat's title bar: warnings, stale, which Claude view has the input, what runs under
 * the agent (2.1.5: the only way into that view; muted "N done" when nothing runs) and the context pie (2.2.12).
 */
@Composable
internal fun PaneTitleChips(vm: AppViewModel, paneId: String, pane: Pane?, frame: AppViewModel.TerminalFrame?, chips: PaneTitleChipState, short: Boolean) {
    chips.warnings?.let {
        TitleChip("⚠ $it", if (it == 1) "1 warning" else "$it warnings", Palette.Orange, onClickLabel = "Show warning details") { vm.openPaneWarnings(paneId) }
    }
    if (chips.stale) StaleBadge(Modifier.padding(horizontal = 2.dp).testTag("pane-title-stale"))
    if (pane != null && chips.activeView != null && chips.viewOwner != null) ClaudeViewChip(vm, paneId, pane, frame, chips.views, chips.activeView, chips.viewOwner, short)
    chips.pill?.let { RunningPillChip(vm, paneId, it, short) }
    chips.context?.let { ContextPie(it.percent, Modifier, it.window, resetKey = paneId) }
}

/** 2.2.17: which Claude Code view input goes to (main or a named helper), and a menu to switch. */
@Composable
private fun ClaudeViewChip(
    vm: AppViewModel, paneId: String, pane: Pane, frame: AppViewModel.TerminalFrame?,
    views: List<com.billmongan.herdrdroid.herdr.ClaudeView>, active: String, owner: Pane, short: Boolean,
) {
    var menuOwner by remember(vm.current?.id, paneId) { mutableStateOf<Pane?>(null) }
    val menuValid = menuOwner?.let { sameOccupant(it, pane) && sameOccupant(it, owner) } == true
    LaunchedEffect(menuValid) { if (!menuValid) menuOwner = null }
    Box {
        TitleChip(
            if (short) active else "Input: $active", "Input: $active", if (active == "main") Palette.Ink else Palette.OrangeInk,
            Modifier.testTag("claude-view-chip").widthIn(max = if (short) 72.dp else 200.dp), onClickLabel = "Switch view",
        ) { if (sameOccupant(owner, pane)) menuOwner = owner }
        DropdownMenu(expanded = menuValid, onDismissRequest = { menuOwner = null }) {
            views.sortedBy { it.row }.forEach { view ->
                DropdownMenuItem(
                    text = { Text((if (view.selected) "✓ " else "") + view.label) },
                    onClick = {
                        val pinned = menuOwner
                        menuOwner = null
                        // Through the fresh-read switch route: occupant pinned to the shown
                        // read owner at menu open, keys recomputed by label, draft or vanished list refuses.
                        if (pinned != null && sameOccupant(pinned, pane)) vm.sendClaudeViewSwitch(paneId, frame, view.label, occupant = pinned)
                    },
                )
            }
        }
    }
}

@Composable
private fun ServerLine(text: String, dot: Color?, server: String? = text, status: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (dot != null) Box(Modifier.padding(end = 5.dp).size(7.dp).background(dot, CircleShape))
        Text(
            text,
            style = MaterialTheme.typography.bodySmall, lineHeight = 15.sp, color = Palette.Muted,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics {
                contentDescription = listOfNotNull(server?.let { "Server $it" }, status).joinToString(", ")
            },
        )
    }
}


@Composable
internal fun PaneWarningBadge(count: Int, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val label = if (count == 1) "1 warning" else "$count warnings"
    val action = if (onClick == null) Modifier else Modifier.clickable(
        role = Role.Button, onClickLabel = "Show warning details", onClick = onClick,
    )
    Text(
        "⚠ $count",
        color = Palette.Orange,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = modifier.then(action).semantics { contentDescription = label },
    )
}
