package com.billmongan.herdrdroid.questions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A request in one server's queue. [skew]: how far that server's clock is ahead of the phone's (milliseconds). */
internal data class AskRow(val serverId: String, val serverLabel: String, val item: AskItem, val skew: Long) {
    /** Another text under the same id is another row: nothing opened or tapped on the old one counts for it. */
    val key: String get() = "$serverId|${item.id}|${item.digest}"
    val agentName: String get() = item.pane.ifBlank { item.agent.ifBlank { "An agent" } }
    val since: Long get() = item.created * 1000 - skew
    fun expired(now: Long): Boolean = item.expires in 1..(now + skew) / 1000
}

/** A message that went nowhere and needs you: its chat has it with Send, Edit and Remove. */
internal data class StuckMessage(
    val key: String, val serverId: String, val serverLabel: String, val paneId: String, val agentName: String,
    val text: String, val since: Long, val note: String?,
    /** Its queue row, when it can be sent from the list as from its chat. */
    val queued: AppViewModel.QueuedPrompt? = null,
)

/** One row of the "Waiting on you" list. */
internal sealed interface Waiting {
    val key: String
    /** Milliseconds on the phone's clock. */
    val since: Long
    /** An agent stands still until it is answered. */
    val blocks: Boolean

    data class Question(val entry: QuestionEntry) : Waiting {
        override val key get() = entry.key
        override val since get() = entry.since
        override val blocks get() = true
    }
    data class Gateway(val prompt: com.billmongan.herdrdroid.hermes.GatewayPrompt, override val since: Long) : Waiting {
        override val key get() = "g:${prompt.sessionId}:${prompt.promptId}"
        override val blocks get() = true
    }
    data class Hermes(val card: HermesPromptCard) : Waiting {
        override val key get() = "hermes:" + card.id
        override val since get() = card.since
        override val blocks get() = true
    }
    /** A finished agent's message ends with a question: it has nothing to do until you answer. */
    data class Prose(val wait: com.billmongan.herdrdroid.ProseWait) : Waiting {
        override val key get() = "prose:" + wait.key + ":" + wait.mark
        override val since get() = wait.since
        override val blocks get() = true
    }
    data class Approval(val row: AskRow) : Waiting {
        override val key get() = "ask:" + row.key
        override val since get() = row.since
        override val blocks get() = false
    }
    data class Message(val message: StuckMessage) : Waiting {
        override val key get() = "msg:" + message.key
        override val since get() = message.since
        override val blocks get() = false
    }
    data class Command(val card: BangCard) : Waiting {
        override val key get() = "bang:" + card.key
        override val since get() = card.seenAt
        override val blocks get() = false
    }
}

/** What stops an agent first, the longest wait on top in each part. The order of equal waits is always the same. */
internal fun waitingOrder(rows: List<Waiting>): List<Waiting> =
    rows.sortedWith(compareBy({ !it.blocks }, { it.since }, { it.key }))

/** A card that stands on a pane's own screen. */
internal data class ShownCard(val serverId: String, val pane: Pane, val prompt: Prompt)

/** The request names [pane]'s own id, or its tab, or else its label. */
internal fun AskItem.namesPane(pane: Pane): Boolean =
    if (tab.isNotBlank()) tab == pane.tabId || tab == pane.id else this.pane.isNotBlank() && this.pane.equals(pane.tabLabel, ignoreCase = true)

/** [this] request is the one [card] asks on the pane's screen, so the list has it once: as the card, which the agent waits on. */
internal fun AskRow.shownAs(card: ShownCard): Boolean {
    if (card.serverId != serverId) return false
    if (!item.namesPane(card.pane)) return false
    val command = card.prompt.parts?.command?.takeIf { it.isNotBlank() }
    return if (command != null) item.sameCommand(command)
        else item.commandIn(card.prompt.approvalIdentity.orEmpty() + "\n" + card.prompt.question)
}

/** Why Approve asks once more, or null when one tap is enough: only a plain action that can be undone needs no second look. */
internal fun askConfirmWhy(item: AskItem): String? = when {
    item.command.isNotBlank() && !BangCommands.valid(item.command) -> ODD_COMMAND
    item.undo == Undo.NO -> "It can't be undone."
    // Only its beginning is in the row, so the words below prove nothing.
    item.cut -> "It is a long command. Check that you have read all of it."
    item.undo == Undo.UNKNOWN -> "The computer can't tell whether it can be undone."
    highRisk(item.command + " " + item.summary) -> "It removes, sends or changes something that matters."
    else -> null
}

