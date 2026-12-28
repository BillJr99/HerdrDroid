package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.AgentComposers
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.LocalPromptSend
import com.billmongan.herdrdroid.herdr.Occupant
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneControl
import com.billmongan.herdrdroid.herdr.PaneControls
import com.billmongan.herdrdroid.herdr.PanelState
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.UsageOverlay
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.agentListOn
import com.billmongan.herdrdroid.herdr.closePanelAndVerify
import com.billmongan.herdrdroid.herdr.controlOfCommand
import com.billmongan.herdrdroid.herdr.forPhone
import com.billmongan.herdrdroid.herdr.infoPanelOn
import com.billmongan.herdrdroid.herdr.inputLineOf
import com.billmongan.herdrdroid.herdr.inputStatus
import com.billmongan.herdrdroid.herdr.paneBoxEmpty
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.herdr.takesInputDuringBackgroundWork
import com.billmongan.herdrdroid.herdr.takesWhileWorking
import com.billmongan.herdrdroid.herdr.typedPromptFallback
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.ssh.LinkDown
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 2.2.33: a pane's mode, thinking, model and session changes. What the agent takes while it works goes at once
 * ([takesWhileWorking]). Everything else, and any change a check holds back, becomes a queued row that says why it waits and
 * goes by itself. Keys are "server|pane" for a pane and "server|pane|CONTROL" for one control of it.
 */
internal class PaneControlState {
    val waits = mutableMapOf<String, Job>()
    /** The place in the pane's queue ([AppViewModel.QueuedPrompt.id]'s clock) of a change that waits or runs. */
    val place = mutableMapOf<String, Long>()
    var rows by mutableStateOf<Map<String, ControlRow>>(emptyMap())
    /** Send now on a waiting change: the turn it would end, until the user says so. */
    var stopAsk by mutableStateOf<StopAsk?>(null)
    /** The turns ended for a change that has not run yet. */
    val stopped = mutableMapOf<String, Pane>()
    /** The change is done and its agent stands still: the offer to tell it to go on. */
    var goOn by mutableStateOf<GoOn?>(null)
    /** How often a waiting change looks at its pane; tests shorten it. */
    var pollMs = 2_000L

    data class ControlRow(val key: String, val control: PaneControl, val what: String, val why: String)
    data class StopAsk(val key: String, val server: String, val pane: Pane, val what: String)
    data class GoOn(val server: String, val pane: Pane, val what: String)
}

private fun AppViewModel.controlKey(paneId: String, control: PaneControl) = "${ck(paneId)}|$control"

internal var AppViewModel.menuWaitPollMs: Long
    get() = controls.pollMs
    set(value) { controls.pollMs = value }

/** A change asked for before row [id] still waits for [paneId], or any is running there now. */
internal fun AppViewModel.menuAhead(paneId: String, id: Long = Long.MAX_VALUE): Boolean =
    paneControlBusy[ck(paneId)] != null || controls.place.any { it.key.startsWith(ck(paneId) + "|") && it.value < id }

/**
 * Queued rows that go before [paneId]'s change: the older ones, or all of them for one tapped just now. A row that needs a
 * tap, and those that wait behind it, don't count: they may never go.
 */
private fun AppViewModel.rowsAhead(paneId: String, control: PaneControl): Boolean = settling(paneId) ||
    queued.asSequence().filter { it.serverId == current?.id && it.paneId == paneId }.takeWhile { !it.stuck }
        .any { it.id < (controls.place[controlKey(paneId, control)] ?: Long.MAX_VALUE) }

/** The rows of the changes that wait for [paneId], oldest first. */
internal fun AppViewModel.controlRows(paneId: String): List<PaneControlState.ControlRow> =
    controls.rows.values.filter { it.key.startsWith(ck(paneId) + "|") }.sortedBy { controls.place[it.key] ?: Long.MAX_VALUE }
internal fun AppViewModel.menuActionWaiting(paneId: String): Boolean =
    controls.waits.any { it.key.startsWith(ck(paneId) + "|") && it.value.isActive }
internal fun AppViewModel.linkWaitFor(paneId: String): String? = controlRows(paneId).firstOrNull()?.what
/** Why it waits, for its row; nothing with the link down, since the row's title says that. */
internal fun AppViewModel.menuWaitWhy(paneId: String): String? = controlRows(paneId).firstOrNull()?.let(::controlRowNote)
internal fun AppViewModel.controlRowNote(row: PaneControlState.ControlRow): String? = "Waits because ${row.why}.".takeUnless { linkDown }

/** Remove on a waiting change, or a newer choice for the same control. */
internal fun AppViewModel.cancelControlWait(key: String) {
    controls.waits.remove(key)?.cancel()
    controls.place.remove(key)
    val row = controls.rows[key]
    controls.rows = controls.rows - key
    if (controls.stopAsk?.key == key) controls.stopAsk = null
    controls.stopped.remove(key)?.let { offerGoOn(it, row?.what.orEmpty()) }
}

