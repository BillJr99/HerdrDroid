package com.billmongan.herdrdroid.ui

import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.board.boardSetupConfirmation
import com.billmongan.herdrdroid.discoverBoard
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.NeedsStep
import com.billmongan.herdrdroid.plugins.PluginAct
import com.billmongan.herdrdroid.plugins.PluginClash
import com.billmongan.herdrdroid.plugins.PluginHost
import com.billmongan.herdrdroid.plugins.PluginSetting
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.PluginWork
import com.billmongan.herdrdroid.plugins.needsConfirmation
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.plugins.pluginConfirmation
import com.billmongan.herdrdroid.store.Server

/** The one button of a plugin's row. [act] null and [enabled]: look again. */
internal data class PluginButton(val label: String, val enabled: Boolean, val act: PluginAct? = null)

/** The app may put its own copy in place of this one: never into a Hermes folder that is a link. */
private fun replaceable(plugin: AppPlugin, s: PluginState.Installed) = s.newer != null && (s.own == null || plugin.host == PluginHost.HERDR)

internal fun pluginButton(plugin: AppPlugin, state: PluginState, work: PluginWork?): PluginButton = when {
    work?.running == true -> PluginButton("Working…", false)
    state is PluginState.Unknown -> PluginButton("Retry", true)
    state is PluginState.Absent -> PluginButton("Install", state.missing == null || state.lacks.isNotEmpty(), PluginAct.INSTALL)
    state is PluginState.Installed && !state.changed && replaceable(plugin, state) -> PluginButton("Update", true, PluginAct.UPDATE)
    state is PluginState.Installed && !state.enabled -> PluginButton("Turn on", true, PluginAct.ENABLE)
    state is PluginState.Installed -> PluginButton("Installed", false)
    else -> PluginButton("Checking…", false)
}

/** What the check found, in words. [known]: whether the plugin was there when the server last answered. */
internal fun pluginStateText(plugin: AppPlugin, state: PluginState, known: Boolean? = null): String = when (state) {
    PluginState.Checking -> if (known == true) "It was there at the last look." else "Looking on the server."
    is PluginState.Unknown -> listOfNotNull("Could not check. ${state.why}", when (known) { true -> "It was there at the last look."; false -> "It was not there at the last look."; null -> null }).joinToString(" ")
    is PluginState.Absent -> state.missing?.let { if (state.lacks.isEmpty()) it else "$it Tap Install to add it." } ?: listOfNotNull("Not installed.", state.less).joinToString(" ")
    is PluginState.Installed -> if (state.theirs && state.newer != null) "Update available: this server has an older code tool." else if (state.theirs) "Installed. This server has its own copy; the app leaves it as it is." else listOfNotNull(
        "Installed, changed on this server.".takeIf { state.changed },
        (state.version?.let { "Version $it" } ?: "Installed") + (if (state.enabled) "." else ", turned off."),
        state.newer?.let { if (it == state.version && !state.changed) "This app has a newer copy of it." else "This app has version $it." },
        state.own?.let { "It is your own copy, in $it." + if (state.newer != null && !replaceable(plugin, state)) " Update that folder yourself." else "" },
        state.less,
    ).joinToString(" ")
}

/** What a server's row says while the app can't look at it. [known] as in [pluginStateText]. */
internal fun awayText(signIn: Boolean, known: Boolean?): String = (if (signIn) "Sign in needed." else "Not connected.") +
    when (known) { true -> " It was there at the last look."; false -> " It was not there at the last look."; null -> "" }

/**
 * 2.2.33: every plugin of this app, with the plugin's own settings for the servers that have it. 2.3.2: under each one, a
 * row for every server with what that server has and its button. Each server is looked at by itself, so a slow one holds
 * up only its own rows. What shows of those stays as it was when the page opened: a look that
 * ends meanwhile adds only what was never known, and the user's own install or removal changes them at once.
 */
