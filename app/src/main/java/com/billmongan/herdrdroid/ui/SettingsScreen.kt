package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.BuildConfig
import com.billmongan.herdrdroid.cogload.cogloadSession
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.ago
import com.billmongan.herdrdroid.herdr.shortLabel
import com.billmongan.herdrdroid.voice.HandsFreeService
import com.billmongan.herdrdroid.voice.LocalVoiceUi
import com.billmongan.herdrdroid.voice.VoiceRoute
import com.billmongan.herdrdroid.voice.VoiceUi
import com.billmongan.herdrdroid.voice.voiceCommandHelp
import kotlinx.coroutines.launch

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SettingsScreen(vm: AppViewModel, back: Screen) {
    // The Plugins section and the settings that belong to a plugin lead to each other.
    val go = androidx.compose.runtime.rememberCoroutineScope()
    val toPlugins = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    val toNotice = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    val showPlugins: () -> Unit = { go.launch { toPlugins.bringIntoView() } }
    val askNotify = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted -> vm.changeWatching(granted) }
    // Choosing a theme or palette rebuilds every screen; the scroll position is kept in the view
    // model so Settings stays where it was instead of jumping to the top.
    val scroll = androidx.compose.runtime.remember { androidx.compose.foundation.ScrollState(vm.settingsScroll) }
    // 2.2.17: the hidden parser self-check opens after seven taps on the version row.
    var versionTaps by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(scroll) {
        androidx.compose.runtime.snapshotFlow { scroll.value }.collect { vm.settingsScroll = it }
    }
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        Surface(color = Palette.Card, border = BorderStroke(1.dp, Palette.Line)) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.screen = back }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Palette.Ink)
                }
                Text("Settings", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Section("Appearance") {
                ThemeMode.entries.forEach { m ->
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.setTheme(m) }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = vm.themeMode == m, onClick = { vm.setTheme(m) })
                        Text(m.label, color = Palette.Ink, fontSize = 16.sp)
                    }
                }
            }
            Section("App lock") {
                Row(Modifier.fillMaxWidth().clickable { vm.changeAppLock(!vm.appLock) }, verticalAlignment = Alignment.CenterVertically) {
                    Text("Ask for my fingerprint when HerdrDroid opens", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    Switch(checked = vm.appLock, onCheckedChange = { vm.changeAppLock(it) })
                }
                Text(
                    "One unlock (fingerprint or the phone's screen lock) when the app starts, for every server. After it, " +
                        "the app checks all your servers at once: whether each is up, its agents, and their usage limits.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
            }
            Section("Agent messaging") {
                Row(
                    Modifier.fillMaxWidth().toggleable(
                        value = vm.agentMessagingEnabled,
                        role = Role.Switch,
                        onValueChange = vm::changeAgentMessaging,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Agent cross-server messaging", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    Switch(checked = vm.agentMessagingEnabled, onCheckedChange = null)
                }
                Text(
                    "Ask an agent in its chat to send a message to an agent on another server. While the app is open and unlocked on that chat, the message is checked and delivered, and its card stays in the chat as a record. A message waits for Deliver on its card when it looks like it holds a secret, when it may be quoted text, or when the agent has already proposed 5 in 10 minutes.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
                // 2.2.19: the Yes/No question is off by default.
                Row(
                    Modifier.fillMaxWidth().testTag("ask-before-agent-messages").toggleable(
                        value = vm.askBeforeAgentMessages,
                        enabled = vm.agentMessagingEnabled,
                        role = Role.Switch,
                        onValueChange = vm::changeAskBeforeAgentMessages,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Ask before delivering agent messages", color = if (vm.agentMessagingEnabled) Palette.Ink else Palette.Muted,
                        fontSize = 16.sp, modifier = Modifier.weight(1f))
                    Switch(checked = vm.askBeforeAgentMessages, enabled = vm.agentMessagingEnabled, onCheckedChange = null)
                }
                CrossServerNoticeSettings(vm)
            }
            Box(Modifier.bringIntoViewRequester(toNotice)) { Section("Questions and approvals") { ApprovalNoticeSettings(vm, showPlugins); ApprovalCodeSettings(vm) } }
            Section("Coordinator") {
                val context = androidx.compose.ui.platform.LocalContext.current
                var pausedUntil by remember { mutableStateOf(com.billmongan.herdrdroid.cogload.CogloadPrefs.quietUntil(context)) }
                var legacyQuiet by remember { mutableStateOf(com.billmongan.herdrdroid.cogload.CogloadPrefs.legacyQuiet(context)) }
                val paused = legacyQuiet || pausedUntil > System.currentTimeMillis()
                if (paused) {
                    // Refresh the button once at expiry, even if Settings stays open.
                    val deadline = pausedUntil
                    if (!legacyQuiet) androidx.compose.runtime.LaunchedEffect(deadline) {
                        kotlinx.coroutines.delay(deadline - System.currentTimeMillis())
                        if (pausedUntil == deadline) pausedUntil = 0L
                    }
                    Button(
                        onClick = {
                            com.billmongan.herdrdroid.cogload.CogloadPrefs.setQuiet(context, false)
                            legacyQuiet = false
                            pausedUntil = 0L
                            vm.cogloadSession.syncTypingHold()
                        },
                        modifier = Modifier.testTag("settings-resume-messages"),
                    ) { Text("Resume messages now") }
                    Text(
                        if (legacyQuiet) "Automatic messages are paused until you tap Resume."
                        else "Automatic messages are paused until ${pauseClock(pausedUntil)}. Tap Resume to let them through again.",
                        color = Palette.Muted, fontSize = 13.sp,
                    )
                } else {
                    Button(
                        onClick = {
                            com.billmongan.herdrdroid.cogload.CogloadPrefs.setQuiet(context, true)
                            pausedUntil = com.billmongan.herdrdroid.cogload.CogloadPrefs.quietUntil(context)
                            vm.cogloadSession.syncTypingHold()
                        },
                        modifier = Modifier.testTag("settings-pause-messages"),
                    ) { Text("Pause messages for 15 minutes") }
                    Text(
                        "Pausing stops server nudges and automatic kickoffs for 15 minutes, then resumes by itself. Typing anywhere also holds them about 20 s after the last key.",
                        color = Palette.Muted, fontSize = 13.sp,
                    )
                }
                Text(
                    "Each server chooses its own coordinator pane and installs or updates the coordinator plugin from the Coordinator screen.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
                vm.current?.let { PluginMissing(vm, it, com.billmongan.herdrdroid.plugins.AppPlugin.COGLOAD, showPlugins) }
                OutlinedButton(onClick = { vm.drawerOpen = false; vm.screen = Screen.Cogload }) {
                    Text("Open Coordinator")
                }
            }
            Box(Modifier.bringIntoViewRequester(toPlugins)) { Section("Plugins") { PluginsSettings(vm) { go.launch { toNotice.bringIntoView() } } } }
            LocalVoiceUi.current?.let { VoiceSettings(it, HandsFreeService.active, vm.appLock) }
            // Only the palettes for the look in use now (with System, whichever the phone shows).
            if (!Palette.dark) Section("Light palette") {
                LightPalette.entries.forEach { p ->
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.chooseLightPalette(p) }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = vm.lightPalette == p, onClick = { vm.chooseLightPalette(p) })
                        Text(p.label, color = Palette.Ink, fontSize = 16.sp)
                    }
                }
                Text("Switch to Dark above (or the phone's dark mode) to choose a dark palette.", color = Palette.Muted, fontSize = 13.sp)
            }
            if (Palette.dark) Section("Dark palette") {
                DarkPalette.entries.forEach { p ->
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.chooseDarkPalette(p) }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = vm.darkPalette == p, onClick = { vm.chooseDarkPalette(p) })
                        Text(p.label, color = Palette.Ink, fontSize = 16.sp)
                    }
                }
                Text("Switch to Light above (or the phone's light mode) to choose a light palette.", color = Palette.Muted, fontSize = 13.sp)
            }
            Section("Alerts") {
                Row(
                    Modifier.fillMaxWidth().clickable {
                        if (vm.watching) vm.changeWatching(false)
                        else if (android.os.Build.VERSION.SDK_INT >= 33) askNotify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        else vm.changeWatching(true)
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Tell me when an agent needs me", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    Switch(checked = vm.watching, onCheckedChange = { on ->
                        if (!on) vm.changeWatching(false)
                        else if (android.os.Build.VERSION.SDK_INT >= 33) askNotify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        else vm.changeWatching(true)
                    })
                }
                Text(
                    "While connected, the app keeps watching in the background (a quiet \"Watching\" notification shows) " +
                        "and alerts you when an agent starts waiting on you or stops with an error, with its first two choices, Esc and Reply as buttons. A " +
                        "button answers only if the same question is still on screen. Agents are checked every 3 seconds. " +
                        "Alerts are made on the phone from what it reads over SSH; nothing is set up or left running on the " +
                        "computer. Watching uses some battery.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
                Text("A message or answer that failed sounds too. Finished agents and other news wait in one silent notification. " +
                    "To hear when one agent finishes, long-press it in the agent list and choose Tell me when it finishes.",
                    color = Palette.Muted, fontSize = 13.sp)
                Row(Modifier.fillMaxWidth().clickable { vm.changeWatchOthers(!vm.watchOthers) }, verticalAlignment = Alignment.CenterVertically) {
                    Text("Watch my other servers too", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    Switch(checked = vm.watchOthers, onCheckedChange = { vm.changeWatchOthers(it) })
                }
                Text(
                    "Servers that sign in without asking (a key or a saved password; fingerprint-locked ones once " +
                        "unlocked) are checked every 5 seconds with alerts on (15 without), and their agents are listed " +
                        "under the ones on this server. A server reached over a WebSocket is watched only while the " +
                        "app is open, so it can sleep when you're away.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
            }
            Section("Quiet hours") { QuietHoursSetting() }
            Section("Connection") { KeepConnectedSetting(vm) }
            Section("Usage alerts") {
                Row(Modifier.fillMaxWidth().clickable { vm.changeAlertUsage(!vm.alertUsage) }, verticalAlignment = Alignment.CenterVertically) {
                    Text("Tell me when a limit passes 80% or 95%, or resets", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    Switch(checked = vm.alertUsage, onCheckedChange = { vm.changeAlertUsage(it) })
                }
                Text(
                    "Checked each time the app reads an agent's usage, on this server and the others it watches. It joins the silent summary, unless you set Usage limits to sound in Android's notification settings.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
            }
            Section("Timed default") {
                Row(Modifier.fillMaxWidth().clickable { vm.changeTimedDefaultEnabled(!vm.timedDefaultEnabled) }, verticalAlignment = Alignment.CenterVertically) {
                    Text("Pick a reversible recommended option after a wait", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    Switch(checked = vm.timedDefaultEnabled, onCheckedChange = { vm.changeTimedDefaultEnabled(it) })
                }
                Text(
                    "Off by default. When on, a menu whose recommended option is marked reversible is answered with that option after the wait below, unless you tap Keep waiting on its card. It never answers an approval or permission card, or anything risky, and it never guesses: a menu without the word reversible is left alone.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
                var minutesText by remember { mutableStateOf(vm.timedDefaultMinutes.toString()) }
                androidx.compose.material3.OutlinedTextField(
                    value = minutesText,
                    onValueChange = { text ->
                        minutesText = text.filter { it.isDigit() }.take(4)
                        minutesText.toLongOrNull()?.takeIf { it >= 1L }?.let { vm.changeTimedDefaultMinutes(it) }
                    },
                    label = { Text("Wait minutes") },
                    enabled = vm.timedDefaultEnabled,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                    singleLine = true,
                )
            }
            Section("Messages") {
                SavedMessagesSetting(vm)
                Text("Messages you send often. Pick one from the menu next to the message box, or hold it there to send it.", color = Palette.Muted, fontSize = 13.sp)
            }
            Section("Diagnostics") {
                ReportsSetting(vm)
                PaneDiagnostics(vm, back)
                Diagnostics()
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { vm.screen = Screen.Bench(Screen.Settings(back)) },
                ) { Text("Bench mode…") }
            }
            Section("Reading font") {
                ReadingFont.entries.forEach { f ->
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.chooseReadingFont(f) }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = vm.readingFont == f, onClick = { vm.chooseReadingFont(f) })
                        Column {
                            Text(f.label, color = Palette.Ink, fontSize = 16.sp)
                            Text(
                                "Done. All 16 tests pass, and the APK is ready.",
                                color = Palette.Muted, fontSize = 14.sp, fontFamily = f.family,
                            )
                        }
                    }
                }
                Text(
                    "Used for the agent's replies. Tables, code and the full terminal always use the monospace font.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
            }
            Section("Updates") {
                val u = vm.updates
                com.billmongan.herdrdroid.update.UpdateSettings(
                    installedVersion = u.installedVersion,
                    checkOnLaunch = u.checkOnLaunch,
                    lastCheckAt = u.lastCheckAt,
                    checking = u.checking,
                    note = u.note,
                    onCheckOnLaunch = u::changeCheckOnLaunch,
                    onCheckNow = u::checkNow,
                )
            }
            Text(
                "HerdrDroid ${BuildConfig.VERSION_NAME}", color = Palette.Muted, fontSize = 13.sp,
                modifier = Modifier.clickable {
                    versionTaps++
                    if (versionTaps >= 7) { versionTaps = 0; vm.screen = Screen.ParserSelfCheck(Screen.Settings(back)) }
                },
            )
        }
    }
}

