package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Glance
import com.billmongan.herdrdroid.herdr.ago
import com.billmongan.herdrdroid.transcript.rowsOf

/**
 * 2.2.33: the last agent as the phone kept it, while its server is being opened. To read only: there is no message box and
 * no answer button, and a question is told as what it asked then.
 */
@Composable
internal fun GlanceScreen(vm: AppViewModel, g: Glance, onServers: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding().testTag("glance")) {
        Row(Modifier.fillMaxWidth().background(Palette.Card).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(g.pane.tabLabel.ifBlank { g.pane.agentName }, color = Palette.Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(glanceNote(vm.connectNote, g.label, g.seenAt), color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("glance-note"))
            }
            TextButton(onClick = onServers) { Text("Servers") }
        }
        ScreenToast()
        val font = vm.readingFont.family
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val chat = g.chat
            if (chat != null) TranscriptChat(
                rows = remember(chat) { rowsOf(chat.items) }, itemTimes = chat.shown, working = false, workingLabel = "", agentName = g.pane.agentName,
                pending = emptyList(), more = false, size = 12.5f, family = font, actions = ChatActions(onQuote = {}),
                state = rememberLazyListState(), modifier = Modifier.fillMaxSize(),
            ) else {
                val scroll = rememberScrollState(Int.MAX_VALUE)
                Text(g.rows, color = Palette.Ink, fontSize = 11.sp, fontFamily = FontFamily.Monospace, softWrap = false,
                    modifier = Modifier.fillMaxSize().verticalScroll(scroll).horizontalScroll(rememberScrollState()).padding(12.dp))
            }
        }
        g.question?.let { q ->
            Column(Modifier.fillMaxWidth().background(Palette.Card).padding(16.dp).testTag("glance-question")) {
                Text("It asked, when last seen", color = Palette.Muted, fontSize = 13.sp)
                Text(q.question, color = Palette.Ink, fontSize = 15.sp, maxLines = 6)
                q.choices.forEach { Text(it.label, color = Palette.Muted, fontSize = 14.sp, maxLines = 2, modifier = Modifier.padding(top = 4.dp)) }
            }
        }
    }
}

internal fun glanceNote(connecting: String?, server: String, seenAt: Long, now: Long = System.currentTimeMillis()): String =
    "Seen ${ago(seenAt, now)}. " + (connecting ?: "Connecting to $server…")
