package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.PhoneReport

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.BuildConfig
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.ago
import com.billmongan.herdrdroid.herdr.shortLabel
import com.billmongan.herdrdroid.openIssue
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.saveCrash
import com.billmongan.herdrdroid.voice.HandsFreeService
import com.billmongan.herdrdroid.voice.LocalVoiceUi
import com.billmongan.herdrdroid.voice.VoiceRoute
import com.billmongan.herdrdroid.voice.VoiceUi
import com.billmongan.herdrdroid.voice.voiceCommandHelp

/** 2.3.5: Settings is a short list. A tap opens a section as a page of its own, and Back returns to the same place in the list. */
@Composable
fun SettingsScreen(vm: AppViewModel, back: Screen) {
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding().imePadding()) {
        PageBar("Settings") { vm.screen = back }
        ScreenToast()
        Column(Modifier.fillMaxSize().verticalScroll(rememberPlace(vm, "settings")).padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            OutlinedTextField(vm.settingsFind, { vm.settingsFind = it }, singleLine = true, label = { Text("Find a setting") },
                modifier = Modifier.fillMaxWidth().testTag("settings-find"))
            if (vm.settingsFind.isNotBlank()) {
                val found = findSettings(vm.settingsFind)
                if (found.isEmpty()) SettingNote("Nothing found.")
                else SettingsGroup { found.forEach { e -> key(e.label) { SettingLink(e.label, e.where, "settings-found") { vm.openSetting(e) } } } }
            } else {
                SettingsGroup { SettingsPart.entries.filter { it.inSettings }.forEach { p -> key(p) {
                    SettingLink(p.title, vm.settingsSummary(p), "settings-${p.name.lowercase()}") { vm.openPart(p) }
                } } }
                SettingNote("Notifications, Voice Control and Diagnostics are in the left menu. Everything else is on the page that it belongs to; the search above finds it.")
            }
        }
    }
}

@Composable
private fun SettingsGroup(rows: @Composable () -> Unit) =
    Surface(shape = RoundedCornerShape(16.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line)) { Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) { rows() } }

/** The bar of a settings page. */
@Composable
internal fun PageBar(title: String, onBack: () -> Unit) = Surface(color = Palette.Card, border = BorderStroke(1.dp, Palette.Line)) {
    Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Back" }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = Palette.Ink) }
        BarTitle(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Palette.Ink)
    }
}

/** Choosing a theme or palette rebuilds every screen, so how far a page was scrolled is kept in the view model. */
@Composable
internal fun rememberPlace(vm: AppViewModel, page: String): androidx.compose.foundation.ScrollState {
    val scroll = remember(page) { androidx.compose.foundation.ScrollState(vm.pagePlaces[page] ?: 0) }
    LaunchedEffect(scroll) { snapshotFlow { scroll.value }.collect { vm.pagePlaces[page] = it } }
    return scroll
}

/** One page of settings: a section of Settings, or a page that the left menu opens. */
@Composable
internal fun SettingsPartScreen(vm: AppViewModel, page: Screen.Part) {
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding().imePadding()) {
        PageBar(page.part.title) { vm.screen = page.back }
        ScreenToast()
        Column(Modifier.fillMaxSize().verticalScroll(rememberPlace(vm, page.part.name)).padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            when (page.part) {
                SettingsPart.APPEARANCE -> AppearanceSettings(vm)
                SettingsPart.LOCK -> Section("When the app starts") {
                    SettingSwitch("Ask for my fingerprint when HerdrDroid opens", vm.appLock, "Your fingerprint or the phone's screen lock",
                        "One unlock when the app starts, for every server. After it, the app checks all your servers at once: whether each is up, its agents, and their usage limits.") { vm.changeAppLock(it) }
                }
                SettingsPart.CHATS -> {
                    Section("Saved messages") {
                        SavedMessagesSetting(vm)
                        SettingNote("Pick one from the menu next to the message box, or hold it there to send it.")
                    }
                    // 2.3.6 (hd236-drafts C): a draft left sitting is sent by the app itself, on by default.
                    SettingSwitch("Send stuck drafts", vm.stuckDrafts.on,
                        "Text typed at the computer sits in the agent's box for 20 seconds",
                        "A draft that has not changed for 20 seconds is sent on its own, so nothing you typed is left hanging. " +
                            "It never sends while a question, approval, picker, password, code or shell prompt is on screen, into a shell, " +
                            "on placeholder text, or on a slash or ! command.",
                        "send-stuck-drafts") { vm.stuckDrafts.change(it) }
                    Section("Finished turns") { TurnProofSetting(vm) }
                    Section("Undo to here") { UndoSetting(vm.undoHere.on, vm.undoHere::change) }
                }
                SettingsPart.MESSAGING -> Section(null) { AgentMessagingSettings(vm) }
                SettingsPart.UPDATES -> UpdatesSettings(vm, page)
                SettingsPart.VOICE -> LocalVoiceUi.current?.let { VoiceSettings(it, HandsFreeService.active, vm.appLock) } ?: SettingNote("Voice Control is not available on this phone.")
                SettingsPart.NOTIFICATIONS -> NotificationSettings(vm)
                SettingsPart.DIAGNOSTICS -> {
                    Section("Reports") { ReportsSetting(vm) }
                    Section("Agent debug tools") { PaneDiagnostics(vm, page.back) }
                    Section("Connection log") { Diagnostics(vm) }
                    Section("Bench mode") {
                        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { vm.screen = Screen.Bench(page) }) { Text("Bench mode…") }
                        SettingNote("The checks on a real phone before a release.")
                    }
                }
                SettingsPart.TIMED -> Section("Answer by itself") { TimedDefaultSetting(vm) }
            }
        }
    }
}

