package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.cogload.CogloadPrefs
import com.billmongan.herdrdroid.cogload.cogloadSession
import com.billmongan.herdrdroid.herdr.CrossServerNotice
import com.billmongan.herdrdroid.plugins.AUTO_APPROVALS
import com.billmongan.herdrdroid.plugins.AUTO_MINUTES
import com.billmongan.herdrdroid.plugins.AUTO_QUESTIONS
import com.billmongan.herdrdroid.plugins.OLDER_STAYS
import com.billmongan.herdrdroid.plugins.PluginHost
import com.billmongan.herdrdroid.plugins.PluginSetting
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.PluginUpdate
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.plugins.updateLine
import com.billmongan.herdrdroid.questions.AdviceMode
import com.billmongan.herdrdroid.store.Server

/**
 * 2.2.33: the plugins of each server. 2.3.6: one check for updates at the top, then each plugin links to its page with its name, one
 * sentence and how it stands. Agent messaging is part of the app and needs no plugin, so it is always here.
 */
@Composable
fun PluginsScreen(vm: AppViewModel, back: Screen) {
    val scroll = rememberPlace(vm, "plugins")
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding().imePadding()) {
        PageBar("Plugins") { vm.screen = back }
        ScreenToast()
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (vm.servers.isNotEmpty()) Section("Updates") {
                val updates = vm.pluginChecks.updates
                OutlinedButton(onClick = { updates.checkAll() }, enabled = !updates.checking, modifier = Modifier.testTag("plugins-check")) {
                    Text(if (updates.checking) "Checking…" else "Check for updates")
                }
                PluginCheckResult(vm)
            }
            SectionHead("On your servers")
            PluginsSettings(vm)
            SectionHead("Built in")
            FoldCard("Agent messaging", "Lets an agent send a message to an agent on another server.",
                if (vm.agentMessagingEnabled) "On" else "Off", "messaging", scroll, open = MESSAGING in vm.pluginChecks.unfolded || vm.seek == SEEK_MESSAGING,
                seek = vm.seek == SEEK_MESSAGING, onSought = { vm.seek = null; vm.pluginChecks.unfolded += MESSAGING },
                onFold = { vm.pluginChecks.unfolded = if (it) vm.pluginChecks.unfolded + MESSAGING else vm.pluginChecks.unfolded - MESSAGING }) { AgentMessagingSettings(vm) }
        }
    }
}

internal const val MESSAGING = "agent-messaging"

@Composable
internal fun SectionHead(text: String) = Text(text, color = Palette.Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })

/** A card that shows its name, one sentence and how it stands. A tap unfolds it in place and brings its head to the top. */
@Composable
internal fun FoldCard(
    name: String, does: String, stands: String, tag: String, scroll: androidx.compose.foundation.ScrollState, open: Boolean, alert: Boolean = false,
    /** Something else opened this one: it goes to the top as after a tap. */
    seek: Boolean = false, onSought: () -> Unit = {}, onFold: (Boolean) -> Unit, content: @Composable () -> Unit,
) {
    var toTop by remember { mutableStateOf(false) }
    val top = remember { floatArrayOf(0f) }
    LaunchedEffect(toTop, seek) {
        if (!toTop && !seek) return@LaunchedEffect
        // The card grows first; only then can the page scroll that far.
        repeat(2) { androidx.compose.runtime.withFrameNanos { } }
        scroll.animateScrollTo(top[0].toInt().coerceAtLeast(0))
        toTop = false
        if (seek) onSought()
    }
    Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp), color = Palette.Card, border = BorderStroke(1.dp, Palette.Line),
        // In the page's own column, so this is how far the page scrolls to have it at the top.
        modifier = Modifier.fillMaxWidth().onGloballyPositioned { top[0] = it.positionInParent().y }.testTag("plugin-$tag")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("plugin-fold-$tag")
                .clickable(onClickLabel = if (open) "Fold" else "Unfold", role = Role.Button) { if (!open) toTop = true; onFold(!open) }
                .semantics { stateDescription = if (open) "Unfolded" else "Folded" },
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(name, color = Palette.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                    Text(does, color = Palette.Muted, fontSize = 13.sp)
                    Text(stands, color = if (alert) Palette.OrangeInk else Palette.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("plugin-stands-$tag"))
                }
                Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = Palette.Muted)
            }
            if (open) content()
        }
    }
}