/** Why a change of [control] must wait for [p] now, said briefly, or null when it can go. [now]: the agent takes it while it works. */
private fun AppViewModel.controlHold(p: Pane, control: PaneControl, now: Boolean): String? {
    val status = queueStatus(p)
    return when {
        linkDown -> LINK_HOLD
        locked -> LOCK_HOLD
        keptQuiet -> AWAY_HOLD
        // 2.2.15: a Claude pane whose only activity is a background task or shell is idle for this.
        status == Status.WORKING && !now -> p.agentName + IS_WORKING
        status == Status.NEEDS_YOU -> "${p.agentName} is waiting for an answer"
        paneControlBusy[ck(p.id)] != null -> "the last change is still being checked"
        // What the agent takes mid-turn never stands behind a message that waits for the turn to end, and a mode behind none.
        now && (status == Status.WORKING || control == PaneControl.MODE || control == PaneControl.APPROVALS) -> null
        rowsAhead(p.id, control) -> "what you sent before it goes first"
        else -> null
    }
}

/** The pane for a menu action, or why it can't go now. A missing pane has no reason. */
internal fun AppViewModel.paneReady(paneId: String, what: String, control: PaneControl = PaneControl.SESSION, now: Boolean = false): Pair<Pane?, String?> {
    val p = pane(paneId) ?: return null to null
    return controlHold(p, control, now)?.let { null to "$what: $it." } ?: (p to null)
}

/**
 * The pane for a menu action, or null when it waits: a pane that can't take it now never turns it away. [retry] runs once
 * the pane is ready, under every check again.
 */
internal fun AppViewModel.paneIdle(paneId: String, what: String, control: PaneControl = PaneControl.SESSION, now: Boolean = false, retry: () -> Unit): Pane? {
    val p = pane(paneId) ?: return null
    val why = controlHold(p, control, now)
    if (why != null) { waitThenRun(current?.id ?: return null, p, what, why, control, now, retry); return null }
    // This choice is the newest: an older one that still waits is over.
    val key = controlKey(paneId, control)
    if (controls.waits[key] != null) cancelControlWait(key)
    return p
}

/**
 * 2.2.15 ("no refusals allowed, always fix and proceed"): shows the action as a queued row that says why it waits, and runs
 * [action] once the pane is ready, still on this server and with the same agent and session. [action] runs every check again
 * (a fresh read, no draft, no question or panel); if one still holds, it waits again. 2.2.33: like a held message, it stays
 * through a lost link, the app lock, time away and a long turn, until it goes, you remove it or another session is there.
 * [server] and [occupant] are those it was chosen for, also when another server is open by the time a check holds it.
 */
private fun AppViewModel.waitThenRun(server: String, occupant: Pane, what: String, why: String, control: PaneControl, now: Boolean, action: () -> Unit) {
    val paneId = occupant.id
    val busyKey = "$server|$paneId"
    val key = "$busyKey|$control"
    // A new or another session ends what still waited for this one.
    if (control == PaneControl.SESSION) controls.rows.keys.filter { it.startsWith("$busyKey|") && it != key }.forEach(::cancelControlWait)
    // Its own retry keeps its place; a newer action goes after what was sent since the one it replaces.
    // The older one's end clears its place, so the new place is taken after it.
    val older = controls.waits.remove(key)
    older?.cancel()
    if (older != null || key !in controls.place) controls.place[key] = System.nanoTime()
    controls.rows = controls.rows + (key to PaneControlState.ControlRow(key, control, what, why))
    DiagLog.log("menu", "$paneId: $what waits")
    val job = viewModelScope.launch {
        while (isActive) {
            delay(controls.pollMs)
            // 2.2.20: with another server open it waits here, like a queued message.
            if (current?.id != server) continue
            if (!foreground && !refreshAppLock()) continue
            val p = pane(paneId) ?: continue
            if (!p.sameCardOccupant(occupant)) {
                controls.stopped.remove(key)
                error = "$what: not done, because another agent or session is in the pane now."
                return@launch
            }
            val hold = controlHold(p, control, now) ?: break
            val say = if (why == MODE_PASSES && hold.endsWith(IS_WORKING)) why else hold
            controls.rows[key]?.takeIf { it.why != say }?.let { controls.rows = controls.rows + (key to it.copy(why = say)) }
        }
        if (!isActive) return@launch
        controls.waits.remove(key)
        // From here Remove could not stop it, so its row goes. A check that holds it brings the row back.
        controls.rows = controls.rows - key
        DiagLog.log("menu", "$paneId: $what: the pane is ready, running it now")
        action()
        // It keeps its place until it ran: what was sent after it goes after it, also when it has to wait again.
        while (paneControlBusy[busyKey] != null) delay(200)
        if (controls.waits[key] == null) {
            settledAt[busyKey] = android.os.SystemClock.elapsedRealtime()
            controls.stopped.remove(key)?.let { offerGoOn(it, what) }
        }
    }
    controls.waits[key] = job
    job.invokeOnCompletion {
        if (controls.waits[key] === job || controls.waits[key] == null) {
            controls.waits.remove(key); controls.place.remove(key); controls.rows = controls.rows - key
            if (controls.stopAsk?.key == key) controls.stopAsk = null
        }
    }
}

// ---- Send now -----------------------------------------------------------------------------------------

/** Whether Send now on [row] has a turn to end: its agent is at work, and nothing else holds the change. */
internal fun AppViewModel.canStopFor(row: PaneControlState.ControlRow, paneId: String): Boolean =
    !linkDown && !locked && pane(paneId)?.let { queueStatus(it) == Status.WORKING && it.agent != null } == true