@Composable
private fun AppearanceSettings(vm: AppViewModel) {
    Section("Date order") {
        Column(Modifier.selectableGroup()) {
            SettingChoice("MM/DD", !vm.prefs.dayFirst) { vm.prefs.dayFirst = false }
            SettingChoice("DD/MM", vm.prefs.dayFirst) { vm.prefs.dayFirst = true }
        }
    }
    Section("Quota and hold times") {
        Column(Modifier.selectableGroup()) {
            SettingChoice("12-hour (3:05 PM)", !vm.prefs.quotaClock24) { vm.prefs.quotaClock24 = false }
            SettingChoice("24-hour (15:05)", vm.prefs.quotaClock24) { vm.prefs.quotaClock24 = true }
        }
    }
    CurrencySettings(vm)
    Section("Theme") { Column(Modifier.selectableGroup()) { ThemeMode.entries.forEach { m -> key(m) { SettingChoice(m.label, vm.themeMode == m) { vm.setTheme(m) } } } } }
    // Only the palettes for the look in use now (with Match phone, whichever the phone shows).
    Section("Palette") {
        Column(Modifier.selectableGroup()) {
            if (Palette.dark) DarkPalette.entries.forEach { p -> key(p) { SettingChoice(p.label, vm.darkPalette == p) { vm.chooseDarkPalette(p) } } }
            else LightPalette.entries.forEach { p -> key(p) { SettingChoice(p.label, vm.lightPalette == p) { vm.chooseLightPalette(p) } } }
        }
        SettingNote(if (Palette.dark) "Switch to Light above to choose a light palette." else "Switch to Dark above to choose a dark palette.")
    }
    Section("Reading font") {
        SettingNote("For the agent's replies. Tables, code and the terminal keep the monospace font.")
        Column(Modifier.selectableGroup()) {
            ReadingFont.entries.forEach { f -> key(f) {
                SettingChoice(f.label, vm.readingFont == f, "Done. All 16 tests pass, and the APK is ready.", noteFont = f.family) { vm.chooseReadingFont(f) }
            } }
        }
    }
}

@Composable
private fun NotificationSettings(vm: AppViewModel) {
    val askNotify = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted -> vm.changeWatching(granted) }
    Section("Alerts") {
        SettingSwitch("Tell me when an agent needs me", vm.watching, "Also when one stops with an error",
            info = "While connected, the app keeps watching in the background (a quiet \"Watching\" notification shows) and alerts you when an agent starts waiting on you " +
                "or stops with an error, with its first two choices, Esc and Reply as buttons. A button answers only if the same question is still on screen. " +
                "Agents are checked every 3 seconds. Alerts are made on the phone from what it reads over SSH; nothing is set up or left running on the computer. Watching uses some battery.\n\n" +
                "A message or answer that failed sounds too. Finished agents and other news wait in one silent notification. " +
                "To hear when one agent finishes, long-press it in the agent list and choose Tell me when it finishes.") { on ->
            if (on && android.os.Build.VERSION.SDK_INT >= 33) askNotify.launch(android.Manifest.permission.POST_NOTIFICATIONS) else vm.changeWatching(on)
        }
        SettingSwitch("Watch my other servers too", vm.watchOthers, "Those that sign in without asking",
            info = "Servers that sign in without asking (a key or a saved password; fingerprint-locked ones once unlocked) are checked every 5 seconds with alerts on (15 without), " +
                "and their agents are listed under the ones on this server. A server reached over a WebSocket is watched only while the app is open, so it can sleep when you're away.") { vm.changeWatchOthers(it) }
        // 2.3.5 (the tour): the sounds note belongs with the alerts it explains.
        SettingNoteInfo("The app makes a sound only when an agent needs you or something failed.",
            "The app makes a sound only when an agent needs you or stops with an error, when a message or answer fails, or when an agent you follow finishes. " +
                "The rest waits in one silent notification. Notification settings you changed in Android stay as they are.", "sounds")
    }
    // 2.3.5 (the tour): the card opens without a title, because its first row is the Morning summary switch itself.
    Section(null) { MorningSetting(vm.away::saveCounts) }
    // 2.3.5 (the tour): the card repeats its own first row, so it opens without a title.
    Section(null) { QuietHoursSetting() }
}