@Composable
internal fun VoiceSettings(voice: VoiceUi, active: Boolean, appLock: Boolean) {
    Section("Voice") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Voice Control", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
            Switch(checked = voice.enabled, onCheckedChange = voice.setEnabled,
                modifier = Modifier.semantics { contentDescription = "Voice Control" })
        }
        Text("Voice audio route", color = Palette.Ink, fontSize = 16.sp)
        val routes = if (android.os.Build.VERSION.SDK_INT >= 31) VoiceRoute.entries else listOf(VoiceRoute.PHONE)
        Column(Modifier.selectableGroup()) {
            routes.forEach { route ->
                Row(Modifier.fillMaxWidth().selectable(
                    selected = route == voice.route, role = Role.RadioButton,
                    onClick = { voice.chooseRoute(route) },
                ).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = route == voice.route, onClick = null, modifier = Modifier.padding(end = 12.dp))
                    Text(route.label, color = Palette.Ink)
                }
            }
        }
        Text("The selected route is used for hands-free and Read aloud. Bluetooth needs Android 12 or later and Phone calls enabled on the Bluetooth device.",
            color = Palette.Muted, fontSize = 13.sp)
        TextButton(enabled = active || voice.enabled, onClick = if (active) voice.stopHandsFree else voice.startHandsFree) {
            Text(if (active) "Stop hands-free" else "Start hands-free")
        }
        Text(when {
            active -> "Hands-free is on. Stop it here or from its notification to restore normal app-lock checks."
            !voice.enabled -> "Turn on Voice Control to start a hands-free session."
            appLock -> "Unlock HerdrDroid and start hands-free yourself. App unlock prompts wait until the session ends."
            else -> "Hands-free listens only after you start it. It can continue when Android locks the screen."
        }, color = Palette.Muted, fontSize = 13.sp)
        Text("Voice commands", color = Palette.Ink, fontWeight = FontWeight.SemiBold)
        Text("Hold the chat mic for a voice command, or in hands-free say “Hey Herdr,” wait for the tone, then give one command. Wake it again for each follow-up. New completed replies in the open chat are read aloud during a hands-free session.",
            color = Palette.Muted, fontSize = 13.sp)
        voiceCommandHelp.forEach { Text(it, color = Palette.Ink, fontSize = 14.sp) }
        Text("“List questions” checks connected panes. In the open chat, say “Read question” or go straight to “Answer option one.” After the full readback, say “Confirm answer” or “Cancel answer.” One-time approvals and denials are supported where the card can be verified. Use the phone for standing permission, typed answers, or complex cards.",
            color = Palette.Muted, fontSize = 13.sp)
        Text("Use a unique pane name from the drawer. Sending a message directly to another server needs a live Fleet connection and an idle pane.",
            color = Palette.Muted, fontSize = 13.sp)
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, color = Palette.Ink)
            content()
        }
    }
}