internal const val ODD_COMMAND = "This command is very long, or it has characters that can't be seen or that look like other ones. Check it on the computer first."

/** What the app says when it does not send a decision, or when the computer refused it. */
internal const val ASK_LOCKED = "Nothing was decided. HerdrDroid is locked; unlock it and try again."
internal const val ASK_CHANGED = "It changed. Nothing was decided. Read it again."
internal const val ASK_GONE = "It is no longer waiting. Nothing was decided."
internal const val ASK_CUT = "Nothing was decided. Open the whole command first."
internal const val ASK_OFFLINE = "Nothing was decided. The computer isn't connected."
internal const val ASK_STALE = "Nothing was decided. The app is connected again and reads the list first."
internal const val ASK_ALREADY = "It was already decided somewhere else."
internal const val ASK_UNSURE = "The app couldn't tell whether the decision arrived. The list is read again."
internal const val ASK_NO_WHOLE = "The computer didn't give the whole command, so it can't be approved from here. You can deny it, or decide on the computer."

internal const val ASK_MASKED = "Part of this command is hidden, so it can't be approved from here. You can deny it, or decide on the computer."

/** Where the list stood when it was left, so that Back finds it there again. */
internal class WaitingPlace {
    var key: String? = null
    var offset = 0
    /** The chat that was opened from the list, as "server|pane". */
    var opened by mutableStateOf<String?>(null)
}

/**
 * 2.2.33: what the "Waiting on you" list adds to the open questions: the servers' approval queues and the messages that
 * went nowhere. Everything here is memory only: after a restart the queues are read again, a shortened command has to be
 * opened again, and no decision is ever repeated by itself.
 */
internal class WaitingOnYou(private val vm: AppViewModel) {
    private var rows by mutableStateOf<Map<String, List<AskRow>>>(emptyMap())
    /** Whole commands by row key, read by "Show command" on a shortened one. */
    private val whole = mutableStateMapOf<String, String>()
    /** Rows whose whole command came with a part of it hidden. */
    private val masked = mutableStateMapOf<String, Boolean>()
    /** Rows with a decision on its way. */
    private val deciding = mutableStateMapOf<String, Boolean>()
    /** Why nothing was decided, on the row itself: by server and request, so that it is there on the changed row too. */
    private val notes = mutableStateMapOf<String, String>()
    /** The outcome of the last decision, for a moment. */
    var said by mutableStateOf<String?>(null)
        private set
    private var saidJob: Job? = null

    /** Each server's last read: on which connection, when, and whether it turned out to have no such tool. */
    private class LastRead(val connection: Any, val at: Long, val without: Boolean)
    private val reads = mutableStateMapOf<String, LastRead>()
    /** Counts decisions per server: a list read that began before one is out of date. */
    private val decisions = HashMap<String, Int>()
    private val gatewaySeen = HashMap<String, Long>()

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null
    private var shown = false

    val place = WaitingPlace()

    // ---- reading ----

    /** Reads the queues for as long as the app lives: often while the list is open, once a minute and on a new connection otherwise. */
    fun watch() {
        if (job?.isActive == true) return
        job = vm.viewModelScope.launch {
            while (isActive) {
                val woken = withTimeoutOrNull(if (vm.inFront) OPEN_MS else QUIET_MS) { wake.receive() } != null
                if (!vm.locked && (vm.inFront || vm.watching)) round(all = woken || shown)
            }
        }
    }

    fun show() { shown = true; watch(); poke() }
    fun hide() { shown = false }
    fun poke() { wake.trySend(Unit) }

    /** One look at every connected server. A server that is offline, or has no such tool, simply has no rows. */
    suspend fun round(all: Boolean = true) {
        val servers = vm.servers
        rows = rows.filterKeys { id -> servers.any { it.id == id } && vm.serverLive(id) }
        coroutineScope { servers.map { s -> async { read(s.id, s.label, all) } }.awaitAll() }
        val keys = rows.values.flatten().map { it.key }.toSet()
        whole.keys.filter { it !in keys }.forEach { whole.remove(it); masked.remove(it) }
        val ids = rows.values.flatten().map { it.noteKey }.toSet()
        notes.keys.filter { it !in ids }.forEach(notes::remove)
        // Against what was last told: a request can also run out between two reads.
        if (open().size != com.billmongan.herdrdroid.notify.WaitingTileState.queued) vm.refreshWaitingSummaryAndTile()
    }

