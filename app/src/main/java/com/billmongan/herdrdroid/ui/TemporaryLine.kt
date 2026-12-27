package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The one line a server's temporary panes sit under; a tap opens or closes it. */
@Composable
internal fun TemporaryLine(serverId: String, count: Int, open: Boolean, onToggle: () -> Unit) {
    Text(
        (if (open) "▾ " else "▸ ") + "Temporary panes (-tmpX) · $count",
        color = Palette.Muted, fontSize = 13.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.fillMaxWidth().testTag("temporary-$serverId")
            .semantics { contentDescription = "$count temporary panes, names ending in tmp and a number" }
            .clickable(onClick = onToggle).padding(horizontal = 16.dp, vertical = 10.dp),
    )
}
