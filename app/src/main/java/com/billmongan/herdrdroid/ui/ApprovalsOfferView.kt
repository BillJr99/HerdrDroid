package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginAct
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.plugins.pluginConfirmation

/** For a server with a queue and no Approvals plugin: one tap shows what would run, a second one installs it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ApprovalsOffer(vm: AppViewModel) {
    val plugin = AppPlugin.APPROVALS
    val checks = vm.pluginChecks
    val batch = vm.waiting.batch
    val queues = vm.servers.filter { vm.waiting.fresh(it.id) }
    val ids = queues.map { it.id }
    LaunchedEffect(ids) { ids.filter { checks.state(it, plugin) == PluginState.Checking }.forEach { checks.check(it) } }
    var installing by remember { mutableStateOf<String?>(null) }
    val offers = batch.offers()
    queues.forEach { s -> key(s.id) {
        val work = checks.work(s.id, plugin)
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            if (s in offers) {
                Text("${s.label} has an approval queue but not the Approvals plugin, which tells the app at once when a request comes.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("ask-offer"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { installing = s.id }, enabled = work?.running != true, modifier = Modifier.testTag("ask-offer-install")) { Text("Install") }
                    TextButton(onClick = { batch.decline(s.id) }, modifier = Modifier.testTag("ask-offer-no")) { Text("Not now") }
                }
            }
            if (work != null && (work.running || work.failed)) Text("Approvals plugin: ${work.text}", color = if (work.failed) Palette.Red else Palette.Blue, fontSize = 13.sp, modifier = Modifier.polite().testTag("ask-offer-work"))
        }
        if (installing == s.id) PluginConfirm(vm.pluginChecks.turns, "Install: ${plugin.label}", "Install",
            pluginConfirmation(plugin, PluginAct.INSTALL, checks.state(s.id, plugin), s.label, s.user, checks.bundled(plugin)),
            onConfirm = { installing = null; checks.run(s.id, plugin, PluginAct.INSTALL) }, onDismiss = { installing = null })
    } }
}
