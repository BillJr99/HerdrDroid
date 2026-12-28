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
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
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
import com.billmongan.herdrdroid.away.AwayKind
import com.billmongan.herdrdroid.away.AwaySummary
import com.billmongan.herdrdroid.away.Summary
import com.billmongan.herdrdroid.away.SummaryLine
import com.billmongan.herdrdroid.away.summary
import java.util.Date
import kotlinx.coroutines.delay

/** "9:40", with the day when it was not today. */
internal fun awayClock(context: Context, at: Long): String {
    val time = DateFormat.getTimeFormat(context).format(Date(at))
    return if (DateUtils.isToday(at)) time else DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY) + " " + time
}

/** What there is to show of a summary: null for none. [needs] says whether a pane still waits, so a question answered since is not marked. */
internal fun AwaySummary?.showing(needs: (AwayEvent) -> Boolean): AwaySummary? =
    this?.copy(events = events.filter { it.kind != AwayKind.NEEDS_YOU || needs(it) })?.takeIf { it.events.isNotEmpty() || it.gaps.isNotEmpty() }

/** 2.3.2: the Summary page, opened from the drawer and the morning notification. It is built again as things change. */
@Composable
internal fun SummaryScreen(vm: AppViewModel, back: Screen) {
    val context = LocalContext.current
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }
    SummaryPage(vm.summary(now) { awayClock(context, it) }, onRead = vm.away::markRead, onBack = { vm.screen = back })
}

@Composable
internal fun SummaryPage(now: Summary, onRead: () -> Unit, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding().testTag("summary-page")) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Palette.Ink) }
            BarTitle("Summary", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)
        }
        HorizontalDivider(color = Palette.Line)
        ScreenToast()
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp)) {
            now.noNews.forEach { Text(it, color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp)) }
            SummaryGroup("Waiting on you", now.waiting)
            SummaryGroup("Stuck", now.stuck)
            SummaryGroup("Finished", now.finished)
            SummaryGroup("Handoff", now.handoff)
            if (now.finished.isNotEmpty() || now.handoff.isNotEmpty()) OutlinedButton(onClick = onRead) { Text("Mark as read") }
        }
    }
}

@Composable
private fun SummaryGroup(title: String, lines: List<SummaryLine>) {
    Text(title, color = Palette.Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp).semantics { heading() })
    if (lines.isEmpty()) Text("Nothing", color = Palette.Muted, fontSize = 14.sp)
    lines.forEachIndexed { i, line -> key(i to line.text) {
        val open = line.open
        Text(line.text, color = if (line.urgent) Palette.OrangeInk else Palette.Ink, fontSize = 15.sp,
            modifier = Modifier.fillMaxWidth()
                .then(if (open == null) Modifier else Modifier.clickable(onClickLabel = line.opens, role = Role.Button, onClick = open))
                .heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically).padding(vertical = 6.dp).testTag("summary-row"))
    } }
}