internal fun AppViewModel.askControlNow(row: PaneControlState.ControlRow, paneId: String) {
    val p = pane(paneId)?.takeIf { canStopFor(row, paneId) } ?: return
    controls.stopAsk = PaneControlState.StopAsk(row.key, current?.id ?: return, p, row.what)
}

/** What ending the turn costs, before it is ended. */
internal fun stopAskText(agentName: String): String =
    "$agentName can't take this while it works. Send now stops what it is doing: the step it is on and the rest of its answer are lost. " +
        "Files it already changed stay changed. The app then makes the change and offers to tell $agentName to go on."

/** Stop and change: ends the turn once, only while the same session still works. The waiting change then goes by itself. */
internal fun AppViewModel.confirmControlNow() {
    val ask = controls.stopAsk ?: return
    controls.stopAsk = null
    val h = herdr
    val connection = h?.connectionIdentity
    if (h == null || linkDown || current?.id != ask.server || controls.waits[ask.key]?.isActive != true) return
    viewModelScope.launch {
        val fresh = quietly { if (it === h) it.panes().singleOrNull { p -> p.id == ask.pane.id } else null }
        when {
            // Another server or connection came up during the read: its pane of the same id is not the one you confirmed.
            current?.id != ask.server || herdr !== h || h.connectionIdentity !== connection || fresh == null ->
                "Not stopped: the pane couldn't be read just then. The change still waits.".let {
                    if (current?.id == ask.server) flash(it) else noteSendProblem(ask.server, ask.pane.id, it)
                }
            !fresh.sameCardOccupant(ask.pane) || controls.waits[ask.key]?.isActive != true -> {}
            // The turn ended meanwhile: the change goes by itself, and nothing is lost.
            inputStatus(fresh) != Status.WORKING -> {}
            else -> { controls.stopped[ask.key] = fresh; stopPane(fresh) }
        }
    }
}

private fun AppViewModel.offerGoOn(pane: Pane, what: String) {
    controls.goOn = PaneControlState.GoOn(current?.id ?: return, pane, what)
}

/** Go on: one message, through the usual send. It waits like any other when the agent can't take it yet. */
internal fun AppViewModel.confirmGoOn() {
    val g = controls.goOn ?: return
    controls.goOn = null
    val p = pane(g.pane.id) ?: return
    if (current?.id == g.server && p.sameCardOccupant(g.pane)) sendMessage(p, GO_ON_TEXT)
}
internal const val GO_ON_TEXT = "Go on with what you were doing before I stopped you."

// ---- The write ----------------------------------------------------------------------------------------

internal inline fun <T> AppViewModel.controlling(paneId: String, what: String, block: () -> T): T {
    val key = ck(paneId)
    paneControlBusy = paneControlBusy + (key to what)
    try { return block() } finally { paneControlBusy = paneControlBusy - key }
}

/** What a menu action writes into the pane, through [menuWrite]: keys, or one command and Enter. */
internal sealed interface MenuInput {
    data class Keys(val keys: List<String>) : MenuInput
    data class Command(val text: String) : MenuInput
}

private const val IS_WORKING = " is working"
/** A mode key that could land on an approve-all mode mid-turn (Claude's Bypass) would let the turn's tools run unasked. */
private const val MODE_PASSES = "the way there can pass a mode that approves everything, so it goes when the turn is over"

/** Menu-write outcomes that are never retried by themselves (it may have gone in; it can't be checked; it isn't yours any more). */
/** The mode a key was chosen for is not on the write's own fresh read any more: no key goes, and the way is worked out again. */
private const val MODE_MOVED = "its mode is being changed at the computer"
private const val MENU_UNCERTAIN = "the app couldn't confirm it went in; check the pane"
private const val MENU_NO_IDENTITY = "herdr doesn't say which session is in the pane, so it can't be checked"
private const val MENU_OTHER_SESSION = "another agent or session is in the pane now"
private fun waitsOut(why: String) = why != MENU_UNCERTAIN && why != MENU_NO_IDENTITY && why != MENU_OTHER_SESSION

/**
 * One menu write (2.2.0, from Grok's review): through the same guarded path as a normal send. The
 * pane's dispatch lane and write gate, a fresh read of the pane and its screen, the same occupant
 * and connection, an empty input line with no draft, no question, dialog or usage panel, and no other
 * write of the app's going in. The agent is idle, or with [now] at work on a turn that takes it. A command
 * goes as herdr's agent prompt (on herdr-core an unforced `hc send`), never typed over a question.
 * [begun]: a mode switch already pressed a key, so it finishes behind the app lock too. [own]: the box
 * holds exactly this text, which the app typed. [listIs]: for the Esc that closes the agent's own list, true when the fresh
 * screen still shows that list; it takes the place of the empty input box, and of herdr's "blocked" for the same list. Null when it went; otherwise why it didn't.
 */
