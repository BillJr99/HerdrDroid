package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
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
 * The pane screen's title (2.1.4, the user 2026-11-21): the pane's name, the server under it in a
 * smaller style, and the model in use under that in the smallest style. Each line is one line,
 * cut with an ellipsis on a narrow phone; the model line is left off when the model is unknown.
 * [status] goes after the server, with its dot.
 * [nameAnchor] draws over the name (the Hermes menu hangs from it). [statusLine] replaces the
 * server's status part, for a link that is down.
 *
 * 2.2.20: the name has a line of its own between the menu and More buttons, so nothing pushes it
 * into an ellipsis. [chips] sit under it at the right; [chipFit] tells them how many words they have room for. [quota],
 * or [quotaNote] when there is none, shares the name's line only when both fit, so it never adds a line. With [chips] the height is always the same
 * for a font size, whatever is shown, so nothing on the screen shifts under a finger.
 */
@Composable
internal fun PaneTitleLines(
    name: String,
    server: String?,
    model: String?,
    modifier: Modifier = Modifier,
    status: String? = null,
    statusInk: Color? = null,
    onName: () -> Unit = {},
    onModel: (() -> Unit)? = null,
    nameAnchor: @Composable () -> Unit = {},
    statusLine: (@Composable () -> Unit)? = null,
    quota: com.billmongan.herdrdroid.herdr.PaneQuotaReading? = null,
    quotaNote: String? = null,
    chipTexts: List<String> = emptyList(),
    stale: Boolean = false,
    chips: (@Composable RowScope.(ChipFit) -> Unit)? = null,
) = BoxWithConstraints(modifier) {
    val measurer = rememberTextMeasurer()
    val base = LocalTextStyle.current
    val room = constraints.maxWidth
    val density = LocalDensity.current
    // Five chips have no room at the largest font sizes, so they stop growing at 1.3; the name and the lines don't.
    val chipDensity = Density(density.density, minOf(density.fontScale, 1.3f))
    fun width(text: String, style: TextStyle, at: Density = density) =
        measurer.measure(text, base.merge(style), softWrap = false, maxLines = 1, density = at).size.width
    // A line's height grows with its own font size: Android makes small text grow more than large text.
    fun lineOf(font: TextUnit, line: Float) = with(density) { font.toDp() } * (line / font.value)
    val gap = with(density) { 8.dp.roundToPx() }
    // By the longest status, so a change of status never changes a chip's width.
    val fit = run {
        val words = chipTexts.sumOf { width(it, TITLE_CHIP, chipDensity) + 2 * gap }
        val longest = width(listOfNotNull(server, "Update waiting").joinToString(" · "), MaterialTheme.typography.bodySmall) + 3 * gap
        val least = chipTexts.size * 34 * chipDensity.fontScale + 48
        ChipFit(short = words + longest > room, tight = least > room / density.density)
    }
    // No room for the stale badge: the status dot turns orange and TalkBack says it, and nothing moves.
    val staleHidden = stale && chips != null && fit.tight
    Column(if (chips == null) Modifier else Modifier.fillMaxWidth()) {
        // 20 sp: the arrow in "Hermes · this pane ▾" comes from a taller font than the name's 19 sp.
        Row(if (chips == null) Modifier else Modifier.height(lineOf(TITLE_NAME.fontSize, 20f)), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f, fill = chips != null)) {
                Text(
                    name, style = TITLE_NAME, color = Palette.Ink,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable(onClick = onName).semantics {
                        contentDescription = "Pane $name"
                        // The letter tile used to show the status; with the keyboard up nothing else says it.
                        listOfNotNull(status, "Screen unchanged for at least 10 minutes".takeIf { staleHidden }).joinToString(", ").ifEmpty { null }?.let { stateDescription = it }
                    },
                )
                nameAnchor()
            }
            // 2.2.32: without its first words where the whole text has no room, never without its age.
            (quota?.let { q -> paneQuotaText(q).let { listOf(it, it.removePrefix("Quota ").removePrefix("${q.window} ")) } } ?: listOfNotNull(quotaNote))
                .firstOrNull { width(name, TITLE_NAME) + gap + width(it, TITLE_QUOTA) <= room }
                ?.let { Text(it, style = TITLE_QUOTA, color = Palette.Muted, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 8.dp)) }
        }
        val lines: @Composable () -> Unit = {
            val serverText = listOfNotNull(server?.trim()?.ifBlank { null }, status).joinToString(" · ")
            // With the link down [status] is only a hold, which still counts (2.2.32).
            if (serverText.isNotEmpty()) {
                ServerLine(serverText, (if (staleHidden) Palette.Orange else statusInk).takeIf { statusLine == null }, server?.trim()?.ifBlank { null }, status)
            }
            // The link's state takes the model line's place and height.
            if (statusLine != null) ProvideTextStyle(LocalTextStyle.current.copy(lineHeight = 14.sp)) { statusLine() }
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
        }
        if (chips == null) lines() else Row(
            Modifier.height(maxOf(30.dp, lineOf(MaterialTheme.typography.bodySmall.fontSize, 15f) + lineOf(MaterialTheme.typography.labelSmall.fontSize, 14f))), verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) { lines() }
            CompositionLocalProvider(LocalDensity provides chipDensity) { chips(fit) }
        }
    }
}

