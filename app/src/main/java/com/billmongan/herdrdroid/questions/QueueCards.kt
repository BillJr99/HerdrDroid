package com.billmongan.herdrdroid.questions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.sameCardOccupant
import com.billmongan.herdrdroid.ui.openFromWaiting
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

internal enum class TerminalStep { WAIT, CHOOSE, CODE, OTHER }

/** A terminal on the server for one request that is approved only there. What it printed stays in memory. */
internal class AskTerminal(val row: AskRow, val connection: Any? = null) {
    var text by mutableStateOf("")
    var running by mutableStateOf(true)
    var line by mutableStateOf("")
    val typed = Channel<String>(Channel.UNLIMITED)
    // Only yes or no. Never keep a code as the decision, even for a nonstandard prompt.
    var last by mutableStateOf("")
    var failure by mutableStateOf<String?>(null)
    var codeSent by mutableStateOf(false)
    val step: TerminalStep get() {
        if (!running || codeSent) return TerminalStep.WAIT
        if (askTerminalPromptReady(text)) return if (last.isEmpty()) TerminalStep.CHOOSE else TerminalStep.WAIT
        val tail = text.substringAfterLast('\n').trimEnd()
        if (tail.endsWith(AUTH_PROMPT)) return if (last.isEmpty()) TerminalStep.WAIT else TerminalStep.CODE
        if (tail.isBlank() || ASK_TERMINAL_PROMPT.startsWith(tail) || AUTH_PROMPT.startsWith(tail) ||
            tail.startsWith(ASK_TERMINAL_PROMPT)) return TerminalStep.WAIT
        return TerminalStep.OTHER
    }

    fun send(input: String, write: (String) -> Unit) {
        val word = input.trim()
        if (word.isEmpty() || '\n' in word || '\r' in word) return
        when (step) {
            TerminalStep.WAIT -> return
            TerminalStep.CHOOSE -> {
                if (word != "yes" && word != "no") return
                last = word
            }
            TerminalStep.CODE -> {
                if (word.length != 6 || word.any { it !in '0'..'9' }) return
                codeSent = true
            }
            TerminalStep.OTHER -> {
                if (last.isEmpty() && word.lowercase() in listOf("yes", "no")) last = word.lowercase()
                if (word.length == 6 && word.all { it in '0'..'9' }) codeSent = true
            }
        }
        line = ""
        write(word)
    }

    fun linkFailure() = if (codeSent || last.isNotEmpty() && !text.trimEnd().endsWith(AUTH_PROMPT))
        "The connection dropped. Check the card before trying again. The server may have received your answer."
    else "Nothing was approved. The connection dropped. Reconnect and try again."

    var job: Job? = null
}

/**
 * 2.2.33: the requests of the approval queue as cards in the chat of the pane that filed them, and of any that names them.
 * A card is built only from
 * the list that [WaitingOnYou] read over the app's own connection, never from what a pane shows or an agent wrote.
 * Everything here is memory only.
 */
internal class QueueCards(private val vm: AppViewModel, private val waiting: WaitingOnYou) {
    private val held = mutableStateMapOf<String, AskHeld>()
    /** When the tap that waits was made: sending it and having to wait again starts no new ten minutes. */
    private val tapped = HashMap<String, Long>()
    private val done = mutableStateMapOf<String, AskDone>()
    /** The requests each server's notification stands for. */
    private val alerted = HashMap<String, Set<String>>()
    private val posted = HashMap<String, Set<String>>()

    // ---- what a chat shows ----

