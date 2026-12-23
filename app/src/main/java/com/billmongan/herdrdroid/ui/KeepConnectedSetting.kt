package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.KeepConnected
import com.billmongan.herdrdroid.clearKept
import com.billmongan.herdrdroid.keptBytes
import com.billmongan.herdrdroid.notify.WatchService
import kotlinx.coroutines.launch

/** 2.2.32: "Keep connected in the background", its cost, and what is true now. */
@Composable
internal fun KeepConnectedSetting(vm: AppViewModel) {
    Row(Modifier.fillMaxWidth().clickable { vm.changeKeepConnected(!vm.keepConnected) }, verticalAlignment = Alignment.CenterVertically) {
        Text("Keep connected in the background", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Switch(checked = vm.keepConnected, onCheckedChange = { vm.changeKeepConnected(it) }, modifier = Modifier.testTag("keep-connected"))
    }
    Text("The open server opens again without reconnecting, and its agents' screens stay up to date while the phone is idle or locked, " +
        "for as long as Android allows. It stops when HerdrDroid itself locks, and this uses some battery and a little data.",
        color = Palette.Muted, fontSize = 13.sp)
    Text(
        KeepConnected.line(vm.keepConnected, vm.current?.label, vm.current?.overWebSocket == true, vm.link, WatchService.running, WatchService.timedOut),
        color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("keep-connected-state"),
    )
    KeptCacheSetting(vm)
}

/** 2.2.33: how much the phone keeps to show agents at once, and "Clear cache". */
@Composable
private fun KeptCacheSetting(vm: AppViewModel) {
    var bytes by remember { mutableStateOf<Long?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { bytes = vm.keptBytes() }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Cached chats and screens: " + (bytes?.let(::cacheSize) ?: "…"), color = Palette.Ink, fontSize = 16.sp,
            modifier = Modifier.weight(1f).testTag("cache-size"))
        TextButton(onClick = { scope.launch { vm.clearKept(); bytes = vm.keptBytes() } }, modifier = Modifier.testTag("clear-cache")) { Text("Clear cache") }
    }
    Text("Encrypted on this phone, never backed up, and up to 64 MB of chats. Agents show from it at once while the live view loads. Clearing it deletes nothing on your computers.",
        color = Palette.Muted, fontSize = 13.sp)
}

internal fun cacheSize(bytes: Long): String = when {
    bytes < 1_024 -> "empty"
    bytes < 1_048_576 -> "${bytes / 1_024} KB"
    else -> "%.1f MB".format(java.util.Locale.US, bytes / 1_048_576.0)
}