internal suspend fun AppViewModel.menuWrite(
    paneId: String, t: MenuTarget, input: MenuInput, now: Boolean = false, begun: Boolean = false, own: String? = null,
    listIs: ((String) -> Boolean)? = null, check: ((String) -> String?)? = null,
): String? {
    if (hermesUnconfirmed(paneId)) return "Hermes has not confirmed that session yet"
    /** What of the app's own stands in the way. A message that waits does not: it goes after the change. */
    fun appHold(): String? = when {
        current?.id != t.server || herdr !== t.h -> "another server is open"
        linkDown || t.h.connectionIdentity !== t.connection -> LINK_HOLD
        locked && !begun -> LOCK_HOLD
        keptQuiet && !begun -> AWAY_HOLD
        (t.server to paneId) in answeringCards -> "your answer is still on its way to it"
        queued.any { it.serverId == t.server && it.paneId == paneId && it.inFlight() } -> "a message is going in just now"
        else -> null
    }
    var why: String? = null
    suspend fun styled(id: String) = quietly(allowBackground = true) { if (it === t.h) it.readStyled(id, if (listIs != null) 60 else sendReadLines(t.occupant.agent)) else null }
    val port = object : LocalPromptSend.Port {
        override suspend fun pane(id: String) =
            quietly(allowBackground = true) { if (it === t.h) it.panes().singleOrNull { p -> p.id == id } else null }
                ?.let { if (listIs != null && it.status == Status.NEEDS_YOU) it.copy(status = Status.WORKING) else it }
        override suspend fun viewport(id: String) = quietScreen(id, styled(id)) { styled(id) }
        override suspend fun settled(fresh: Pane, viewport: String, allowed: () -> Boolean) =
            if (own != null || listIs != null) viewport else withoutProvenSuggestion(t.h, fresh, viewport, t.connection, allowed)
        override fun blocked(fresh: Pane, viewport: String): Boolean {
            // 2.2.2: [check] judges the same fresh read (a toggle's mode must still be the one it was chosen for).
            why = when {
                listIs != null -> if (listIs(viewport)) null else "its list isn't open any more"
                own != null -> ownTextHold(fresh, viewport, own) ?: QUESTION_OPEN.takeIf { blocksNormalSend(fresh, viewport) }
                else -> menuWriteBlock(fresh, viewport, now)
            } ?: check?.invoke(viewport)
            return why != null
        }
        override suspend fun send(fresh: Pane, text: String, permit: WritePermit) = when (input) {
            is MenuInput.Keys -> { t.h.sendPermittedKeys(fresh.id, input.keys, t.connection, permit); Unit }
            // 2.2.15: Vibe's command is typed when herdr does not run it; [menuWriteBlock] proved its box empty.
            is MenuInput.Command -> t.h.sendPermitted(if (fresh.status == Status.WORKING) fresh.copy(status = Status.IDLE) else fresh,
                input.text, t.connection, permit, typedFallback = typedPromptFallback(fresh.agent))
        }
    }
    suspend fun once() = localPromptSend.send(t.server, t.occupant, (input as? MenuInput.Command)?.text ?: "",
        { appHold() == null }, port, allowWorking = now, byScreen = true)
    var r = once()
    // Another write is in the pane's lane: it is over in a moment.
    for (i in 0 until 10) if (r.stop == LocalPromptSend.Stop.LANE) { delay(200); r = once() }
    (r.failure as? LinkDown)?.let { if (herdr === t.h) linkLostForPaneRead(it) }
    val name = pane(paneId)?.agentName ?: "the agent"
    return when (r.outcome) {
        LocalPromptSend.Outcome.SENT -> { (input as? MenuInput.Command)?.let { c -> pane(paneId)?.let { noteOwnCommand(t.server, it, c.text) } }; null }
        LocalPromptSend.Outcome.UNCERTAIN -> MENU_UNCERTAIN
        LocalPromptSend.Outcome.NO_IDENTITY -> MENU_NO_IDENTITY
        LocalPromptSend.Outcome.CONNECTION_CHANGED -> LINK_HOLD
        LocalPromptSend.Outcome.REFUSED -> when (r.stop) {
            LocalPromptSend.Stop.LANE -> "another send to it is still going in"
            LocalPromptSend.Stop.CLOSING -> "its pane is being closed"
            LocalPromptSend.Stop.NOT_ALLOWED -> appHold() ?: "the app was busy with it just then"
            LocalPromptSend.Stop.NO_PANE -> "herdr didn't list its pane just then"
            LocalPromptSend.Stop.OTHER_SESSION -> MENU_OTHER_SESSION
            LocalPromptSend.Stop.WORKING -> name + IS_WORKING
            LocalPromptSend.Stop.QUESTION -> "$name is waiting for an answer"
            LocalPromptSend.Stop.SCROLLED -> "its terminal is scrolled back"
            LocalPromptSend.Stop.NO_SCREEN -> "its screen couldn't be read just then"
            LocalPromptSend.Stop.SHELL -> "its input box is in shell mode (\"!\")"
            LocalPromptSend.Stop.BLOCKED -> why ?: "its screen isn't ready"
            LocalPromptSend.Stop.FAILED, null -> "the computer didn't take it (${r.failure?.let(::friendly) ?: "no reason given"})"
        }
    }
}

/** The app's own command still stands in the box; anything else there is someone's text. */
private fun ownTextHold(fresh: Pane, viewport: String, own: String): String? {
    fun squeezed(s: String?) = s?.filterNot { it.isWhitespace() }
    return if (squeezed(inputLineOf(viewport, fresh.agent, menuWrite = true)) == squeezed(own)) null else PaneControls.TYPED
}