    /**
     * The open requests for [pane]'s chat, the oldest first: its own, and those that [text] in it names, which is all of
     * them for the list itself. While the server is away these are the last known ones.
     */
    fun rows(serverId: String, pane: Pane, text: String = ""): List<AskRow> {
        val all = namesQueueList(text)
        return waiting.listed(inbox = false).filter { it.serverId == serverId && (all || it.item.namesPane(pane) || it.item.namedIn(text)) }
            .sortedWith(compareBy({ it.item.created }, { it.item.id }))
    }
    /** How many wait on [serverId] besides those in [shown]. */
    fun others(serverId: String, shown: List<AskRow>): Int = waiting.listed(inbox = false).count { it.serverId == serverId && it !in shown }
    /** What came of [pane]'s requests, and of those in [shown] (note keys), which its chat had too. */
    fun done(serverId: String, pane: Pane, shown: Set<String> = emptySet()): List<AskDone> =
        if (vm.locked) emptyList() else done.values.filter { it.row.serverId == serverId && (it.row.item.namesPane(pane) || it.row.noteKey in shown) }.sortedBy { it.row.item.id }

    /** How [row] ended a moment ago. */
    fun endOf(row: AskRow): String? = done[row.noteKey]?.text
    fun heldFor(row: AskRow): AskHeld? = held[row.noteKey]?.takeIf { it.row.key == row.key }
    /** Answers that wait for a connection, on every server. */
    fun allHeld(): List<AskHeld> = if (vm.locked) emptyList() else held.values.sortedBy { it.row.item.id }

    /** A chat on this server is on screen, or the app is behind and watches: a new request is news within seconds. */
    fun near(serverId: String): Boolean =
        if (vm.inFront) vm.screen is Screen.Agent && vm.current?.id == serverId || held.values.any { it.row.serverId == serverId } else vm.watching

    // ---- answering ----

    /** One answer from the form. Without a connection it waits for one, and this returns null, as for one that is on its way already. */
    suspend fun settle(row: AskRow, approve: Boolean, onTaken: () -> Unit): String? {
        if (heldFor(row) != null) return null
        tapped.remove(row.noteKey)
        return waiting.settle(row, approve, hold = if (row.batchCode) null else 0, onTaken = onTaken)
    }

    fun cancelHold(row: AskRow) { held.remove(row.noteKey) }

    internal fun hold(row: AskRow, approve: Boolean, tries: Int) {
        held[row.noteKey] = AskHeld(row, approve, tapped.getOrPut(row.noteKey, ::clock), tries)
    }