@Composable
private fun TimedDefaultSetting(vm: AppViewModel) {
    SettingSwitch("Pick a reversible recommended option after a wait", vm.timedDefaultEnabled, "Never an approval, and never anything risky",
        "Off by default. When on, a menu whose recommended option is marked reversible is answered with that option after the wait below, unless you tap Keep waiting on its card. " +
            "It never answers an approval or permission card, or anything risky, and it never guesses: a menu without the word reversible is left alone.") { vm.changeTimedDefaultEnabled(it) }
    var minutesText by remember { mutableStateOf(vm.timedDefaultMinutes.toString()) }
    OutlinedTextField(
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

/** The end of the Usage screen. */
@Composable
internal fun UsageAlertSetting(vm: AppViewModel) = Section("Usage alerts") {
    SettingSwitch("Tell me when a limit passes 80% or 95%, or resets", vm.alertUsage, "In the silent notification",
        "The app checks five-hour limits every 5 minutes, daily limits every 15 minutes, weekly limits every 30 minutes and monthly limits every hour. At 90% it checks every 5 minutes. Pull down on Usage to check sooner. Between checks, the app labels estimates based on token counts and two readings of the same limit. Only real readings trigger alerts. It joins the silent summary, unless you set Usage limits to sound in Android's notification settings.") { vm.changeAlertUsage(it) }
}

@Composable
private fun UpdatesSettings(vm: AppViewModel, page: Screen.Part) {
    val u = vm.updates
    val plugins = vm.pluginChecks.updates
    Section("Check for updates") {
        com.billmongan.herdrdroid.update.UpdateSettings(
            installedVersion = u.installedVersion,
            checkOnLaunch = u.checkOnLaunch,
            lastCheckAt = u.lastCheckAt,
            checking = u.checking || plugins.checking,
            note = u.note,
            onCheckOnLaunch = u::changeCheckOnLaunch,
            onCheckNow = { u.checkNow(); plugins.checkAll() },
        )
        if (u.newer != null) androidx.compose.material3.Button(onClick = u::offer, modifier = Modifier.testTag("app-update")) { Text("Install HerdrDroid ${u.newer?.version}") }
    }
    Section("Plugins on your servers") {
        if (u.newer != null) SettingNote("Install the app first. It brings the newest plugins, and asks about them when it starts again.")
        PluginCheckResult(vm)
    }
    Section("This version") {
        OutlinedButton(onClick = { vm.openWhatsNew() }, modifier = Modifier.testTag("whats-new")) { Text("What's new") }
        // 2.2.17: the hidden parser self-check opens after seven taps on the version row.
        var versionTaps by remember { androidx.compose.runtime.mutableIntStateOf(0) }
        Text(
            "HerdrDroid ${BuildConfig.VERSION_NAME}", color = Palette.Muted, fontSize = 13.sp,
            modifier = Modifier.heightIn(min = 48.dp).clickable {
                versionTaps++
                if (versionTaps >= 7) { versionTaps = 0; vm.screen = Screen.ParserSelfCheck(page) }
            }.padding(vertical = 14.dp),
        )
    }
}

@Composable
internal fun VoiceSettings(voice: VoiceUi, active: Boolean, appLock: Boolean) {
    Section("Hands-free") {
        SettingSwitch("Voice Control", voice.enabled, "Speak to your agents, by the chat's microphone or hands-free", onChange = voice.setEnabled)
        TextButton(enabled = active || voice.enabled, onClick = if (active) voice.stopHandsFree else voice.startHandsFree) {
            Text(if (active) "Stop hands-free" else "Start hands-free")
        }
        SettingNote(when {
            active -> "Hands-free is on. Stop it here or from its notification to restore normal app-lock checks."
            !voice.enabled -> "Turn on Voice Control to start a hands-free session."
            appLock -> "Unlock HerdrDroid and start hands-free yourself. App unlock prompts wait until the session ends."
            else -> "Hands-free listens only after you start it. It can continue when Android locks the screen."
        })
    }
    // 2.3.5 (the tour): one choice is no setting; the section waits until there are two.
    val routes = if (android.os.Build.VERSION.SDK_INT >= 31) VoiceRoute.entries else listOf(VoiceRoute.PHONE)
    if (routes.size > 1) Section("Voice audio route") {
        Column(Modifier.selectableGroup()) { routes.forEach { route -> key(route) { SettingChoice(route.label, route == voice.route) { voice.chooseRoute(route) } } } }
        SettingNote("For hands-free and Read aloud. Bluetooth needs Android 12 or later and Phone calls enabled on the Bluetooth device.")
    }
    Section("Voice commands") {
        SettingNoteInfo("Hold the chat mic for a command, or say “Hey Herdr” in hands-free and wait for the tone.",
            "Give one command after each “Hey Herdr.” New completed replies in the open chat are read aloud during a hands-free session.\n\n" +
            "“List questions” checks connected panes. In the open chat, say “Read question” or go straight to “Answer option one.” After the full readback, say “Confirm answer” or “Cancel answer.” " +
            "One-time approvals and denials are supported where the card can be verified. Use the phone for standing permission, typed answers, or complex cards.\n\n" +
            "Use a unique pane name from the drawer. Sending a message directly to another server needs a live Fleet connection and an idle pane.", "voice commands")
        voiceCommandHelp.forEach { Text(it, color = Palette.Ink, fontSize = 14.sp) }
    }
}

@Composable
internal fun Section(title: String?, content: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            title?.let { Text(it, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, color = Palette.Ink, modifier = Modifier.semantics { heading() }) }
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
    // A one-time note (1.4.0: "Debug bundle copied"). A note that went through has no button: it goes by itself (2.3.24).
    vm.notice?.let { notice ->
        if (wentThrough(notice)) QuietNote(notice) else ErrorBanner(notice) { vm.notice = null }
    }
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
                    Text(quotaResetText(it) ?: it, color = Palette.Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(0.9f))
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
 * Save… as the connection log does it: the phone's own file picker, then "Saved." or why not. [text] gives what goes
 * into the file of the name that was asked for.
 */
@Composable
internal fun rememberTextSave(say: (String) -> Unit, text: (String) -> String?): (String) -> Unit {
    val context = androidx.compose.ui.platform.LocalContext.current
    // Kept over a restart while the picker is up.
    var asked by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val save = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            say(runCatching {
                val body = checkNotNull(text(asked)) { "it is no longer on this phone" }
                checkNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(body.toByteArray()) }
                "Saved."
            }.getOrElse { "Couldn't save: ${it.message}" })
        }
    }
    return { name -> asked = name; save.launch(name) }
}