private const val QUESTION_OPEN = "a question, dialog or usage panel is open in it"

/** Why a menu write must wait, from the fresh read: the checks of a normal send, said plainly. */
private fun AppViewModel.menuWriteBlock(fresh: Pane, viewport: String, now: Boolean): String? {
    // 2.2.15: Claude Code's composer stays live while its background tasks and shells run.
    if (!now && fresh.backgroundBusy && !takesInputDuringBackgroundWork(fresh.agent)) return "it is running work in the background"
    // 2.2.1: an informational panel over the composer is closed first when it is positively known.
    if (infoPanelOn(fresh.agent, viewport) != null) return panelHold(current?.id, fresh, viewport)
    PaneControls.writeBlock(fresh.agent, viewport)?.let { return it }
    if (blocksNormalSend(fresh, viewport)) return QUESTION_OPEN
    // 2.2.15: a command that may be typed (Vibe) goes only into a box positively read as empty.
    if (typedPromptFallback(fresh.agent) && !paneBoxEmpty(viewport, fresh.agent)) return "its input box couldn't be read as empty"
    return holdReasonFor(fresh.id, viewport, menuWrite = true)
}

/** A menu write that didn't go. A check that can clear holds the action (2.2.15); the few that can't are said, nothing sent. */
internal fun AppViewModel.menuRefused(t: MenuTarget, what: String, why: String, control: PaneControl = PaneControl.SESSION, now: Boolean = false, retry: () -> Unit) {
    if (waitsOut(why)) return waitThenRun(t.server, t.pane, what, why, control, now, retry)
    sayOn(t.server, t.pane.id, "$what: not sent, because $why.")
    DiagLog.log("menu", "${t.pane.id}: $what refused")
}

/** Says what went wrong with a pane of [server]: here when that server is open now, otherwise with the pane, for when it is. */
private fun AppViewModel.sayOn(server: String, paneId: String, text: String) {
    if (current?.id == server) error = text else noteSendProblem(server, paneId, text)
}

/** The guarded identity a menu action keeps: this server, this client and connection, this occupant. */
internal data class MenuTarget(val server: String, val h: Herdr, val connection: Any, val pane: Pane) {
    val occupant = Occupant.of(pane)
}

internal fun AppViewModel.menuTarget(p: Pane): MenuTarget? {
    val h = herdr ?: return null
    val connection = h.connectionIdentity ?: return null
    val server = current?.id ?: return null
    return MenuTarget(server, h, connection, p)
}

/**
 * One command typed into the pane through [menuWrite]; null when it went. 2.2.2 (from review): where
 * typed spaces can't be told from an empty box (Oh My Pi, Copilot), the agent's own delete-to-line-
 * start key goes first, through the same guarded write (a no-op on an empty line), so the command
 * never goes in after spaces as a chat message.
 */
internal suspend fun AppViewModel.menuCommand(paneId: String, t: MenuTarget, text: String, now: Boolean = false, check: ((String) -> String?)? = null): String? {
    AgentComposers.clearKey(t.occupant.agent)?.let { k ->
        menuWrite(paneId, t, MenuInput.Keys(listOf(k)), now, check = check)?.let { return it }
        delay(200)
    }
    return menuWrite(paneId, t, MenuInput.Command(text), now, check = check)
}

/** 2.2.33: [text] was typed but still stands in the box (pi's completion list can take the Enter): Enter, once. */
private suspend fun AppViewModel.finishTyped(paneId: String, t: MenuTarget, text: String, now: Boolean): Boolean {
    val shown = runCatching { readPaneScreen(t.h, paneId, 60) }.getOrNull() ?: return false
    if (ownTextHold(pane(paneId) ?: return false, shown, text) != null) return false
    return menuWrite(paneId, t, MenuInput.Keys(listOf("enter")), now, begun = true, own = text) == null
}

// ---- Mode ---------------------------------------------------------------------------------------------

/** How a mode switch ended without its target: [waits] when nothing was sent yet and a later try can do it. */
private class ModeEnd(val why: String, val waits: Boolean = false)

/** How many times a mode key is tried again, 300 ms apart, once the first one went. */
private const val MODE_KEY_TRIES = 20

/**
 * Switches the pane's permission mode to [target] (2.2.0): presses the agent's own key one step at a
 * time, each press through [menuWrite], and reads the footer after each, until the footer shows
 * [target]. A target the session's cycle doesn't hold goes on round to the starting mode. It never
 * stops on a mode that approves everything that wasn't the confirmed target: it presses on to the
 * start, and if it can't get back it says so loudly, in the chat and as an alert. 2.2.33: it goes while
 * the agent works where the agent takes it, past any message that waits; a check that holds the first
 * key makes it wait, and one that holds a later key is tried again before it says where it stopped.
 */
