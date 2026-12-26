package com.billmongan.herdrdroid.ui

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.sp

@Composable
internal fun PluginPower(
    row: String, on: Boolean, busy: Boolean, worker: Boolean, running: Boolean, problem: String?,
    retry: () -> Unit, change: (Boolean) -> Unit,
) {
    val status = when {
        !on -> "Off"
        !worker -> "On"
        busy -> "On, starting"
        problem != null && problem.startsWith("Can't check") -> problem
        problem != null -> "On, but not running. $problem"
        running -> "On and running"
        else -> "Can't check"
    }
    SettingSwitch("On", on, tag = "plugin-on-$row", enabled = !busy, onChange = change)
    if (status != "On") Text(status, color = Palette.Ink, fontSize = 14.sp)
    if (on && worker && !busy && (!running || problem != null))
        TextButton(onClick = retry) { Text("Try again") }
}
