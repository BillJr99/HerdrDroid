package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.board.ReleasePlan
import com.billmongan.herdrdroid.board.ReleaseRow

/**
 * hd237-release-page: one release's pieces, their owners, how far each is and what blocks it.
 * Every value comes from the board plus the app's live questions; nothing is invented here.
 */
@Composable
internal fun ReleaseScreen(
    releases: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    plan: ReleasePlan?,
    age: String?,
    onRefresh: () -> Unit,
    onOpen: (String, String) -> Unit,
    onBack: () -> Unit,
) {
    var selecting by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Palette.Ground).testTag("release-screen")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, modifier = Modifier.testTag("release-close")) { Text("Close") }
            Text("Release", color = Palette.Ink, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            IconButton(onClick = onRefresh, modifier = Modifier.testTag("release-refresh")) {
                Icon(Icons.Filled.Refresh, "Refresh boards", tint = Palette.Muted)
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { selecting = true }, modifier = Modifier.testTag("release-select")) { Text(selected) }
            DropdownMenu(expanded = selecting, onDismissRequest = { selecting = false }) {
                releases.forEach { name ->
                    DropdownMenuItem(text = { Text(name) }, onClick = { selecting = false; onSelect(name) })
                }
            }
        }
        if (plan == null || plan.rows.isEmpty()) {
            val message = when {
                releases.isEmpty() -> "No releases on this board."
                else -> "No cards for $selected."
            }
            Text(message, color = Palette.Muted, modifier = Modifier.padding(16.dp).testTag("release-empty"))
            return@Column
        }
        Text(
            "${plan.done} of ${plan.total} done - ${plan.blocked} blocked - ${plan.needsYouCount} need you",
            color = Palette.Ink, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).testTag("release-counts"),
        )
        age?.let {
            Text(it, color = Palette.Muted, fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp).testTag("release-age"))
        }
        LazyColumn(Modifier.fillMaxSize().testTag("release-list")) {
            items(plan.rows, key = { it.serverId + ":" + it.cardId }) { row -> ReleaseRowView(row, onOpen) }
        }
    }
}

@Composable
private fun ReleaseRowView(row: ReleaseRow, onOpen: (String, String) -> Unit) {
    Column(
        Modifier.fillMaxWidth().clickable { onOpen(row.serverId, row.cardId) }.testTag("release-row-" + row.cardId)
            .semantics { contentDescription = "Release card " + row.title },
    ) {
        // One line each, ellipsised: a long owner or path is a single word that must not break.
        Text(row.title, color = Palette.Ink, fontWeight = FontWeight.Bold, maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp))
        // One wrapped line, not a row of chips: at 320 dp a long owner must wrap, not push the state out.
        val meta = buildList {
            add(row.state)
            if (row.owner.isNotBlank()) add(row.owner)
            if (row.needsYou) add("Needs you")
        }.joinToString(" · ")
        Text(meta, color = if (row.needsYou) Palette.OrangeInk else Palette.Muted, fontSize = 12.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp).testTag(
                if (row.needsYou) "release-needs-you-" + row.cardId else "release-meta-" + row.cardId))
        row.blocker?.let {
            Text("Blocked by $it", color = Palette.Red, fontSize = 12.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp).testTag("release-blocker-" + row.cardId))
        }
        row.build?.let {
            Text("Build: $it", color = Palette.Muted, fontSize = 12.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp).testTag("release-build-" + row.cardId))
        }
        HorizontalDivider()
    }
}