internal fun AppViewModel.switchMode(paneId: String, target: String, title: String = "Mode") {
    val spec = PaneControls.modeMenus(pane(paneId)?.agent).firstOrNull { it.title == title } ?: return
    fun labelOf(name: String) = (spec.options.firstOrNull { it.name == name }?.label ?: name).substringBefore(" (")
    val label = labelOf(target)
    val control = if (title == "Mode") PaneControl.MODE else PaneControl.APPROVALS
    val now = takesWhileWorking(pane(paneId)?.agent, control)
    val what = "Change the ${title.lowercase()} to $label"
    val again = { switchMode(paneId, target, title) }
    val p = paneIdle(paneId, what, control, now, again) ?: return
    val t = menuTarget(p) ?: return
    viewModelScope.launch {
        var last: String? = null
        var start: String? = null
        /** 2.2.2 (from review): a press after which the mode couldn't be read at all. */
        var unread = false
        suspend fun look() = try { readPaneScreen(t.h, paneId, 60) } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
        suspend fun change(): ModeEnd? {
            var first = look()
            // A footer that is being redrawn shows no mode for a moment.
            for (i in 0 until 4) if (first == null || spec.read(first) == null && !spec.absolute) { delay(300); first = look() }
            if (first == null) return ModeEnd("its screen couldn't be read just then", waits = true)
            var mode = spec.read(first)
            start = mode
            last = mode
            if (mode == target) return null
            // 2.2.2: where the agent has a command for this switch, it goes once, as a menu write,
            // and the screen is read until it shows the target (or the agent's reply names it).
            // The command is chosen from this read; the guarded write's own fresh read must show
            // the same mode, or nothing is sent (a toggle would otherwise flip the other way).
            val cmd = spec.commandFor(mode, target)?.takeIf { mode != null || spec.absolute }
            if (cmd != null) {
                val from = mode
                val held = menuCommand(paneId, t, cmd, now) { v -> if (spec.read(v) != from) "the ${title.lowercase()} is changing at the computer" else null }
                // One that may have gone in is read like one that did.
                if (held != null && held != MENU_UNCERTAIN) return ModeEnd(held, waits = waitsOut(held))
                for (i in 0 until 16) {
                    delay(300)
                    val after = look() ?: continue
                    val said = spec.replied?.invoke(first, after)
                    val seen = said ?: spec.read(after)
                    if (seen != null) last = seen
                    if (seen == target) return null
                    if (PaneControls.unconfirmedApproveAll(spec, seen, target)) return ModeEnd("it shows $seen after $cmd")
                    if (said != null) return ModeEnd("${p.agentName} replied with another mode after $cmd")
                }
                unread = held != null
                // Nothing confirmed: if the command opened the agent's own picker, close it.
                closeOpenedPicker(paneId, t, p.agentName)?.let { return ModeEnd("the screen didn't confirm it after $cmd; $it") }
                return ModeEnd("the screen didn't confirm it after $cmd")
            }
            val begin = mode ?: return ModeEnd("its screen doesn't show the ${title.lowercase()} yet", waits = true)
            if (spec.key.isEmpty()) return ModeEnd("the app has no command from ${labelOf(begin)} to $label; change it at the computer")
            var sw = PaneControls.ModeSwitcher(spec, begin, target)
            var moves = 0
            var step = sw.next(mode)
            val key = spec.keyOn?.invoke(first) ?: spec.key
            var pressed = false
            while (true) {
                when (val s = step) {
                    is PaneControls.Step.Done -> return null
                    is PaneControls.Step.Stop -> return ModeEnd(s.why)
                    PaneControls.Step.Press -> {
                        val before = mode
                        // 2.2.33: never over an approve-all mode while a turn runs; from one, away from it at once.
                        val passes = now && PaneControls.mayPassApproveAll(spec, before ?: begin, target)
                        suspend fun press() = menuWrite(paneId, t, MenuInput.Keys(listOf(key)), now && !passes, begun = pressed) { v ->
                            if (spec.read(stripAnsi(v)) != before) MODE_MOVED else null
                        }
                        var held = press()
                        // Between two modes it doesn't stop for what is over in a moment.
                        if (pressed) for (i in 0 until MODE_KEY_TRIES) if (held != null && held != MODE_MOVED && waitsOut(held)) {
                            delay(300)
                            held = press()
                        }
                        if (held == MODE_MOVED) {
                            // Someone changed it at the computer: this key was for another mode, so the way starts again from here.
                            var there = look()?.let(spec::read)
                            for (i in 0 until 4) if (there == null) { delay(300); there = look()?.let(spec::read) }
                            if (there == null || ++moves > 5) {
                                unread = pressed && there == null
                                return ModeEnd(held, waits = !pressed)
                            }
                            mode = there
                            last = there
                            sw = PaneControls.ModeSwitcher(spec, there, target)
                            step = sw.next(there)
                            continue
                        }
                        if (passes && held?.endsWith(IS_WORKING) == true) held = MODE_PASSES
                        if (held != null && held != MENU_UNCERTAIN) return ModeEnd(held, waits = !pressed && waitsOut(held))
                        pressed = true
                        // The footer redraws after the key; wait for it to change, up to 4 s. No mode on it is a redraw.
                        var seen: String? = null
                        for (i in 0 until 16) {
                            delay(250)
                            seen = look()?.let(spec::read)
                            if (seen != null && seen != before) break
                        }
                        mode = seen
                        last = seen
                        if (seen == null) {
                            // 2.2.2 (from review): an unreadable mode after a press is unknown, never
                            // safe: no more presses, and the alarm below says to check at the computer.
                            unread = true
                            return ModeEnd("the mode couldn't be read after $key")
                        }
                        // It may have gone in, and may still land: the mode on the screen is not certain.
                        if (held != null && seen == before) { unread = true; return ModeEnd(held) }
                        step = if (seen == before) sw.unchanged(seen) else sw.next(seen)
                    }
                }
            }
        }
        controlling(paneId, "Changing the ${title.lowercase()} to $label…") {
            val end = change()
            val gone = end?.waits != true && replaced(t)
            // After the last read: another server can be opened during any of them.
            val away = !stillOn(t)
            when {
                end?.waits == true -> menuRefused(t, what, end.why, control, now && end.why != MODE_PASSES, again)
                gone -> if (!away) error = "$what: not confirmed, because $MENU_OTHER_SESSION."
                end == null -> if (!away) notice = "$title: ${spec.options.firstOrNull { it.name == target }?.label ?: target} (confirmed on screen)"
                PaneControls.unconfirmedApproveAll(spec, last, target) && last != start ->
                    modeAlarm(t, spec.options.firstOrNull { it.name == last }?.label ?: last.orEmpty(), end.why)
                unread -> modeUnknownAlarm(t, end.why)
                else -> ("$title not changed to $label: ${end.why}." + (last?.let { " It is in ${labelOf(it)} now." } ?: ""))
                    .let { if (away) noteSendProblem(t.server, paneId, it) else error = it }
            }
            DiagLog.log("mode", "$paneId: to $target: ${if (end == null) "done" else "not confirmed"}")
        }
        readPane(paneId)
    }
}

