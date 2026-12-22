package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.KeepConnected
import com.billmongan.herdrdroid.notify.WatchService

/** 2.2.32: "Keep connected in the background", its cost, and what is true now. */
@Composable
internal fun KeepConnectedSetting(vm: AppViewModel) {
    Row(Modifier.fillMaxWidth().clickable { vm.changeKeepConnected(!vm.keepConnected) }, verticalAlignment = Alignment.CenterVertically) {
        Text("Keep connected in the background", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Switch(checked = vm.keepConnected, onCheckedChange = { vm.changeKeepConnected(it) }, modifier = Modifier.testTag("keep-connected"))
    }
    Text("The open server opens again without reconnecting, for as long as Android allows, and this uses some battery.",
        color = Palette.Muted, fontSize = 13.sp)
    Text(
        KeepConnected.line(vm.keepConnected, vm.current?.label, vm.current?.overWebSocket == true, vm.link, WatchService.running, WatchService.timedOut),
        color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("keep-connected-state"),
    )
}
