package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.width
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.ago
import com.billmongan.herdrdroid.herdr.shortLabel
import com.billmongan.herdrdroid.voice.HandsFreeService
import com.billmongan.herdrdroid.voice.LocalVoiceUi
import com.billmongan.herdrdroid.voice.VoiceRoute
import com.billmongan.herdrdroid.voice.VoiceUi
import com.billmongan.herdrdroid.voice.voiceCommandHelp

@Composable
fun SettingsScreen(vm: AppViewModel, back: Screen) {
    val askNotify = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted -> vm.changeWatching(granted) }
    // Choosing a theme or palette rebuilds every screen; the scroll position is kept in the view
    // model so Settings stays where it was instead of jumping to the top.
    val scroll = androidx.compose.runtime.remember { androidx.compose.foundation.ScrollState(vm.settingsScroll) }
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
                    "Ask an agent in its chat to send a message to an agent on another server. It shows the message on a card with a code. Nothing is sent until you type that code in the same chat on this phone while the app is open and unlocked.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
                CrossServerNoticeSettings(vm)
            }
            Section("Coordinator") {
                val context = androidx.compose.ui.platform.LocalContext.current
                var coordinator by remember { mutableStateOf(com.billmongan.herdrdroid.cogload.CogloadPrefs.coordinator(context)) }
                var quiet by remember { mutableStateOf(com.billmongan.herdrdroid.cogload.CogloadPrefs.quiet(context)) }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Quiet while I type", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    Switch(checked = quiet, onCheckedChange = {
                        quiet = it
                        com.billmongan.herdrdroid.cogload.CogloadPrefs.setQuiet(context, it)
                        com.billmongan.herdrdroid.cogload.TypingHold.pulse()
                        vm.cogloadSession.syncTypingHold()
                    })
                }
                Text(
                    "Nudges and kickoffs wait while this is on, and for a few seconds after you type anywhere in the app.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
                OutlinedTextField(
                    value = coordinator,
                    onValueChange = {
                        com.billmongan.herdrdroid.cogload.TypingHold.pulse()
                        coordinator = it
                        if (com.billmongan.herdrdroid.cogload.CogloadPrefs.valid(it)) {
                            com.billmongan.herdrdroid.cogload.CogloadPrefs.setCoordinator(context, it)
                        }
                    },
                    label = { Text("Coordinator pane") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!com.billmongan.herdrdroid.cogload.CogloadPrefs.valid(coordinator)) {
                    Text("Use a pane name such as claude. Copilot is not a coordinator.", color = Palette.Muted, fontSize = 13.sp)
                }
            }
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
                        "and alerts you when an agent starts waiting on you (only then; finishing doesn't notify), with its first two choices, Esc and Reply as buttons. A " +
                        "button answers only if the same question is still on screen. Agents are checked every 3 seconds. " +
                        "Alerts are made on the phone from what it reads over SSH; nothing is set up or left running on the " +
                        "computer. Watching uses some battery.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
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
            Section("Usage alerts") {
                Row(Modifier.fillMaxWidth().clickable { vm.changeAlertUsage(!vm.alertUsage) }, verticalAlignment = Alignment.CenterVertically) {
                    Text("Tell me when a limit passes 80% or 95%, or resets", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    Switch(checked = vm.alertUsage, onCheckedChange = { vm.changeAlertUsage(it) })
                }
                Text(
                    "Checked each time the app reads an agent's usage, on this server and the others it watches.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
            }
            Section("Connection") {
                Row(Modifier.fillMaxWidth().clickable { vm.changeSmallPacketsOnVpn(!vm.smallPacketsOnVpn) }, verticalAlignment = Alignment.CenterVertically) {
                    Text("Small packets on VPN (automatic)", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    Switch(checked = vm.smallPacketsOnVpn, onCheckedChange = { vm.changeSmallPacketsOnVpn(it) })
                }
                Text(
                    "Off by default: connections start with normal packets and fall back to small ones for the session if large replies stall. On: a direct connection made on a VPN starts with small packets.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
                Row(Modifier.fillMaxWidth().clickable { vm.changeSmallPacketsOnCellular(!vm.smallPacketsOnCellular) }, verticalAlignment = Alignment.CenterVertically) {
                    Text("Small packets on cellular (automatic)", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    Switch(checked = vm.smallPacketsOnCellular, onCheckedChange = { vm.changeSmallPacketsOnCellular(it) })
                }
                Text(
                    "Off by default. On: a direct connection made on cellular (also a VPN over cellular) starts with small packets. Takes effect on the next connect.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
                Row(Modifier.fillMaxWidth().clickable { vm.changeSmallPacketsOnWifi(!vm.smallPacketsOnWifi) }, verticalAlignment = Alignment.CenterVertically) {
                    Text("Small packets on Wi-Fi (automatic)", color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    Switch(checked = vm.smallPacketsOnWifi, onCheckedChange = { vm.changeSmallPacketsOnWifi(it) })
                }
                Text(
                    "Off by default. On: a direct connection made on Wi-Fi starts with small packets (a VPN over Wi-Fi follows the VPN setting). Takes effect on the next connect.",
                    color = Palette.Muted, fontSize = 13.sp,
                )
            }
            Section("Diagnostics") { PaneDiagnostics(vm, back); Diagnostics() }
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
            Section("Usage limits") {
                Text(
                    "Every card shows its agent's limits, always. The app keeps them up to date by itself only where it can " +
                        "read them without typing into a pane: Oh My Pi's and Muse Code's own usage reports and Mistral Vibe's " +
                        "footer. None of these uses a model call. For the other agents, a reading comes from their usage " +
                        "command (such as /usage) when you run it; the app never types one for you.",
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
            Text("HerdrDroid ${BuildConfig.VERSION_NAME}", color = Palette.Muted, fontSize = 13.sp)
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
    if (vm.link == Link.OFFLINE) {
        ErrorBanner(
            "Can't reach ${vm.current?.label ?: "the computer"}. " + (vm.linkProblem ?: "") +
                if (vm.queuedCount > 0) " What you sent will go out when it's back." else "",
            actionLabel = "Retry",
            // Stops the reconnect tries and goes back to the server list.
            secondLabel = "Disconnect", onSecond = { vm.disconnect() },
        ) { vm.retryNow() }
    }
    vm.error?.let { ErrorBanner(it) { vm.error = null } }
    // 2.2.6: the session fell back to small packets. 2.2.7: a notice, not a question (Bill: "fall back
    // to small packets automatically without asking and just tell me when it does this").
    if (vm.smallPacketOffer != null && vm.smallPacketOffer == vm.current?.id) {
        ErrorBanner(
            smallPacketNotice(vm.current?.label ?: "this server"),
            actionLabel = "Keep for this server",
            secondLabel = "Dismiss", onSecond = { vm.dismissSmallPacketOffer() },
        ) { vm.keepSmallPacketsOn() }
    }
    // 2.2.7: an attachment that didn't arrive whole; the message box doesn't point at it.
    vm.attachFailure?.let { f ->
        ErrorBanner("Couldn't attach ${f.name}: ${f.why}", actionLabel = "Retry",
            secondLabel = "Dismiss", onSecond = { vm.attachFailure = null }) { vm.retryAttach() }
    }
    // 2.2.7 Send a secret: its path went into another pane's message box.
    vm.secretElsewhere?.let { e ->
        ErrorBanner(e.text, actionLabel = "Open pane", secondLabel = "Dismiss", onSecond = { vm.secretElsewhere = null }) {
            vm.secretElsewhere = null
            vm.switchTo(e.serverId, e.paneId)
        }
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
    var text by remember { mutableStateOf(com.billmongan.herdrdroid.diag.DiagLog.text()) }
    var note by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        var seen = -1L
        while (true) {
            val v = com.billmongan.herdrdroid.diag.DiagLog.version
            if (v != seen) { seen = v; text = com.billmongan.herdrdroid.diag.DiagLog.text() }
            kotlinx.coroutines.delay(1_000)
        }
    }
    val save = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            note = runCatching {
                // 2.2.7: the whole log as it is now, not the on-screen copy.
                context.contentResolver.openOutputStream(uri)?.use { it.write(com.billmongan.herdrdroid.diag.DiagLog.text().toByteArray()) }
                "Saved."
            }.getOrElse { "Couldn't save: ${it.message}" }
        }
    }
    Text(
        "What the app did while connecting: the WebSocket bridge's steps and byte counts, and each SSH step. " +
            "It has no server addresses, keys or passwords, so it's safe to copy and send. Kept in memory only " +
            "(the last ${com.billmongan.herdrdroid.diag.DiagLog.MAX} lines) until the app closes.",
        color = Palette.Muted, fontSize = 13.sp,
    )
    Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.OutlinedButton(enabled = text.isNotEmpty(), onClick = {
            // 2.2.7: the newest lines, whole, with a note when the oldest were left out.
            val copy = com.billmongan.herdrdroid.diag.DiagLog.forClipboard()
            clipboard.setText(androidx.compose.ui.text.AnnotatedString(copy))
            note = if (copy.startsWith("(trimmed:")) "Copied the newest lines; use Save for the full log." else "Copied."
        }) { Text("Copy") }
        androidx.compose.material3.OutlinedButton(enabled = text.isNotEmpty(), onClick = {
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
            save.launch("herdrdroid-diagnostics-$stamp.txt")
        }) { Text("Save…") }
        androidx.compose.material3.OutlinedButton(enabled = text.isNotEmpty(), onClick = {
            com.billmongan.herdrdroid.diag.DiagLog.clear(); note = null
        }) { Text("Clear") }
    }
    note?.let { Text(it, color = Palette.Blue, fontSize = 13.sp) }
    androidx.compose.foundation.text.selection.SelectionContainer {
        Text(
            text.ifEmpty { "Nothing yet. Connect to a server, then come back here." }.lines().takeLast(200).joinToString("\n"),
            fontFamily = Fonts.Mono, fontSize = 11.sp, lineHeight = 15.sp, color = Palette.Ink,
            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)
                .background(Palette.Gray, androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                .verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(10.dp),
        )
    }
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
    vm.noticeSummary.forEach { (id, sum) ->
        val label = vm.servers.firstOrNull { it.id == id }?.name ?: id
        val parts = buildList {
            add("sent ${sum.sent}")
            if (sum.limited.isNotEmpty()) add("skipped, out of usage: ${sum.limited.joinToString(", ")}")
            if (sum.waiting.isNotEmpty()) add("skipped, waiting on a question: ${sum.waiting.joinToString(", ")}")
            if (sum.unread.isNotEmpty()) add("skipped, screen not readable: ${sum.unread.joinToString(", ")}")
        }
        Text("$label: ${parts.joinToString("; ")}", color = Palette.Muted, fontSize = 13.sp,
            modifier = Modifier.testTag("notice-summary-$id"))
    }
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

/** 2.2.7: the notice the automatic small-packets fallback shows (it has already switched). */
internal fun smallPacketNotice(server: String) =
    "Switched to small packets for $server for this session: large replies were stalling."