@Composable
internal fun PluginsSettings(vm: AppViewModel) {
    val checks = vm.pluginChecks
    if (vm.servers.isEmpty()) { Text("Add a server first.", color = Palette.Muted, fontSize = 13.sp); return }
    vm.servers.forEach { s -> key(s.id) { LaunchedEffect(vm.serverLive(s.id)) { checks.onOpen(s.id); vm.discoverBoard(s.id) } } }
    val opened = remember { vm.servers.flatMap { s -> AppPlugin.entries.map { p -> (s.id to p) to Triple(checks.known(s.id, p), checks.has(s.id, p), checks.work(s.id, p)) } }.toMap() }
    fun shows(id: String, p: AppPlugin): Boolean {
        // A fresh answer that the plugin is gone hides its settings, though their values stay.
        if (checks.known(id, p) == false) return false
        val (known, had, before) = opened[id to p] ?: Triple(null, false, null)
        val work = checks.work(id, p)
        if (work != null && work !== before && !work.running && !work.failed) return checks.has(id, p)
        return had || known == null && checks.has(id, p)
    }
    Text("Small programs that run on a server and add to the app. The app brings them along; nothing is installed until you say so.", color = Palette.Muted, fontSize = 13.sp)
    AppPlugin.entries.forEach { p -> key(p) { PluginBlock(vm, p, vm.servers.filter { shows(it.id, p) }) } }
}

/** One line that shows the choice and opens the others; [choices] are id and text. */
@Composable
internal fun ChoiceMenu(text: String, description: String, tag: String, choices: List<Pair<String, String>>, enabled: Boolean = true, onChoice: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        Surface(color = Palette.Card, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, Palette.Line),
            modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.DropdownList) { open = true }.testTag(tag)) {
            Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(text, color = if (enabled) Palette.Ink else Palette.Muted, fontSize = 15.sp, modifier = Modifier.weight(1f))
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = description, tint = Palette.Muted)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { (id, label) -> key(id) {
                DropdownMenuItem(text = { Text(label) }, onClick = { open = false; onChoice(id) }, modifier = Modifier.testTag("$tag-$id"))
            } }
        }
    }
}