/** "Connected", "Reconnecting…" or "Offline", with a dot. Reconnecting is normal and not alarming. */
@Composable
fun LinkLabel(vm: AppViewModel, extra: String) {
    val (dot, text) = when (vm.link) {
        Link.CONNECTED -> Palette.Green to "Connected"
        Link.RECONNECTING -> Palette.Muted to "Reconnecting…"
        Link.OFFLINE -> Palette.Orange to "Offline"
    }
    val waiting = if (vm.queuedCount > 0) " · ${vm.queuedCount} waiting to send" else ""
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(dot, CircleShape))
        Text(
            text + extra + waiting,
            color = Palette.Muted,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

/** Banners for a server screen: offline after retrying for a while, or a problem to act on. */
@Composable
fun ServerBanners(vm: AppViewModel) {
    ConnHealthBanner(vm)
    if (vm.link == Link.OFFLINE) {
        ErrorBanner(
            "Can't reach ${vm.current?.label ?: "the computer"}. " + (vm.linkProblem ?: ""),
            actionLabel = "Retry",
            // Stops the reconnect tries and goes back to the server list.
            secondLabel = "Disconnect", onSecond = { vm.disconnect() },
        ) { vm.retryNow() }
    }
    vm.error?.let { ErrorBanner(it) { vm.error = null } }
    // 2.2.7: an attachment that didn't arrive whole; the message box doesn't point at it.
    vm.attachFailure?.let { f ->
        ErrorBanner("Couldn't attach ${f.name}: ${f.why}", actionLabel = "Retry",
            secondLabel = "Dismiss", onSecond = { vm.attachFailure = null }) { vm.retryAttach() }
    }
    if (vm.agentMessagesDefaultUntold && vm.agentMessagingEnabled) {
        ErrorBanner("Agent messages to other servers now go without asking you first.", actionLabel = "OK",
            secondLabel = "Ask first", onSecond = { vm.changeAskBeforeAgentMessages(true) }) { vm.changeAskBeforeAgentMessages(false) }
    }
    // A one-time note (1.4.0: "Debug bundle copied").
    vm.notice?.let { ErrorBanner(it) { vm.notice = null } }
}

/**
 * The tightest limit on an agent's card, in two short lines: a short name, a bar and the percent
 * used, then when it resets and how old the reading is.
 */
@Composable
fun QuotaLine(r: QuotaReading, modifier: Modifier = Modifier) {
    if (r.items.isEmpty()) return
    // Every limit the agent reports (the 5-hour window, the weekly one, a weekly per-model one...),
    // one row each in the agent's own order, then how old the reading is.
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        r.items.forEach { t ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    shortLabel(t.label),
                    color = Palette.Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1.1f),
                )
                Box(Modifier.weight(1f)) { QuotaBar(t) }
                Text("${t.usedPercent.fmt()}%", color = Palette.Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                t.resets?.let {
                    Text(com.billmongan.herdrdroid.herdr.shortReset(it), color = Palette.Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(0.9f))
                }
            }
        }
        Text(ago(r.at), color = Palette.Muted, fontSize = 11.5.sp, maxLines = 1)
    }
}

