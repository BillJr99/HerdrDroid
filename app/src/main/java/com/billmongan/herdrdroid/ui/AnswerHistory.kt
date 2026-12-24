package com.billmongan.herdrdroid.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.answerHistory
import com.billmongan.herdrdroid.clearAnswerHistory
import com.billmongan.herdrdroid.herdr.Arrival
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 2.3.1: what you answered, newest first, from the phone alone. Opened from "Waiting on you". */
@Composable
internal fun AnswerHistoryPage(onClose: () -> Unit) {
    val ctx = LocalContext.current
    var entries by remember { mutableStateOf(answerHistory(ctx)) }
    var asking by remember { mutableStateOf(false) }
    val time = remember { DateTimeFormatter.ofPattern("d MMM, H:mm", Locale.US).withZone(ZoneId.systemDefault()) }
    BackHandler { onClose() }
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding().testTag("answer-history")) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose, modifier = Modifier.testTag("history-close")) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Palette.Ink) }
            Text("Your answers", color = Palette.Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f).semantics { heading() })
            if (entries.isNotEmpty()) TextButton(onClick = { asking = true }, modifier = Modifier.testTag("history-clear")) { Text("Clear") }
        }
        Text("Kept on this phone for 30 days, at most 200. Password and code prompts are never kept.", color = Palette.Muted,
            fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        if (entries.isEmpty()) Text("No answers yet", color = Palette.Muted, fontSize = 16.sp, modifier = Modifier.padding(24.dp))
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(entries) { e ->
                Surface(shape = RoundedCornerShape(14.dp), color = Palette.Card, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${e.agent} · ${e.server} · ${time.format(Instant.ofEpochMilli(e.at))}", color = Palette.Muted, fontSize = 12.sp)
                        Text(e.question, color = Palette.Ink, fontSize = 14.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        Text("You answered: ${e.answer}", color = Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        Text(e.arrival.words.replaceFirstChar(Char::uppercase), fontSize = 13.sp,
                            color = if (e.arrival == Arrival.ARRIVED) Palette.Green else Palette.OrangeInk)
                    }
                }
            }
        }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Clear your answers?") },
        text = { Text("The list on this phone is emptied. Nothing on a computer changes.") },
        confirmButton = { TextButton(onClick = { clearAnswerHistory(ctx); entries = emptyList(); asking = false }, modifier = Modifier.testTag("history-clear-yes")) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
    )
}
