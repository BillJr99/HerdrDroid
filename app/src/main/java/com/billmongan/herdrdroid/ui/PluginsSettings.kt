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
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.changePrivatePane
import com.billmongan.herdrdroid.privateMarks
import com.billmongan.herdrdroid.matches
import com.billmongan.herdrdroid.readPrivateMarks
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.board.boardSetupConfirmation
import com.billmongan.herdrdroid.discoverBoard
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.NeedsStep
import com.billmongan.herdrdroid.plugins.PluginAct
import com.billmongan.herdrdroid.plugins.PluginClash
import com.billmongan.herdrdroid.plugins.PluginHost
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.PluginWork
import com.billmongan.herdrdroid.plugins.PluginChecks
import com.billmongan.herdrdroid.plugins.needsConfirmation
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.plugins.pluginConfirmation
import com.billmongan.herdrdroid.store.Server

/** The one button of a plugin's row. [act] null and [enabled]: look again. */
internal data class PluginButton(val label: String, val enabled: Boolean, val act: PluginAct? = null)

/** The app may put its own copy in place of this one: never into a Hermes folder that is a link. */
private fun replaceable(s: PluginState.Installed) = s.newer != null && s.own == null && !s.theirs

/** The Update button, with the versions: "Update from 1.0.0 to 1.2.1", or "Update" when one is not known. */
internal fun updateButton(state: PluginState.Installed): String =
    if (state.version != null && state.newer != null) "Update from ${state.version} to ${state.newer}" else "Update"

internal fun pluginButton(plugin: AppPlugin, state: PluginState, work: PluginWork?): PluginButton = when {
    work?.running == true -> PluginButton("Working…", false)
    state is PluginState.Unknown -> PluginButton("Retry", true)
    state is PluginState.Absent -> PluginButton("Install", state.missing == null || state.lacks.isNotEmpty(), PluginAct.INSTALL)
    state is PluginState.Installed && state.serverOwn -> PluginButton("Installed", false)
    state is PluginState.Installed && (work?.retrySetup == true || state.theirs || state.own != null) -> PluginButton("Install", true, PluginAct.INSTALL)
    state is PluginState.Installed && !state.changed && replaceable(state) -> PluginButton(updateButton(state), true, PluginAct.UPDATE)
    state is PluginState.Installed && !state.enabled -> PluginButton("Turn on", true, PluginAct.ENABLE)
    state is PluginState.Installed -> PluginButton("Installed", false)
    else -> PluginButton("Checking…", false)
}

/** What the check found, in words. [known]: whether the plugin was there when the server last answered. */
internal fun pluginStateText(plugin: AppPlugin, state: PluginState, known: Boolean? = null): String = when (state) {
    PluginState.Checking -> if (known == true) "It was there at the last look." else "Looking on the server."
    is PluginState.Unknown -> listOfNotNull("Could not check. ${state.why}", when (known) { true -> "It was there at the last look."; false -> "It was not there at the last look."; null -> null }).joinToString(" ")
    is PluginState.Absent -> state.missing?.let { if (state.lacks.isEmpty()) it else "$it Tap Install to add it." } ?: listOfNotNull("Not installed.", state.less).joinToString(" ")
    is PluginState.Installed -> if (state.serverOwn) when (plugin) {
        AppPlugin.APPROVAL_CODE -> "Used by this server's own approval tool."
        else -> "This server uses its own approval tool."
    } else if (state.theirs) "Installed outside the app. Tap Install to use the app's copy." else listOfNotNull(
        "Installed, changed on this server.".takeIf { state.changed },
        (state.version?.let { "Version $it" } ?: "Installed") + (if (state.enabled) "." else ", turned off."),
        state.newer?.let { if (it == state.version && !state.changed) "This app has a newer copy of it." else "This app has version $it." },
        state.own?.let { "It is your own copy, in $it. Tap Install to use the app's copy." },
        state.less,
    ).joinToString(" ")
}

/** What a server's row says while the app can't look at it. [known] as in [pluginStateText]. */
internal fun awayText(signIn: Boolean, known: Boolean?): String = (if (signIn) "Sign in needed." else "Not connected.") +
    when (known) { true -> " It was there at the last look."; false -> " It was not there at the last look."; null -> "" }

/**
 * 2.3.6: the short list of the Plugins screen. Every plugin, folded to its name, one sentence and how it stands;
 * a tap opens its own page. No plugin's settings are here.
 */