@Composable
fun QuotaBar(item: QuotaItem) {
    val frac = (item.usedPercent / 100.0).toFloat().coerceIn(0f, 1f)
    val color = when {
        item.usedPercent >= 90 -> Palette.OrangeInk
        item.usedPercent >= 70 -> Palette.Orange
        else -> Palette.Blue
    }
    LinearProgressIndicator(
        progress = { frac },
        color = color,
        trackColor = Palette.Gray,
        drawStopIndicator = {},
        modifier = Modifier.fillMaxWidth().height(4.dp),
    )
}


private fun Double.fmt(): String = if (this % 1.0 == 0.0) toInt().toString() else "%.1f".format(this)

/**
 * The diagnostic log (connections, the WebSocket bridge, SSH steps), with Copy, Save and Clear.
 * It holds no addresses of WebSocket servers, keys, passwords or file contents.
 */
@Composable
private fun Diagnostics() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var hasEntries by remember { mutableStateOf(DiagLog.size() > 0) }
    var note by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            hasEntries = DiagLog.size() > 0
            kotlinx.coroutines.delay(1_000)
        }
    }
    val save = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            note = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { it.write(DiagLog.text().toByteArray()) }
                "Saved."
            }.getOrElse { "Couldn't save: ${it.message}" }
        }
    }
    Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.OutlinedButton(enabled = hasEntries, onClick = {
            // 2.2.7: the newest lines, whole, with a note when the oldest were left out.
            val copy = DiagLog.forClipboard()
            clipboard.setText(androidx.compose.ui.text.AnnotatedString(copy))
            note = if (copy.startsWith("(trimmed:")) "Copied the newest lines; use Save for the full log." else "Copied."
        }) { Text("Copy") }
        androidx.compose.material3.OutlinedButton(enabled = hasEntries, onClick = {
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
            save.launch("herdrdroid-diagnostics-$stamp.txt")
        }) { Text("Save…") }
        androidx.compose.material3.OutlinedButton(enabled = hasEntries, onClick = {
            DiagLog.clear()
            hasEntries = false
            note = null
        }) { Text("Clear") }
    }
    note?.let { Text(it, color = Palette.Blue, fontSize = 13.sp) }
    ReportProblemRow()
}

