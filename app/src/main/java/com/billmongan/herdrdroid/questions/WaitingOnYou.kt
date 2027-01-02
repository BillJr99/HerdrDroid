package com.billmongan.herdrdroid.questions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.cogload.coordinatorTab
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.asksPermission
import com.billmongan.herdrdroid.paneIsPrivate
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.recordAnswer
import com.billmongan.herdrdroid.updateNoticeLoop
import com.billmongan.herdrdroid.herdr.NO_CHANNEL
import com.billmongan.herdrdroid.ssh.ExecResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.billmongan.herdrdroid.QueuedPrompt

/** A request in one server's queue. [skew]: how far that server's clock is ahead of the phone's (milliseconds). */
internal data class AskRow(val serverId: String, val serverLabel: String, val item: AskItem, val skew: Long, val batchCode: Boolean = false) {
    /** Another text under the same id is another row: nothing opened or tapped on the old one counts for it. */
    val key: String get() = "$serverId|${item.id}|${item.digest}" + if (batchCode) "|batch" else ""
    val sourceKey get() = item.id + ":" + item.digest
    val agentName: String get() = item.pane.ifBlank { item.agent.ifBlank { "An agent" } }
    /** The request itself, whatever its text is now. */
    val noteKey: String get() = "$serverId|${item.id}"
    val since: Long get() = item.created * 1000 - skew
    fun expired(now: Long): Boolean = item.expires in 1..(now + skew) / 1000
}

