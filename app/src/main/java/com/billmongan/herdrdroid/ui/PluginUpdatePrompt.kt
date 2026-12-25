package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.SendAnyway
import com.billmongan.herdrdroid.plugins.PluginHost
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.plugins.OLDER_STAYS
import com.billmongan.herdrdroid.plugins.updateLine

/** Whether a question or an approval is on screen: nothing comes up over one. */
private fun AppViewModel.showsCard(): Boolean = when (val s = screen) {
    is Screen.Questions -> openQuestionCount() > 0
    is Screen.Agent -> waitingSheet || hermesPromptCards.isNotEmpty() || pane(s.paneId)?.let { chatOwn(it, null) }?.let { waitingCount(it) < openQuestionCount() } == true
    else -> false
}

/** 2.3.2: one question about all plugins that are older on a server than in this app. Shown only while the app is unlocked. */
@Composable
internal fun PluginUpdatePrompt(vm: AppViewModel) {
    val checks = vm.pluginChecks
    val updates = checks.updates
    vm.servers.forEach { s -> key(s.id) {
        val live = vm.serverLive(s.id)
        LaunchedEffect(live) { if (live) updates.look(s.id) }
    } }
    val offer = updates.offer
    if (offer.isEmpty() || vm.locked || vm.starting || vm.updates.dialog != null || SendAnyway.ask?.valid() == true ||
        vm.screen is Screen.Plugins || vm.showsCard()) return
    AlertDialog(
        // A tap beside it is no answer.
        onDismissRequest = {},
        modifier = Modifier.testTag("plugin-updates"),
        title = { Text("Plugin updates") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("This app has newer versions of these plugins:")
                offer.forEach { u ->
                    val state = checks.state(u.server, u.plugin) as? PluginState.Installed ?: return@forEach
                    Text(updateLine(u.plugin, vm.servers.first { it.id == u.server }.label, state), modifier = Modifier.testTag("plugin-update-${u.plugin.key}-${u.server}"))
                }
                Text("An update replaces only the app's own files. If you changed one of them, the Plugins screen asks first.")
                if (offer.any { (checks.state(it.server, it.plugin) as? PluginState.Installed)?.theirs == true }) Text(OLDER_STAYS, modifier = Modifier.testTag("plugin-updates-older"))
                if (offer.any { it.plugin.host == PluginHost.HERMES }) Text("Hermes loads its plugin at its next restart.")
            }
        },
        confirmButton = { TextButton(onClick = { updates.updateAll(offer) }, modifier = Modifier.testTag("plugin-updates-all")) { Text("Update all") } },
        dismissButton = {
            Row {
                TextButton(onClick = updates::notNow, modifier = Modifier.testTag("plugin-updates-not-now")) { Text("Not now") }
                TextButton(onClick = updates::choose, modifier = Modifier.testTag("plugin-updates-choose")) { Text("Choose") }
            }
        },
    )
}