/**
 * One limit's readings over the last days: percent used (0 to 100) against time, a line with a
 * light fill, the latest point marked, and the time span below.
 */
@Composable
fun UsageChart(points: List<Pair<Long, Double>>) {
    val line = Palette.Blue
    val fill = Palette.BlueSoft
    val grid = Palette.Line
    val t0 = points.first().first
    val t1 = points.last().first.coerceAtLeast(t0 + 1)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(44.dp)) {
            val w = size.width
            val h = size.height
            fun x(t: Long) = (t - t0).toFloat() / (t1 - t0) * w
            fun y(v: Double) = h - (v.coerceIn(0.0, 100.0) / 100.0).toFloat() * h
            listOf(0.0, 50.0, 100.0).forEach { g -> drawLine(grid, androidx.compose.ui.geometry.Offset(0f, y(g)), androidx.compose.ui.geometry.Offset(w, y(g)), 1f) }
            val path = androidx.compose.ui.graphics.Path()
            points.forEachIndexed { k, (t, v) -> if (k == 0) path.moveTo(x(t), y(v)) else path.lineTo(x(t), y(v)) }
            val area = androidx.compose.ui.graphics.Path().apply { addPath(path); lineTo(x(points.last().first), h); lineTo(x(t0), h); close() }
            drawPath(area, fill)
            drawPath(path, line, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3f))
            drawCircle(line, 5f, androidx.compose.ui.geometry.Offset(x(points.last().first), y(points.last().second)))
        }
        val days = (t1 - t0) / 86_400_000.0
        Text(
            if (days >= 1) "Last %.1f days".format(days) else "Last %d hours".format(((t1 - t0) / 3_600_000).coerceAtLeast(1)),
            color = Palette.Muted, fontSize = 11.sp,
        )
    }
}

