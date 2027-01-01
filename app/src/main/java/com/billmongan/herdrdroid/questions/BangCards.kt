package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.away.over

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.askTwoRowLeft
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.sameCardOccupant
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.BangRequest
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.CommandTab
import com.billmongan.herdrdroid.herdr.canonicalAgent
import com.billmongan.herdrdroid.herdr.claudeWaitingBangs
import com.billmongan.herdrdroid.herdr.runInCommandTab
import com.billmongan.herdrdroid.herdr.sameBang
import com.billmongan.herdrdroid.herdr.sha256Hex
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.Transcript
import com.billmongan.herdrdroid.transcript.UserItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/*
 * The cards for commands agents ask you to run (2.2.15; every clear request since 2.2.20), by server, pane and agent
 * session. A card comes from a read of the pane's chat once the turn that asked is over ([readBangCards], 2.2.33) and
 * stays, whatever the agent does meanwhile,
 * until you run or dismiss it or the agent takes it back. An answered request is remembered by a hash of where it was
 * asked, on the phone, so it does not come back after a restart; the command itself is not stored.
 * One tap on Run is one run ([runBangCommand]). What can't go yet waits and goes by itself (2.2.33); what may have
 * started is never sent again without another tap.
 */

/** One command an agent asked you to run, in [pane] as it was at the last read (its occupant and folder). */
internal data class BangCard(
    val serverId: String,
    val pane: Pane,
    val request: BangRequest,
    val seenAt: Long,
) {
    val paneId: String get() = pane.id
    val agent: String? get() = pane.agent
    val agentName: String get() = pane.agentName

    /** [live] is still the same agent session in the same terminal as when the request was read. */
    fun sameOccupant(live: Pane): Boolean = QuestionsAggregator.sameOccupant(pane, live)

    val key = "$serverId|$paneId|" + sha256Hex(request.command.toByteArray())
    /** Runs in the agent's own "!" shell mode; everything else runs in a new Command tab. */
    val composer: Boolean get() = request.typed != null && BangCommands.runsInComposer(agent)
    val valid: Boolean get() = BangCommands.valid(request.command)
    val where: String get() = if (!valid) "Copy only" else if (composer) "$agentName's own shell (! in its input box${if (several) ", one at a time" else ""})" else "a new Command tab"
    val folder: String get() = Redact.text(pane.cwd)
    val source: String get() = Redact.text("Proposed by ${pane.tabName}")
    /** Exactly what runs: the one line typed into the input box, or the script for the Command tab. */
    val displayed: String get() = if (composer) checkNotNull(request.typed).joinToString("\n") else script
    /** 2.2.33: the script for a Command tab: the commands without blank lines, comments and prompt marks. */
    val script: String get() = request.steps.joinToString("\n").ifEmpty { request.command }
    /** 2.2.33: more than one command, each sent by itself. */
    val several: Boolean get() = composer && request.steps.size > 1

    // The manual sheet shows the original input. Proposal cards show only this preview.
    val preview = BangCommands.shown(displayed)
    val masked get() = preview != displayed
    /** A command with a hidden part never runs from a card: what you see would not be what runs. */
    val blank: String? get() = request.blank
    val runnable: Boolean get() = valid && blank == null

    /** The card's heading. */
    val title: String get() = "$agentName asks you to run a command"
}

/** A submitted command is no longer actionable. Its log entry and output can arrive separately. */
internal enum class BangReceipt { SENDING, RUNNING, DONE }

/** What became of a tap on Run (2.2.20). */
internal enum class BangState { READY, QUEUED, SENDING, RAN, MAYBE, FAILED }

/**
 * 2.2.33, for [several][BangCard.several] commands: [rows] holds each command's queue row (0 for none), and [sent] and
 * [unsure] count those the agent took and those that may have run and are never sent again.
 */
/**
 * [rowId] is the command's row in the app's queue, which says how it stands until it left; [tab] is where a script runs.
 * 2.2.33: [askedAt] and [tries] are for a new Command tab that could not open yet: when you tapped, and how often it was tried.
 */
internal data class BangRun(val state: BangState, val rowId: Long? = null, val note: String? = null, val tab: CommandTab? = null,
    val askedAt: Long = 0, val tries: Int = 0, val rows: List<Long> = emptyList(), val sent: Int = 0, val unsure: Int = 0,
    val receipt: BangReceipt? = null, val inputKey: String? = null, val wait: BangWait? = null) {
    /** You tapped Run and the app has the rest to do: nothing waits for you. */
    val pending: Boolean get() = state == BangState.QUEUED || state == BangState.SENDING
    fun hidesQueueRow(cardVisible: Boolean) = cardVisible && (state == BangState.FAILED || state == BangState.MAYBE)
    val tapped: Boolean get() = pending || state == BangState.RAN
}

/** [load] and [save] keep the answered requests on the phone: one "<kind> <hash>" a line, no command. */
internal class BangCardStore(load: () -> String? = { null }, private val save: (String) -> Unit = {}) {
    /** 2.3.2: the code half typed on that form, so a turn of the phone keeps it. Memory only; another form starts empty. */
    val shellCode = mutableStateOf("")
    private var asked by mutableStateOf<ShellAsk?>(null)
    /** 2.3.0: the "Run as me" form that is up, and the runs and their output, by card key; neither is stored, and no code is in them. */
    var shellAsk: ShellAsk?
        get() = asked
        set(value) { if (value !== asked) shellCode.value = ""; asked = value }
    var shells by mutableStateOf<Map<String, ShellRun>>(emptyMap())
    /** The Command tab whose output is offered. */
    var output by mutableStateOf<CommandTab?>(null)
    /** Opens the Command tabs that wait, while any does (2.2.33). */
    var opener: Job? = null
    /** The open cards: each pane's oldest request last, so a new one never moves the others off the bottom of the chat. */
    var cards by mutableStateOf<List<BangCard>>(emptyList())
        private set
    /** Cards with a tap on Run behind them, by card key. */
    var runs by mutableStateOf<Map<String, BangRun>>(emptyMap())
        private set