@Composable
internal fun PluginsSettings(vm: AppViewModel) {
    val checks = vm.pluginChecks
    if (vm.servers.isEmpty()) { Text("Add a server first.", color = Palette.Muted, fontSize = 13.sp); return }
    vm.servers.forEach { s -> key(s.id) { LaunchedEffect(vm.serverLive(s.id)) { checks.onOpen(s.id); vm.discoverBoard(s.id) } } }
    Text("Small programs that run on a server and add to the app. The app brings them along; nothing is installed until you say so. Choose Settings to configure or remove a plugin.", color = Palette.Muted, fontSize = 13.sp)
    AppPlugin.entries.forEach { p -> key(p) { PluginRow(vm, p) } }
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

/** How a plugin stands on one server, in a word or two; the reason is in the row under it. */
internal fun pluginStatus(state: PluginState, away: Boolean, work: PluginWork? = null): String = when {
    work?.running == true -> "Working…"
    away -> "Not connected"
    work?.asks?.isNotEmpty() == true || work?.failed == true -> "Needs you"
    state is PluginState.Checking -> "Checking…"
    state is PluginState.Unknown -> "Could not check"
    state is PluginState.Absent -> "Not installed"
    state is PluginState.Installed && state.newer != null -> "Update available"
    state is PluginState.Installed && !state.enabled -> "Turned off"
    else -> "Up to date"
}

/**
 * The same for all servers together, by name. A server that is away says nothing here: the check above the list names it.
 * One word when they agree, the server's name when one differs, else how many of each.
 */
internal fun pluginStands(all: List<Pair<String, String>>): String {
    val each = all.filter { it.second != "Not connected" }.ifEmpty { return "Not connected" }
    val odd = each.filter { it.second != "Up to date" }
    if (odd.isEmpty()) return "Installed"
    if (each.size == 1) return odd[0].second
    odd.singleOrNull()?.let { (server, status) -> return if (status == "Not installed") "Not on $server" else "$status on $server" }
    val words = each.map { it.second }
    return words.distinct().singleOrNull() ?: words.groupingBy { it }.eachCount().entries.joinToString(" · ") { "${it.value} ${it.key.replaceFirstChar(Char::lowercase)}" }
}

/** 2.3.6: whether the plugin's settings show for [id]. The plugin's own page uses this for its list of servers. */
internal fun PluginChecks.shows(id: String, p: AppPlugin): Boolean = known(id, p) ?: has(id, p)

/**
 * 2.3.6: the short row of the Plugins screen: the name, one sentence, how it stands and each server's state. A tap
 * opens the plugin's own page ([Screen.Plugin]). Server actions use the same confirmations on both screens.
 */
@Composable
private fun PluginRow(vm: AppViewModel, plugin: AppPlugin) {
    val checks = vm.pluginChecks
    // 2.3.6 fix round 3 (L3): the list is where the user first looks, so a recommendations worker
    // that is on but not running is flagged here too, not only on the plugin's own page.
    val adviceDown = plugin == AppPlugin.ADVICE && vm.servers.any { s ->
        (checks.state(s.id, plugin) as? PluginState.Installed)?.enabled == true &&
            checks.recommendations.problem(s.id)?.takeIf { !it.startsWith("Can't check") } != null
    }
    val alert = vm.servers.any { checks.needsYou(it.id, plugin) } || adviceDown
    Surface(color = Palette.Card, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, Palette.Line),
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { vm.openPlugin(plugin) }
                .testTag("plugin-row-${plugin.key}"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(plugin.label, color = Palette.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                Text(plugin.does, color = Palette.Muted, fontSize = 13.sp)
                Text(pluginStands(vm.servers.map { it.label to pluginStatus(checks.state(it.id, plugin), !vm.serverLive(it.id), checks.work(it.id, plugin)) }) +
                    if (adviceDown) " · On, but not running" else "",
                    color = if (alert) Palette.OrangeInk else Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("plugin-stands-${plugin.key}"))
            }
            vm.servers.forEach { s -> key(s.id) {
                ServerPlugin(vm, s, plugin, compact = true)
            } }
            PluginSettingsButton(vm, plugin, "Settings")
        }
    }
}

/**
 * 2.3.6: which panes this server keeps private, on the Coordinator recommendations page. The server's own pane setup
 * file is the source; the switches below call the plugin's private-set and the page reads private-get.
 */
