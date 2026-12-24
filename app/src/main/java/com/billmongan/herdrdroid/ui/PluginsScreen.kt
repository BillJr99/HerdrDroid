package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.cogload.CogloadPrefs
import com.billmongan.herdrdroid.cogload.cogloadSession
import com.billmongan.herdrdroid.herdr.ApprovalNotice
import com.billmongan.herdrdroid.herdr.CrossServerNotice
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.questions.AdviceMode
import com.billmongan.herdrdroid.plugins.PluginSetting
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.store.Server

/**
 * 2.2.33: the plugins of each server, each with its own settings under it. Agent messaging is part of the app and needs no
 * plugin, so its group is always here.
 */
@Composable
fun PluginsScreen(vm: AppViewModel, back: Screen) {
    Column(Modifier.fillMaxSize().background(Palette.Ground).systemBarsPadding()) {
        Surface(color = Palette.Card, border = BorderStroke(1.dp, Palette.Line)) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.screen = back }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Palette.Ink)
                }
                Text("Plugins", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Palette.Ink, modifier = Modifier.semantics { heading() })
            }
        }
        ScreenToast()
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Section("On your servers") { PluginsSettings(vm) }
            Section("Built in") {
                BuiltInMessaging(vm)
                // The coordinator advises without the Approvals plugin too, whose own switch shows only where it is installed.
                val alone = vm.servers.filter { it.id in vm.coordinatorSync.files && !vm.pluginChecks.has(it.id, AppPlugin.APPROVALS) }
                if (alone.isNotEmpty()) CoordinatorAdviceSettings(vm, alone)
            }
        }
    }
}

/** One switch that reads as one item: the whole line can be tapped. */
@Composable
private fun SwitchRow(text: String, on: Boolean, tag: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).then(if (tag == null) Modifier else Modifier.testTag(tag))
            .toggleable(value = on, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = if (enabled) Palette.Ink else Palette.Muted, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Switch(checked = on, enabled = enabled, onCheckedChange = null)
    }
}

@Composable
private fun Note(text: String) = Text(text, color = Palette.Muted, fontSize = 13.sp)

@Composable
private fun BuiltInMessaging(vm: AppViewModel) {
    Text("Agent messaging", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
    AgentMessagingSettings(vm)
}

@Composable
private fun AgentMessagingSettings(vm: AppViewModel) {
    Note("This is part of the app. It needs no plugin on a server.")
    SwitchRow("Agent cross-server messaging", vm.agentMessagingEnabled, onChange = vm::changeAgentMessaging)
    Note("Ask an agent in its chat to send a message to an agent on another server. While the app is open and unlocked on that chat, the message is checked and delivered, and its card stays in the chat as a record. A message waits for Deliver on its card when it looks like it holds a secret, when it may be quoted text, or when the agent has already proposed 5 in 10 minutes.")
    // 2.2.19: the Yes/No question is off by default.
    SwitchRow("Ask before delivering agent messages", vm.askBeforeAgentMessages, "ask-before-agent-messages", vm.agentMessagingEnabled, vm::changeAskBeforeAgentMessages)
    CrossServerNoticeSettings(vm)
}

/**
 * 2.1.4: tell each agent, once per session and change in the reachable agents, how to propose a
 * message and which agents on other servers the phone can reach. Acts only while cross-server
 * messaging is on.
 */
@Composable
internal fun CrossServerNoticeSettings(vm: AppViewModel) {
    val feature = vm.agentMessagingEnabled
    SwitchRow("Tell agents about cross-server messaging", feature && vm.crossServerNotice, enabled = feature, onChange = vm::changeCrossServerNotice)
    Note("Each agent gets one short notice with the message format and the agents on other servers, by name only.")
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
    if (hours > 0) Note("A repeat goes only to an agent that has worked since the last one.")
    TextButton(enabled = enabled, onClick = { if (cards) vm.tellApprovalNoticeNow() else vm.tellAgentsNow() },
        modifier = Modifier.testTag("$tag-now")) { Text(if (cards) "Tell them now" else "Tell agents now") }
    // 2.2.15: agents out of usage, or with a question open, are skipped; the result is said per server.
    SwitchRow("Include agents that are out of usage", vm.noticeIncludeLimited, "$tag-include-limited", enabled) { vm.noticeIncludeLimited = it }
    NoticeSummaryLines(vm, if (cards) vm.approvalNoticeSummary else vm.noticeSummary, "$tag-summary")
    val pct = vm.crossServerNoticeQuota
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (pct >= 100) "Skip agents at or above 100% of quota (never skip)" else "Skip agents at or above $pct% of quota",
            color = Palette.Ink, fontSize = 16.sp, modifier = Modifier.weight(1f),
        )
        TextButton(enabled = pct > 50, onClick = { vm.changeCrossServerNoticeQuota(pct - 5) },
            modifier = Modifier.semantics { contentDescription = "Lower quota limit$about" }) { Text("\u2212") }
        TextButton(enabled = pct < 100, onClick = { vm.changeCrossServerNoticeQuota(pct + 5) },
            modifier = Modifier.semantics { contentDescription = "Raise quota limit$about" }) { Text("+") }
    }
    Note("Those agents are told once their usage falls below it. An agent whose usage is unknown is not skipped. This limit and the switch above it count for both notices, the one about messaging and the one about questions.")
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
 */
