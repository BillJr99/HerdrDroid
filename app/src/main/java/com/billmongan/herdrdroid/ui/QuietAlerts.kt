package com.billmongan.herdrdroid.ui

import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.Follows
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.notify.QuietHours
import com.billmongan.herdrdroid.store.AppPrefs
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Calendar
import java.util.Locale

/** 2.2.33: Quiet hours in Settings. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuietHoursSetting() {
    val context = LocalContext.current
    val prefs = remember { AppPrefs(context) }
    var hours by remember { mutableStateOf(QuietHours.read(prefs.quietHours)) }
    fun change(next: QuietHours) { hours = next; prefs.quietHours = next.save() }
    fun clock(minute: Int): String = DateFormat.getTimeFormat(context).format(
        Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, minute / 60); set(Calendar.MINUTE, minute % 60) }.time)
    fun pick(minute: Int, done: (Int) -> Unit) = TimePickerDialog(context, { _, h, m -> done(h * 60 + m) },
        minute / 60, minute % 60, DateFormat.is24HourFormat(context)).show()

    SwitchRow("Quiet hours", hours.on, "quiet-hours") { change(hours.copy(on = it)) }
    Text("Between these times alerts still arrive, but make no sound and don't pop up. The times follow the phone's clock.",
        color = Palette.Muted, fontSize = 13.sp)
    if (!hours.on) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { pick(hours.start) { change(hours.copy(start = it)) } }, modifier = Modifier.testTag("quiet-start")) {
            Text("From ${clock(hours.start)}")
        }
        OutlinedButton(onClick = { pick(hours.end) { change(hours.copy(end = it)) } }, modifier = Modifier.testTag("quiet-end")) {
            Text("To ${clock(hours.end)}" + if (hours.end <= hours.start) " the next day" else "")
        }
    }
    Text("Starting on", color = Palette.Ink, fontSize = 14.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DayOfWeek.entries.forEach { day ->
            key(day) {
                val name = day.getDisplayName(TextStyle.FULL, Locale.US)
                FilterChip(
                    selected = day in hours.days,
                    onClick = { change(hours.copy(days = if (day in hours.days) hours.days - day else hours.days + day)) },
                    label = { Text(name.take(3)) },
                    modifier = Modifier.testTag("quiet-day-${day.value}").semantics { contentDescription = name },
                )
            }
        }
    }
    if (hours.days.isEmpty()) Text("No day is chosen, so quiet hours never start.", color = Palette.OrangeInk, fontSize = 13.sp)
    SwitchRow("Still sound when an agent needs me", hours.needsYou, "quiet-needs-you") { change(hours.copy(needsYou = it)) }
}

@Composable
private fun SwitchRow(label: String, on: Boolean, tag: String, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { change(!on) }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = change, modifier = Modifier.testTag(tag).semantics { contentDescription = label })
    }
}

/** Whether the note about the quieter alerts still has to be shown: once, and only to someone who had the app before. */
@Composable
internal fun rememberQuietNote(): MutableState<Boolean> {
    val context = LocalContext.current
    return remember { mutableStateOf(AppPrefs(context).quietNote == QUIET_NOTE_SHOW) }
}

internal const val QUIET_NOTE_SHOW = "show"
internal const val QUIET_NOTE_SEEN = "seen"

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuietNote(onSettings: () -> Unit, onSeen: () -> Unit) {
    val context = LocalContext.current
    fun seen() { AppPrefs(context).quietNote = QUIET_NOTE_SEEN; onSeen() }
    Surface(shape = RoundedCornerShape(14.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("quiet-note")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Fewer sounds", color = Palette.Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, modifier = Modifier.semantics { heading() })
            Text("The app now makes a sound only when an agent needs you or stops with an error, when a message or answer fails, " +
                "or when an agent you follow finishes. The rest waits in one silent notification. " +
                "Notification settings you changed in Android stay as they are.", color = Palette.Muted, fontSize = 13.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { seen() }) { Text("OK") }
                TextButton(onClick = { seen(); onSettings() }) { Text("Quiet hours…") }
            }
        }
    }
}

/** The long-press item that follows one agent until its next finished turn. Without alerts on, nothing would be seen behind. */
@Composable
internal fun FollowItem(watching: Boolean, serverId: String, pane: Pane, onDone: () -> Unit) {
    val context = LocalContext.current
    val following = remember { Follows.has(AppPrefs(context), serverId, pane) }
    DropdownMenuItem(
        text = { Text(if (following) "Don't tell me when it finishes" else if (watching) "Tell me when it finishes" else "Tell me when it finishes (turn on alerts first)") },
        enabled = watching || following,
        onClick = { Follows.set(AppPrefs(context), serverId, pane, !following); onDone() },
    )
}