@Composable
internal fun PrivatePanesSettings(vm: AppViewModel, server: Server) {
    Text("Private panes", color = Palette.Ink, fontSize = 16.sp)
    PrivatePanesServer(vm, server)
    SettingNote("Questions from private panes are never sent to the coordinator. With none marked, all panes are public.")
}

@Composable
private fun PrivatePanesServer(vm: AppViewModel, server: Server) {
    val live = vm.serverLive(server.id)
    val id = server.id
    var marks by remember(id) { mutableStateOf(vm.privateMarks(id)) }
    var busy by remember(id) { mutableStateOf(true) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    var retry by remember(id) { mutableStateOf(0) }
    LaunchedEffect(id, live, retry) {
        if (live) {
            busy = true
            error = if (vm.readPrivateMarks(id)) null else "Could not read private panes. Check the setup file and the plugin version."
            marks = vm.privateMarks(id)
            busy = false
        }
    }
    fun change(name: String?, pane: String?, on: Boolean) {
        busy = true
        vm.viewModelScope.launch {
            error = if (vm.changePrivatePane(id, name, pane, on)) null else "Could not save every change. Check the name and file permissions."
            marks = vm.privateMarks(id)
            busy = false
        }
    }
    if (!live) SettingNote("Not connected, so the server's list cannot be read.")
    if (live && (busy || marks.unreadable)) SettingNote("Checking which panes are private.")
    error?.let {
        SettingNote(it)
        TextButton(enabled = live && !busy, onClick = { retry++ }) { Text("Try again") }
    }
    val enabled = live && !busy && !marks.unreadable && marks.known
    val panes = vm.sessions().filter { it.server.id == id }.map { it.pane }.filter { !it.isProbe }
    val names = panes.associateWith {
        if (com.billmongan.herdrdroid.herdr.HermesTelegramScreen.identified(it)) "hermes"
        else it.serverTabLabel ?: it.tabLabel.ifBlank { it.agent.orEmpty() }
    }
    for ((pane, name) in names) {
        val covered = marks.names.firstOrNull { mark ->
            !mark.equals(name, true) && (name.startsWith("$mark-", true) || pane.agent.equals(mark, true))
        }
        val label = if (com.billmongan.herdrdroid.herdr.HermesTelegramScreen.identified(pane)) "Hermes Telegram" else name
        SettingSwitch(label.ifBlank { pane.id }, marks.matches(pane), tag = "private-pane-${pane.id}",
            enabled = enabled && covered == null, note = covered?.let { "$it also covers $name." }) { want ->
            change(name.takeIf { it.isNotBlank() && (want || it in marks.names) }, pane.id, want)
        }
    }
    for (name in marks.names - names.values.toSet())
        SettingSwitch(name, true, enabled = enabled) { change(name, null, false) }
    for (pane in marks.panes - panes.map { it.id }.toSet())
        SettingSwitch(pane, true, enabled = enabled) { change(null, pane, false) }
    var add by remember(id) { mutableStateOf("") }
    OutlinedTextField(add, { add = it }, singleLine = true, label = { Text("Add a name") },
        modifier = Modifier.fillMaxWidth().testTag("private-pane-add-$id"))
    TextButton(enabled = enabled && add.isNotBlank(), onClick = {
        change(add.trim(), null, true)
        add = ""
    }, modifier = Modifier.testTag("private-pane-add-go-$id")) { Text("Mark that name private") }
    if (marks.known && !marks.unreadable && marks.names.isEmpty() && marks.panes.isEmpty()) SettingNote("None")
    else if (marks.names.isNotEmpty() || marks.panes.isNotEmpty())
        SettingNote("Marked: " + (marks.names + marks.panes).sorted().joinToString(", "))
    SettingNote("Marking an agent also prevents temporary panes from opening for that agent.")
}

@Composable
internal fun PluginSettingsButton(vm: AppViewModel, plugin: AppPlugin, label: String = "Plugin settings") {
    androidx.compose.material3.OutlinedButton(onClick = { vm.openPlugin(plugin) },
        modifier = Modifier.testTag("plugin-open-" + plugin.key).semantics { contentDescription = plugin.label + " settings" }) {
        Text(label)
    }
}

@Composable
internal fun PluginDetails(vm: AppViewModel, plugin: AppPlugin, servers: List<Server>) {
    val checks = vm.pluginChecks
    SectionHead("Plugin details")
    Text("In the app: ${plugin.shows}.", color = Palette.Muted, fontSize = 13.sp)
    checks.bundled(plugin)?.let { Text("Version $it in this app.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("plugin-version-${plugin.key}")) }
    if (!checks.needsMet(plugin)) Text("Works with: ${plugin.needsText}.", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("plugin-works-with-${plugin.key}"))
    Text("What this saves on the server:" + if (plugin.leaves.isEmpty()) " nothing beyond its own files." else "", color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("plugin-saves-${plugin.key}"))
    plugin.leaves.forEach { leaf ->
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Text("~/$leaf", color = Palette.Muted, fontSize = 13.sp,
                modifier = Modifier.testTag("plugin-saves-path-${plugin.key}"))
        }
    }
    servers.forEach { s -> key(s.id) { RemovePlugin(vm, s, plugin) } }
}

internal fun removalReason(plugin: AppPlugin, state: PluginState, connected: Boolean, busy: Boolean): String? = when {
    !connected -> "Connect to check whether the app can remove this plugin."
    state !is PluginState.Installed -> "Removal needs a current installation check."
    state.serverOwn || state.theirs || state.own != null -> "The app can only remove copies it installed."
    plugin == AppPlugin.BOARD -> "The app does not remove Board."
    busy -> "Wait for the current operation to finish."
    plugin.host == PluginHost.HERMES && !state.enabled -> "Turn on the Hermes plugin before removing it."
    else -> null
}

/** Taking [plugin] off [server], where the app may do that. */
@Composable
private fun RemovePlugin(vm: AppViewModel, server: Server, plugin: AppPlugin, compact: Boolean = false) {
    val checks = vm.pluginChecks
    val state = checks.state(server.id, plugin)
    if (state is PluginState.Absent || state !is PluginState.Installed && checks.known(server.id, plugin) != true) return
    val reason = removalReason(plugin, state, vm.serverLive(server.id), checks.work(server.id, plugin)?.running == true)
    if (reason != null) {
        Text(if (compact) reason else server.label + " · " + reason, color = Palette.Muted, fontSize = 13.sp,
            modifier = Modifier.testTag("plugin-kept-" + plugin.key + "-" + server.id))
        return
    }
    var asking by remember(server, plugin, state) { mutableStateOf(false) }
    TextButton(onClick = { asking = true }, modifier = Modifier.testTag("plugin-remove-${plugin.key}-${server.id}")
            .semantics { contentDescription = "Remove: ${plugin.label} on ${server.label}" }) { Text(if (compact) "Uninstall" else "Remove from ${server.label}") }
    if (asking) PluginConfirm(checks.turns, "${PluginAct.REMOVE.label}: ${plugin.label}", PluginAct.REMOVE.label, pluginConfirmation(plugin, PluginAct.REMOVE, state, server.label, server.user, checks.bundled(plugin)),
        onConfirm = { asking = false; checks.run(server.id, plugin, PluginAct.REMOVE) }, onDismiss = { asking = false })
}

/** What [server] has of [plugin], with the buttons that change it there. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ServerPlugin(vm: AppViewModel, server: Server, plugin: AppPlugin, compact: Boolean = false) {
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
    var asking by remember(server, plugin, state, away) { mutableStateOf<PluginAct?>(null) }
    var restore by remember(server, plugin, state, away) { mutableStateOf(false) }
    var askingLeftovers by remember { mutableStateOf(false) }
    var wasRunning by remember { mutableStateOf(false) }
    LaunchedEffect(status?.running) { if (status?.running == true) wasRunning = true else if (wasRunning) { wasRunning = false; checks.check(server.id) } }
    // After this page's own remove finishes, offer the leftover paths once. Read straight
    // off the work so no effect can miss it: any other work replaces it and hides the offer.
    val justRemoved = work != null && !work.running && !work.failed && work.text.startsWith("Removed.") &&
        !work.text.startsWith("Removed leftovers")
    Column(Modifier.fillMaxWidth().padding(top = 4.dp).testTag("plugin-row-$row")) {
        Column(Modifier.fillMaxWidth()) {
            Text(server.label, color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.semantics { if (!compact) heading() })
            Text(pluginStatus(state, away, work), color = if (away || checks.needsYou(server.id, plugin)) Palette.OrangeInk else Palette.Ink, fontSize = 14.sp, modifier = Modifier.testTag("plugin-status-$row"))
        }
        if (away || state is PluginState.Unknown) {
            Text("Can't check", color = Palette.Muted, fontSize = 14.sp)
        } else if (!compact && state is PluginState.Installed && !state.theirs) {
            val service = checks.recommendations
            val worker = plugin == AppPlugin.ADVICE && state.enabled
            val busy = work?.running == true || worker && service.busy(server.id)
            PluginPower(row, state.enabled, busy, worker, service.running(server.id), service.problem(server.id),
                retry = { checks.check(server.id) },
                change = { on ->
                    if (plugin == AppPlugin.QUESTIONS) asking = if (on) PluginAct.ENABLE else PluginAct.DISABLE
                    else if (!on && (plugin == AppPlugin.APPROVAL_CODE || plugin == AppPlugin.APPROVAL_QUEUE))
                        asking = PluginAct.DISABLE
                    else checks.run(server.id, plugin, if (on) PluginAct.ENABLE else PluginAct.DISABLE)
                })
        }
        val known = checks.known(server.id, plugin)
        if (!away && plugin == AppPlugin.QUESTIONS && state is PluginState.Installed && state.own == null && !state.theirs) {
            Text("Questions queue by themselves: " + (state.queueing ?: "unknown"), color = Palette.Ink,
                modifier = Modifier.testTag("question-hooks-$row"))
            Text("Only Claude Code queues questions automatically. Other agents keep their usual dialogs.",
                color = Palette.Muted, fontSize = 13.sp)
        }
        val previous = checks.previous(server.id, plugin)
        val says = pluginStatus(state, away, work)
        when {
            away -> awayText(signIn, known)
            setup != null && !setup.actionable -> setup.kind.label
            compact && state is PluginState.Absent && state.missing != null -> state.missing
            previous != null -> "Checking. Last result: " + pluginStateText(plugin, previous)
            else -> pluginStateText(plugin, state, known)
        }.takeIf { it.trimEnd('.') != says }?.let {
            Text(it, color = if (away || state is PluginState.Unknown) Palette.OrangeInk else Palette.Muted, fontSize = 13.sp, modifier = Modifier.testTag("plugin-state-$row"))
        }
        work?.let { Text(it.text, color = if (it.failed) Palette.Red else Palette.Blue, fontSize = 13.sp, modifier = Modifier.polite().testTag("plugin-work-$row")) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!compact && button.act != PluginAct.ENABLE && (button.act != null || button.enabled)) {
                // 2.3.10: this names where the action applies. It must not read as the notice's own
                // "On <server>" switch lower down, which would put two alike texts in one reading order.
                Text("Applies on ${server.label}", color = Palette.Muted, fontSize = 13.sp,
                    modifier = Modifier.testTag("plugin-destination-$row"))
            }
            if (!away && state is PluginState.Installed && state.changed && replaceable(state) && work?.running != true) TextButton(onClick = { asking = PluginAct.UPDATE },
                modifier = Modifier.testTag("plugin-replace-$row")) { Text("Use the app's copy") }
            val needs = compact && button.act == PluginAct.INSTALL && state is PluginState.Absent && state.missing != null
            if (needs && button.enabled) {
                TextButton(onClick = { checks.askNeeds(server.id, plugin) },
                    modifier = Modifier.testTag("plugin-needs-$row")) { Text("Satisfy requirements") }
            }
            if (button.act != PluginAct.ENABLE && !(button.act == null && !button.enabled)) Button(onClick = { if (signIn) vm.openServers() else if (button.act == null) { vm.reconnectServer(server.id); checks.check(server.id) }
                    else if (button.act == PluginAct.INSTALL && (state as? PluginState.Absent)?.missing != null) checks.askNeeds(server.id, plugin) else asking = button.act },
                enabled = button.enabled && !needs && setup?.actionable != false,
                modifier = Modifier.testTag("plugin-button-$row").semantics { contentDescription = "${button.label}: ${plugin.label} on ${server.label}" }) { Text(button.label) }
            if (compact && state is PluginState.Installed) RemovePlugin(vm, server, plugin, compact = true)
            if (justRemoved && state is PluginState.Absent && plugin.leaves.isNotEmpty() && work?.running != true)
                TextButton(onClick = { askingLeftovers = true }, modifier = Modifier.testTag("plugin-leftovers-$row")
                    .semantics { contentDescription = "Remove leftovers: ${plugin.label} on ${server.label}" }) { Text("Remove leftovers…") }
        }
    }
    if (!away && state is PluginState.Unknown && work?.running != true) state.recoveryToken?.let { token ->
        TextButton(onClick = { restore = true }, modifier = Modifier.testTag("plugin-restore-$row")) { Text("Restore previous copy") }
        if (restore) PluginConfirm(checks.turns, "Restore ${plugin.label} on ${server.label}?", "Back up and restore",
            "The app will move these items into the same backup folder under ~/.local/share/herdrdroid/replaced/ and restore the previous installation.\n\n${state.why}",
            onConfirm = { restore = false; checks.recover(server.id, plugin, token) }, onDismiss = { restore = false })
    }
    if (askingLeftovers) PluginConfirm(checks.turns, "Remove leftovers: ${plugin.label} on ${server.label}", "Remove leftovers",
        "This deletes only these files and folders on ${server.label}:\n" +
            plugin.leaves.joinToString("\n") { "~/${it}" } +
            "\nIf one of them is a link, the app leaves it alone and tells you. Afterwards it checks what is left.",
        onConfirm = { askingLeftovers = false; checks.leftovers(server.id, plugin) },
        onDismiss = { askingLeftovers = false })
    work?.asks?.takeIf { it.isNotEmpty() }?.let { asks ->
        InTurn(checks.turns) { AlertDialog(
            onDismissRequest = { checks.keepMine(server.id, plugin) },
            title = { Text("Already on ${server.label}") },
            text = { Text(clashText(asks), modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).testTag("plugin-clash-text")) },
            confirmButton = { TextButton(onClick = { checks.run(server.id, plugin, work.act, agreed = asks.map { it.id }.toSet()) }, modifier = Modifier.testTag("plugin-clash-replace")) { Text("Replace") } },
            dismissButton = { Button(onClick = { checks.keepMine(server.id, plugin) }, modifier = Modifier.testTag("plugin-clash-keep")) { Text("Keep mine") } },
        ) }
    }
    when (val step = checks.needsStep(server.id, plugin)) {
        null -> {}
        NeedsStep.Ready -> LaunchedEffect(Unit) { checks.closeNeeds(server.id, plugin); asking = PluginAct.INSTALL }
        is NeedsStep.Ask -> PluginConfirm(checks.turns, "Install on ${server.label}: ${step.plan.packages.joinToString(" and ")}", "Install",
            needsConfirmation(plugin.label, step.plan, server.label, if (step.board != null) boardSetupConfirmation(step.board, server.label, server.user)
                else pluginConfirmation(plugin, PluginAct.INSTALL, state, server.label, server.user, checks.bundled(plugin))),
            onConfirm = { checks.installNeeds(server.id, plugin) }, onDismiss = { checks.closeNeeds(server.id, plugin) }, dismiss = "Not now")
        is NeedsStep.ByHand -> InTurn(checks.turns) { NeedsByHand(plugin.label, step, onCheck = { checks.askNeeds(server.id, plugin) }, onDismiss = { checks.closeNeeds(server.id, plugin) }) }
    }
    asking?.let { act ->
        if (plugin == AppPlugin.BOARD && act != PluginAct.UPDATE) { if (setup != null) PluginConfirm(checks.turns, setup.kind.action ?: act.label, act.label, boardSetupConfirmation(setup.kind, server.label, server.user),
            onConfirm = { asking = null; vm.confirmBoardSetup(setup) }, onDismiss = { asking = null }) }
        else {
            val label = act.label
            PluginConfirm(checks.turns, "$label: ${plugin.label}", label, pluginConfirmation(plugin, act, state, server.label, server.user, checks.bundled(plugin)),
                onConfirm = { asking = null; checks.run(server.id, plugin, act) }, onDismiss = { asking = null })
        }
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
    (if (asks.any { it.file != null }) "\n\nReplace saves your original files under ~/.local/share/herdrdroid/replaced/ and shows you the folder." else "") +
    "\n\nKeep mine leaves all of it as it is."

/** 2.3.5: one dialog at a time: the one that came first stays, and the others wait until it is closed. */
@Composable
internal fun InTurn(turns: MutableList<Any>, dialog: @Composable () -> Unit) {
    val me = remember { Any() }
    DisposableEffect(turns) { turns.add(me); onDispose { turns.remove(me) } }
    if (turns.firstOrNull() === me) dialog()
}

/** The one question before a plugin is changed: all of what will run. */
@Composable
internal fun PluginConfirm(turns: MutableList<Any>, title: String, button: String, text: String, onConfirm: () -> Unit, onDismiss: () -> Unit, dismiss: String = "Cancel") = InTurn(turns) { AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text, modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).testTag("plugin-confirm-text")) },
    confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.testTag("plugin-confirm")) { Text(button) } },
    dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("plugin-cancel")) { Text(dismiss) } },
) }
