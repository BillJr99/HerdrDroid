package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.transcript.NewLine
import com.billmongan.herdrdroid.transcript.ReadMarks

/**
 * What a chat needs for its "New" line: the message last read in it, whether the log was read this visit ([settled]),
 * whether a question card is up (the chat then opens at its end), and where to note how far you have read. [found]: the
 * chat shows a search result's message, which wins over the line and the end.
 */
class ReadMark(val chat: String, val last: String?, val settled: Boolean, val cardUp: Boolean, val found: Boolean = false, val onRead: (String) -> Unit)

internal fun AppViewModel.readMark(chat: String, session: String?, settled: Boolean, cardUp: Boolean, found: Boolean = false) =
    ReadMark(chat, ReadMarks.of(prefs.readMarks, chat, session), settled, cardUp, found) { key ->
        prefs.readMarks = ReadMarks.put(prefs.readMarks, chat, session, key)
    }

/** One opening of a chat: what was read before it, the line, and whether where to open has been decided. */
internal class ChatOpening(val since: String?) {
    var line by mutableStateOf<NewLine?>(null)
    var lineKey by mutableStateOf<String?>(null)
    var done by mutableStateOf(false)
    var reached = since
}

@Composable
internal fun NewLineRule(older: Boolean) {
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp).testTag("new-line"), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = Palette.Blue)
        Text(if (older) "Older new messages above" else "New", color = Palette.Blue, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp))
        HorizontalDivider(Modifier.weight(1f), color = Palette.Blue)
    }
}
