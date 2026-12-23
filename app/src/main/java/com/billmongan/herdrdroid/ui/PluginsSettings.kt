package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.board.boardSetupConfirmation
import com.billmongan.herdrdroid.discoverBoard
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginAct
import com.billmongan.herdrdroid.plugins.PluginHost
import com.billmongan.herdrdroid.plugins.PluginSetting
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.PluginWork
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.plugins.pluginConfirmation
import com.billmongan.herdrdroid.plugins.turnsOn
import com.billmongan.herdrdroid.store.Server

/** The one button of a plugin's row. [act] null and [enabled]: look again. */
internal data class PluginButton(val label: String, val enabled: Boolean, val act: PluginAct? = null)

/** The app may put its own copy in place of this one: never into a Hermes folder that is a link. */
private fun replaceable(plugin: AppPlugin, s: PluginState.Installed) = s.newer != null && (s.own == null || plugin.host == PluginHost.HERDR)

internal fun pluginButton(plugin: AppPlugin, state: PluginState, work: PluginWork?): PluginButton = when {
    work?.running == true -> PluginButton("Working…", false)
    state is PluginState.Unknown -> PluginButton("Retry", true)
    state is PluginState.Absent -> PluginButton("Install", state.missing == null, PluginAct.INSTALL)
    state is PluginState.Installed && !state.changed && replaceable(plugin, state) -> PluginButton("Update", true, PluginAct.UPDATE)
    state is PluginState.Installed && !state.enabled -> PluginButton("Turn on", true, PluginAct.ENABLE)
    state is PluginState.Installed -> PluginButton("Installed", false)
    else -> PluginButton("Checking…", false)
}

/** What the check found, in words, or null when the button says it all. */
internal fun pluginStateText(plugin: AppPlugin, state: PluginState): String? = when (state) {
    PluginState.Checking -> null
    is PluginState.Unknown -> "Could not check. ${state.why}"
    is PluginState.Absent -> state.missing ?: "Not installed."
    is PluginState.Installed -> listOfNotNull(
        "Installed, changed on this server.".takeIf { state.changed },
        (state.version?.let { "Version $it" } ?: "Installed") + (if (state.enabled) "." else ", turned off."),
        state.newer?.let { if (it == state.version && !state.changed) "This app has a newer copy of it." else "This app has version $it." },
        state.own?.let { "It is your own copy, in $it." + if (state.newer != null && !replaceable(plugin, state)) " Update that folder yourself." else "" },
    ).joinToString(" ")
}

/** 2.2.33, Settings: every plugin of this app on one chosen server, each with what the server has and one button. [toSetting] goes to a switch. */
@Composable
internal fun PluginsSettings(vm: AppViewModel, toSetting: (PluginSetting) -> Unit = {}) {
    val checks = vm.pluginChecks
    val chosen = checks.chosen ?: vm.current?.id
    val server = vm.servers.firstOrNull { it.id == chosen } ?: vm.servers.firstOrNull()
    if (server == null) { Text("Add a server first.", color = Palette.Muted, fontSize = 13.sp); return }
    val live = vm.serverLive(server.id)
    LaunchedEffect(server.id, live) { checks.check(server.id); vm.discoverBoard(server.id) }
    Text("Small programs that run on a server and add to the app. The app brings them along; nothing is installed until you say so.", color = Palette.Muted, fontSize = 13.sp)
    ServerMenu(vm.servers, server) { checks.chosen = it }
    AppPlugin.entries.forEach { p -> key(server.id, p) { PluginRow(vm, server, p, toSetting) } }
}

