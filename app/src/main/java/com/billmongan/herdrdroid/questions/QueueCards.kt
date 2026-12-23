package com.billmongan.herdrdroid.questions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.notify.Notify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A tap that waits for the connection. [tries]: how often it was sent without an answer. */
internal data class AskHeld(val row: AskRow, val approve: Boolean, val at: Long, val tries: Int)

/** What came of a request, shown for a moment where its card was. */
internal data class AskDone(val row: AskRow, val text: String)

/** "Already approved from Telegram. Nothing was sent." */
internal fun alreadyText(d: AskDecided): String = "Already ${endedText(d)} Nothing was sent."

private fun endedText(d: AskDecided): String = (if (d.approved) "approved" else "denied") + when (d.by) {
    "app" -> " in the app."
    "telegram" -> " from Telegram."
    "code" -> " with a code."
    "shell" -> " in a terminal."
    else -> " somewhere else."
}

/** A terminal on the server for one request that is approved only there. What it printed stays in memory. */
internal class AskTerminal(val row: AskRow) {
    var text by mutableStateOf("")
    var running by mutableStateOf(true)
    val typed = Channel<String>(Channel.UNLIMITED)
    /** The last line sent, which is the answer when the tool then says that it is done. */
    var last = ""
    var job: Job? = null
}

/**
 * 2.2.33: the requests of the approval queue as cards in the chat of the pane that filed them, and of any that names them.
 * A card is built only from
 * the list that [WaitingOnYou] read over the app's own connection, never from what a pane shows or an agent wrote.
 * Everything here is memory only.
 */
internal class QueueCards(private val vm: AppViewModel, private val waiting: WaitingOnYou) {
    /** Rows whose whole command was on the screen. */
    private val seen = mutableStateMapOf<String, Boolean>()
    private val held = mutableStateMapOf<String, AskHeld>()
    /** When the tap that waits was made: sending it and having to wait again starts no new ten minutes. */
    private val tapped = HashMap<String, Long>()
    private val done = mutableStateMapOf<String, AskDone>()
    private var several by mutableStateOf(false)
    /** The requests each server's notification stands for. */
    private val alerted = HashMap<String, Set<String>>()
    private val posted = HashMap<String, Set<String>>()

    // ---- what a chat shows ----

    /**
     * The open requests for [pane]'s chat, the oldest first: its own, and those that [text] in it names, which is all of
     * them for the list itself. While the server is away these are the last known ones.
     */
    fun rows(serverId: String, pane: Pane, text: String = ""): List<AskRow> {
        val all = listOpen(serverId, pane) || namesQueueList(text)
        return waiting.listed().filter { it.serverId == serverId && (all || it.item.namesPane(pane) || it.item.namedIn(text)) }
            .sortedWith(compareBy({ it.item.created }, { it.item.id }))
    }
    /** How many wait on [serverId] besides those in [shown]. */
    fun others(serverId: String, shown: List<AskRow>): Int = waiting.listed().count { it.serverId == serverId && it !in shown }
    /** What came of [pane]'s requests, and of those in [shown] (note keys), which its chat had too. */
    fun done(serverId: String, pane: Pane, shown: Set<String> = emptySet()): List<AskDone> =
        if (vm.locked) emptyList() else done.values.filter { it.row.serverId == serverId && (it.row.item.namesPane(pane) || it.row.noteKey in shown) }.sortedBy { it.row.item.id }

    /** Chats where the list was asked for with Run: they show every request, whatever kind of pane it is, and nothing is typed there. */
    private val lists = mutableStateMapOf<String, Boolean>()
    fun listOpen(serverId: String, pane: Pane): Boolean = "$serverId|${pane.id}" in lists
    fun openList(serverId: String, pane: Pane) { lists["$serverId|${pane.id}"] = true; waiting.poke() }
    fun closeList(serverId: String, pane: Pane) { lists.remove("$serverId|${pane.id}") }

    fun heldFor(row: AskRow): AskHeld? = held[row.noteKey]?.takeIf { it.row.key == row.key }
    fun seen(row: AskRow): Boolean = row.key in seen
    fun markSeen(row: AskRow) { seen[row.key] = true }

    /** A chat on this server is on screen, or the app is behind and watches: a new request is news within seconds. */
    fun near(serverId: String): Boolean =
        if (vm.inFront) vm.screen is Screen.Agent && vm.current?.id == serverId || held.values.any { it.row.serverId == serverId } else vm.watching

    // ---- answering ----

    /** The tap on Approve (after its confirmation) or Deny. Without a connection it waits for one. */
    fun tap(row: AskRow, approve: Boolean) {
        if (heldFor(row) != null || waiting.busy(row)) return
        tapped.remove(row.noteKey)
        vm.viewModelScope.launch { waiting.settle(row, approve, hold = 0) }
    }

    /** Answers [picked], each with its own id and digest, one after the other. The cards say what came of each. */
    fun all(picked: List<AskRow>, approve: Boolean) {
        if (several) return
        several = true
        vm.viewModelScope.launch {
            try { picked.filter { seen(it) && heldFor(it) == null && !(approve && waiting.hidden(it)) }.forEach { tapped.remove(it.noteKey); waiting.settle(it, approve, hold = 0) } } finally { several = false }
        }
    }
    fun allBusy(): Boolean = several

    fun cancelHold(row: AskRow) { held.remove(row.noteKey) }

    internal fun hold(row: AskRow, approve: Boolean, tries: Int) {
        held[row.noteKey] = AskHeld(row, approve, tapped.getOrPut(row.noteKey, ::clock), tries)
    }