/**
 * The diagnostic log (connections, the WebSocket bridge, SSH steps), with Copy, Save and Clear.
 * It holds no addresses of WebSocket servers, keys, passwords or file contents.
 */
@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
private fun Diagnostics(vm: AppViewModel) {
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

    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.OutlinedButton(enabled = hasEntries, onClick = {
            // 2.2.7: the newest lines, whole, with a note when the oldest were left out.
            val copy = DiagLog.forClipboard()
            clipboard.setText(androidx.compose.ui.text.AnnotatedString(copy))
            note = if (copy.startsWith("(trimmed:")) "Copied the newest lines; use Save for the full log." else "Copied."
        }) { Text("Copy") }
        androidx.compose.material3.OutlinedButton(enabled = hasEntries, onClick = {
            DiagLog.clear()
            hasEntries = false
            note = null
        }) { Text("Clear") }
    }
    ReportActions(vm, vm.current?.id, copy = false, enabled = hasEntries) {
        PhoneReport("diagnostics", DiagLog.text(), vm.current?.id,
            filename = "herdrdroid-diagnostics-${System.currentTimeMillis()}.txt")
    }
    note?.let { Text(it, color = Palette.Blue, fontSize = 13.sp) }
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
                reset = { Text(t.resets?.let { quotaResetText(it) ?: it }.orEmpty(), color = Palette.Muted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