@Composable
private fun ServerMenu(servers: List<Server>, selected: Server, onServer: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        Surface(color = Palette.Card, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, Palette.Line),
            modifier = Modifier.fillMaxWidth().clickable(role = Role.DropdownList) { open = true }.testTag("plugins-server")) {
            Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Server: ${selected.label}", color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Choose a server", tint = Palette.Muted)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            servers.forEach { s -> key(s.id) {
                DropdownMenuItem(text = { Text(s.label) }, onClick = { open = false; onServer(s.id) }, modifier = Modifier.testTag("plugins-server-${s.id}"))
            } }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PluginRow(vm: AppViewModel, server: Server, plugin: AppPlugin, toSetting: (PluginSetting) -> Unit) {
    val checks = vm.pluginChecks
    val state = checks.state(server.id, plugin)
    // The Board's first setup looks for an existing board, so it stays the Board's own.
    val status = if (plugin == AppPlugin.BOARD) vm.boardSetupStatus[server.id] else null
    val work = status?.takeIf { it.running }?.let { PluginWork(it.message, running = true) } ?: checks.work(server.id, plugin) ?: status?.let { PluginWork(it.message) }
    val button = pluginButton(plugin, state, work)
    val setup = if (plugin == AppPlugin.BOARD && button.enabled && (button.act == PluginAct.INSTALL || button.act == PluginAct.ENABLE)) vm.boardSetupRow(server) else null
    var asking by remember { mutableStateOf<PluginAct?>(null) }
    val uris = androidx.compose.ui.platform.LocalUriHandler.current
    var askingSettings by remember { mutableStateOf(false) }
    val works = state is PluginState.Installed && state.enabled
    var wasRunning by remember { mutableStateOf(false) }
    LaunchedEffect(status?.running) { if (status?.running == true) wasRunning = true else if (wasRunning) { wasRunning = false; checks.check(server.id) } }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("plugin-${plugin.key}"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(plugin.label, color = Palette.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text(plugin.does, color = Palette.Ink, fontSize = 14.sp)
        Text("Needs ${plugin.needsText}.", color = Palette.Muted, fontSize = 13.sp)
        Text("In the app: ${plugin.shows}." + if (plugin.settings.isEmpty()) " It has no switch of its own." else "", color = Palette.Muted, fontSize = 13.sp)
        plugin.settings.forEach { s -> key(s) {
            TextButton(onClick = { toSetting(s) }, modifier = Modifier.testTag("plugin-setting-${s.name}")) {
                Text("${s.label}: ${if (checks.on(server.id, s)) "on" else "off"} for ${server.label}")
            }
        } }
        (if (setup != null && !setup.actionable) setup.kind.label else pluginStateText(plugin, state))?.let {
            Text(it, color = if (state is PluginState.Unknown) Palette.OrangeInk else Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("plugin-state-${plugin.key}"))
        }
        work?.let { Text(it.text, color = if (it.failed) Palette.Red else Palette.Blue, fontSize = 13.sp, modifier = Modifier.polite().testTag("plugin-work-${plugin.key}")) }
        TextButton(onClick = { runCatching { uris.openUri(plugin.savesLink) } }, modifier = Modifier.testTag("plugin-saves-${plugin.key}")) { Text("What this saves on the server") }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (works && plugin.settings.any { !checks.on(server.id, it) }) TextButton(onClick = { askingSettings = true },
                modifier = Modifier.testTag("plugin-settings-on-${plugin.key}")) { Text("Turn on its settings") }
            if (state is PluginState.Installed && state.changed && replaceable(plugin, state) && work?.running != true) TextButton(onClick = { asking = PluginAct.UPDATE },
                modifier = Modifier.testTag("plugin-replace-${plugin.key}")) { Text("Use the app's copy") }
            Button(onClick = { if (button.act == null) { vm.reconnectServer(server.id); checks.check(server.id) } else asking = button.act },
                enabled = button.enabled && setup?.actionable != false,
                modifier = Modifier.testTag("plugin-button-${plugin.key}").semantics { contentDescription = "${button.label}: ${plugin.label} on ${server.label}" }) { Text(button.label) }
            if (state is PluginState.Installed && state.own == null && plugin != AppPlugin.BOARD && work?.running != true && !(plugin.host == PluginHost.HERMES && !state.enabled))
                TextButton(onClick = { asking = PluginAct.REMOVE }, modifier = Modifier.testTag("plugin-remove-${plugin.key}")
                    .semantics { contentDescription = "Remove: ${plugin.label} on ${server.label}" }) { Text("Remove") }
        }
    }
    if (askingSettings) PluginConfirm("Turn on its settings", "Turn on", turnsOn(plugin, server.label).orEmpty(),
        onConfirm = { askingSettings = false; checks.turn(server.id, plugin, true) }, onDismiss = { askingSettings = false })
    asking?.let { act ->
        if (plugin == AppPlugin.BOARD && act != PluginAct.UPDATE) { if (setup != null) PluginConfirm(setup.kind.action ?: act.label, act.label, boardSetupConfirmation(setup.kind, server.label, server.user),
            onConfirm = { asking = null; vm.confirmBoardSetup(setup) }, onDismiss = { asking = null }) }
        else PluginConfirm("${act.label}: ${plugin.label}", act.label, pluginConfirmation(plugin, act, state, server.label, server.user, checks.bundled(plugin)),
            onConfirm = { asking = null; checks.run(server.id, plugin, act) }, onDismiss = { asking = null })
    }
}

/** Under a setting: [plugin] is not on [server], and the way to the list that installs it. Nothing while that is not known. */
@Composable
internal fun PluginMissing(vm: AppViewModel, server: Server, plugin: AppPlugin, toPlugins: () -> Unit) {
    val state = vm.pluginChecks.state(server.id, plugin) as? PluginState.Absent ?: return
    Text("The ${plugin.label} plugin is not on ${server.label}." + (state.missing?.let { " $it" } ?: ""), color = Palette.Muted, fontSize = 13.sp,
        modifier = Modifier.testTag("plugin-missing-${plugin.key}-${server.id}"))
    TextButton(onClick = { vm.pluginChecks.chosen = server.id; toPlugins() }, modifier = Modifier.testTag("plugin-missing-open-${plugin.key}-${server.id}")) { Text("Open Plugins") }
}

/** The one question before a plugin is changed: all of what will run. */
@Composable
internal fun PluginConfirm(title: String, button: String, text: String, onConfirm: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text, modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).testTag("plugin-confirm-text")) },
    confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.testTag("plugin-confirm")) { Text(button) } },
    dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("plugin-cancel")) { Text("Cancel") } },
)
