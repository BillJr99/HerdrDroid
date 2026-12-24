package com.billmongan.herdrdroid.ui

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.away.AwayEvent
import com.billmongan.herdrdroid.away.AwayGap
import com.billmongan.herdrdroid.away.AwayKind
import com.billmongan.herdrdroid.away.AwaySummary
import com.billmongan.herdrdroid.away.AwayWhen
import com.billmongan.herdrdroid.herdr.Status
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

/** 2.3.1: the "While you were away" page, opened from the drawer. What waits is looked up again while it is open. */
@Composable
internal fun AwayScreen(vm: AppViewModel, back: Screen) {
    val all = vm.sessions(includeShells = true)
    fun at(e: AwayEvent) = all.firstOrNull { it.server.id == e.serverId && it.pane.id == e.paneId }
    val now = vm.away.card?.against { e -> at(e)?.pane }.showing { e -> at(e)?.status == Status.NEEDS_YOU }
    AwayPage(now, onOpen = { vm.away.open(it) }, onBack = { vm.screen = back })
}

/** [now] is what [showing] left. */
@Composable
internal fun AwayPage(now: AwaySummary?, onOpen: (AwayEvent) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val clock = { at: Long -> awayClock(context, at) }
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding().testTag("away-page")) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Palette.Ink) }
            Text("While you were away", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Ink, modifier = Modifier.semantics { heading() })
        }
        HorizontalDivider(color = Palette.Line)
        ScreenToast()
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp)) {
            if (now == null) Text("Nothing happened while you were away.", color = Palette.Ink) else AwayRows(now, clock, onOpen)
        }
    }
}

@Composable
private fun AwayRows(now: AwaySummary, clock: (Long) -> String, onOpen: (AwayEvent) -> Unit) {
    val many = now.events.distinctBy { it.serverId }.size > 1
    Text("Since ${clock(now.left)}", color = Palette.Muted, fontSize = 13.sp)
    now.all().forEach { e ->
        key(e.line) {
            val color = when (e.kind) {
                AwayKind.NEEDS_YOU -> Palette.OrangeInk
                AwayKind.FAILED, AwayKind.SEND_FAILED -> Palette.Red
                else -> Palette.Ink
            }
            Text(awayLine(e, many, clock), color = color, fontSize = 15.sp,
                modifier = Modifier.fillMaxWidth()
                    .clickable(enabled = !e.closed, onClickLabel = "Open ${e.name}", role = Role.Button) { onOpen(e) }
                    .heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically).padding(vertical = 6.dp).testTag("away-row"))
        }
    }
    if (now.gaps.isNotEmpty()) Text(awayGapLine(now.gaps, clock), color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 4.dp))
}