/** Every usage limit for the cards, one per line: short name, a bar, the percent used, when it resets. */
@Composable
fun QuotaChips(r: QuotaReading, modifier: Modifier = Modifier) {
    if (r.items.isEmpty()) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        r.items.forEach { t ->
            QuotaLine(
                label = { Text(shortLabel(t.label), color = Palette.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                bar = { Box(Modifier.width(52.dp)) { QuotaBar(t) } },
                percent = { Text("${t.usedPercent.fmt()}%", color = if (t.usedPercent >= 90) Palette.OrangeInk else Palette.Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false) },
                reset = { Text(t.resets?.let { com.billmongan.herdrdroid.herdr.shortReset(it) }.orEmpty(), color = Palette.Muted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

/**
 * One usage line: label, bar, percent, reset time. The bar and percent keep their size; the label
 * and the reset time both get their full width when they fit, and only when they don't is the
 * longer one shortened (each keeps at least half of the room), so nothing is cut while there is room.
 */
@Composable
private fun QuotaLine(
    label: @Composable () -> Unit, bar: @Composable () -> Unit,
    percent: @Composable () -> Unit, reset: @Composable () -> Unit,
) {
    val gap = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.roundToPx() }
    androidx.compose.ui.layout.Layout(contents = listOf(label, bar, percent, reset)) { (l, b, p, r), c ->
        val loose = c.copy(minWidth = 0)
        val bp = b.first().measure(loose)
        val pp = p.first().measure(loose)
        val room = (c.maxWidth - bp.width - pp.width - 3 * gap).coerceAtLeast(0)
        val lw = l.first().maxIntrinsicWidth(c.maxHeight.coerceAtMost(10_000))
        val rw = r.first().maxIntrinsicWidth(c.maxHeight.coerceAtMost(10_000))
        val (la, ra) = if (lw + rw <= room) lw to rw else {
            val half = room / 2
            when {
                lw <= half -> lw to room - lw
                rw <= half -> room - rw to rw
                else -> half to room - half
            }
        }
        val lp = l.first().measure(loose.copy(maxWidth = la))
        val rp = r.first().measure(loose.copy(maxWidth = ra))
        val h = maxOf(lp.height, bp.height, pp.height, rp.height)
        val w = if (c.hasBoundedWidth) c.maxWidth else lp.width + bp.width + pp.width + rp.width + 3 * gap
        layout(w, h) {
            var x = 0
            for (pl in listOf(lp, bp, pp, rp)) {
                pl.placeRelative(x, (h - pl.height) / 2)
                x += pl.width + gap
            }
        }
    }
}


/**
 * 2.1.4: tell each agent, once per session and change in the reachable agents, how to propose a
 * message and which agents on other servers the phone can reach. Acts only while cross-server
 * messaging is on.
 */
@Composable
internal fun CrossServerNoticeSettings(vm: AppViewModel) {
    val feature = vm.agentMessagingEnabled
    Row(
        Modifier.fillMaxWidth().toggleable(
            value = vm.crossServerNotice,
            enabled = feature,
            role = Role.Switch,
            onValueChange = vm::changeCrossServerNotice,
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Tell agents about cross-server messaging", color = if (feature) Palette.Ink else Palette.Muted,
            fontSize = 16.sp, modifier = Modifier.weight(1f))
        Switch(checked = feature && vm.crossServerNotice, enabled = feature, onCheckedChange = null)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Each agent gets one short notice with the message format and the agents on other servers, by name only.",
            color = Palette.Muted, fontSize = 13.sp, modifier = Modifier.weight(1f),
        )
        TextButton(enabled = feature && vm.crossServerNotice, onClick = vm::tellAgentsNow) { Text("Tell agents now") }
    }
    // 2.2.15: agents out of usage, or with a question open, are skipped; the result is said per server.
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Include agents that are out of usage", color = if (feature) Palette.Ink else Palette.Muted,
            fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(checked = vm.noticeIncludeLimited, enabled = feature && vm.crossServerNotice,
            onCheckedChange = { vm.noticeIncludeLimited = it }, modifier = Modifier.testTag("notice-include-limited"))
    }
    NoticeSummaryLines(vm, vm.noticeSummary, "notice-summary")
    val pct = vm.crossServerNoticeQuota
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (pct >= 100) "Skip agents at or above 100% of quota (never skip)" else "Skip agents at or above $pct% of quota",
            color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f),
        )
        TextButton(enabled = pct > 50, onClick = { vm.changeCrossServerNoticeQuota(pct - 5) },
            modifier = Modifier.semantics { contentDescription = "Lower quota limit" }) { Text("\u2212") }
        TextButton(enabled = pct < 100, onClick = { vm.changeCrossServerNoticeQuota(pct + 5) },
            modifier = Modifier.semantics { contentDescription = "Raise quota limit" }) { Text("+") }
    }
    Text(
        "Those agents are told once their usage falls below it. An agent whose usage is unknown is not skipped.",
        color = Palette.Muted, fontSize = 13.sp,
    )
}

/** A pause end time as a phone shows it, for the Settings resume line. */
private fun pauseClock(ms: Long): String =
    java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(ms))