    private enum class Kind { SETTLED, OPEN, BEGUN }
    private val marks: MutableMap<String, Kind> by lazy {
        LinkedHashMap<String, Kind>().apply {
            load()?.lineSequence()?.forEach { l ->
                val kind = Kind.entries.firstOrNull { l.startsWith(it.name + " ") } ?: return@forEach
                put(l.substringAfter(' '), kind)
            }
        }
    }

    private fun hash(serverId: String, pane: Pane, id: String) =
        sha256Hex(listOf(serverId, pane.id, pane.sessionId ?: pane.terminalId, id).joinToString("\u0000").toByteArray())

    /**
     * 2.2.33: what is remembered of [id], moved to the end of the list each time it is read. Herdr may list a pane before
     * it knows the session; a mark made then is taken over once by the session that gets its name, and by no later one.
     */
    private fun kind(serverId: String, pane: Pane, id: String): Kind? {
        val key = hash(serverId, pane, id)
        marks.remove(key)?.let { marks[key] = it; return it }
        if (pane.sessionId == null || pane.terminalId == null) return null
        val early = marks.remove(hash(serverId, pane.copy(sessionId = null), id)) ?: return null
        marks[key] = early
        persist()
        return early
    }

    /** A card made by hand has no place in a chat: its command stands for it. */
    private fun ids(c: BangCard) = c.request.ids.ifEmpty { setOf(c.request.command) }
    private fun hashes(c: BangCard) = ids(c).map { hash(c.serverId, c.pane, it) }
    private fun kinds(c: BangCard) = ids(c).map { kind(c.serverId, c.pane, it) }

    private fun persist() = save(marks.entries.joinToString("\n") { "${it.value.name} ${it.key}" })

    /** Past [MAX_MARKS] the oldest go, those never answered first: an answer given is not lost to other chats' requests. */
    private fun remember(keys: List<String>, kind: Kind) {
        keys.forEach { marks.remove(it); marks[it] = kind }
        val over = marks.size - MAX_MARKS
        if (over > 0) marks.entries.filter { it.value == Kind.OPEN && it.key !in keys }.take(over).map { it.key }.forEach(marks::remove)
        while (marks.size > MAX_MARKS) marks.remove(marks.keys.first())
        persist()
    }

    private fun mark(c: BangCard, kind: Kind) {
        if (kinds(c).all { it == kind }) return
        remember(hashes(c), kind)
    }

    private fun stepIds(c: BangCard, i: Int) = ids(c).map { "$it\u0001$i" }

    /** 2.2.33: command [i] of [c] was taken ([sure]) or may have run; either way it is not sent again. Ends the card with its last one. */
    fun stepDone(c: BangCard, i: Int, sure: Boolean) {
        remember(stepIds(c, i).map { hash(c.serverId, c.pane, it) }, if (sure) Kind.SETTLED else Kind.BEGUN)
    }

    /** 2.3.0: command [i] of [c] provably did not run, or has to run again elsewhere: it is still to be sent. */
    fun stepBack(c: BangCard, i: Int) {
        stepIds(c, i).forEach { marks.remove(hash(c.serverId, c.pane, it)) }
        persist()
    }

    /** Null while command [i] of [c] is still to be sent; else whether it was surely taken. */
    fun step(c: BangCard, i: Int): Boolean? = stepIds(c, i).map { kind(c.serverId, c.pane, it) }.firstNotNullOfOrNull { it }?.let { it == Kind.SETTLED }

    fun settled(serverId: String, pane: Pane, id: String) = kind(serverId, pane, id) == Kind.SETTLED
    fun known(serverId: String, pane: Pane, id: String) = kind(serverId, pane, id) != null
    /** A run of [card] began and how it ended was never seen: the app was closed, or the link broke. */
    fun begun(card: BangCard) = Kind.BEGUN in kinds(card)

    /**
     * The newest read of [pane]'s chat asks for [found]. They are the pane's cards now, without the answered ones; a card
     * keeps its first-seen time and its state while the same session is in the pane. [loaded] are the chat items read: a
     * card asked for in an item that is no longer among them stays, for nothing took it back.
     */
    fun seen(serverId: String, pane: Pane, found: List<BangRequest>, now: Long, loaded: Set<String>? = null) {
        val mine = cards.filter { it.serverId == serverId && it.paneId == pane.id }
        val before = mine.filter { it.sameOccupant(pane) }.associateBy { it.key }
        val fresh = found.map { BangCard(serverId, pane, it, now) }.filterNot(::isSettled)
            .map { c -> before[c.key]?.let { c.copy(seenAt = it.seenAt) } ?: c }
        val keys = fresh.map { it.key }.toSet()
        val kept = before.values.filter { it.key !in keys && (it.key in runs || it.key in shells || loaded != null && it.request.item != null && it.request.item !in loaded) }
        val all = (kept + fresh).associateBy { it.key }
        val next = all.values.filter { it.key !in before } + mine.mapNotNull { m -> all[m.key]?.takeIf { m.key in before } }
        // A form whose card is gone does not come back with it.
        if (shellAsk?.card?.let { it.serverId == serverId && it.paneId == pane.id && it.key !in all } == true) shellAsk = null
        if (next == mine) return
        cards = cards.filterNot { it.serverId == serverId && it.paneId == pane.id } + next
        // Asked for again after it ran: a new request, with its own Run.
        val again = fresh.filter { runs[it.key]?.state == BangState.RAN }.map { it.key }
        runs = runs - (mine.map { it.key }.toSet() - all.keys) - again.toSet()
        fresh.filter { c -> null in kinds(c) }.forEach { mark(it, if (begun(it)) Kind.BEGUN else Kind.OPEN) }
    }