    /** [serverId] has just been read: a tap that waited goes out if its request is still the one that was on screen. */
    internal fun release(serverId: String, decided: Map<String, AskDecided>) {
        for (h in held.values.filter { it.row.serverId == serverId }) {
            held.remove(h.row.noteKey)
            val now = waiting.current(h.row)
            // An earlier try under another digest may have arrived, so only one that never left goes on for the new one.
            val same = if (h.tries == 0) waiting.follow(h.row) else now?.takeIf { it.key == h.row.key }
            when {
                now == null -> decided[h.row.item.id].let { d ->
                    val mine = d != null && h.tries > 0 && d.by == "app" && d.approved == h.approve
                    finish(h.row, if (mine) null else d?.let(::alreadyText) ?: if (h.tries > 0) ASK_GONE_UNSURE else ASK_GONE, h.approve)
                }
                same == null -> waiting.note(now, waiting.changedAway(h.row))
                clock() - h.at > HOLD_MS -> waiting.note(now, ASK_WAITED)
                else -> vm.viewModelScope.launch { waiting.settle(same, h.approve, hold = h.tries) }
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

    // ---- after a yes ----

    /** Approved requests whose agent did nothing since, by request. */
    private val stalled = mutableStateMapOf<String, AskRow>()

    /** Looks for a minute whether [row]'s agent goes on after your yes. The app never runs the command itself. */
    internal fun follow(row: AskRow) {
        val pane = paneOf(row) ?: return
        fun now() = vm.paneOn(row.serverId, pane.id)?.takeIf { it.sameCardOccupant(pane) }
        vm.viewModelScope.launch {
            repeat((GO_ON_MS / LOOK_MS).toInt()) { delay(LOOK_MS); if (now()?.status == Status.WORKING) return@launch }
            if (now() != null) stalled[row.noteKey] = row
        }
    }
    /** Of [pane], or of every pane on every server. */
    fun stalled(serverId: String? = null, pane: Pane? = null): List<AskRow> = if (vm.locked) emptyList() else stalled.values.filter { r ->
        (pane == null || r.serverId == serverId && r.item.namesPane(pane)) && paneOf(r).let { it != null && it.status != Status.WORKING }
    }.sortedBy { it.item.id }
    fun leave(row: AskRow) { stalled.remove(row.noteKey) }
    /** One message to the agent, like one that you send; for a pane on another server its chat opens first. */
    fun nudge(row: AskRow) {
        val pane = paneOf(row) ?: return leave(row)
        if (vm.current?.id != row.serverId) return vm.openFromWaiting(row.serverId, pane.id)
        if (vm.enqueue(pane.id, "Your request ${row.item.id} is approved. Send exactly the same command once, from the same folder.")) leave(row)
    }

    private fun paneOf(row: AskRow): Pane? = vm.sessions().filter { it.server.id == row.serverId && row.item.namesPane(it.pane) }
        .let { s -> s.singleOrNull() ?: s.firstOrNull { it.pane.agent.equals(row.item.agent, ignoreCase = true) } }?.pane
    /** The pane [row] asks on, if it names one the app lists. */
    internal fun paneFor(row: AskRow): Pane? = paneOf(row)
    fun nameOf(row: AskRow): String = paneOf(row)?.tabName ?: inertLine(row.agentName)

    internal fun afterRound() {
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
        val connection = client?.connectionIdentity
        if (connection == null) {
            terminal?.takeIf { it.row === row }?.failure = "Reconnect to the server before trying again."
            return waiting.note(row, ASK_OFFLINE)
        }
        closeTerminal()
        val t = AskTerminal(row, connection)
        terminal = t
        t.job = vm.viewModelScope.launch {
            val exit = try {
                client.askQueueTerminal(connection, row.item, t.typed) { more ->
                    vm.viewModelScope.launch {
                        // Some terminals echo input. The exit status tells us what happened after the code.
                        if (terminal === t && !t.codeSent) {
                            val before = t.step
                            t.text = (t.text + stripAnsi(more).replace("\r", "")).takeLast(TERMINAL_MAX)
                            if (before != t.step) t.line = ""
                        }
                    }
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (terminal !== t) return@launch
            t.running = false
            t.line = ""
            t.typed.cancel()
            val decided = t.last.isNotEmpty()
            if (exit != ASK_NO_ANSWER && (exit == 3 || decided)) {
                waiting.outcome(row, t.last == "yes", exit, client, connection)
            } else waiting.note(row, ASK_TROUBLE)
            if (exit == 0 && decided) {
                if (terminal === t) terminal = null
            } else t.failure = when (exit) {
                7 -> "Nothing was approved. The code was wrong, expired or already used. Try again with a new code."
                3 -> "Nothing was approved. The request changed. Check the latest card."
                4 -> "This request was already answered. Check the card."
                null, -1 -> t.linkFailure()
                else -> "Nothing was approved. The server ended the request without accepting an answer."
            }
            waiting.poke()
        }
    }

    /** True only while [t] is still the open terminal on its original live connection. */
    fun terminalLive(t: AskTerminal): Boolean {
        if (vm.locked || !t.running || terminal !== t) return false
        val conn = t.connection ?: return true
        val id = t.row.serverId
        return vm.serverLive(id) && vm.clientFor(id)?.connectionIdentity === conn
    }

    /** What the user typed and sent (or chose from Approve/Deny once the prompt line stands). */
    fun type(t: AskTerminal, line: String) {
        if (!terminalLive(t)) return
        t.send(line) { t.typed.trySend(it) }
    }

    fun closeTerminal() {
        val t = terminal ?: return
        terminal = null
        t.line = ""
        t.job?.cancel()
        t.typed.cancel()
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
            val onScreen = pane != null && vm.paneOnScreen(serverId, pane) || vm.inFront && !vm.locked && vm.listOnScreen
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
        const val GO_ON_MS = 60_000L
        const val LOOK_MS = 2_000L
        const val TERMINAL_MAX = 200_000
    }
}