/** The app still shows the server and the session a menu action was for. */
private fun AppViewModel.stillOn(t: MenuTarget) =
    current?.id == t.server && herdr === t.h && pane(t.pane.id)?.let(Occupant::of) == t.occupant

/** Another session is in the pane now, by a fresh read of its own server: what the screen shows is not about this one. */
private suspend fun replaced(t: MenuTarget): Boolean {
    val there = try { t.h.panes() } catch (c: CancellationException) { throw c } catch (_: Exception) { return false }
    return there.singleOrNull { it.id == t.pane.id }?.let(Occupant::of) != t.occupant
}

/** A mode warning belongs to the server the change was for, also when another one is open by now. */
private fun AppViewModel.modeWarning(t: MenuTarget, text: String) {
    if (current?.id == t.server) error = text
    noteSendProblem(t.server, t.pane.id, text)
    runCatching {
        Notify.agentError(getApplication<Application>(), t.server, servers.firstOrNull { it.id == t.server }?.name.orEmpty(), t.pane.id, t.pane.agentName, text)
    }
}

/** 2.2.2: a key press left the mode unreadable: not confirmed, said loudly in the chat, as an error and as an alert. */
private fun AppViewModel.modeUnknownAlarm(t: MenuTarget, why: String) {
    val p = t.pane
    if (p.isProbe || probePane(t.server, p.id)) return
    val text = "${p.agentName}'s mode is not confirmed" + (if (why.isNotBlank()) " ($why)" else "") + "; check it at the computer."
    modeWarning(t, text)
}

/**
 * 2.2.2 (from review): after a command that wasn't confirmed, a picker the agent opened instead
 * is closed through [closePanelAndVerify]: Esc only while the same
 * picker, with an Esc hint in its rows, is on two reads in a row, at most twice, and only "closed"
 * once the input box is back. Null when nothing was open; otherwise what happened.
 */
private suspend fun AppViewModel.closeOpenedPicker(paneId: String, t: MenuTarget, agentName: String): String? {
    val agent = pane(paneId)?.agent ?: return null
    // 2.2.33: only the agent's own list of models, levels or sessions. A permission that opened meanwhile has an Esc too.
    fun listOn(v: String): List<String>? {
        val text = forPhone(v)
        val escHint = text.lines().filter { it.isNotBlank() }.takeLast(6).any { Regex("""(?i)\besc\b""").containsMatchIn(it) }
        return if (escHint) agentListOn(text, agent) else null
    }
    fun pickerOn(v: String) = listOn(v) != null
    fun current() = current?.id == t.server && herdr === t.h && t.h.connectionIdentity === t.connection && pane(paneId)?.let(Occupant::of) == t.occupant
    val firstLook = runCatching { readPaneScreen(t.h, paneId, 60) }.getOrNull() ?: return null
    if (inputLineOf(firstLook, agent, menuWrite = true) == "" && !pickerOn(firstLook)) return null
    if (!pickerOn(firstLook)) return "something else is on its screen; check the pane"
    val occupant = t.occupant.toString()
    val outcome = closePanelAndVerify(
        stillCurrent = { current() },
        readState = {
            val v = readPaneScreen(t.h, paneId, 60)
            when {
                pickerOn(v) -> PanelState.Open(UsageOverlay(occupant, v))
                inputLineOf(v, agent, menuWrite = true) == "" -> PanelState.Closed
                else -> PanelState.Stop("the screen shows something else")
            }
        },
        sendEscape = { shown ->
            // 2.2.33: while the agent works the rest of the screen moves on, so the open menu itself is compared, on the
            // guarded write's own fresh read and in the same session.
            val open = listOn(shown.visible)
            open != null && menuWrite(paneId, t, MenuInput.Keys(listOf("esc")), now = true, begun = true, listIs = { listOn(it) == open }) == null
        },
        settle = { delay(PANEL_SETTLE_MS) },
    )
    DiagLog.log("mode", "$paneId: picker after a mode command: " +
        if (outcome.closed) "closed, ${outcome.escapes} Esc" else "not closed, ${outcome.why}")
    return if (outcome.closed) "$agentName opened its own list instead, so it was closed and nothing was changed"
        else "$agentName opened its own list, and it couldn't be closed (${outcome.why}); close it at the computer"
}