/** What the check found: nothing to do, or each update with its button. It is the same on Plugins and in Settings, Updates. */
@Composable
internal fun PluginCheckResult(vm: AppViewModel) {
    val updates = vm.pluginChecks.updates
    val ready = updates.ready
    var asking by remember { mutableStateOf<List<PluginUpdate>>(emptyList()) }
    SettingNote(when {
        updates.checking -> "Checking every server…"
        updates.checkedAt > 0 -> "Last checked: ${com.billmongan.herdrdroid.update.lastCheckLabel(updates.checkedAt)}"
        else -> "Not checked yet"
    }, "plugins-checked")
    if (updates.working) Text("Working on your servers…", color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.polite().testTag("plugins-working"))
    else if (!updates.checking && updates.checkedAt > 0 && ready.isEmpty() && updates.asked.isNotEmpty())
        Text(if (updates.edited.isEmpty()) (if (updates.silent.isEmpty() && updates.partly.isEmpty()) "Everything is up to date." else "Up to date on ${updates.asked.joinToString()}.") else "Changed on a server, so the app does not replace it by itself: ${updates.edited.joinToString()}.",
            color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.polite().testTag("plugins-up-to-date"))
    if (updates.silent.isNotEmpty() && !updates.checking) Text("No answer, so not checked: ${updates.silent.joinToString()}", color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("plugins-silent"))
    if (updates.partly.isNotEmpty() && !updates.checking) Text("Could not check: ${updates.partly.joinToString()}", color = Palette.OrangeInk, fontSize = 13.sp, modifier = Modifier.testTag("plugins-partly"))
    ready.forEach { u -> key(u.server, u.plugin) {
        val state = vm.pluginChecks.state(u.server, u.plugin) as? PluginState.Installed
        if (state != null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(updateLine(u.plugin, vm.servers.first { it.id == u.server }.label, state), color = Palette.Ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { asking = listOf(u) }, modifier = Modifier.testTag("plugin-update-now-${u.plugin.key}-${u.server}")) { Text("Update") }
        }
    } }
    if (ready.size > 1) Button(onClick = { asking = ready }, modifier = Modifier.testTag("plugins-update-all")) { Text("Update all") }
    if (asking.isNotEmpty()) {
        val all = asking
        PluginConfirm(vm.pluginChecks.turns, if (all.size == 1) "Update a plugin" else "Update ${all.size} plugins", "Update",
            all.mapNotNull { u -> (vm.pluginChecks.state(u.server, u.plugin) as? PluginState.Installed)?.let { updateLine(u.plugin, vm.servers.first { s -> s.id == u.server }.label, it) } }.joinToString("\n") +
                "\n\n" + updateNotes(vm, all).joinToString("\n\n"),
            onConfirm = { asking = emptyList(); updates.updateAll(all) }, onDismiss = { asking = emptyList() })
    }
}

/** What to know before updates start: the same in the prompt and on the Plugins screen. */
internal fun updateNotes(vm: AppViewModel, all: List<PluginUpdate>): List<String> = listOfNotNull(
    "An update replaces only the app's own files. If you changed one of them, the Plugins screen asks first.",
    OLDER_STAYS.takeIf { all.any { (vm.pluginChecks.state(it.server, it.plugin) as? PluginState.Installed)?.theirs == true } },
    "Hermes loads its plugin at its next restart.".takeIf { all.any { it.plugin.host == PluginHost.HERMES } },
)

@Composable
private fun AgentMessagingSettings(vm: AppViewModel) {
    SettingSwitch("Agent cross-server messaging", vm.agentMessagingEnabled, "It needs no plugin on a server",
        "Ask an agent in its chat to send a message to an agent on another server. While the app is open and unlocked on that chat, the message is checked and delivered, and its card stays in the chat as a record. A message waits for Deliver on its card when it looks like it holds a secret, when it may be quoted text, or when the agent has already proposed 5 in 10 minutes.",
        onChange = vm::changeAgentMessaging)
    // 2.2.19: the Yes/No question is off by default.
    SettingSwitch("Ask before delivering agent messages", vm.askBeforeAgentMessages, tag = "ask-before-agent-messages", enabled = vm.agentMessagingEnabled, onChange = vm::changeAskBeforeAgentMessages)
    CrossServerNoticeSettings(vm)
}