    /** Dismissed: the card goes for good. */
    fun settle(card: BangCard) {
        mark(card, Kind.SETTLED)
        cards = cards.filterNot { it.key == card.key }
        runs = runs - card.key
        shells = shells - card.key
        if (shellAsk?.card?.key == card.key) shellAsk = null
    }

    fun isSettled(card: BangCard): Boolean = Kind.SETTLED in kinds(card)

    fun put(card: BangCard, run: BangRun?) { runs = if (run == null) runs - card.key else runs + (card.key to run) }

    fun ofRow(id: Long) = runs.entries.firstOrNull { it.value.rowId == id || id in it.value.rows }?.key?.let { k -> cards.firstOrNull { it.key == k } }

    /** The queue row [id] is about to be typed, so from here on a lost link means "it may have run". */
    fun beginRow(id: Long) { ofRow(id)?.let(::begin) }
    fun begin(card: BangCard) = mark(card, Kind.BEGUN)
    /** The row [id] went in ([ran]), or provably nothing of it was typed. */
    fun endRow(id: Long, ran: Boolean): BangCard? = ofRow(id)?.also { card ->
        val i = runs[card.key]?.rows?.indexOf(id) ?: -1
        if (i < 0) {
            end(card, ran)
            if (ran && card.request.item != null) put(card, BangRun(BangState.RAN, receipt = BangReceipt.SENDING))
            return@also
        }
        if (!ran) {
            if (card.request.steps.indices.none { step(card, it) != null }) end(card, ran = false)
            return@also
        }
        stepDone(card, i, sure = true)
        if (card.request.steps.indices.all { step(card, it) != null }) end(card, ran = true)
    }
    fun end(card: BangCard, ran: Boolean, tab: CommandTab? = null) {
        mark(card, if (ran) Kind.SETTLED else Kind.OPEN)
        if (ran) put(card, BangRun(BangState.RAN, tab = tab))
    }

    private companion object { const val MAX_MARKS = 600 }
}

/** 2.2.33: [pane]'s agent is not in a turn. Claude Code's background work holds none open. */
internal fun AppViewModel.turnOver(pane: Pane): Boolean = queueStatus(pane) != Status.WORKING

/** The chat of [pane], read again: its cards follow. */
internal fun AppViewModel.readBangCards(serverId: String, pane: Pane, items: List<Item>, times: Map<String, Long> = emptyMap(),
                                         waiting: List<String> = emptyList(), recent: (BangRequest) -> Boolean = { true }) {
    settleTakenBangs(serverId, pane, items, times, waiting)
    val found = BangCommands.requests(items, { bangCards.settled(serverId, pane, it) }, { bangCards.known(serverId, pane, it) }, turnOver(pane))
        .filter { r -> recent(r) || r.ids.any { bangCards.known(serverId, pane, it) } }
    bangCards.seen(serverId, pane, found, System.currentTimeMillis(), items.mapTo(HashSet()) { it.key })
    takeUpRows(serverId, pane)
}

/** The queue row that types [text] for [card]: its own command, in its pane, for the same agent; not one of [used]. */
private fun AppViewModel.rowFor(card: BangCard, text: String, used: Set<Long>): Long? = queued.firstOrNull {
    it.id !in used && it.command && it.text == text.trim() && it.serverId == card.serverId && it.paneId == card.paneId &&
        (it.occupant ?: it.writtenFor)?.sameCardOccupant(card.pane) != false
}?.id

/**
 * 2.2.33: the queue outlives the app and a tap does not. A card read again beside its rows is one thing with them: it says
 * what they say, its Run sends those rows, and its Dismiss takes them back. Run never adds a second row.
 */
private fun AppViewModel.takeUpRows(serverId: String, pane: Pane) {
    for (card in bangCards.cards.filter { it.serverId == serverId && it.paneId == pane.id && it.sameOccupant(pane) }) {
        if (!card.composer || card.key in bangCards.runs) continue
        val texts = if (card.several) checkNotNull(card.request.typed) else listOf(card.displayed)
        val used = HashSet<Long>()
        val rows = texts.mapIndexed { i, text ->
            if (card.several && bangCards.step(card, i) != null) 0L else rowFor(card, text, used)?.also { used += it } ?: 0L
        }
        if (used.isEmpty()) continue
        bangCards.put(card, if (card.several) BangRun(BangState.QUEUED, rows = rows) else BangRun(BangState.QUEUED, rowId = rows.single()))
    }
}

/**
 * 2.2.33: closes what [pane]'s agent has surely taken, so that "Run again" never offers a second run of it: a command whose
 * delivery was not confirmed (the link or the app stopped, or the screen moved on) and that the agent's log ([items], with
 * their [times]) shows run after it was asked for or sent, or that the agent holds until its turn ends ([waiting]). The
 * queue row goes with its card. What is still to be sent, and what failed, stays. Nothing is ever sent from here.
 */
