package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.herdr.RemindLater
import com.billmongan.herdrdroid.herdr.Reminder
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.notify.Reminders
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 2.3.1: under a waiting question, "Remind me later", or when the reminder comes and a way to cancel it. The question
 * stays where it is, and nothing is sent to the agent. [closes]: the prompt is known to close by itself.
 */
@Composable
internal fun RemindRow(serverId: String, paneId: String, agent: String, server: String, question: String, status: Status, closes: Boolean) {
    val ctx = LocalContext.current
    Reminders.version // Drawn again when a reminder is set, cancelled or done.
    val set = Reminders.of(ctx, serverId, paneId)?.takeIf { it.at > System.currentTimeMillis() }
    var menu by remember { mutableStateOf(false) }
    fun at(ms: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault())
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        if (set == null) Box {
            TextButton(onClick = { menu = true }, modifier = Modifier.testTag("remind-later")) { Text("Remind me later") }
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                fun choose(time: Long) {
                    menu = false
                    Notify.channels(ctx)
                    Reminders.set(ctx, Reminder(serverId, paneId, agent, server, question, time, status))
                }
                DropdownMenuItem(text = { Text("In 1 hour") }, modifier = Modifier.testTag("remind-hour"),
                    onClick = { choose(System.currentTimeMillis() + RemindLater.HOUR_MS) })
                DropdownMenuItem(text = { Text("Tomorrow at 8:00") }, modifier = Modifier.testTag("remind-morning"),
                    onClick = { choose(RemindLater.tomorrowMorning(LocalDateTime.now()).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()) })
            }
        } else Row(verticalAlignment = Alignment.CenterVertically) {
            Text(RemindLater.label(at(set.at), LocalDateTime.now()), color = Palette.Muted, fontSize = 13.sp,
                modifier = Modifier.weight(1f).testTag("remind-mark"))
            TextButton(onClick = { Reminders.cancel(ctx, serverId, paneId) }, modifier = Modifier.testTag("remind-cancel")) { Text("Cancel reminder") }
        }
        if (closes) Text("This prompt closes by itself, maybe before you get back to it.", color = Palette.OrangeInk, fontSize = 12.sp,
            modifier = Modifier.testTag("remind-closes"))
    }
}
