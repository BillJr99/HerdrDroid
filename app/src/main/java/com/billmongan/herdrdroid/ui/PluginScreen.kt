package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.discoverBoard
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.plugins.AppPlugin

/**
 * 2.3.6: one plugin's own page. What it does, how it stands on each server, and below that only this plugin's
 * settings: a setting another plugin also needs is drawn here once, and the other plugin's page links to it.
 */
@Composable
internal fun PluginScreen(vm: AppViewModel, plugin: AppPlugin, server: String?, back: com.billmongan.herdrdroid.Screen) {
    val scroll = rememberPlace(vm, "plugin-${plugin.key}")
    val servers = vm.servers.filter { server == null || it.id == server }
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        PageBar(plugin.label) { vm.screen = back }
        ScreenToast()
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Text(plugin.does, color = Palette.Ink, fontSize = 15.sp)
            SectionHead("On your servers")
            if (servers.isEmpty()) Text("Add a server first.", color = Palette.Muted, fontSize = 13.sp)
            servers.forEach { s -> key(s.id) { LaunchedEffect(vm.serverLive(s.id)) { vm.pluginChecks.onOpen(s.id); vm.discoverBoard(s.id) }; ServerPlugin(vm, s, plugin) } }
            val here = servers.filter { vm.pluginChecks.shows(it.id, plugin) }
            if (here.isNotEmpty() || plugin.settings.isEmpty()) {
                SectionHead("Settings")
                PluginSettings(vm, plugin, here)
            }
            PluginMore(vm, plugin)
        }
    }
}

/** The section title of a settings block, as the Plugins list uses. */
@Composable
private fun SectionHead(text: String) = Text(text, color = Palette.Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