internal fun AppViewModel.settleTakenBangs(serverId: String, pane: Pane, items: List<Item>, times: Map<String, Long>, waiting: List<String>) {
    fun held(command: String?) = command != null && waiting.any { sameBang(it, command) }
    /** Where the log shows [row]'s command typed after it was sent: an older one that reads the same is not this one. */
    fun typedAt(row: AppViewModel.QueuedPrompt) = if (row.sentAt <= 0) -1 else items.indexOfFirst {
        it is UserItem && !it.sending && it.text.trim() == row.text && (times[it.key] ?: 0L) >= row.sentAt - CLOCK_SLACK_MS
    }
    /** The command ran: the first non-blank line it printed, when the log has it. */
    fun tell(at: Int, outputIndex: Int = at + 1) {
        val firstLine = (items.getOrNull(outputIndex) as? NoteItem)?.text
            ?.lineSequence()?.map(String::trim)?.firstOrNull { it.isNotEmpty() }
        val said = firstLine?.let { BangCommands.shown(it).take(120) }
        flashNote("${pane.agentName} ran the command" + if (at < 0 || said == null) "." else ": $said")
    }
    for (card in bangCards.cards.filter { it.serverId == serverId && it.paneId == pane.id && it.sameOccupant(pane) }) {
        val run = bangRun(card)
        // A list is settled command by command, by its rows below.
        if (card.several || run.receipt == BangReceipt.DONE || run.state == BangState.RAN && run.receipt == null) continue
        if (run.state == BangState.SENDING && run.rowId == null || card.key in bangCards.shells) continue
        val uncertain = run.state == BangState.MAYBE || bangCards.begun(card)
        val row = queued.firstOrNull { it.id == run.rowId }?.takeIf { it.sentAt > 0 }
        val asked = items.indexOfLast { it.key == card.request.item }
        val at = when {
            run.inputKey != null -> items.indexOfFirst { it.key == run.inputKey }
            card.request.item == null -> row?.let(::typedAt) ?: -1
            else -> items.indices.firstOrNull { i ->
                val item = items[i]
                i > asked && item is UserItem && !item.sending && item.text.startsWith("! ") &&
                    (item.text.trim() == card.request.one || item.text.substring(2).trim() == card.request.command) &&
                    (row == null || (times[item.key] ?: Long.MAX_VALUE) >= row.sentAt - CLOCK_SLACK_MS)
            } ?: -1
        }
        if (at < 0 && !(uncertain && held(card.request.one))) continue
        if (run.receipt == null) {
            DiagLog.log("command", "taken ${pane.id} card")
            run.rowId?.let { leaveQueue(it) }
        }
        if (at < 0 || !card.composer || card.request.item == null) {
            if (run.receipt == null && uncertain && at >= 0 && row?.recovering != true) tell(at)
            bangCards.settle(card)
            continue
        }
        if (run.receipt == null) bangCards.end(card, ran = true)
        val output = (items.getOrNull(at + 1) as? NoteItem)?.text
        val bgId = output?.takeIf { it.startsWith("Moved to the background (ID ") }
            ?.substringAfter("(ID ")?.substringBefore(')')
        val bgEndIndex = if (bgId != null) {
            items.indices.drop(at + 2).firstOrNull { i ->
                val item = items[i]
                item is NoteItem && item.text.startsWith("Background command (ID $bgId) ")
            }
        } else null
        val movedOn = items.drop(if (bgId != null) at + 2 else at + 1).any {
            (it is UserItem && !it.sending) || it is com.billmongan.herdrdroid.transcript.TextItem ||
                it is com.billmongan.herdrdroid.transcript.ToolItem
        }
        val done = when {
            output == null -> false
            bgId != null -> bgEndIndex != null
            else -> true
        }
        // 2.3.8 (hd238-done-note): finished commands close their card immediately with one brief note
        // (never a Done card with Dismiss); a silent background command clears once the agent moves on.
        if (done) {
            bangCards.settle(card)
            if (row?.recovering != true) tell(at, bgEndIndex ?: (at + 1))
        } else if (movedOn) {
            bangCards.settle(card)
        } else {
            bangCards.put(card, BangRun(BangState.RAN, inputKey = items[at].key, receipt = BangReceipt.RUNNING))
        }
    }
    for (row in queued) {
        if (!row.mayHaveSent || row.inFlight() || row.serverId != serverId || row.paneId != pane.id ||
            (row.occupant ?: row.writtenFor)?.sameCardOccupant(pane) != true) continue
        val at = typedAt(row)
        if (at < 0 && !(row.command && held(row.text))) continue
        DiagLog.log("command", "taken ${pane.id} row")
        // 2.3.2: a message whose delivery was not confirmed: the log shows it sent, so its row goes and nothing offers it again.
        if (!row.command) { askTwoRowLeft(row.copy(leaving = true)); leaveQueue(row.id, delivered = true); continue }
        bangCards.endRow(row.id, ran = true)
        // The log is proof the command went: its receipt can show Delivered like any sent row.
        leaveQueue(row.id, delivered = true)
        if (at >= 0 && !row.recovering) tell(at)
    }
}

/** The commands [paneId]'s Claude Code holds until its turn ends, by the last read of its screen. */
internal fun AppViewModel.heldBangs(paneId: String): List<String> =
    if (paneTextPane == paneId && pane(paneId)?.agent?.let(::canonicalAgent) == "claude") claudeWaitingBangs(paneText) else emptyList()

/**
 * 2.2.33: a card closes once its agent or its new Command tab has the command. Until then it says that the command runs or
 * waits, so a tap never leaves you guessing. No card shows either for what the agent holds already (typed at the computer, say),
 * or for a command of an approval queue that the app reads itself: the requests are there as cards, with nothing to run.
 */
internal fun AppViewModel.bangCardDismissed(card: BangCard, includeReceipts: Boolean = false): Boolean =
    bangRun(card).state == BangState.RAN && card.key !in bangCards.shells && !(includeReceipts && bangCards.runs[card.key]?.receipt != null) ||
    card.request.one?.let { c -> heldBangs(card.paneId).any { sameBang(it, c) } } == true ||
    isQueueCommand(card.request.command) && waiting.fresh(card.serverId)

/**
 * The cards the Questions view shows: on the open server, for a pane that is still there with the same agent session,
 * whatever it is doing (2.2.20).
 */