    /** [serverId] has just been read: a tap that waited goes out if its request is still the one that was on screen. */
    internal fun release(serverId: String, decided: Map<String, AskDecided>) {
        for (h in held.values.filter { it.row.serverId == serverId }) {
            held.remove(h.row.noteKey)
            val now = waiting.current(h.row)
            when {
                now == null -> decided[h.row.item.id].let { d ->
                    val mine = d != null && h.tries > 0 && d.by == "app" && d.approved == h.approve
                    finish(h.row, if (mine) null else d?.let(::alreadyText) ?: if (h.tries > 0) ASK_GONE_UNSURE else ASK_GONE, h.approve)
                }
                now.key != h.row.key -> waiting.note(now, ASK_CHANGED_AWAY)
                clock() - h.at > HOLD_MS -> waiting.note(now, ASK_WAITED)
                else -> vm.viewModelScope.launch { waiting.settle(h.row, h.approve, hold = h.tries) }
            }
        }
    }

    internal fun endedElsewhere(row: AskRow, how: AskDecided) {
        if (row.noteKey !in held && row.noteKey !in done) finish(row, endedText(how).replaceFirstChar(Char::uppercase), how.approved)
    }

    /** [text], or by default that the user's own answer was taken, in the place of the card, and then nothing. */
    internal fun finish(row: AskRow, text: String?, approve: Boolean) {
        held.remove(row.noteKey)
        val end = AskDone(row, text ?: if (approve) "Approved. ${nameOf(row)} runs it now." else WaitingOnYou.DENIED)
        done[row.noteKey] = end
        vm.viewModelScope.launch { delay(DONE_MS); if (done[row.noteKey] === end) done.remove(row.noteKey) }
    }

    private fun paneOf(row: AskRow): Pane? = vm.sessions().filter { it.server.id == row.serverId && row.item.namesPane(it.pane) }
        .let { s -> s.singleOrNull() ?: s.firstOrNull { it.pane.agent.equals(row.item.agent, ignoreCase = true) } }?.pane
    fun nameOf(row: AskRow): String = paneOf(row)?.agentName ?: inertLine(row.item.agent).replaceFirstChar(Char::uppercase).ifBlank { "The agent" }

    internal fun afterRound(keys: Set<String>) {
        seen.keys.filter { it !in keys }.forEach(seen::remove)
        // A server that stays away: the tap is not kept for ever.
        for (h in held.values.filter { clock() - it.at > HOLD_MS && !waiting.fresh(it.row.serverId) }) {
            held.remove(h.row.noteKey)
            waiting.note(h.row, ASK_WAITED)
        }
    }

    // ---- the terminal ----

    var terminal by mutableStateOf<AskTerminal?>(null)
        private set

    /** Opens a terminal over the app's own connection that prints [row]'s request and asks for yes or no. Nothing is typed there by itself. */
    fun openTerminal(row: AskRow) {
        if (vm.locked) return
        val client = vm.clientFor(row.serverId)?.takeIf { waiting.fresh(row.serverId) }
        val connection = client?.connectionIdentity ?: return waiting.note(row, ASK_OFFLINE)
        closeTerminal()
        val t = AskTerminal(row)
        terminal = t
        t.job = vm.viewModelScope.launch {
            val exit = try {
                client.askQueueTerminal(connection, row.item, t.typed) { more -> vm.viewModelScope.launch { t.text = (t.text + stripAnsi(more).replace("\r", "")).takeLast(TERMINAL_MAX) } }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            t.running = false
            when (exit) {
                ASK_NO_ANSWER -> Unit
                // Nothing was answered: the tool could not show the request.
                else -> if (exit == 3 || t.last.isNotEmpty()) waiting.outcome(row, t.last.equals("yes", ignoreCase = true), exit, client, connection)
                    else waiting.note(row, ASK_TROUBLE)
            }
            if (exit == 0 && terminal === t) terminal = null
            waiting.poke()
        }
    }

    /** What the user typed and sent. */
    fun type(t: AskTerminal, line: String) {
        if (vm.locked || !t.running) return
        t.last = line.trim()
        t.typed.trySend(t.last)
    }

    fun closeTerminal() {
        val t = terminal ?: return
        terminal = null
        t.job?.cancel()
        waiting.poke()
    }

    // ---- the notification ----

    /** Tells about new [open] requests of a server like about a question, unless their chat or the list is on screen. It names no command. */
    internal fun alert(serverId: String, label: String, open: List<AskRow>) {
        val app = vm.getApplication<android.app.Application>()
        val before = alerted.put(serverId, open.map { it.key }.toSet()).orEmpty()
        val groups = open.groupBy { paneOf(it)?.id ?: it.agentName }
        for ((group, rows) in groups) {
            val pane = paneOf(rows.first())?.id
            val onScreen = pane != null && vm.paneOnScreen(serverId, pane) || vm.inFront && !vm.locked && vm.screen == Screen.Questions
            val tag = "$serverId|$group"
            if (onScreen) Notify.clearAsks(app, tag)
            else if (vm.watching && rows.any { it.key !in before }) Notify.asks(app, serverId, label, pane, tag, nameOf(rows.first()), rows.size, vm.locked)
        }
        val tags = groups.keys.map { "$serverId|$it" }.toSet()
        for (gone in posted.put(serverId, tags).orEmpty() - tags) Notify.clearAsks(app, gone)
    }

    /** The clock that counts sleep. */
    private fun clock(): Long = android.os.SystemClock.elapsedRealtime()

    private companion object {
        const val DONE_MS = 6_000L
        const val HOLD_MS = 10 * 60_000L
        const val TERMINAL_MAX = 200_000
    }
}
