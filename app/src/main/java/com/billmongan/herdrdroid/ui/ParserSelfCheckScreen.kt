package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.DetectorHit
import com.billmongan.herdrdroid.herdr.DetectorReport
import com.billmongan.herdrdroid.herdr.runDetectors

/**
 * 2.2.17 (the user: "a hidden parser self-check page"): opened by tapping the version row seven times
 * in Settings. It picks a pane and shows, read-only, which detectors matched the screen the app
 * last read for it: the composer, the prompt and its options, the model chip, the status reason,
 * the draft and its region, and quota. Each row names the detector, the line or region it read
 * and the value it produced, so a screen that reads wrong can be compared against the captures.
 */
@Composable
internal fun ParserSelfCheckScreen(vm: AppViewModel, back: Screen) {
    val from = (((back as? Screen.Settings)?.back ?: back) as? Screen.Agent)?.paneId
    var chosen by remember { mutableStateOf(from) }
    var picking by remember { mutableStateOf(false) }
    val panes = vm.panes
    val ids = (listOfNotNull(from) + panes.map { it.id }).distinct()
    val paneId = chosen?.takeIf { it in ids } ?: ids.firstOrNull()
    val pane = vm.pane(paneId ?: "")
    // The live read when this pane is the open one, else the opening preview (the same text the
    // card path uses before a fresh read lands).
    val screen = if (paneId != null && vm.paneTextPane == paneId) vm.paneText
        else vm.prefetchedPaneText(paneId ?: "").orEmpty()
    val report = remember(pane?.agent, screen) { runDetectors(pane?.agent, screen) }
    val live = paneId != null && vm.paneTextPane == paneId

    Column(Modifier.fillMaxSize().background(Palette.Ground)) {
        Surface(color = Palette.Card, border = BorderStroke(1.dp, Palette.Line)) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.screen = back }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Palette.Ink)
                }
                Text("Parser self-check", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)
            }
        }
        ScreenToast()
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (paneId == null) {
                Text("No agent to read. Open an agent, then come back here.", color = Palette.Muted, fontSize = 14.sp)
                return@Column
            }
            fun label(id: String) = vm.pane(id)?.let { p ->
                listOf(sessionName(p), p.folder).filter { it.isNotBlank() }.joinToString(" · ")
            } ?: id
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    onClick = { picking = true },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Agent: ${label(paneId)}  ▾", maxLines = 1) }
                DropdownMenu(expanded = picking, onDismissRequest = { picking = false }) {
                    ids.forEach { id ->
                        androidx.compose.runtime.key(id) {
                            DropdownMenuItem(
                                text = { Text((if (id == paneId) "✓ " else "") + label(id), maxLines = 1) },
                                onClick = { picking = false; chosen = id },
                            )
                        }
                    }
                }
            }
            Text(
                "agent ${pane?.agent ?: "unknown"}, status ${pane?.status?.name?.lowercase() ?: "unknown"}, " +
                    "${screen.lines().size} rows, " + if (live) "the live read" else "the opening preview",
                color = Palette.Muted, fontSize = 13.sp,
            )
            if (screen.isBlank()) {
                Text(
                    "No screen held for this pane. Open it and let it read, then come back: the self-check reads " +
                        "only what the app already has, it never reads the computer.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
            }
            Family("Composer", report.composer)
            Family("Prompt", report.prompt)
            Family("Model chip", report.model)
            Family("Status", report.status)
            Family("Draft", report.draft)
            Family("Quota", report.quota)
            if (report.isEmpty) Text("No detector matched this screen.", color = Palette.Muted, fontSize = 13.sp)
            Gaps()
        }
    }
}

/** 2.2.20: the questions no parser understood ([com.billmongan.herdrdroid.diag.ParserGaps]), to fix the parser from. */
@Composable
private fun Gaps() {
    val gaps = com.billmongan.herdrdroid.diag.ParserGaps.kept
    if (gaps.isEmpty()) return
    Text("Questions the app did not understand (kept in memory until the app closes)", color = Palette.Muted, fontSize = 13.sp)
    gaps.forEach { gap ->
        Surface(shape = RoundedCornerShape(16.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line)) {
            androidx.compose.foundation.text.selection.SelectionContainer(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("${gap.agent} ${gap.version.orEmpty()} · ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(gap.at))} · ${gap.server} · ${gap.columns}x${gap.height}\n" +
                    gap.rows.joinToString("\n"), color = Palette.Ink, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
private fun Family(title: String, hits: List<DetectorHit>) {
    if (hits.isEmpty()) return
    Surface(shape = RoundedCornerShape(16.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, color = Palette.Ink)
            hits.forEach { hit ->
                Column {
                    Text(hit.detector, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = Palette.Ink)
                    val where = listOfNotNull(
                        hit.line?.let { "line $it" },
                        hit.region?.let { "region \"${it.take(80)}\"" },
                    ).joinToString(", ")
                    Text(
                        (if (where.isEmpty()) "screen" else where) + (hit.value?.let { "  ·  $it" } ?: ""),
                        color = Palette.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}
