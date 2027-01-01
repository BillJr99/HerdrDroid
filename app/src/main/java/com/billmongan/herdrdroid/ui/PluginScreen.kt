package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.discoverBoard
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginState

/**
 * 2.3.6: one plugin's own page. What it does, how it stands on each server, and below that only this plugin's
 * settings: a setting another plugin also needs is drawn here once, and the other plugin's page links to it.
 */
@Composable
internal fun PluginScreen(vm: AppViewModel, plugin: AppPlugin, server: String?, back: Screen) {
    val scroll = rememberPlace(vm, "plugin-${plugin.key}")
    val servers = vm.servers.filter { server == null || it.id == server }
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding().imePadding()) {
        PageBar(plugin.label) { vm.screen = back }
        ScreenToast()
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Text(plugin.does, color = Palette.Ink, fontSize = 15.sp)
            SectionHead("On your servers")
            if (servers.isEmpty()) Text("Add a server first.", color = Palette.Muted, fontSize = 13.sp)
            if (server == null) vm.pluginChecks.partialWarning(plugin)?.let { warning ->
                Text("On ${warning.on.joinToString(", ")} but not on ${warning.missing.joinToString(", ")}.",
                    color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("plugin-partial-${plugin.key}"))
                TextButton(onClick = { vm.pluginChecks.dismissPartial(plugin) },
                    modifier = Modifier.testTag("plugin-partial-dismiss-${plugin.key}")) { Text("Dismiss") }
            }
            servers.forEach { s -> key(s.id) {
                LaunchedEffect(vm.serverLive(s.id)) {
                    vm.pluginChecks.onOpen(s.id)
                    if (plugin == AppPlugin.BOARD) vm.discoverBoard(s.id)
                }
                ServerPlugin(vm, s, plugin)
            } }
            PluginSettings(vm, plugin, servers)
            PluginDetails(vm, plugin, servers)
        }
    }
}

@Composable
private fun PluginSettings(vm: AppViewModel, plugin: AppPlugin, servers: List<Server>) {
    val having = servers.filter { vm.pluginChecks.shows(it.id, plugin) && !vm.pluginChecks.off(it.id, plugin) }
    if (plugin == AppPlugin.APPROVALS && having.isEmpty()) return
    SectionHead("Settings")
    val tag = Modifier.testTag("plugin-settings-${plugin.key}")
    when (plugin) {
        AppPlugin.COGLOAD -> OutlinedButton(onClick = { vm.openFrom(Screen.Cogload) }, modifier = tag) { Text("Settings") }
        AppPlugin.ADVICE -> Column(tag, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CoordinatorAdviceSettings(vm, servers.filterNot { vm.pluginChecks.off(it.id, plugin) })
        }
        AppPlugin.LOOP -> {
            val installed = having.filter { vm.pluginChecks.state(it.id, plugin) is PluginState.Installed }
            if (installed.isEmpty()) Text("Use the server controls above to change this plugin.", color = Palette.Muted, fontSize = 13.sp)
            else Column(tag) { LoopSettings(vm, installed) }
        }
        AppPlugin.APPROVALS -> Column(tag) {
            Column(Modifier.testTag("plugin-setting-APPROVAL_NOTICE"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ApprovalNoticeSettings(vm, having)
            }
        }
        AppPlugin.APPROVAL_CODE -> Column(tag) { ApprovalCodeSettings(vm, having, servers.filterNot { vm.pluginChecks.off(it.id, plugin) }) }
        AppPlugin.BOARD, AppPlugin.HERMES_TELEGRAM, AppPlugin.APPROVAL_QUEUE, AppPlugin.QUESTIONS, AppPlugin.HERDR_BRIDGE -> {
            Text("Use the server controls above to change this plugin.", color = Palette.Muted, fontSize = 13.sp)
            if (plugin == AppPlugin.BOARD && vm.boardPageAvailable)
                OutlinedButton(onClick = vm::openBoard, modifier = tag) { Text("Open Board") }
        }
    }
}