/**
 * 2.1.4: tell each agent, once per session and change in the reachable agents, how to propose a
 * message and which agents on other servers the phone can reach. Acts only while cross-server
 * messaging is on. 2.3.5: what the notice says is in the README, not here.
 */
@Composable
internal fun CrossServerNoticeSettings(vm: AppViewModel) {
    val feature = vm.agentMessagingEnabled
    SettingSwitch("Tell agents about cross-server messaging", feature && vm.crossServerNotice, "One short notice to each agent", enabled = feature, onChange = vm::changeCrossServerNotice)
    NoticeControls(vm, cards = false, enabled = feature && vm.crossServerNotice)
}

/** How often a notice goes, whom it skips, sending it now, and what the last pass did: the same for both notices. */
@Composable
private fun NoticeControls(vm: AppViewModel, cards: Boolean, enabled: Boolean) {
    val about = if (cards) " for questions and approvals" else ""
    val tag = if (cards) "approval-notice" else "notice"
    val hours = if (cards) vm.approvalNoticeHours else vm.crossServerNoticeHours
    fun said(h: Int) = if (h == 0) "Once in a session" else "Every $h hours at most"
    ChoiceMenu("How often: ${said(hours)}", "Choose how often$about", "$tag-hours", CrossServerNotice.HOURS.map { "$it" to said(it) }, enabled) {
        if (cards) vm.changeApprovalNoticeHours(it.toInt()) else vm.changeCrossServerNoticeHours(it.toInt())
    }
    if (hours > 0) SettingNote("A repeat goes only to an agent that has worked since the last one.")
    TextButton(enabled = enabled, onClick = { if (cards) vm.tellApprovalNoticeNow() else vm.tellAgentsNow() },
        modifier = Modifier.testTag("$tag-now")) { Text(if (cards) "Tell them now" else "Tell agents now") }
    // 2.2.15: agents out of usage, or with a question open, are skipped; the result is said per server.
    SettingSwitch("Include agents that are out of usage", vm.noticeIncludeLimited, tag = "$tag-include-limited", enabled = enabled) { vm.noticeIncludeLimited = it }
    NoticeSummaryLines(vm, if (cards) vm.approvalNoticeSummary else vm.noticeSummary, "$tag-summary")
    val pct = vm.crossServerNoticeQuota
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (pct >= 100) "Skip agents at or above 100% of quota (never skip)" else "Skip agents at or above $pct% of quota",
            color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f),
        )
        TextButton(enabled = pct > 50, onClick = { vm.changeCrossServerNoticeQuota(pct - 5) },
            modifier = Modifier.semantics { contentDescription = "Lower quota limit$about" }) { Text("\u2212", fontSize = 22.sp) }
        TextButton(enabled = pct < 100, onClick = { vm.changeCrossServerNoticeQuota(pct + 5) },
            modifier = Modifier.semantics { contentDescription = "Raise quota limit$about" }) { Text("+", fontSize = 22.sp) }
    }
    SettingMore("Those agents are told once their usage falls below it. An agent whose usage is unknown is not skipped. This limit and the switch above it count for both notices, the one about messaging and the one about questions.", "the quota limit$about")
}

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
 * 2.2.33: tell each agent on a server with the Approvals plugin how to ask the user and how approvals are answered here,
 * with one switch for each of [servers]. Installing the plugin turns it on for that server. The cards work without it.
 * 2.3.5: what the notice says is in the README, not here.
 */