/** What the last pass of a notice did, one line a server. */
@Composable
private fun NoticeSummaryLines(vm: AppViewModel, all: Map<String, AppViewModel.NoticeSummary>, tag: String) {
    all.forEach { (id, sum) ->
        val label = vm.servers.firstOrNull { it.id == id }?.name ?: id
        val parts = buildList {
            add("sent ${sum.sent}")
            if (sum.limited.isNotEmpty()) add("skipped, out of usage: ${sum.limited.joinToString(", ")}")
            if (sum.waiting.isNotEmpty()) add("skipped, waiting on a question: ${sum.waiting.joinToString(", ")}")
            if (sum.unread.isNotEmpty()) add("skipped, screen not readable: ${sum.unread.joinToString(", ")}")
        }
        Text("$label: ${parts.joinToString("; ")}", color = Palette.Muted, fontSize = 13.sp,
            modifier = Modifier.testTag("$tag-$id"))
    }
}

/**
 * 2.2.33: tell each agent on a server with an approval queue, once per session and change of the text, how questions and
 * approvals are answered here. Installing the Approvals plugin turns it on for that server. The cards work without it.
 */
@Composable
internal fun ApprovalNoticeSettings(vm: AppViewModel, toPlugins: () -> Unit = {}) {
    var draft by remember { mutableStateOf<String?>(null) }
    val checks = vm.pluginChecks
    val approvals = com.billmongan.herdrdroid.plugins.AppPlugin.APPROVALS
    val live = vm.servers.filter { vm.serverLive(it.id) }.map { it.id }
    androidx.compose.runtime.LaunchedEffect(live) { live.filter { checks.state(it, approvals) == com.billmongan.herdrdroid.plugins.PluginState.Checking }.forEach { checks.check(it) } }
    Text("Tell agents how you answer", color = Palette.Ink, fontSize = 16.sp)
    vm.servers.forEach { s -> androidx.compose.runtime.key(s.id) {
        val on = s.id in vm.approvalNoticeServers
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("approval-notice-${s.id}").toggleable(value = on, role = Role.Switch, onValueChange = { vm.changeApprovalNotice(s.id, it) }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("On ${s.label}", color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
            Switch(checked = on, onCheckedChange = null)
        }
        PluginMissing(vm, s, approvals, toPlugins)
    } }
    Text(
        "Each agent on a server with an approval queue gets one short notice when it is idle. The cards work without it, but with it off an agent may put several questions in one message, stop working while an approval waits, or not say which request it means.",
        color = Palette.Muted, fontSize = 13.sp,
    )
    val edited = draft
    if (edited == null) {
        Text(vm.approvalNoticeText, color = Palette.Ink, fontSize = 13.sp, modifier = Modifier.testTag("approval-notice-text"))
        TextButton(onClick = { draft = vm.approvalNoticeText }, modifier = Modifier.testTag("approval-notice-edit")) { Text("Edit the text") }
        TextButton(enabled = vm.approvalNoticeServers.isNotEmpty(), onClick = vm::tellApprovalNoticeNow, modifier = Modifier.testTag("approval-notice-now")) { Text("Tell them now") }
    } else {
        OutlinedTextField(edited, { draft = it.take(com.billmongan.herdrdroid.herdr.CrossServerNotice.MAX_CHARS) },
            label = { Text("What agents are told") }, modifier = Modifier.fillMaxWidth().testTag("approval-notice-field"))
        TextButton(onClick = { vm.changeApprovalNoticeText(edited); draft = null }, modifier = Modifier.testTag("approval-notice-save")) { Text("Save") }
        TextButton(onClick = { draft = null }) { Text("Cancel") }
    }
    if (vm.approvalNoticeText != com.billmongan.herdrdroid.herdr.ApprovalNotice.DEFAULT)
        TextButton(onClick = { vm.changeApprovalNoticeText(""); draft = null }, modifier = Modifier.testTag("approval-notice-reset")) { Text("Reset to default") }
    NoticeSummaryLines(vm, vm.approvalNoticeSummary, "approval-notice-summary")
}