/** One plugin: what it is, a row for each server, and its settings. */
@Composable
private fun PluginBlock(vm: AppViewModel, plugin: AppPlugin, having: List<Server>) {
    val checks = vm.pluginChecks
    var showSaves by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("plugin-${plugin.key}"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(plugin.label, color = Palette.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
        checks.bundled(plugin)?.let { Text("Version $it in this app.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("plugin-version-${plugin.key}")) }
        Text(plugin.does, color = Palette.Ink, fontSize = 14.sp)
        // What is missing is said in the row of the server that lacks it.
        if (!checks.needsMet(plugin)) Text("Works with: ${plugin.needsText}.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("plugin-works-with-${plugin.key}"))
        Text("In the app: ${plugin.shows}." + if (plugin.settings.isEmpty() && plugin != AppPlugin.APPROVAL_CODE) " It has no settings." else "", color = Palette.Muted, fontSize = 13.sp)
        checks.partialWarning(plugin)?.let { w ->
            Text("On ${w.on.joinToString(", ")} but not on ${w.missing.joinToString(", ")}.", color = Palette.OrangeInk, fontSize = 13.sp,
                modifier = Modifier.testTag("plugin-partial-${plugin.key}"))
            TextButton(onClick = { checks.dismissPartial(plugin) }, modifier = Modifier.testTag("plugin-partial-dismiss-${plugin.key}")) { Text("Dismiss") }
        }
        vm.servers.forEach { s -> key(s.id) { ServerPlugin(vm, s, plugin) } }
        TextButton(onClick = { showSaves = !showSaves }, modifier = Modifier.testTag("plugin-saves-${plugin.key}")) { Text("What this saves on the server") }
        if (showSaves) {
            if (plugin.leaves.isEmpty()) Text("Nothing beyond its own files.", color = Palette.Muted, fontSize = 13.sp)
            else plugin.leaves.forEach { leaf ->
                Text("~/$leaf", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("plugin-saves-path-${plugin.key}"))
            }
        }
        if (having.isNotEmpty()) plugin.settings.filter { it.perServer }.forEach { s -> key(s) {
            Column(Modifier.testTag("plugin-setting-${s.name}"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (s) {
                    PluginSetting.APPROVAL_NOTICE -> ApprovalNoticeSettings(vm, having)
                    PluginSetting.COORDINATOR_ADVICE -> CoordinatorAdviceSettings(vm, having)
                    PluginSetting.MESSAGE_PAUSE -> MessagePauseSettings(vm)
                }
            }
        } }
        if (plugin == AppPlugin.APPROVAL_CODE) ApprovalCodeSettings(vm, having)
        // The message pause shows once: when a server has the plugin, so it can be started here, and always while on.
        // has() covers the on case and the fresh answer, which the snapshot in having() may not have seen yet.
        if (plugin.settings.any { !it.perServer } && (having.isNotEmpty() || vm.servers.any { checks.has(it.id, plugin) })) {
            Column(Modifier.testTag("plugin-setting-MESSAGE_PAUSE"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MessagePauseSettings(vm)
            }
        }
    }
}

/** What [server] has of [plugin], with the buttons that change it there. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServerPlugin(vm: AppViewModel, server: Server, plugin: AppPlugin) {
    val checks = vm.pluginChecks
    val row = "${plugin.key}-${server.id}"
    val state = checks.state(server.id, plugin)
    // The Board's first setup looks for an existing board, so it stays the Board's own.
    val status = if (plugin == AppPlugin.BOARD) vm.boardSetupStatus[server.id] else null
    val work = status?.takeIf { it.running }?.let { PluginWork(it.message, running = true) } ?: checks.work(server.id, plugin) ?: status?.let { PluginWork(it.message) }
    val away = !vm.serverLive(server.id) && work?.running != true
    val signIn = away && !vm.canSignInSilently(server)
    val button = if (signIn) PluginButton("Sign in", true) else if (away) PluginButton("Retry", true) else pluginButton(plugin, state, work)
    val setup = if (plugin == AppPlugin.BOARD && button.enabled && (button.act == PluginAct.INSTALL || button.act == PluginAct.ENABLE)) vm.boardSetupRow(server) else null
    var asking by remember { mutableStateOf<PluginAct?>(null) }
    var askingLeftovers by remember { mutableStateOf(false) }
    var wasRunning by remember { mutableStateOf(false) }
    LaunchedEffect(status?.running) { if (status?.running == true) wasRunning = true else if (wasRunning) { wasRunning = false; checks.check(server.id) } }
    // After this page's own remove finishes, offer the leftover paths once. Read straight
    // off the work so no effect can miss it: any other work replaces it and hides the offer.
    val justRemoved = work != null && !work.running && !work.failed && work.text.startsWith("Removed.") &&
        !work.text.startsWith("Removed leftovers")
    Column(Modifier.fillMaxWidth().padding(top = 4.dp).testTag("plugin-row-$row")) {
        Text(server.label, color = Palette.Ink, fontSize = 15.sp)
        val known = checks.known(server.id, plugin)
        val previous = checks.previous(server.id, plugin)
        Text(when {
                away -> awayText(signIn, known)
                setup != null && !setup.actionable -> setup.kind.label
                previous != null -> "Checking. Last result: " + pluginStateText(plugin, previous)
                else -> pluginStateText(plugin, state, known)
            },
            color = if (away || state is PluginState.Unknown) Palette.OrangeInk else Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("plugin-state-$row"))
        work?.let { Text(it.text, color = if (it.failed) Palette.Red else Palette.Blue, fontSize = 13.sp, modifier = Modifier.polite().testTag("plugin-work-$row")) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!away && state is PluginState.Installed && state.changed && replaceable(plugin, state) && work?.running != true) TextButton(onClick = { asking = PluginAct.UPDATE },
                modifier = Modifier.testTag("plugin-replace-$row")) { Text("Use the app's copy") }
            Button(onClick = { if (signIn) vm.openServers() else if (button.act == null) { vm.reconnectServer(server.id); checks.check(server.id) }
                    else if (button.act == PluginAct.INSTALL && (state as? PluginState.Absent)?.missing != null) checks.askNeeds(server.id, plugin) else asking = button.act },
                enabled = button.enabled && setup?.actionable != false,
                modifier = Modifier.testTag("plugin-button-$row").semantics { contentDescription = "${button.label}: ${plugin.label} on ${server.label}" }) { Text(button.label) }
            if (!away && state is PluginState.Installed && state.own == null && !state.theirs && plugin != AppPlugin.BOARD && work?.running != true && !(plugin.host == PluginHost.HERMES && !state.enabled))
                TextButton(onClick = { asking = PluginAct.REMOVE }, modifier = Modifier.testTag("plugin-remove-$row")
                    .semantics { contentDescription = "Remove: ${plugin.label} on ${server.label}" }) { Text("Remove") }
            if (justRemoved && state is PluginState.Absent && plugin.leaves.isNotEmpty() && work?.running != true)
                TextButton(onClick = { askingLeftovers = true }, modifier = Modifier.testTag("plugin-leftovers-$row")
                    .semantics { contentDescription = "Remove leftovers: ${plugin.label} on ${server.label}" }) { Text("Remove leftovers…") }
        }
    }
    if (askingLeftovers) PluginConfirm("Remove leftovers: ${plugin.label} on ${server.label}", "Remove leftovers",
        "This deletes only these files and folders on ${server.label}:\n" +
            plugin.leaves.joinToString("\n") { "~/${it}" } +
            "\nIf one of them is a link, the app leaves it alone and tells you. Afterwards it checks what is left.",
        onConfirm = { askingLeftovers = false; checks.leftovers(server.id, plugin) },
        onDismiss = { askingLeftovers = false })
    work?.asks?.takeIf { it.isNotEmpty() }?.let { asks ->
        AlertDialog(
            onDismissRequest = { checks.keepMine(server.id, plugin) },
            title = { Text("Already on ${server.label}") },
            text = { Text(clashText(asks), modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).testTag("plugin-clash-text")) },
            confirmButton = { TextButton(onClick = { checks.run(server.id, plugin, work.act, agreed = asks.map { it.id }.toSet()) }, modifier = Modifier.testTag("plugin-clash-replace")) { Text("Replace") } },
            dismissButton = { Button(onClick = { checks.keepMine(server.id, plugin) }, modifier = Modifier.testTag("plugin-clash-keep")) { Text("Keep mine") } },
        )
    }
    when (val step = checks.needsStep(server.id, plugin)) {
        null -> {}
        NeedsStep.Ready -> LaunchedEffect(Unit) { checks.closeNeeds(server.id, plugin); asking = PluginAct.INSTALL }
        is NeedsStep.Ask -> PluginConfirm("Install on ${server.label}: ${step.plan.packages.joinToString(" and ")}", "Install",
            needsConfirmation(plugin.label, step.plan, server.label, if (step.board != null) boardSetupConfirmation(step.board, server.label, server.user)
                else pluginConfirmation(plugin, PluginAct.INSTALL, state, server.label, server.user, checks.bundled(plugin))),
            onConfirm = { checks.installNeeds(server.id, plugin) }, onDismiss = { checks.closeNeeds(server.id, plugin) }, dismiss = "Not now")
        is NeedsStep.ByHand -> NeedsByHand(plugin.label, step, onCheck = { checks.askNeeds(server.id, plugin) }, onDismiss = { checks.closeNeeds(server.id, plugin) })
    }
    asking?.let { act ->
        if (plugin == AppPlugin.BOARD && act != PluginAct.UPDATE) { if (setup != null) PluginConfirm(setup.kind.action ?: act.label, act.label, boardSetupConfirmation(setup.kind, server.label, server.user),
            onConfirm = { asking = null; vm.confirmBoardSetup(setup) }, onDismiss = { asking = null }) }
        else PluginConfirm("${act.label}: ${plugin.label}", act.label, pluginConfirmation(plugin, act, state, server.label, server.user, checks.bundled(plugin)),
            onConfirm = { asking = null; checks.run(server.id, plugin, act) }, onDismiss = { asking = null })
    }
}

/** What the app can't install itself, with the command for it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NeedsByHand(label: String, step: NeedsStep.ByHand, onCheck: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Needed for $label") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(step.why, modifier = Modifier.testTag("plugin-needs-why"))
                step.command?.let { command ->
                    Text(command, fontFamily = FontFamily.Monospace, fontSize = 14.sp, modifier = Modifier.testTag("plugin-needs-command"))
                    TextButton(onClick = {
                        runCatching { context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Command", command)) }
                    }, modifier = Modifier.testTag("plugin-needs-copy")) { Text("Copy") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onCheck, modifier = Modifier.testTag("plugin-needs-check")) { Text("Check again") } },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("plugin-needs-close")) { Text("Not now") } },
    )
}

/** What is in the way of an install, and what would take its place. */
internal fun clashText(asks: List<PluginClash>): String = "Nothing was changed yet.\n\n" +
    asks.joinToString("\n\n") { "${it.what}. Replace puts in its place: ${it.becomes}." } +
    (if (asks.any { it.file != null }) "\n\nReplace first keeps your files in a folder beside them, named backup and the date, and tells you where." else "") +
    "\n\nKeep mine leaves all of it as it is."

/** The one question before a plugin is changed: all of what will run. */
@Composable
internal fun PluginConfirm(title: String, button: String, text: String, onConfirm: () -> Unit, onDismiss: () -> Unit, dismiss: String = "Cancel") = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text, modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).testTag("plugin-confirm-text")) },
    confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.testTag("plugin-confirm")) { Text(button) } },
    dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("plugin-cancel")) { Text(dismiss) } },
)