    private suspend fun read(serverId: String, label: String, now: Boolean) {
        if (!vm.serverLive(serverId)) return
        val client = vm.clientFor(serverId) ?: return
        val connection = client.connectionIdentity ?: return
        val last = reads[serverId]?.takeIf { it.connection === connection }
        if (last != null && clock() - last.at < (if (last.without) WITHOUT_MS else if (now) 0L else QUIET_MS)) return
        val asOf = decisions[serverId] ?: 0
        val r = try { client.askQueueList(connection) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        // A decision went out meanwhile: this list may still have its row.
        if (asOf != (decisions[serverId] ?: 0)) return poke()
        reads[serverId] = LastRead(connection, clock(), without = r?.exit == NO_ASK_QUEUE)
        val list = r?.takeIf { it.exit == 0 }?.let { parseAskList(it.out) }
        val live = vm.serverLive(serverId) && vm.clientFor(serverId)?.connectionIdentity === connection
        rows = if (list == null || !live) rows - serverId
            else rows + (serverId to list.items.map { AskRow(serverId, label, it, list.now * 1000 - System.currentTimeMillis()) })
    }

    // ---- what is listed ----

    private fun cards(): List<ShownCard> =
        vm.visibleQuestions().mapNotNull { e -> e.prompt?.takeIf { e.state == EntryState.READY }?.let { ShownCard(e.source.serverId, e.source.pane, it) } } +
            vm.sessions().mapNotNull { s -> vm.cardCache.get(s.server.id, s.pane.id, s.pane)?.let { ShownCard(s.server.id, s.pane, it.prompt) } }

    /** The rows of [serverId] came over the connection it has now. */
    private fun fresh(serverId: String): Boolean =
        vm.serverLive(serverId) && reads[serverId]?.let { it.connection === vm.clientFor(serverId)?.connectionIdentity } == true

    /** The requests to decide, without those a card on a pane's screen already asks: one that surely is that pane's. */
    fun open(): List<AskRow> {
        val all = rows.values.flatten()
        if (vm.locked || all.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val cards = cards()
        val sessions = vm.sessions()
        fun surely(r: AskRow, card: ShownCard) = r.item.tab == card.pane.id || sessions.count { it.server.id == r.serverId && r.item.namesPane(it.pane) } <= 1
        return all.filter { r -> fresh(r.serverId) && !r.expired(now) && cards.none { r.shownAs(it) && surely(r, it) } }
    }

    /** Messages nothing sends without you, on every server. */
    fun messages(): List<StuckMessage> {
        if (vm.locked) return emptyList()
        val label = vm.servers.associate { it.id to it.label }
        fun name(server: String, pane: String) = vm.paneOn(server, pane)?.let { com.billmongan.herdrdroid.ui.sessionName(it) } ?: "an agent"
        val queued = vm.queued.filter { it.stuck && !it.command && it.serverId in label }.map { q ->
            StuckMessage("q${q.id}", q.serverId, label.getValue(q.serverId), q.paneId, name(q.serverId, q.paneId), q.text,
                System.currentTimeMillis() - (clock() - q.askedAt), q.note, q.takeIf { !it.mayHaveSent && it.serverId == vm.current?.id })
        }
        val failed = vm.pendingSends.filter { it.canResend && it.serverId?.let(label::containsKey) == true }.map { p ->
            val server = checkNotNull(p.serverId)
            StuckMessage("p${p.id}", server, label.getValue(server), p.paneId, name(server, p.paneId), p.text, p.at, p.said ?: p.held)
        }
        // One message can have both a queue row and a copy in its chat.
        return (queued + failed).distinctBy { Triple(it.serverId, it.paneId, it.text) }
    }

    /** What the badge counts besides the questions. */
    fun count(): Int = open().size + messages().size + vm.prose.open().size

    /** When the app first saw a Hermes gateway prompt, which has no time of its own. */
    fun gatewaySince(p: com.billmongan.herdrdroid.hermes.GatewayPrompt): Long =
        gatewaySeen.getOrPut("${p.sessionId}|${p.promptId}") { System.currentTimeMillis() }

    // ---- the whole command ----

    fun wholeOf(row: AskRow): String? = if (row.item.cut) whole[row.key] else row.item.command
    /** Whether a part of the command is hidden even in the whole text, so that it can only be denied here. */
    fun hidden(row: AskRow): Boolean = row.item.masked || row.key in masked
    fun noteOf(row: AskRow): String? = notes[row.noteKey]
    fun busy(row: AskRow): Boolean = deciding[row.key] == true

    /** Reads all of a shortened command, for exactly the request that is on screen. */
    fun openWhole(row: AskRow) {
        if (vm.locked || !row.item.cut || row.key in whole || busy(row)) return
        val client = vm.clientFor(row.serverId)
        val connection = client?.connectionIdentity ?: return note(row, ASK_OFFLINE)
        vm.viewModelScope.launch {
            val r = try { client.askQueueShow(connection, row.item) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            val got = r?.takeIf { it.exit == 0 }?.let { parseAskWhole(it.out) }
            when {
                r?.exit == CHANGED_EXIT -> { note(row, ASK_CHANGED); poke() }
                got == null || got.cut || got.id != row.item.id || got.digest != row.item.digest || got.command.isBlank() -> note(row, ASK_NO_WHOLE)
                else -> { if (got.masked) masked[row.key] = true; whole[row.key] = got.command; notes.remove(row.noteKey) }
            }
        }
    }

    // ---- deciding ----

    /** Why [row] can't be approved now, or null. [row] is what was on screen at the tap. */
    fun refusal(row: AskRow, approve: Boolean): String? {
        val now = rows[row.serverId].orEmpty().firstOrNull { it.item.id == row.item.id }
        return when {
            vm.locked -> ASK_LOCKED
            !vm.serverLive(row.serverId) -> ASK_OFFLINE
            !fresh(row.serverId) -> ASK_STALE
            now == null || now.expired(System.currentTimeMillis()) -> ASK_GONE
            now.item.digest != row.item.digest -> ASK_CHANGED
            approve && (hidden(row) || now.item.masked) -> ASK_MASKED
            approve && row.item.cut && row.key !in whole -> ASK_CUT
            else -> null
        }
    }

    /** The tap on Approve (after its confirmation) or Deny. */
    fun decide(row: AskRow, approve: Boolean) {
        vm.viewModelScope.launch { say(settle(row, approve) ?: return@launch) }
    }

    /** Whether [row] may be in "Approve several": the server says it can be undone, all of it was shown, and nothing about it needs a second look. */
    fun together(row: AskRow): Boolean = row.item.undo == Undo.YES && !row.item.cut && !hidden(row) && row.item.command.isNotBlank() && askConfirmWhy(row.item) == null

    /** Approves the [picked] rows, each as it was listed in the confirmation, one after the other. */
    fun approveTogether(picked: List<AskRow>) {
        vm.viewModelScope.launch {
            val done = picked.filter(::together).count { settle(it, true) == APPROVED }
            say(if (done == picked.size) "Approved $done." else "Approved $done of ${picked.size}. The others say why.")
        }
    }

    /** Sends one decision, once. What came of it, or null when one is already on its way. */
    private suspend fun settle(row: AskRow, approve: Boolean): String? {
        if (busy(row)) return null
        refusal(row, approve)?.let { note(row, it); poke(); return it }
        val client = vm.clientFor(row.serverId)
        val connection = client?.connectionIdentity ?: return ASK_OFFLINE.also { note(row, it) }
        deciding[row.key] = true
        decided(row.serverId)
        try {
            val exit = try { client.askQueueDecide(connection, row.item, approve).exit }
                catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            val text = when (exit) {
                0 -> if (approve) APPROVED else DENIED
                CHANGED_EXIT -> ASK_CHANGED
                ALREADY_EXIT -> ASK_ALREADY
                else -> ASK_UNSURE
            }
            if (exit == 0 || exit == ALREADY_EXIT) {
                rows = rows + (row.serverId to rows[row.serverId].orEmpty().filterNot { it.key == row.key })
                notes.remove(row.noteKey)
                vm.refreshWaitingSummaryAndTile()
            } else note(row, text)
            return text
        } finally {
            decided(row.serverId)
            deciding.remove(row.key)
            poke()
        }
    }

    private fun decided(serverId: String) { decisions[serverId] = (decisions[serverId] ?: 0) + 1 }

    /** The clock that counts sleep, as [AppViewModel.QueuedPrompt.askedAt]. */
    private fun clock(): Long = android.os.SystemClock.elapsedRealtime()

    private val AskRow.noteKey get() = "$serverId|${item.id}"
    private fun note(row: AskRow, text: String) { notes[row.noteKey] = text }

    private fun say(text: String) {
        said = text
        saidJob?.cancel()
        saidJob = vm.viewModelScope.launch { delay(SAID_MS); said = null }
    }

    companion object {
        const val APPROVED = "Approved. The agent can run it once."
        const val DENIED = "Denied."
        private const val CHANGED_EXIT = 3
        private const val ALREADY_EXIT = 4
        private const val OPEN_MS = 5_000L
        private const val QUIET_MS = 60_000L
        private const val WITHOUT_MS = 5 * 60_000L
        private const val SAID_MS = 6_000L
    }
}