@Composable
internal fun ApprovalNoticeSettings(vm: AppViewModel, servers: List<Server> = vm.servers) {
    var draft by rememberSaveable { mutableStateOf<String?>(null) }
    Text("Tell agents how you answer", color = Palette.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    servers.forEach { s -> key(s.id) {
        SwitchRow("On ${s.label}", s.id in vm.approvalNoticeServers, "approval-notice-${s.id}") { vm.changeApprovalNotice(s.id, it) }
    } }
    Note("Each agent there gets a short notice when it is idle. The cards work without it, but with it off an agent may put several questions in one message, stop working while an approval waits, or not say which request it means. On a server without an approval queue, agents get only the part about questions. Your own text goes to every server as you wrote it.")
    val edited = draft
    if (edited == null) {
        Text(vm.approvalNoticeText, color = Palette.Ink, fontSize = 13.sp, modifier = Modifier.testTag("approval-notice-text"))
        TextButton(onClick = { draft = vm.approvalNoticeText }, modifier = Modifier.testTag("approval-notice-edit")) { Text("Edit the text") }
    } else {
        OutlinedTextField(edited, { draft = it.take(CrossServerNotice.MAX_CHARS) },
            label = { Text("What agents are told") }, modifier = Modifier.fillMaxWidth().testTag("approval-notice-field"))
        TextButton(onClick = { vm.changeApprovalNoticeText(edited); draft = null }, modifier = Modifier.testTag("approval-notice-save")) { Text("Save") }
        TextButton(onClick = { draft = null }) { Text("Cancel") }
    }
    if (vm.approvalNoticeText != ApprovalNotice.DEFAULT)
        TextButton(onClick = { vm.changeApprovalNoticeText(""); draft = null }, modifier = Modifier.testTag("approval-notice-reset")) { Text("Reset to default") }
    NoticeControls(vm, cards = true, enabled = servers.any { it.id in vm.approvalNoticeServers })
}

@Composable
internal fun CoordinatorAdviceSettings(vm: AppViewModel, servers: List<Server>) {
    val setting = PluginSetting.COORDINATOR_ADVICE
    Text(setting.label, color = Palette.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    servers.forEach { s -> key(s.id) {
        Text(s.label, color = Palette.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Column(Modifier.selectableGroup().testTag("${setting.key}-${s.id}")) { AdviceMode.entries.forEach { m -> key(m) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = vm.coordinatorAdvice(s.id) == m, role = Role.RadioButton) { vm.changeCoordinatorAdvice(s.id, m) }
                .testTag("${setting.key}-${m.key}-${s.id}"), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = vm.coordinatorAdvice(s.id) == m, onClick = null, modifier = Modifier.padding(end = 10.dp))
                Text(m.label, color = Palette.Ink, fontSize = 15.sp)
            }
        } } }
    } }
    Note(setting.does)
}

/** The Coordinator plugin's setting, for every server at once: hold automatic messages for a while. */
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
        Note(if (legacyQuiet) "Automatic messages are paused until you tap Resume."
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
        Note("Pausing stops server nudges and automatic kickoffs for 15 minutes, then resumes by itself. Typing anywhere also holds them about 20 s after the last key.")
    }
    Note("Each server chooses its own coordinator pane on the Coordinator screen.")
    OutlinedButton(onClick = { vm.drawerOpen = false; vm.screen = Screen.Cogload }) { Text("Open Coordinator") }
}

/** A pause end time as a phone shows it, for the resume line. */
private fun pauseClock(ms: Long): String =
    java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(ms))
