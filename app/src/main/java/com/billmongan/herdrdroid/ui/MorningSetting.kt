package com.billmongan.herdrdroid.ui

import android.app.TimePickerDialog
import android.os.Build
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.notify.MorningSummary
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.store.AppPrefs
import java.util.Calendar

/** 2.3.2: "Morning summary" on the Notifications page. [changed] saves the counts the first notification will use. */
@Composable
internal fun MorningSetting(changed: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { AppPrefs(context) }
    var on by remember { mutableStateOf(prefs.morningOn) }
    var at by remember { mutableIntStateOf(prefs.morningAt) }
    fun turn(next: Boolean) {
        on = next
        prefs.morningOn = next
        MorningSummary.arm(context, fresh = true)
        changed()
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { turn(true) }
    fun toggle(next: Boolean) =
        if (next && Build.VERSION.SDK_INT >= 33 && !Notify.allowed(context)) ask.launch(android.Manifest.permission.POST_NOTIFICATIONS) else turn(next)

    SettingSwitch("Morning summary", on, "One silent notification a day",
        info = "It says how many wait on you, are stuck and finished. If the app is closed, the counts are from the last connection. After the phone restarts, open the app once.",
        tag = "morning-on", onChange = ::toggle)
    if (!on) return
    val clock = DateFormat.getTimeFormat(context).format(
        Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, at / 60); set(Calendar.MINUTE, at % 60) }.time)
    OutlinedButton(onClick = {
        TimePickerDialog(context, { _, h, m ->
            at = h * 60 + m
            prefs.morningAt = at
            MorningSummary.arm(context, fresh = true)
        }, at / 60, at % 60, DateFormat.is24HourFormat(context)).show()
    }, modifier = Modifier.testTag("morning-at")) { Text("Every day at $clock") }
    if (!Notify.allowed(context)) Text("Notifications are off for HerdrDroid in Android, so it cannot show.", color = Palette.OrangeInk, fontSize = 13.sp)
}