internal fun AppViewModel.bangCardsShown(includeReceipts: Boolean = false): List<BangCard> {
    val server = current?.id ?: return emptyList()
    val cards = bangCards.cards.filter { it.serverId == server }
    if (cards.isEmpty()) return emptyList()
    val panes = sessions().filter { it.server.id == server }.associateBy { it.pane.id }
    return cards.filter { c -> panes[c.paneId]?.let { s -> !s.pane.isProbe && c.sameOccupant(s.pane) } == true }
        .filterNot { bangCardDismissed(it, includeReceipts) }
}

/** Pending commands belong to the chat queue. They need no action on Waiting. */
internal fun AppViewModel.bangCardsForWaiting() = bangCardsShown(includeReceipts = true).filterNot {
    bangRun(it).tapped && it.key !in bangCards.shells
}

/** The open cards of [pane] in the Chat. */
internal fun AppViewModel.bangCardsInPane(pane: Pane, includeReceipts: Boolean = false): List<BangCard> {
    val server = current?.id ?: return emptyList()
    return bangCards.cards.filter { it.serverId == server && it.paneId == pane.id && it.sameOccupant(pane) }
        .filterNot { bangCardDismissed(it, includeReceipts) }
}

/** The cards that still wait for you: not the ones that ran, nor the ones already queued or sending (2.2.22). */
internal fun AppViewModel.bangCardsWaiting(): Int = bangCardsShown().count { !bangRun(it).tapped }

/**
 * 2.2.22: whether [pane] on [serverId] still has a command card waiting for you, whatever its own status. The Agents
 * menu shows this as the same "needs you" state as a question, so a Pi command request is not only a Questions count.
 */
internal fun AppViewModel.waitingBangCard(serverId: String, pane: Pane): Boolean {
    if (pane.isProbe) return false
    return bangCards.cards.any { c ->
        c.serverId == serverId && c.paneId == pane.id && c.sameOccupant(pane) &&
            !bangCardDismissed(c) && !bangRun(c).tapped
    }
}

/** How [card] stands now. While its row is in the queue, the row says it. */
internal fun AppViewModel.bangRun(card: BangCard): BangRun {
    val done = if (card.several) card.request.steps.indices.mapNotNull { bangCards.step(card, it) } else emptyList()
    val sent = done.count { it }
    val ready = BangRun(BangState.READY, note = if (done.isEmpty() && bangCards.begun(card)) MAY_HAVE_RUN else null,
        sent = sent, unsure = done.size - sent)
    val run = bangCards.runs[card.key]?.copy(sent = sent, unsure = done.size - sent) ?: return ready
    // 2.2.33: several commands stand where the first of their waiting rows stands.
    val rowId = if (run.rows.isEmpty()) run.rowId else run.rows.firstOrNull { id -> queued.any { it.id == id } } ?: return ready
    val now = if (rowId == null) run else {
        val row = queued.firstOrNull { it.id == rowId } ?: return ready
        run.copy(rowId = rowId, note = row.note, wait = row.bangWait, state = when {
            row.inFlight() -> BangState.SENDING
            row.mayHaveSent -> BangState.MAYBE
            row.needsTap -> BangState.FAILED
            else -> BangState.QUEUED
        })
    }
    if (now.state != BangState.QUEUED || now.note != null) return now
    val row = now.rowId?.let { id -> queued.firstOrNull { it.id == id } }
    // A row that waits for a tap holds every later row of its pane.
    val before = now.rowId?.let { id -> queued.take(queued.indexOfFirst { it.id == id }.coerceAtLeast(0)) }.orEmpty()
        .firstOrNull { it.serverId == card.serverId && it.paneId == card.paneId && it.stuck }
    if (before != null) return now.copy(note = "Waits for your answer on the ${if (before.command) "command" else "message"} before it.")
    // hd235: a queued command never sits silent. Each thing that can hold it has its own line; what none of them names
    // goes at once, and a card that has said nothing for two seconds says so.
    if (linkDown) return now.copy(wait = BangWait.OFFLINE, note = "It runs by itself once the app is connected again. If the app closes first, the card asks again.")
    if (locked) return now.copy(wait = BangWait.LOCKED, note = "Runs by itself once the app is unlocked.")
    if (row != null) {
        pane(card.paneId)?.let { live ->
            if (!live.status.over) return now.copy(wait = BangWait.WORKING, note = "Waits until ${live.agentName} is done with this turn, then runs by itself.")
            if (waiting.open().any { it.serverId == card.serverId && it.item.pane == live.id }) return now.copy(note = "Waits while ${live.agentName} asks you something, then runs by itself.")
        }
        val held = android.os.SystemClock.elapsedRealtime() - maxOf(row.askedAt, row.triedAt)
        if (held >= 2_000L) return now.copy(wait = BangWait.UNREADABLE, note = "Runs in a moment: the app could not read ${card.pane.agentName}'s input box just now.")
    }
    return now
}

internal const val MAY_HAVE_RUN = "This may already have run. Check the chat before you run it again."

internal fun bangChecking(agentName: String) =
    "Checking whether $agentName ran it: the app is looking for it in the chat. Don't send it again yet."

internal const val NOT_CONFIRMED = "Not confirmed: the command may have run. Check the chat before you run it again."

/** When the chat's log is read for a command whose screen did not show it, each after the one before: about three minutes. */
private val LOG_LOOKS = listOf(1_000L, 2_000, 4_000, 8_000, 15_000, 30_000, 60_000, 60_000)

/**
 * 2.2.33: the agent's log is the proof that a command went; the screen is only a hint (a long command, a reply that began
 * at once, output that scrolled the line away). Reads [pane]'s log until row [rowId] is settled by it or the looks are
 * over. Nothing is ever sent from here.
 */
