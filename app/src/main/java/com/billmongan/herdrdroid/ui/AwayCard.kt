package com.billmongan.herdrdroid.ui

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.away.AwayEvent
import com.billmongan.herdrdroid.away.AwayGap
import com.billmongan.herdrdroid.away.AwayKind
import com.billmongan.herdrdroid.away.AwaySummary
import com.billmongan.herdrdroid.away.AwayWhen
import java.util.Date

/** "9:40", with the day when it was not today. */
internal fun awayClock(context: Context, at: Long): String {
    val time = DateFormat.getTimeFormat(context).format(Date(at))
    return if (DateUtils.isToday(at)) time else DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY) + " " + time
}

internal fun awayLine(e: AwayEvent, manyServers: Boolean, clock: (Long) -> String): String {
    val time = when (e.on) {
        AwayWhen.EXACT -> (if (e.kind == AwayKind.NEEDS_YOU) " since " else " at ") + clock(e.at)
        AwayWhen.AFTER -> " some time after " + clock(e.at)
        AwayWhen.BEFORE_LEAVING -> ""
    }
    val said = when (e.kind) {
        AwayKind.NEEDS_YOU -> if (e.on == AwayWhen.BEFORE_LEAVING) "${e.name} still needs you" else "${e.name} needs you"
        AwayKind.SEND_FAILED -> "A message to ${e.name} didn't go through"
        AwayKind.FAILED -> "${e.name} stopped on an error"
        AwayKind.FINISHED -> "${e.name} finished"
        AwayKind.ANSWERED -> "${e.name}'s question was answered"
    }
    return (if (manyServers) "${e.server}: " else "") + said + time + (if (e.closed) ", tab closed since" else "") + (if (e.text.isBlank()) "" else " · ${e.text}")
}

internal fun awayGapLine(gaps: List<AwayGap>, clock: (Long) -> String): String {
    val since = clock(gaps.minOf { it.since })
    return if (gaps.size == 1) "Since $since, one server could not be read: ${gaps[0].server}"
        else "Since $since, ${gaps.size} servers could not be read: ${gaps.joinToString { it.server }}"
}

/** What there is to show of a summary: null for none. [needs] says whether a pane still waits, so a question answered since is not shown as open. */
internal fun AwaySummary?.showing(needs: (AwayEvent) -> Boolean): AwaySummary? =
    this?.copy(events = events.filter { it.kind != AwayKind.NEEDS_YOU || needs(it) })?.takeIf { it.events.isNotEmpty() || it.gaps.isNotEmpty() }

/** 2.3.0: the "While you were away" window, opened from the drawer. [now] is what [showing] left. */
@Composable
internal fun AwayWindow(now: AwaySummary?, onOpen: (AwayEvent) -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        modifier = Modifier.testTag("away-window"),
        title = { Text("While you were away", modifier = Modifier.semantics { heading() }) },
        text = { if (now == null) Text("Nothing happened while you were away.") else AwayList(now, onOpen) },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

@Composable
private fun AwayList(now: AwaySummary, onOpen: (AwayEvent) -> Unit) {
    val context = LocalContext.current
    val clock = { at: Long -> awayClock(context, at) }
    var all by remember(now.back) { mutableStateOf(false) }
    val rows = if (all) now.all() else now.short()
    val many = now.events.distinctBy { it.serverId }.size > 1
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Text("Since ${clock(now.left)}", color = Palette.Muted, fontSize = 13.sp)
        rows.forEach { e ->
            key(e.line) {
                val color = when (e.kind) {
                    AwayKind.NEEDS_YOU -> Palette.OrangeInk
                    AwayKind.FAILED, AwayKind.SEND_FAILED -> Palette.Red
                    else -> Palette.Ink
                }
                Text(awayLine(e, many, clock), color = color, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                        .clickable(enabled = !e.closed, onClickLabel = "Open ${e.name}", role = Role.Button) { onOpen(e) }
                        .heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically).testTag("away-row"))
            }
        }
        if (now.gaps.isNotEmpty()) Text(awayGapLine(now.gaps, clock), color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 4.dp))
        if (!all && rows.size < now.events.size) TextButton(onClick = { all = true }) { Text("Show all ${now.events.size}") }
    }
}