@Composable
internal fun ApprovalNoticeSettings(vm: AppViewModel, servers: List<Server> = vm.servers) {
    Text("Tell agents how you answer", color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    servers.forEach { s -> key(s.id) {
        SettingSwitch("On ${s.label}", s.id in vm.approvalNoticeServers, tag = "approval-notice-${s.id}") { vm.changeApprovalNotice(s.id, it) }
    } }
    SettingNote("Each agent there gets a short notice when it is idle.")
    SettingMore("The cards work without it, but with it off an agent may put several questions in one message, stop working while an approval waits, or not say which request it means. On a server without an approval queue, agents get only the part about questions.", "the notice to agents")
    NoticeControls(vm, cards = true, enabled = servers.any { it.id in vm.approvalNoticeServers })
}

@Composable
internal fun CoordinatorAdviceSettings(vm: AppViewModel, servers: List<Server>) {
    val setting = PluginSetting.COORDINATOR_ADVICE
    Text(setting.label, color = Palette.Ink, fontSize = 16.sp)
    if (servers.isEmpty()) SettingNote("Add a server first.")
    if (servers.isNotEmpty()) {
        TextButton(onClick = {
            val enabled = vm.servers.map { it.id }.toSet() + vm.pluginChecks.recommendations.autoAnswerQuestions + vm.pluginChecks.recommendations.autoAnswerApprovals
            enabled.forEach { id ->
                vm.pluginChecks.recommendations.changeAutoAnswerQuestions(id, false)
                vm.pluginChecks.recommendations.changeAutoAnswerApprovals(id, false)
            }
        }, modifier = Modifier.testTag("auto-off-all")) { Text("Turn off automatic answers on all servers") }
        SettingNote("Offline servers can still answer until they reconnect.")
    }
    servers.forEach { s -> key(s.id) {
        if (servers.size > 1) Text(s.label, color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Column(Modifier.selectableGroup().testTag("${setting.key}-${s.id}")) { AdviceMode.entries.forEach { m -> key(m) {
            SettingChoice(m.label, vm.coordinatorAdvice(s.id) == m, tag = "${setting.key}-${m.key}-${s.id}") { vm.changeCoordinatorAdvice(s.id, m) }
        } } }
        val service = vm.pluginChecks.recommendations
        LaunchedEffect(s.id) { service.refresh(s.id) }
        SettingNote(when {
            !vm.coordinatorAdviceEnabled(s.id) -> "Choose Always or Only when the coordinator isn’t busy to get recommendations."
            service.active(s.id) -> "Recommendations are made on this server, also when the phone is off."
            else -> "To get recommendations while the phone is off, install and start Coordinator recommendations in Plugins."
        })
        if (s.id !in vm.coordinatorSync.files) SettingNote("No coordinator is known there yet.", "coordinator-advice-none-${s.id}")
        AutoAnswerSettings(vm, s.id)
    } }
    SettingNote(setting.does)
}

/** 2.3.10: hd238-auto-answer. Both toggles start off; turning one on needs its confirmation, and Cancel leaves it off. */
internal const val AUTO_ANSWER_QUESTIONS_CONFIRM =
    "Answer ordinary questions on this server automatically? The server sends the answer the coordinator " +
        "recommends without asking you again. Requests that need your code will still wait for you."

/** Bill's approved words for the command-approval confirmation (discussion-2310). */
internal const val AUTO_ANSWER_APPROVALS_WARNING =
    "Allow automatic command approvals on this server? The server can approve a command the coordinator " +
        "recommends without asking you again. A mistaken approval could delete files or publish work. " +
        "Requests that need your code will still wait for you."

@Composable
internal fun AutoAnswerSettings(vm: AppViewModel, serverId: String) {
    if (!vm.pluginChecks.recommendations.autoAnswerSupported(serverId) &&
        serverId !in vm.pluginChecks.recommendations.autoAnswerQuestions && serverId !in vm.pluginChecks.recommendations.autoAnswerApprovals) return
    AutomaticControls(vm, serverId)
}

@Composable
internal fun AutomaticControls(vm: AppViewModel, serverId: String) {
    val service = vm.pluginChecks.recommendations
    val delay = service.minutes(serverId)
    val questionsOn = service.effective(serverId, AUTO_QUESTIONS, serverId in service.autoAnswerQuestions)
    val approvalsOn = service.effective(serverId, AUTO_APPROVALS, serverId in service.autoAnswerApprovals)
    if (service.awaitingConfirmation(serverId)) SettingNote("Waiting for this server to confirm the change. Its previous settings may still apply.")
    var minutes by remember(serverId, delay) { mutableStateOf(delay.toString()) }
    androidx.compose.material3.OutlinedTextField(
        value = minutes, onValueChange = { value ->
            if (value.length <= 4 && value.all { it.isDigit() }) {
                minutes = value
                value.toIntOrNull()?.takeIf { it in 1..1440 }?.let {
                    vm.prefs.setAutoMinutes(serverId, it)
                    service.change(serverId, AUTO_MINUTES)
                }
            }
        }, singleLine = true, label = { Text("Wait in minutes (1 to 1440)") },
        isError = (minutes.toIntOrNull() ?: 0) !in 1..1440, modifier = Modifier.testTag("auto-minutes-$serverId")
    )
    val validDelay = (minutes.toIntOrNull() ?: 0) in 1..1440
    val questions = PluginSetting.AUTO_ANSWER_QUESTIONS
    val approvals = PluginSetting.AUTO_ANSWER_APPROVALS
    var pending by remember(serverId) { mutableStateOf<String?>(null) }
    SettingSwitch(questions.label, questionsOn, tag = "${questions.key}-$serverId",
        enabled = validDelay || questionsOn) {
        if (it) pending = questions.key else service.changeAutoAnswerQuestions(serverId, false)
    }
    SettingSwitch(approvals.label, approvalsOn, tag = "${approvals.key}-$serverId",
        enabled = validDelay || approvalsOn) {
        if (it) pending = approvals.key else service.changeAutoAnswerApprovals(serverId, false)
    }
    SettingNote("Both start off. The server needs the current coordinator’s recommendation. Requests that need your code always wait for you.")
    if (pending != null) AlertDialog(
        onDismissRequest = { pending = null },
        modifier = Modifier.testTag("auto-answer-confirm-$serverId"),
        title = { Text("Turn on for ${vm.servers.firstOrNull { it.id == serverId }?.label ?: serverId}?") },
        text = {
            val warning = if (pending == questions.key) AUTO_ANSWER_QUESTIONS_CONFIRM else AUTO_ANSWER_APPROVALS_WARNING
            Text("$warning The server waits $delay minutes and at least two minutes after a recommendation arrives. The coordinator can be wrong. HerdrDroid comes without warranty. You are responsible for what is sent.")
        },
        confirmButton = {
            TextButton(onClick = {
                if (pending == questions.key) service.changeAutoAnswerQuestions(serverId, true)
                else service.changeAutoAnswerApprovals(serverId, true)
                pending = null
            }) { Text("Turn on") }
        },
        dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
    )
}

/** On the Coordinator screen, for every server at once: hold automatic messages for a while. */
@Composable
internal fun MessagePauseSettings(vm: AppViewModel) {
    val context = LocalContext.current
    var pausedUntil by remember { mutableStateOf(CogloadPrefs.quietUntil(context)) }
    var legacyQuiet by remember { mutableStateOf(CogloadPrefs.legacyQuiet(context)) }
    if (legacyQuiet || pausedUntil > System.currentTimeMillis()) {
        // Refresh the button once at expiry, even if the page stays open.
        val deadline = pausedUntil
        if (!legacyQuiet) LaunchedEffect(deadline) {
            kotlinx.coroutines.delay(deadline - System.currentTimeMillis())
            if (pausedUntil == deadline) pausedUntil = 0L
        }
        Button(
            onClick = {
                CogloadPrefs.setQuiet(context, false)
                legacyQuiet = false
                pausedUntil = 0L
                vm.cogloadSession.syncTypingHold()
            },
            modifier = Modifier.testTag("settings-resume-messages"),
        ) { Text("Resume messages now") }
        SettingNote(if (legacyQuiet) "Automatic messages are paused until you tap Resume."
            else "Automatic messages are paused until ${pauseClock(pausedUntil)}. Tap Resume to let them through again.")
    } else {
        Button(
            onClick = {
                CogloadPrefs.setQuiet(context, true)
                pausedUntil = CogloadPrefs.quietUntil(context)
                vm.cogloadSession.syncTypingHold()
            },
            modifier = Modifier.testTag("settings-pause-messages"),
        ) { Text("Pause messages for 15 minutes") }
        SettingNote("Pausing stops server nudges and automatic kickoffs for 15 minutes, then resumes by itself. Typing anywhere also holds them about 20 s after the last key.")
    }
}

/** A pause end time as a phone shows it, for the resume line. */
private fun pauseClock(ms: Long): String =
    java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(ms))