internal fun AppViewModel.confirmFromLog(rowId: Long, pane: Pane) {
    val server = queued.firstOrNull { it.id == rowId && it.paneId == pane.id }?.serverId ?: return
    fun row() = queued.firstOrNull { it.id == rowId && it.serverId == server && it.mayHaveSent }
    viewModelScope.launch {
        for (wait in LOG_LOOKS) {
            delay(wait)
            if (row() == null || current?.id != server) return@launch
            if (link != Link.CONNECTED || locked) continue
            // A reconnect can replace the client and briefly clear the inventory.
            val client = herdr ?: continue
            val live = pane(pane.id) ?: continue
            if (!pane.sameCardOccupant(live)) return@launch
            val read = try {
                client.transcript(paneForLogRead(live), "", transcriptScript)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Exception) {
                null
            }
            if (read?.ok == true && current?.id == server && herdr === client && row() != null &&
                pane(pane.id)?.sameCardOccupant(live) == true) {
                settleTakenBangs(server, live, Transcript.merge(emptyList(), read.items, true),
                    Transcript.labelTimesOf(read.items), heldBangs(live.id))
            }
        }
        if (row()?.command == true) sayOnRow(rowId, NOT_CONFIRMED)
    }
}

internal const val CHAT_UNREADABLE = "The app couldn't read the chat to check whether this already ran. Tap Run to send it anyway."

/** Check again under the pane lock in case someone pasted the command while the row waited. */
internal suspend fun AppViewModel.checkBangLog(
    q: AppViewModel.QueuedPrompt, target: AppViewModel.CardTarget, allowed: () -> Boolean, allowUnreadable: Boolean,
): Boolean {
    val card = bangCards.ofRow(q.id) ?: return true
    if (card.several || card.request.item == null) return true
    fun currentRow() = allowed() && queuedById(q.id)?.sending == true && bangCards.ofRow(q.id) == card
    // A tap after the warning authorizes one send without proof. Still honor a recovered log.
    val read = kotlinx.coroutines.withTimeoutOrNull(if (allowUnreadable) 1_000L else 10_000L) {
        repeat(if (allowUnreadable) 1 else 3) { attempt ->
            if (attempt > 0) delay(1_000)
            if (!currentRow()) return@withTimeoutOrNull null
            val result = try {
                target.client.transcript(paneForLogRead(target.pane), "", transcriptScript)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Exception) {
                null
            }
            if (result?.ok == true) return@withTimeoutOrNull result
        }
        null
    }
    if (!currentRow()) return false
    if (read == null) {
        if (allowUnreadable) return true
        updateQueued(q.id) { it.copy(sending = false, leaving = false, needsTap = true, note = CHAT_UNREADABLE) }
        return false
    }
    val items = Transcript.merge(emptyList(), read.items, true)
    if (!BangCommands.ranSince(items, card.request)) return true
    settleTakenBangs(q.serverId, target.pane, items, Transcript.labelTimesOf(read.items), emptyList())
    flashNote("Already in ${target.pane.agentName}'s chat, so nothing was sent again.")
    return false
}

internal enum class BangWait(val label: String) {
    OFFLINE("Offline"), LOCKED("App locked"), WORKING("Agent busy"), UNREADABLE("Retrying read")
}

internal fun bangAutomaticWait(why: Herdr.BangSend?): BangWait? = when (why) {
    Herdr.BangSend.NOT_IDLE -> BangWait.WORKING
    Herdr.BangSend.NOT_CHECKED, null -> BangWait.UNREADABLE
    else -> null
}

internal fun bangWaitNote(why: Herdr.BangSend?, agent: String, force: Boolean): String? = when (why) {
    Herdr.BangSend.DRAFT -> "Waits until $agent's input box is empty."
    Herdr.BangSend.NOT_IDLE -> if (force) "$agent is working. The command runs when it is ready." else null
    Herdr.BangSend.ASKING -> if (force) "$agent is asking a question. The command runs once it is answered." else null
    Herdr.BangSend.HELPER_VIEW -> "Waits while Claude Code shows a helper's view. Switch it back to main in Terminal, and it runs."
    Herdr.BangSend.NO_SHELL_MODE -> bangNoShellMode(agent)
    else -> if (force) "The app couldn't read $agent's input box, so nothing ran. It tries again by itself." else null
}

/** Why a command could not be typed, on its row and card. Every other reason waits and is tried again. */
internal fun bangNoShellMode(agentName: String): String =
    "Not sent: $agentName did not show its shell mode after the ! key, so the command was not typed. Clear any ! left in its input box in Terminal, then try again."

/**
 * Run on a card: one tap, one run, of exactly the command the card shows. For the agent's own shell mode it becomes a row
 * in the app's queue, which goes at once or waits for the agent; a script, or an agent without that mode, gets a new
 * Command tab ([newTab] asks for that too). Nothing runs for a card that changed or was answered, and the app says so
 * (2.2.33); one that is already on its way shows that.
 */
internal fun AppViewModel.runBangCommand(card: BangCard, newTab: Boolean = false) {
    // Such a card has no Run.
    if (card.masked || !card.runnable) return
    val shown = bangCards.cards.firstOrNull { it.key == card.key && it.sameOccupant(card.pane) && it.displayed == card.displayed && it.folder == card.folder }
        ?.takeIf { it.serverId == current?.id } ?: return flashNote("Not run: this request was answered or has changed.")
    val live = pane(card.paneId)?.takeIf { card.sameOccupant(it) && !it.isProbe }
        ?: return flashNote("Not run: that pane is gone or holds another session now.")
    if (bangCards.shells[shown.key]?.running == true) return flashNote("Not run: it is running as you now. Stop that first.")
    bangCards.shells -= shown.key
    val now = bangRun(shown)
    if (now.pending && !newTab) return
    if (shown.several && !newTab) return runSteps(shown, live, now)
    when (now.state) {
        BangState.SENDING, BangState.RAN -> return
        BangState.QUEUED, BangState.FAILED, BangState.MAYBE -> {
            val row = queued.firstOrNull { it.id == now.rowId }
            // Run again is this same row, so there are never two of them.
            if (row != null && !newTab) {
                if (now.state != BangState.QUEUED) runRowAgain(row.id, allowUnreadable = row.needsTap && row.note == CHAT_UNREADABLE)
                return
            }
            if (row != null && !cancelQueued(row)) return
        }
        BangState.READY -> {}
    }
    if (shown.composer && !newTab) {
        // The row may go at once, so the card must know it first.
        executeCommand(live, shown.displayed) { id -> bangCards.put(shown, BangRun(BangState.QUEUED, rowId = id)) }
            ?: bangCards.put(shown, BangRun(BangState.FAILED, note = "Not sent: the app could not queue it for this pane."))
        return
    }
    openTab(shown, BangRun(BangState.QUEUED, askedAt = android.os.SystemClock.elapsedRealtime()))
}

