package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.hermesApprovalText
import com.billmongan.herdrdroid.questions.sameHermesCommand
import com.billmongan.herdrdroid.questions.hermesCopies
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.questions.WaitingPlace

/** What one chat shows itself: left out of the line under its title bar and of the sheet that the line opens. */
internal class ChatOwn(
    val serverId: String,
    val of: Pane,
    /** The approval requests in the chat, by [com.billmongan.herdrdroid.questions.AskRow.noteKey]. */
    val asks: Set<String>,
    /** The Hermes prompts in the chat, as session and prompt id. */
    private val hermes: Set<Pair<String, String>>,
    private val mirrors: Set<String> = emptySet(),
) {
    fun pane(server: String, pane: String) = server == serverId && (pane == of.id || pane in mirrors)
    fun draws(session: String, prompt: String) = session to prompt in hermes
}

/** [liveSession]: the Hermes conversation that the pane's live chat shows, when it does. */
internal fun AppViewModel.chatOwn(pane: Pane, liveSession: String?): ChatOwn? {
    val server = current?.id ?: return null
    val hermes = when {
        !pane.agent.equals("hermes", true) -> emptyList()
        liveSession != null -> hermesPromptCards.filter { it.session.id == liveSession }.map { it.key.sessionId to it.key.promptId }
        else -> hermesGatewayPrompts.map { it.sessionId to it.promptId }
    }
    val asks = waiting.chat.rows(server, pane, newestText(pane)).map { it.noteKey }
    if (!pane.agent.equals("hermes", true) && !com.billmongan.herdrdroid.herdr.HermesTelegramScreen.identified(pane))
        return ChatOwn(server, pane, asks.toSet(), hermes.toSet())
    val entries = visibleQuestions().filter { it.source.serverId == server &&
        (it.source.pane.agent == "hermes" || com.billmongan.herdrdroid.herdr.HermesTelegramScreen.identified(it.source.pane)) }
    val own = entries.singleOrNull { it.source.pane.id == pane.id && it.state == EntryState.READY }
    val command = own?.prompt?.hermesApprovalText()
    val shown = hermes.toMutableSet()
    val mirrors = mutableSetOf<String>()
    if (command != null) {
        val key = "$server|${pane.id}"
        val pairs = hermesCopies(entries)
        (pairs[key] ?: pairs.entries.firstOrNull { it.value == key }?.key)?.let { mirrors += it.removePrefix("$server|") }
    }
    for (g in hermesGatewayPrompts) {
        if (!g.isApproval || !g.commandWhole) continue
        val id = g.sessionId to g.promptId
        if (sameHermesCommand(command, g.command)) shown += id
        if (id in shown) entries.filter { it.state == EntryState.READY && sameHermesCommand(it.prompt?.hermesApprovalText(), g.command) }
            .forEach { mirrors += it.source.pane.id }
    }
    return ChatOwn(server, pane, asks.toSet(), shown, mirrors)
}

/**
 * 2.3.0: the "Waiting on you" list as a sheet over the open chat, without what the chat shows itself. The chat stays as it
 * is underneath. It is drawn in the app's own window, so the code page is kept off screenshots here too.
 */
@Composable
internal fun WaitingSheet(vm: AppViewModel, pane: Pane?, liveSession: String?) {
    if (!vm.waitingSheet || pane == null) return
    val own = vm.chatOwn(pane, liveSession) ?: return
    val close = { vm.waitingSheet = false }
    val focus = LocalFocusManager.current
    LaunchedEffect(Unit) { focus.clearFocus(force = true) }
    BackHandler(enabled = !vm.drawerOpen) { close() }
    val place = remember { WaitingPlace() }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)).pointerInput(Unit) { detectTapGestures { close() } }
        .systemBarsPadding().imePadding(), contentAlignment = Alignment.BottomCenter) {
        Surface(Modifier.fillMaxSize().padding(top = 32.dp)
            // A tap on the sheet's own text or empty space is not one on the dark edge that closes it.
            .pointerInput(Unit) { detectTapGestures { } }.testTag("waiting-sheet"), shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp), color = Palette.Ground) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    BarTitle("Waiting on you", color = Palette.Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = { close(); vm.screen = Screen.Questions }, modifier = Modifier.testTag("waiting-sheet-all")) { Text("See all") }
                    TextButton(onClick = close, modifier = Modifier.testTag("waiting-sheet-close")) { Text("Close") }
                }
                WaitingList(vm, "sheet", own, place)
            }
        }
    }
}