/** [short]: names and counts only. [tight]: hardly room even for those, so the status dot shows stale instead of the badge. */
internal data class ChipFit(val short: Boolean, val tight: Boolean)

private val TITLE_NAME = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 19.sp, letterSpacing = 0.sp)
private val TITLE_QUOTA = TextStyle(fontSize = 11.5.sp, lineHeight = 19.sp, letterSpacing = 0.sp)
private val TITLE_CHIP = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 12.sp, letterSpacing = 0.sp)

/** The title bar's name: "claude-tmp12", not "Claude · claude-tmp12", when the tab's name already says the agent. */
internal fun paneTitleName(p: Pane): String =
    p.tabLabel.trim().takeIf {
        val agent = p.agent.orEmpty().ifBlank { p.agentName }
        it.length > agent.length && it.startsWith(agent, ignoreCase = true) && !it[agent.length].isLetter()
    } ?: sessionName(p)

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
    /** The chips' full words. Warnings, stale and the context pie always count, so one that comes or goes doesn't resize the rest. */
    val texts: List<String> get() = listOfNotNull("⚠ 99", "10m+", activeView?.let { "Input: $it" }, pill?.label, "⚠ 1")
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
 * They line up from the right, the steadiest there: the pie keeps its place while unknown, and what comes and goes
 * most is at the left, where it pushes nothing that can be tapped.
 */
@Composable
internal fun PaneTitleChips(vm: AppViewModel, paneId: String, pane: Pane?, frame: AppViewModel.TerminalFrame?, chips: PaneTitleChipState, fit: ChipFit) {
    chips.warnings?.let {
        TitleChip("⚠ $it", if (it == 1) "1 warning" else "$it warnings", Palette.Orange, onClickLabel = "Show warning details") { vm.openPaneWarnings(paneId) }
    }
    if (chips.stale && !fit.tight) StaleBadge(Modifier.padding(horizontal = 2.dp).testTag("pane-title-stale"))
    chips.pill?.let { RunningPillChip(vm, paneId, it, fit.short) }
    if (pane != null && chips.activeView != null && chips.viewOwner != null) ClaudeViewChip(vm, paneId, pane, frame, chips.views, chips.activeView, chips.viewOwner, fit.short)
    Box(Modifier.size(28.dp)) { chips.context?.let { ContextPie(it.percent, Modifier, it.window, resetKey = paneId) } }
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
            views.sortedBy { it.row }.forEach { view -> key(view.label) {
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
            } }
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