/**
 * 2.2.33: Run on a card with several commands. Each gets its own queue row, so it goes alone, in order, when the agent
 * is done with the one before, and never over a draft or a question. A command that may have gone is passed over, never
 * sent again; the next tap goes on with the rest.
 */
private fun AppViewModel.runSteps(card: BangCard, live: Pane, now: BangRun) {
    val head = queued.firstOrNull { it.id == now.rowId }
    when (now.state) {
        BangState.SENDING, BangState.RAN, BangState.QUEUED -> return
        BangState.MAYBE -> if (head != null) {
            bangCards.stepDone(card, now.rows.indexOf(head.id), sure = false)
            if (!cancelQueued(head)) return
            if (card.request.steps.indices.all { bangCards.step(card, it) != null }) {
                flashNote("One command was not confirmed. Check the chat before you run it again.")
                return bangCards.settle(card)
            }
        }
        BangState.FAILED, BangState.READY -> {}
    }
    val texts = checkNotNull(card.request.typed)
    val used = HashSet<Long>()
    // Rows that outlived the app, or a skipped one, are taken up again, never doubled.
    val rows = texts.mapIndexed { i, text ->
        if (bangCards.step(card, i) != null) 0L
        else rowFor(card, text, used)?.also { used += it } ?: 0L
    }
    if (used.isEmpty()) {
        val todo = texts.indices.filter { bangCards.step(card, it) == null }
        if (todo.isEmpty()) return flashNote("Every command on this card has been sent. Check the chat before you run one again.")
        executeCommands(live, todo.map { texts[it] }) { ids ->
            bangCards.put(card, BangRun(BangState.QUEUED, rows = texts.indices.map { i -> todo.indexOf(i).let { if (it < 0) 0L else ids[it] } }))
        } ?: bangCards.put(card, BangRun(BangState.FAILED, note = "Not sent: the app could not queue these for this pane."))
        return
    }
    bangCards.put(card, BangRun(BangState.QUEUED, rows = rows))
    val first = queued.first { it.id in used }
    if (first.mayHaveSent) return
    releaseRows(used)
    runRowAgain(first.id)
}

/** 2.2.33: Stop on a card with several commands: what has not gone does not go. One on its way can't be called back. */
internal fun AppViewModel.stopBangSteps(card: BangCard) {
    val run = bangCards.runs[card.key] ?: return
    if (run.state == BangState.SENDING && run.rowId == null && run.rows.isEmpty()) return
    var late = false
    for (row in queued.filter { it.id in run.rows || it.id == run.rowId }) {
        if (row.id in run.rows && row.mayHaveSent && !row.inFlight()) bangCards.stepDone(card, run.rows.indexOf(row.id), sure = false)
        if (!cancelQueued(row)) late = true
    }
    if (late) flashNote("The command being sent may still run." + if (card.several) " The rest will not be sent." else "")
    else bangCards.put(card, null)
}

/** The computer's clock is estimated; a log time this much before the send still counts as after it. */
private const val CLOCK_SLACK_MS = 5_000L

/** How often a Command tab that provably did not start is tried, and how far apart (2.2.33). */
private const val TAB_TRIES = 3
private const val TAB_RETRY_MS = 3_000L

/** 2.2.33: opens the Command tab for [card] now, or keeps it waiting as [asked] while nothing can reach the pane. */
private fun AppViewModel.openTab(card: BangCard, asked: BangRun) {
    if (android.os.SystemClock.elapsedRealtime() - asked.askedAt > AppViewModel.QueuedPrompt.COMMAND_WAIT_MS)
        return bangCards.put(card, BangRun(BangState.FAILED, note = "Not run: it waited for over an hour. Tap Run to run it now."))
    if (!canOpenTabs() || current?.id != card.serverId || pane(card.paneId) == null) {
        bangCards.put(card, asked)
        return openWaitingTabs()
    }
    bangCards.put(card, asked.copy(state = BangState.SENDING))
    bangCards.begin(card)
    runInNewTab(card) { tab, sent, why ->
        when {
            sent == true -> {
                bangCards.end(card, ran = true, tab = tab)
                bangCards.output = tab
                flashNote("Running in Command tab ${tab?.tab}.")
            }
            // Dismissed meanwhile: the card stays closed, and nothing is tried again.
            bangCards.isSettled(card) -> if (sent == null) flashNote(checkNotNull(why))
            sent == null -> bangCards.put(card, BangRun(BangState.MAYBE, note = why))
            else -> {
                bangCards.end(card, ran = false)
                val tries = asked.tries + 1
                if (tries < TAB_TRIES) {
                    bangCards.put(card, asked.copy(tries = tries, note = "The computer could not open a new tab yet. The app tries again by itself."))
                    openWaitingTabs()
                } else {
                    bangCards.put(card, BangRun(BangState.FAILED, note = why))
                    // The pane holds another session by now, so its card shows nowhere.
                    if (bangCardsShown().none { it.key == card.key }) flashNote(checkNotNull(why))
                }
            }
        }
    }
}