/** The mode switch ended on a mode that approves every tool the user didn't pick: said in the chat, as an error and as an alert. */
private fun AppViewModel.modeAlarm(t: MenuTarget, mode: String, why: String) {
    val p = t.pane
    if (p.isProbe || probePane(t.server, p.id)) return
    val text = "${p.agentName} is in $mode, which approves every tool, and the app couldn't switch it back" +
        (if (why.isNotBlank()) " ($why)" else "") + ". Change its mode at the computer now."
    modeWarning(t, text)
}

/** 2.2.33: the app's list of the agent's own menu was left without a choice: the menu is closed in the pane too. */
internal fun AppViewModel.closeAgentMenu(paneId: String) {
    val p = pane(paneId) ?: return
    val t = menuTarget(p) ?: return
    viewModelScope.launch {
        controlling(paneId, "Closing the list…") {
            closeOpenedPicker(paneId, t, p.agentName)?.takeIf { "couldn't be closed" in it && stillOn(t) }?.let { error = "$it." }
        }
        readPane(paneId)
    }
}

/** 2.2.33: a Hermes session picked while Hermes is busy: the switch waits like any other, then checks the list again. */
internal fun AppViewModel.resumeHermesWhenReady(paneId: String, s: com.billmongan.herdrdroid.herdr.PastSession) {
    paneIdle(paneId, "Switch sessions") { resumeHermesWhenReady(paneId, s) } ?: return
    val server = current?.id ?: return
    viewModelScope.launch { resumeHermesSession(paneId, s).onFailure { e -> e.message?.let { sayOn(server, paneId, it) } } }
}

// ---- Thinking and model ---------------------------------------------------------------------------------

/** Sets the pane's thinking level with the agent's own command and confirms it from the screen (2.2.0). */
internal fun AppViewModel.setThinking(paneId: String, level: String) {
    val spec = PaneControls.thinking(pane(paneId)?.agent) ?: return
    if (level !in spec.levels) return
    val cmd = spec.command(level)
    val now = takesWhileWorking(pane(paneId)?.agent, PaneControl.THINKING, cmd)
    val what = "Change the thinking level to $level"
    val again = { setThinking(paneId, level) }
    val p = paneIdle(paneId, what, PaneControl.THINKING, now, again) ?: return
    val t = menuTarget(p) ?: return
    viewModelScope.launch {
        controlling(paneId, "Setting thinking to $level…") {
            suspend fun look() = try { readPaneScreen(t.h, paneId, 80) } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
            val before = look()
            val held = if (before == null) "its screen couldn't be read just then" else menuCommand(paneId, t, cmd, now)
            if (held != null) { menuRefused(t, what, held, PaneControl.THINKING, now, again); return@controlling }
            suspend fun seen(): Boolean {
                for (i in 0 until 16) {
                    delay(300)
                    if (PaneControls.thinkingConfirmed(spec, level, before!!, look() ?: continue)) return true
                }
                return false
            }
            val took = seen() || finishTyped(paneId, t, cmd, now) && seen()
            if (!stillOn(t)) return@controlling
            if (took) {
                notice = "Thinking: $level (confirmed on screen)"
                efforts = efforts + (paneId to level)
            } else {
                val closed = closeOpenedPicker(paneId, t, p.agentName)
                if (stillOn(t)) error = "Sent $cmd, but the screen didn't confirm it. " +
                    (closed?.let { "$it." } ?: "Check the pane: the model may not offer $level.")
            }
        }
        readPane(paneId)
    }
}

/** Types a model command into the pane and presses Enter (the agent's own picker answers it). 2.2.33: mid-turn too, where the agent takes it. */
internal fun AppViewModel.runCommand(paneId: String, command: String, sent: () -> Unit = {}) {
    val control = controlOfCommand(command)
    val now = takesWhileWorking(pane(paneId)?.agent, control, command)
    val value = command.substringAfter(' ', "").substringAfter("--reasoning=").trim()
    val what = (if (control == PaneControl.THINKING) "Change the thinking level" else if (value.isEmpty()) "Open the model list" else "Change the model") +
        if (value.isEmpty()) "" else " to $value"
    val again = { runCommand(paneId, command, sent) }
    val p = paneIdle(paneId, what, control, now, again) ?: return
    val t = menuTarget(p) ?: return
    viewModelScope.launch {
        val why = controlling(paneId, "$what…") {
            menuWrite(paneId, t, MenuInput.Command(command), now)
                .also { if (it == null && value.isNotEmpty()) { delay(700); finishTyped(paneId, t, command, now) } }
        }
        if (why != null) { menuRefused(t, what, why, control, now, again); return@launch }
        if (herdr === t.h && t.connection === t.h.connectionIdentity && (screen as? Screen.Agent)?.paneId == paneId) sent()
    }
}