/** A message that went nowhere and needs you: its chat has it with Send, Edit and Remove. */
internal data class StuckMessage(
    val key: String, val serverId: String, val serverLabel: String, val paneId: String, val agentName: String,
    val text: String, val since: Long, val note: String?,
    /** Its queue row, when it can be sent from the list as from its chat. */
    val queued: QueuedPrompt? = null,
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

/** Show blocking questions first, with the oldest wait at the top of each group. */
internal fun waitingOrder(rows: List<Waiting>, gatewayServer: String? = null): List<Waiting> =
    distinctWaitingRows(rows, gatewayServer).sortedWith(compareBy({ !it.blocks }, { it.since }, { it.key }))

/**
 * 2.3.7 (the user: "if a pane has a q-xxx approval queue question ... show it as waiting for user in the left agent menu"): the
 * line of [pane]'s row for its oldest open request in [open], or null. [panes] are the server's panes: a tab or a name that
 * fits several of its agents marks none of them.
 */
internal fun askLine(open: List<AskRow>, pane: Pane, panes: List<Pane>, now: Long): String? {
    if (pane.agent == null) return null
    val mine = open.filter { r -> !r.expired(now) && r.item.namesPane(pane) &&
        (r.item.tab == pane.id || panes.count { it.agent != null && r.item.namesPane(it) } == 1) }
    val first = mine.minByOrNull { it.since }?.item ?: return null
    return "Waiting on you: " + inertLine(first.summary).ifBlank { first.id } + if (mine.size > 1) " (and ${mine.size - 1} more)" else ""
}

/** A card that stands on a pane's own screen. */
internal data class ShownCard(val serverId: String, val pane: Pane, val prompt: Prompt)

/** The request names [pane]'s own id, or its tab, or else its label. */
internal fun AskItem.namesPane(pane: Pane): Boolean =
    if (tab.isNotBlank()) tab == pane.tabId || tab == pane.id else this.pane.isNotBlank() && this.pane.equals(pane.tabLabel, ignoreCase = true)

/** [this] request is the one [card] asks on the pane's screen, so the list has it once: as the card, which the agent waits on. */
internal fun AskRow.shownAs(card: ShownCard): Boolean {
    if (card.serverId != serverId) return false
    if (!item.namesPane(card.pane) || !asksPermission(card.prompt)) return false
    // Words around the question don't count: a question that only mentions a request must not hide it.
    val command = card.prompt.parts?.command?.takeIf { it.isNotBlank() }
    return if (command != null) item.sameCommand(command)
        else item.commandIn(card.prompt.approvalIdentity.orEmpty() + "\n" + card.prompt.question)
}

/**
 * The request [row] ended and [card] is its card. A shortened command may be the beginning of another one, and a request
 * still open may show the same words: then the card stays until the pane's own screen says that it went.
 */
internal fun endsCard(row: AskRow, open: List<AskRow>, card: ShownCard): Boolean =
    !row.item.cut && row.shownAs(card) && open.none { it.shownAs(card) }

/**
 * Whether [item] stays out of "Answer all as recommended" and takes its own tap on its card: only a plain action that
 * can be undone goes with the others. It gates nothing on the card itself, where one tap on Approve sends.
 */
internal fun needsOwnAnswer(item: AskItem): Boolean = item.command.isNotBlank() && !BangCommands.valid(item.command) ||
    // [AskItem.cut]: only its beginning is in the row, so the words prove nothing.
    item.undo != Undo.YES || item.cut || highRisk(item.command + " " + item.summary)

internal const val ODD_COMMAND = "This command is very long, or has hidden or look-alike characters. Hidden ones show as \u2039U+202E\u203A."

/** What the app says when it does not send a decision, or when the computer refused it. */
internal const val ASK_LOCKED = "Nothing was decided. HerdrDroid is locked; unlock it and try again."
private const val READ_AGAIN = "Nothing was decided. Read it again."
internal const val ASK_CHANGED = "It changed. $READ_AGAIN"
internal const val CODE_REFUSED = "code was not accepted"
internal const val ASK_GONE = "It is no longer waiting. Nothing was decided."
internal const val ASK_OFFLINE = "Nothing was decided. The computer isn't connected."
internal const val ASK_STALE = "Nothing was decided. The app is connected again and reads the list first."
internal const val ASK_ALREADY = "It was already decided somewhere else."
internal const val ASK_UNSURE = "The app couldn't tell whether the decision arrived. The list is read again."
internal const val ASK_NO_WHOLE = "The computer didn't give the whole command. Only its beginning is shown."

internal const val ASK_MASKED = "Part of this command is hidden on this card. Tap Show it all and approve to see all of it; that page answers by itself with its own code."
/** Exit 5: the tool does not take this login as the user's own. */
internal const val ASK_CODE = "The computer takes this only with a code from your authenticator."
internal const val ASK_NOT_YOU = "Nothing was decided. The computer didn't take this connection for your own login. In the server's settings, use the account you sign in with yourself, connect again, and tap again."
internal const val ASK_TROUBLE = "The computer's queue reported a problem. The list is read again. If this is still here, tap again."
internal const val ASK_GONE_UNSURE = "It is no longer waiting. Your answer may have arrived."
internal const val ASK_CHANGED_AWAY = "It changed while the app was offline, so your answer was not sent. Read it again."
internal const val ASK_WAITED = "Your answer was not sent: the computer was away for more than 10 minutes. Tap again."

/**
 * 2.3.4: whether [now] is the same request as [old], filed or written anew: an answer to one is an answer to the other.
 * Legacy servers may refresh the digest when only the timestamps differ. A text that the app has not in full proves nothing.
 */
internal fun sameRequest(old: AskItem, now: AskItem): Boolean = old.copy(digest = now.digest, created = now.created, expires = now.expires) == now &&
    !now.cut && !now.masked && now.command.isNotBlank() && MASK !in now.command

/** What is different in [now], in plain words, or null when what is shown is the same. */
private fun whatChanged(old: AskItem, now: AskItem): String? = when {
    now.command != old.command -> "The command is"
    now.cwd != old.cwd -> "The folder is"
    now.host != old.host -> "The computer it runs on is"
    now.pane != old.pane || now.tab != old.tab || now.agent != old.agent -> "The agent that asks is"
    now.summary != old.summary || now.reason != old.reason || now.undo != old.undo -> "What it says about the command is"
    else -> null
}?.let { "$it different now." }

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
    val preview = com.billmongan.herdrdroid.WaitingPreview(vm)
    private var visit = 0L

    /** hd-async-questions-1231 part 7: the one question line per pane, shared with every screen. */
    internal val cardLine by lazy { CardLineFeed() }

    /** Keep just the count for the public notification that replaces the private one. */
    fun locked(): Int {
        val count = vm.openQuestionCount()
        questionRows.retain(vm, emptySet())
        batch.locked()
        code.locked()
        vm.questionsFeed.hide(forget = true)
        visit++
        preview.clear()
        rows = emptyMap()
        reads.clear()
        hints.clear()
        notes.clear()
        whole.clear()
        masked.clear()
        ranOut.clear()
        return count
    }

    internal val keptAdvice = KeptAdvice(vm)
    /** The same requests as cards in the chats. */
    val chat = QueueCards(vm, this)
    /** The answers marked in the list, and what came of them. */
    val batch = ApprovalBatch(vm, this)

    /** hd-async-questions-1231 part 4: the server question queue, read in the same round as the approval queue. */
    val questionRows = com.billmongan.herdrdroid.questions.QuestionRows()
    /** What the tools are called on each server, and the key behind the codes. */
    val code = ApprovalCode(vm)
    private var rows by mutableStateOf<Map<String, List<AskRow>>>(emptyMap())
    /** Whole commands by row key, read by "Show command" on a shortened one. */
    private val whole = mutableStateMapOf<String, String>()
    /** Rows whose whole command came with a part of it hidden. */
    private val masked = mutableStateMapOf<String, Boolean>()
    /** What agents suggest, by row key, so only for the exact text each one is about. */
    private val adviceErrors = mutableStateMapOf<String, String>()
    internal fun adviceError(row: AskRow) = adviceErrors[row.key]
    private val hints = mutableStateMapOf<String, AskHint>()
    /** [AskHint.coordinator] is true here only when [fromCoordinator] says so, so every mark and button can trust it. */
    fun hintOf(row: AskRow): AskHint? {
        if (vm.locked) return null
        val hint = hints[row.key] ?: keptAdvice.request(row)
        // What the agent itself suggests stays on its own server, so a private pane may show that.
        if (hint?.coordinator != true) return hint
        if (row.item.command.isBlank()) return hint.local
        val lead = vm.adviceLead(row.serverId) ?: return hint.local
        if (!vm.shareRequest(row, lead)) return hint.local
        // A request that can't be undone keeps the coordinator's words on its card; only answering all at once leaves it out.
        if (hint.approve && (hidden(row) || row.item.cut || shareableCommand(row.item).masked)) return hint.local
        // Recommendations switched off: nothing of the coordinator's shows.
        if (!vm.coordinatorAdviceEnabled(row.serverId)) return hint.local
        return if (fromCoordinator(row, hint)) hint else hint.copy(coordinator = false)
    }

    /**
     * Any agent can write into the coordinator's folder, so the name in the file must be the tab of the coordinator named
     * at the time of the write, even for its own filed request. The name is still a label and no proof.
     */
    private fun fromCoordinator(row: AskRow, hint: AskHint): Boolean {
        val panes = vm.sessions().filter { it.server.id == row.serverId }.map { it.pane }
        val lead = vm.coordinatorSync.files[row.serverId]?.target(panes) ?: return false
        val file = vm.coordinatorSync.files[row.serverId] ?: return false
        if (hint.by == file.authorAt(hint.writtenMs)) return true
        return vm.coordinatorAdvice(row.serverId).acceptsRoutedReply(file, hint.by,
            vm.pluginChecks.recommendations.asked(row.serverId, row.sourceKey, hint.by))
    }
    /** Requests with a decision on its way, by [AskRow.noteKey]. */
    private val deciding = mutableStateMapOf<String, Boolean>()
    /**
     * 2.3.6: rows the queue says ended elsewhere, by `server|id`, so a tap
     * on their card says where the answer went instead of that nothing was decided.
     */
    private val elsewhereDecided = HashMap<Pair<String, String>, AskDecided>()
    /** Why nothing was decided, on the row itself: by server and request, so that it is there on the changed row too. */
    private val notes = mutableStateMapOf<String, String>()
    /** Each server's last read: on which connection, when, whether it turned out to have no such tool, and whether a list came. */
    private class LastRead(val connection: Any, val at: Long, val without: Boolean, val ok: Boolean)
    private val reads = mutableStateMapOf<String, LastRead>()
    /** Counts decisions per server: a list read that began before one is out of date. */
    private val decisions = HashMap<String, Int>()
    private val gatewaySeen = HashMap<String, Long>()

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null
    private var shown = false

    val place = WaitingPlace()

    // ---- reading ----

    /**
     * Reads the queues for as long as the app lives: every five seconds while the list or a chat on that server is
     * open, or while the app is behind and watches, and once a minute and on a new connection otherwise.
     */
    fun watch() {
        preview.warm()
        if (!vm.locked) vm.viewModelScope.launch { keptAdvice.load() }
        if (job?.isActive == true) return
        job = vm.viewModelScope.launch {
            val reading = mutableSetOf<String>()
            while (isActive) {
                val woken = withTimeoutOrNull(if (shown && vm.inFront) 2_000L else if (vm.inFront || vm.watching) OPEN_MS else QUIET_MS) { wake.receive() } != null
                if (vm.locked) chat.closeTerminal()
                if (if (vm.locked) vm.watching else vm.inFront || vm.watching) {
                    val all = woken || shown
                    // A slow server keeps its own place. The next wake can still refresh every other server.
                    for (server in vm.servers) if (reading.add(server.id)) launch {
                        try { round(all, server.id) } finally { reading.remove(server.id) }
                    }
                }
            }
        }
    }

    fun show() { shown = true; watch(); poke() }
    fun hide() { shown = false }
    fun poke() { wake.trySend(Unit) }

    /** One look at every connected server. A server that is offline, or has no such tool, simply has no rows. */
    suspend fun round(all: Boolean = true, only: String? = null) {
        val servers = vm.servers
        // Alerts go by what is known of the lock, which is 10 seconds old at most.
        com.billmongan.herdrdroid.store.KeyWorker.off { com.billmongan.herdrdroid.store.Vaults.locked() }
        // An offline server's rows stay for its chats, where a tap waits for the connection; [open] leaves them out.
        rows = rows.filterKeys { id -> servers.any { it.id == id } }
        questionRows.retain(vm, servers.map { it.id }.toSet())
        val selected = servers.filter { only == null || it.id == only }
        for (s in selected) questionRows.poll(vm, s.id, s.label)
        coroutineScope {
            for (s in selected) launch { read(s.id, s.label, all, withHints = true) }
        }
        val keys = rows.values.flatten().map { it.key }.toSet()
        batch.tidy(keys)
        hints.keys.filter { it !in keys }.forEach(hints::remove)
        whole.keys.filter { it !in keys }.forEach { whole.remove(it); masked.remove(it) }
        val ids = rows.values.flatten().map { it.noteKey }.toSet()
        notes.keys.filter { it !in ids }.forEach(notes::remove)
        chat.afterRound()
        batch.tend()
        // What the notice about questions and approvals says depends on whether there is a queue.
        vm.updateNoticeLoop()
        // Against what was last told: a request can also run out between two reads.
        if (listed().size != com.billmongan.herdrdroid.notify.WaitingTileState.queued) vm.refreshWaitingSummaryAndTile()
    }

    /** [withHints]: also what agents suggest. The form then has both at once, and starts at the right page. */
    private suspend fun read(serverId: String, label: String, now: Boolean, withHints: Boolean = false) {
        if (!vm.serverLive(serverId)) return
        if (vm.pluginChecks.off(serverId, AppPlugin.APPROVAL_QUEUE)) {
            rows = rows - serverId
            reads.remove(serverId)
            return
        }
        val client = vm.clientFor(serverId) ?: return
        val connection = client.connectionIdentity ?: return
        val last = reads[serverId]?.takeIf { it.connection === connection }
        // A server without the tool is asked once on each connection.
        if (last != null && (last.without || !now && !chat.near(serverId) && clock() - last.at < QUIET_MS)) return
        val began = visit
        val asOf = decisions[serverId] ?: 0
        suspend fun ask() = try { client.askQueueList(connection) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        fun ExecResult?.list() = this?.takeIf { it.exit == 0 }?.let { parseAskList(it.out) }
        var r = ask()
        // 2.3.5: one look that failed must not take the cards off the screen or refuse an answer that is on its way.
        for (again in 1..RESENDS) {
            if (r.list() != null || r?.exit == NO_ASK_QUEUE || !vm.serverLive(serverId) || client.connectionIdentity !== connection) break
            delay(REREAD_MS)
            r = ask()
        }
        // A successful but incomplete list can also miss a row during a refresh.
        val first = r.list()
        if (first != null && batch.frozen && batch.pending.any { a ->
                val id = a.row.item.id
                a.row.serverId == serverId && id !in first.decided && id !in first.expired &&
                    first.items.none { it.id == id }
            } && vm.serverLive(serverId) && client.connectionIdentity === connection) r = ask()
        val list = r.list()
        if (vm.pluginChecks.off(serverId, AppPlugin.APPROVAL_QUEUE)) return
        // A decision went out meanwhile: this list may still have its row.
        if (began != visit || asOf != (decisions[serverId] ?: 0)) return poke()
        val live = vm.serverLive(serverId) && vm.clientFor(serverId)?.connectionIdentity === connection
        val fresh = list?.items?.map { AskRow(serverId, label, it, list.now * 1000 - System.currentTimeMillis(), list.batchCode) }
        // While the app is locked a read only tells that something waits: nothing of it is kept.
        reads[serverId] = LastRead(connection, clock(), without = r?.exit == NO_ASK_QUEUE, ok = fresh != null && live && !vm.locked)
        if (vm.locked) return chat.alert(serverId, label, fresh.orEmpty())
        // A read that failed says nothing about the requests.
        if (r == null || !live || fresh == null && r.exit != NO_ASK_QUEUE) return
        val before = rows[serverId].orEmpty()
        rows = if (fresh == null) rows - serverId else rows + (serverId to fresh)
        // hd238-waiting-has-queue: an expired request gets one quiet line, kept until dismissed.
        val nowMs = System.currentTimeMillis()
        for (list in rows.values) for (r in list) if (r.expired(nowMs)) sayRanOut(r) else ranOut.remove(r.noteKey)
        for (id in fresh.orEmpty().map { it.item.id }) elsewhereDecided.remove(serverId to id)
        for (old in before) {
            val now = fresh?.firstOrNull { it.item.id == old.item.id }
            if (now != null && now.key != old.key) { if (!old.batchCode && !now.batchCode && sameRequest(old.item, now.item)) batch.moved(old, now) else note(now, changed(old)) }
            else if (now == null) {
                val decided = list?.decided?.get(old.item.id)
                if (decided != null) {
                    elsewhereDecided[old.serverId to old.item.id] = decided
                    chat.endedElsewhere(old, decided)
                    dropPaneCardFor(old, fresh, decided)
                } else if (old.expired(nowMs) || old.item.id in list?.expired.orEmpty()) sayRanOut(old)
            }
        }
        if (fresh != null) for (row in fresh) if (!row.expired(System.currentTimeMillis())) ranOut.remove(row.noteKey)
        chat.release(serverId, list?.decided.orEmpty())
        chat.alert(serverId, label, open().filter { it.serverId == serverId })
        // Show rows as soon as their queue replies. Optional advice must not delay them.
        val invalid = mutableSetOf<String>()
        val suggested = if (list == null || !withHints || vm.locked) null else
            try { client.askHints(connection, list.items) { invalid.add(it) } } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        if (vm.pluginChecks.off(serverId, AppPlugin.APPROVAL_QUEUE)) return
        // The list never waits for this. Until it is known, and after a read that failed, no coordinator hint shows.
        if (suggested?.values?.any { it.coordinator } == true && !vm.locked && vm.coordinatorAdviceEnabled(serverId))
            vm.pluginChecks.recommendations.refreshPrivacy(serverId, client, connection)
        if (visit != began || (decisions[serverId] ?: 0) != asOf) return poke()
        if (vm.locked || !vm.serverLive(serverId) || vm.clientFor(serverId)?.connectionIdentity !== connection ||
            rows[serverId] != fresh) return
        if (suggested != null) for (row in fresh.orEmpty()) {
            val first = if (vm.coordinatorAdvice(serverId) == AdviceMode.ALWAYS) hints[row.key] ?: keptAdvice.request(row) else null
            val received = suggested[row.item.id]
            val hint = first?.takeIf { it.coordinator && !it.odd && fromCoordinator(row, it) }
                ?.copy(local = if (received?.coordinator == true) received.local else received)
                ?: received?.takeIf { it.digest == row.item.digest }
            val issue = when {
                row.item.id in invalid -> "The recommendation file does not match this request."
                hint?.coordinator != true -> null
                !fromCoordinator(row, hint) -> "The recommendation is from a different tab."
                hint.approve && (hidden(row) || row.item.cut || shareableCommand(row.item).masked) ->
                    "The command is hidden or incomplete."
                else -> null
            }
            if (issue == null) adviceErrors.remove(row.key)
            else if (adviceErrors.put(row.key, issue) != issue)
                com.billmongan.herdrdroid.diag.DiagLog.log("advice", "${row.item.id} $issue", serverId)
            if (hint == null) hints.remove(row.key) else hints[row.key] = hint
        }
        if (suggested != null) keptAdvice.requests(fresh.orEmpty(), hints)
    }

    /**
     * 2.3.6: the queue confirms [row] ended elsewhere, so its chat card goes in the same round as its list row.
     * Another question on the same pane keeps its card; its own reads manage it.
     */
    private fun dropPaneCardFor(row: AskRow, fresh: List<AskRow>?, decided: AskDecided) {
        if (!shouldDropResolvedCard(fresh.orEmpty().map { it.item }, row.item.id, decided)) return
        dropMatchingCard(row, fresh.orEmpty())
    }

    private fun dropMatchingCard(row: AskRow, fresh: List<AskRow>) {
        val pane = chat.paneFor(row) ?: return
        val card = vm.cardCache.get(row.serverId, pane.id, pane) ?: return
        // The agent may have gone on and ask something else by now: only this request's own card goes.
        if (!endsCard(row, fresh, ShownCard(row.serverId, pane, card.prompt))) return
        vm.cardCache.drop(row.serverId, pane.id)
        vm.questionsFeed.poke()
    }

    /** The request [row] is about as it stands now, or null when it is gone. */
    fun current(row: AskRow): AskRow? = rows[row.serverId].orEmpty().firstOrNull { it.item.id == row.item.id }

    /** 2.3.4: [row] as it stands now, when it is still the same request, so that an answer to it goes on; else null. */
    fun follow(row: AskRow): AskRow? = current(row)?.takeIf { it.key == row.key || !row.batchCode && !it.batchCode && sameRequest(row.item, it.item) }

    /** Says what is different in [row]'s request since it was on screen. */
    private fun changed(row: AskRow): String = current(row).also { now ->
        com.billmongan.herdrdroid.diag.DiagLog.log("ask", "${row.item.id}: not sent; ${now?.let { whatChanged(row.item, it.item)?.substringBefore(" is ") } ?: "nothing shown"} changed; " +
            "cut ${row.item.cut} ${now?.item?.cut}, masked ${row.item.masked} ${now?.item?.masked}", row.serverId)
    }?.let { whatChanged(row.item, it.item) }?.let { "$it $READ_AGAIN" } ?: ASK_CHANGED
    fun changedAway(row: AskRow): String = listOfNotNull(current(row)?.let { whatChanged(row.item, it.item) }, ASK_CHANGED_AWAY).joinToString(" ")

    // ---- what is listed ----

    private fun cards(inbox: Boolean): List<ShownCard> {
        val live = vm.visibleQuestions().mapNotNull { e ->
            e.prompt?.takeIf { e.state == EntryState.READY && !vm.questionsFeed.checking(e.key) }
                ?.let { ShownCard(e.source.serverId, e.source.pane, it) }
        }
        // A cached Chat card may be absent from Waiting or still awaiting a live check.
        if (inbox) return live
        return live + vm.sessions().mapNotNull { s ->
            vm.cardCache.get(s.server.id, s.pane.id, s.pane)?.let { ShownCard(s.server.id, s.pane, it.prompt) }
        }
    }

    /** The rows of [serverId] came over the connection it has now. */
    fun fresh(serverId: String): Boolean =
        vm.serverLive(serverId) && reads[serverId]?.let { it.ok && it.connection === vm.clientFor(serverId)?.connectionIdentity } == true

    /** Whether [serverId] has an approval queue, from this connection's last read; null: not known now. */
    fun hasQueue(serverId: String): Boolean? = reads[serverId]?.takeIf { vm.serverLive(serverId) && it.connection === vm.clientFor(serverId)?.connectionIdentity }
        ?.let { if (it.ok) true else if (it.without) false else null }

    /** The requests to decide, without those a card on a pane's screen already asks: one that surely is that pane's. */
    fun open(): List<AskRow> = listed().filter { fresh(it.serverId) }
    /** [open], and the last known ones of a server that can't be asked now. */
    fun listed(inbox: Boolean = true): List<AskRow> {
        val all = rows.values.flatten()
        if (vm.locked || all.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val cards = cards(inbox)
        val sessions = vm.sessions()
        fun surely(r: AskRow, card: ShownCard) = r.item.tab == card.pane.id || sessions.count { it.server.id == r.serverId && r.item.namesPane(it.pane) } <= 1
        return all.filter { r -> !r.expired(now) && cards.none { r.shownAs(it) && surely(r, it) } }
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

    /** What the badge counts besides the questions, without what [own]'s chat shows itself. It never says 0 while anything is open. */
    fun count(own: com.billmongan.herdrdroid.ui.ChatOwn? = null): Int {
        val requests = listed()
        val n = requests.count { own == null || it.noteKey !in own.asks } +
            messages().count { own?.pane(it.serverId, it.paneId) != true } + vm.prose.open().count { own?.pane(it.serverId, it.pane.id) != true }
        if (n > 0) return n
        // Everything open is on the chat's own screen: the badge may leave it out, but not say nothing.
        return if (requests.isNotEmpty() || messages().isNotEmpty() || vm.prose.open().isNotEmpty()) 1 else 0
    }

    /** A server whose queue has not been read on this connection yet, or whose last read failed. */
    data class QueueStatus(val serverId: String, val label: String, val failed: Boolean)

    /** Connected servers the page cannot call read yet. Offline servers are not required. */
    fun unchecked(): List<QueueStatus> = vm.servers.filter { s ->
        vm.serverLive(s.id) && vm.clientFor(s.id)?.connectionIdentity != null && !checked(s.id)
    }.map { s -> QueueStatus(s.id, s.label, failed = reads[s.id]?.let { !it.ok && !it.without } == true) }

    /** The last read of [serverId] was a success on the connection it has now, or a read that said there is no queue. */
    fun checked(serverId: String): Boolean {
        val last = reads[serverId] ?: return false
        if (!vm.serverLive(serverId) || last.connection !== vm.clientFor(serverId)?.connectionIdentity) return false
        return last.ok || last.without
    }

    /** Requests that ran out of time without an answer, until dismissed (hd238-waiting-has-queue). */
    private val ranOut = mutableStateMapOf<String, AskRow>()
    fun expiredRows(): List<AskRow> = ranOut.values.sortedBy { it.item.summary }
    /** Dismissed ones stay away, also while the server still lists them. */
    private val ranOutDismissed = HashSet<String>()
    private fun sayRanOut(row: AskRow) { if (row.noteKey !in ranOutDismissed) ranOut[row.noteKey] = row }
    fun dismissRanOut(key: String) { ranOut.remove(key); ranOutDismissed += key }

    /** When the app first saw a Hermes gateway prompt, which has no time of its own. */
    fun gatewaySince(p: com.billmongan.herdrdroid.hermes.GatewayPrompt): Long =
        gatewaySeen.getOrPut("${p.sessionId}|${p.promptId}") { System.currentTimeMillis() }

    // ---- the whole command ----

    fun wholeOf(row: AskRow): String? = if (row.item.cut) whole[row.key] else row.item.command
    /** Whether a part of the command is hidden even in the whole text, so that it can only be denied here. */
    fun hidden(row: AskRow): Boolean = row.item.masked || row.key in masked
    fun noteOf(row: AskRow): String? = notes[row.noteKey]
    fun busy(row: AskRow): Boolean = deciding[row.noteKey] == true
    /** A decision the tool recorded retires its row at once; the next read confirms it (a row the server still holds comes back). */
    fun retireDecided(row: AskRow) {
        val current = rows[row.serverId].orEmpty()
        if (current.any { it.noteKey == row.noteKey && it.key != row.key }) return
        val remaining = current.filterNot { it.key == row.key }
        if (remaining.size != current.size) rows = rows + (row.serverId to remaining)
        // A concurrent refresh can remove the row before this decision reaches Chat.
        dropMatchingCard(row, remaining)
    }

    /** [askLine] for a pane of [serverId], from this connection's own read of the queue. */
    fun lineOf(serverId: String, pane: Pane, panes: List<Pane>): String? = rows[serverId].orEmpty().let { all ->
        if (vm.locked || all.isEmpty() || !fresh(serverId)) null else askLine(all.filterNot(::busy), pane, panes, System.currentTimeMillis())
    }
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

    // ---- with a code ----

    /** The connection of each server that refused this login without a code. */
    private val wantsCode = mutableStateMapOf<String, Any>()
    private val coding = mutableStateMapOf<String, Boolean>()

    fun needsCode(serverId: String): Boolean = wantsCode[serverId]?.let { it === vm.clientFor(serverId)?.connectionIdentity } == true

    /**
     * Sends [picks], each as it was on screen, with one [code], once. Nothing keeps the code, and nothing sends it again:
     * after a refusal it takes a new one. One of [picks] that can't be answered any more is left out, and the others go.
     * Returns what came of each row, by its key; none when another send is on its way or [code] is no code; null when the server's
     * tool does not know such an answer, so that nothing was decided.
     */
    suspend fun answerWithCode(serverId: String, picks: List<Pair<AskRow, Boolean>>, code: String, onTaken: (String) -> Unit = {}): Map<String, String>? {
        if (coding[serverId] == true || picks.isEmpty() || !Regex("[0-9]{6}").matches(code)) return emptyMap()
        val stopped = picks.mapNotNull { (row, yes) -> (refusal(row, yes) ?: "It is being answered already.".takeIf { busy(row) })?.let { note(row, it); row.key to it } }.toMap()
        val client = vm.clientFor(serverId)
        val connection = client?.connectionIdentity
        val go = picks.filter { it.first.key !in stopped }
        fun all(text: String, uncertain: Boolean = false): Map<String, String> = stopped + go.associate { (row, yes) ->
            if (uncertain) {
                note(row, text)
                record(row, yes, com.billmongan.herdrdroid.herdr.Arrival.UNCONFIRMED)
            }
            row.key to text
        }
        if (go.isEmpty() || connection == null) { poke(); return all(ASK_OFFLINE) }
        coding[serverId] = true
        go.forEach { deciding[it.first.noteKey] = true }
        decided(serverId)
        try {
            suspend fun send() = try { client.askQueueAnswer(connection, go.map { it.first.item to it.second }, code) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            val batchCode = go.any { it.first.batchCode }
            var r = send()
            // 2.3.4: the computer had no free channel, so the code never left the phone and may still go, for what is still the same.
            for (again in 1..RESENDS) {
                if (batchCode || r?.exit != NO_CHANNEL) break
                delay(PLACE_MS)
                if (client.connectionIdentity !== connection || go.any { (row, yes) -> refusal(row, yes) != null }) break
                r = send()
            }
            if (r?.exit == CODE_EXIT) {
                val reason = if (batchCode) null else r.err.substringAfter("the code was not accepted: ", "")
                    .substringBefore(". Nothing changed").takeIf { it.isNotBlank() && code !in it }
                return all("The $CODE_REFUSED: " + (reason?.let { inertLine(it).take(160) }
                    ?: "it is wrong, too old or already used") + ". Nothing changed.")
            }
            val ends = go.map { (row, yes) -> r?.let { answeredExit(it, row.item.id, yes) } }
            return when {
                ends.any { it != null } -> stopped + go.zip(ends).associate { (pick, exit) ->
                    pick.first.key to outcome(pick.first, pick.second, exit, client, connection, words = if (batchCode) null else r?.let { answeredText(it, pick.first.item.id) }) { onTaken(pick.first.key) } }
                r?.exit == NO_CHANNEL -> all(ASK_NO_PLACE)
                r == null || r.exit < 0 -> all("The code was sent, but no answer to it came back. The list is read again. Use a new code for what is still here.", uncertain = true)
                batchCode -> all(ASK_UNSURE, uncertain = true)
                r.exit == 2 || r.exit == NO_ASK_QUEUE -> null
                else -> all(ASK_TROUBLE)
            }
        } finally {
            decided(serverId)
            go.forEach { deciding.remove(it.first.noteKey) }
            coding.remove(serverId)
            poke()
        }
    }

    // ---- deciding ----

    /** Reads the lists of [picks] now, and says of each that can't be answered as it was on screen why not, by row key. */
    suspend fun recheck(picks: List<Pair<AskRow, Boolean>>): Map<String, String> {
        coroutineScope { picks.map { it.first.serverId to it.first.serverLabel }.distinct().map { (id, label) -> async { read(id, label, true) } }.awaitAll() }
        return picks.mapNotNull { (row, yes) -> refusal(row, yes)?.let { row.key to it } }.toMap()
    }

    /** The queue tool of [serverId] may have come or gone: it is asked anew. */
    fun forget(serverId: String) { questionRows.clear(vm, serverId); reads.remove(serverId); rows = rows - serverId; wantsCode.remove(serverId); elsewhereDecided.keys.removeAll { it.first == serverId }; poke() }

    /** A missing connection says nothing about a request. Never carry a batch choice to a new digest. */
    internal fun batchChange(row: AskRow, approve: Boolean): String? {
        if (!fresh(row.serverId)) return null
        val now = current(row)
        val decided = elsewhereDecided[row.serverId to row.item.id]
        return when {
            now == null && decided?.status in setOf("approved", "denied") -> "was already ${decided?.status}."
            now == null && decided != null -> "was withdrawn."
            (now ?: row).expired(System.currentTimeMillis()) || row.noteKey in ranOut -> "expired."
            now == null -> "was withdrawn."
            now.batchCode != row.batchCode -> "requires a different confirmation method. Review your choices and tap Send again."
            now.item.command != row.item.command -> "command changed. Review the new request."
            now.key != row.key -> "changed. Review the new request."
            approve && (hidden(row) || now.item.masked) -> ASK_MASKED
            else -> null
        }
    }

    /** Why [row] can't be approved now, or null. [row] is what was on screen at the tap. */
    fun refusal(row: AskRow, approve: Boolean): String? {
        val now = current(row)
        return when {
            vm.locked -> ASK_LOCKED
            !vm.serverLive(row.serverId) -> ASK_OFFLINE
            !fresh(row.serverId) -> ASK_STALE
            now == null || now.expired(System.currentTimeMillis()) ->
                alreadyTextForTap(elsewhereDecided[row.serverId to row.item.id])
            follow(row) == null -> changed(row)
            approve && (hidden(row) || now.item.masked) -> ASK_MASKED
            else -> null
        }
    }

    /**
     * Sends one decision, once. 2.3.4: when the computer says that the request changed, nothing was decided: the list is
     * read again, and the same request goes with its new digest, at most [RESENDS] times. What came of it, or null when one is already on its way.
     */
    suspend fun settle(row: AskRow, approve: Boolean, hold: Int? = null, onTaken: () -> Unit = {}): String? {
        if (busy(row)) return null
        if (row.batchCode && approve) return ASK_CODE
        refusal(row, approve)?.let {
            if (hold != null && (it == ASK_OFFLINE || it == ASK_STALE)) { chat.hold(row, approve, hold); poke(); return null }
            record(row, approve, com.billmongan.herdrdroid.herdr.Arrival.NOT_SENT)
            note(row, it); poke(); return it
        }
        val client = vm.clientFor(row.serverId)
        val connection = client?.connectionIdentity ?: return ASK_OFFLINE.also { note(row, it) }
        return deciding(listOf(row)) {
            suspend fun send(now: AskRow) = try { client.askQueueDecide(connection, now.item, approve) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            var row = follow(row) ?: row
            var r = send(row)
            val until = clock() + RESEND_MS
            for (again in 1..RESENDS) {
                if (row.batchCode || r?.exit != CHANGED_EXIT) break
                read(row.serverId, row.serverLabel, true)
                val now = follow(row)?.takeIf { it.key != row.key && refusal(it, approve) == null } ?: break
                if (clock() > until || client.connectionIdentity !== connection) break
                row = now
                r = send(row)
            }
            // The connection broke, or the computer had no room or time: the next list tells whether it arrived.
            // 2.3.4: with no free channel nothing was sent, so that is no try.
            if (hold != null && r?.exit == NO_CHANNEL) { chat.hold(row, approve, hold); null }
            else if (hold != null && (r == null || r.exit < 0) && hold + 1 < TRIES) { chat.hold(row, approve, hold + 1); null }
            else outcome(row, approve, r?.exit, client, connection, again = (hold ?: 0) > 0, onTaken = onTaken)
        }
    }

    /** What the tool's answer to a decision means for [row]. [again]: an earlier try may have arrived. [words]: the tool's own. */
    suspend fun outcome(row: AskRow, approve: Boolean, exit: Int?, client: com.billmongan.herdrdroid.herdr.Herdr, connection: Any, again: Boolean = false, words: String? = null, onTaken: () -> Unit = {}): String {
        // A list read that began before this may still have the row.
        decided(row.serverId)
        val by = if (exit != ALREADY_EXIT) null else
            try { parseAskList(client.askQueueList(connection).out)?.decided?.get(row.item.id) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        val mine = exit == 0 || again && by?.by == "app" && by.approved == approve
        if (mine) onTaken()
        val text = when {
            mine -> words ?: if (approve) APPROVED else DENIED
            exit == CHANGED_EXIT -> changed(row)
            exit == ALREADY_EXIT -> by?.let(::alreadyText) ?: ASK_ALREADY
            exit == NOT_YOU_EXIT -> ASK_CODE.also { wantsCode[row.serverId] = connection }
            exit == MASKED_EXIT -> ASK_MASKED
            exit == null || exit < 0 -> ASK_UNSURE
            else -> ASK_TROUBLE
        }
        record(row, approve, when {
            mine -> com.billmongan.herdrdroid.herdr.Arrival.ARRIVED
            exit == null || exit < 0 -> com.billmongan.herdrdroid.herdr.Arrival.UNCONFIRMED
            else -> com.billmongan.herdrdroid.herdr.Arrival.NOT_SENT
        })
        if (exit == MASKED_EXIT) masked[row.key] = true
        if (exit == 0 || exit == ALREADY_EXIT) {
            retireDecided(row)
            notes.remove(row.noteKey)
            chat.finish(row, if (mine) words else text, approve)
            if (mine && approve) chat.follow(row)
            vm.refreshWaitingSummaryAndTile()
        } else note(row, text)
        return text
    }

    /** For the history of answers. The code of an answer given with one is not passed here. */
    private fun record(row: AskRow, approve: Boolean, arrival: com.billmongan.herdrdroid.herdr.Arrival) =
        vm.recordAnswer(row.serverId, row.agentName, row.item.command.ifBlank { row.item.summary }, if (approve) "Approve" else "Deny",
            arrival, prompt = row.item.summary, server = row.serverLabel)

    private fun decided(serverId: String) { decisions[serverId] = (decisions[serverId] ?: 0) + 1 }

    /** The clock that counts sleep, as [QueuedPrompt.askedAt]. */
    private fun clock(): Long = android.os.SystemClock.elapsedRealtime()

    fun note(row: AskRow, text: String) { notes[row.noteKey] = text }

    /** Marks [some] as being decided while [send] runs, so that no other tap decides them too. */
    suspend fun <T> deciding(some: List<AskRow>, send: suspend () -> T): T {
        some.forEach { deciding[it.noteKey] = true }
        some.map { it.serverId }.toSet().forEach(::decided)
        try { return send() } finally {
            some.map { it.serverId }.toSet().forEach(::decided)
            some.forEach { deciding.remove(it.noteKey) }
            poke()
        }
    }

    companion object {
        const val APPROVED = "Approved. The agent can run it once."
        const val DENIED = "Denied."
        private const val CHANGED_EXIT = 3
        private const val ALREADY_EXIT = 4
        private const val NOT_YOU_EXIT = 5
        private const val MASKED_EXIT = 6
        private const val CODE_EXIT = 7
        /** How often, and for how long, an answer is sent again after the computer said that the request changed. */
        private const val RESENDS = 2
        private const val RESEND_MS = 5_000L
        private const val PLACE_MS = 2_000L
        private const val REREAD_MS = 1_000L
        /** How often one tap in a chat is sent, each time only after a list that still has the same request. */
        private const val TRIES = 3
        private const val OPEN_MS = 5_000L
        private const val QUIET_MS = 60_000L
    }
}