private fun AppViewModel.canOpenTabs() = !linkDown && foreground && !locked

/** Tries the Command tabs that wait again, until none does. Each is one card, so none ever starts twice. */
private fun AppViewModel.openWaitingTabs() {
    fun waiting() = bangCards.cards.filter { c -> bangCards.runs[c.key]?.let { it.state == BangState.QUEUED && it.rowId == null } == true }
    if (bangCards.opener?.isActive == true) return
    bangCards.opener = viewModelScope.launch {
        while (waiting().isNotEmpty()) {
            delay(TAB_RETRY_MS)
            snapshotFlow { canOpenTabs() }.first { it }
            for (card in waiting()) bangCards.runs[card.key]?.let { openTab(card, it) }
        }
    }
}

/** 2.2.33: [card]'s script without the commands that have gone already. */
private fun AppViewModel.unsent(card: BangCard) =
    card.request.steps.filterIndexed { i, _ -> bangCards.step(card, i) == null }.joinToString("\n").ifEmpty { card.script }

/** Dismiss always closes the card (2.2.33). A command that still waits goes with it; one on its way can't be called back, and the app says so. */
internal fun AppViewModel.dismissBangCard(card: BangCard) {
    if (bangCards.shells[card.key]?.running == true) flashNote("The command that runs as you goes on, and the app no longer shows it.")
    val run = bangRun(card)
    val rows = queued.filter { it.id == run.rowId || it.id in run.rows }
    var late = rows.isEmpty() && run.state == BangState.SENDING
    for (row in rows) if (!cancelQueued(row)) late = true
    if (late) flashNote("The command was already on its way, so it may still run.")
    bangCards.settle(card)
}

/**
 * 2.2.33: Edit on a command with a gap: the line goes into its pane's message box, where you fill the gap and send it.
 * Nothing is sent here. A box that holds text of yours is left alone.
 */
internal fun AppViewModel.editBangCard(card: BangCard) {
    val live = pane(card.paneId)?.takeIf { card.sameOccupant(it) && card.serverId == current?.id }
        ?: return flashNote("That pane is gone or holds another session now.")
    if ((screen as? Screen.Agent)?.paneId != live.id) openPane(live.id, "edit command")
    if (composerDraft(live.id).isNotBlank()) return flashNote("Your message box has text. Send or clear it, then tap Edit.")
    setComposerDraft(live.id, card.preview)
}

private fun AppViewModel.openCard(pane: Pane, card: BangCard) = bangCards.cards.firstOrNull { it.key == card.key && it.sameOccupant(pane) }

/** What the open card for [request] says when the command may already have run, for the long-press menu and the Run editor. */
internal fun AppViewModel.mayHaveRun(pane: Pane, request: BangRequest): String? {
    val id = current?.id ?: return null
    val open = openCard(pane, BangCard(id, pane, request, 0)) ?: return null
    val run = bangRun(open)
    return if (run.state == BangState.MAYBE || run.note == MAY_HAVE_RUN) run.note ?: MAY_HAVE_RUN else null
}

/** A command chosen by a long press, or typed in the Run editor: the open card for it when there is one, else the same two routes. */
internal fun AppViewModel.runChosen(pane: Pane, request: BangRequest, onRefused: (String) -> Unit = ::flashNote, onStarted: () -> Unit = {}) {
    val card = BangCard(current?.id ?: return, pane, request, 0)
    if (!card.runnable) return
    val open = openCard(pane, card)
    if (open != null && !open.masked && bangRun(open).state != BangState.RAN) { runBangCommand(open); return onStarted() }
    if (card.composer) return if (executeCommands(pane, checkNotNull(request.typed)) != null) onStarted()
        else onRefused("Not run: the app could not queue it for this pane.")
    runInNewTab(card) { tab, sent, why ->
        when (sent) {
            true -> { bangCards.output = tab; onStarted() }
            false -> onRefused(checkNotNull(why))
            null -> { flashNote(checkNotNull(why)); onStarted() }
        }
    }
}

/**
 * Runs [card]'s command in a new Command tab in the pane's folder. Nothing is typed into the pane itself, so it may be busy.
 * [onDone] gets the tab and true, or why not and false; null when the link broke and it may have started.
 */
private fun AppViewModel.runInNewTab(card: BangCard, onDone: (CommandTab?, Boolean?, String?) -> Unit) {
    val client = herdr
    val connection = client?.connectionIdentity
    fun current() = foreground && !locked && link == Link.CONNECTED && herdr === client && client?.connectionIdentity === connection &&
        current?.id == card.serverId && pane(card.paneId)?.let { card.sameOccupant(it) && !it.isProbe } == true
    if (client == null || connection == null || !current()) return onDone(null, false, "Not run: the app isn't connected to this pane. Tap Run once it is.")
    viewModelScope.launch {
        try {
            val tab = client.runInCommandTab(card.serverId, card.pane, unsent(card), connection, tmpScriptBytes(), ::current)
            DiagLog.log("command", "${if (tab != null) "submitted" else "refused"} ${card.paneId} terminal")
            if (tab != null) onDone(tab, true, null) else onDone(null, false, "Not run: the pane or its folder changed, or the computer had no free channel. Check the card and tap Run again.")
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: Exception) {
            DiagLog.log("command", "uncertain ${card.paneId} terminal")
            onDone(null, null, "The command may have started. Look for a new Command tab before you run it again.")
        }
    }
}

/** Execute on a typed "! <cmd>" draft, and long-press Execute in Chat: one queue row that goes at once when it can (2.2.20). */
internal fun runTypedBangCommand(vm: AppViewModel, pane: Pane, text: String, onSent: () -> Unit = {}) {
    val command = com.billmongan.herdrdroid.herdr.typedBangText(text) ?: return
    if (vm.executeCommand(pane, command) != null) onSent()
}
