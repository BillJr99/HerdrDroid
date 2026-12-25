package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.questions.readBangCards
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.away.over
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.canonicalAgent
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.sanitizeLivePaneText
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.transcript.thisSession
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.Transcript
import com.billmongan.herdrdroid.ui.TextQuestion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** At its prompt: finished, or with only background work still running under it. */
internal val Pane.atPrompt: Boolean get() = status.over || backgroundBusy

/** A question a finished agent asked in its message. [mark] names that message ([ProseQuestions.markOf]). [moved]: the agent went on since. [mustShow]: its answer goes only while the screen ends with it.
 *  [pick]: the answer that was tapped, which goes with the number it has now; null for words that you typed. */
internal data class ProseWait(val serverId: String, val serverLabel: String, val pane: Pane, val question: TextQuestion, val mark: String, val since: Long,
    val moved: Boolean = false, val working: Boolean = false, val mustShow: Boolean = false, val pick: TextQuestion.Choice? = null) {
    val key: String get() = "$serverId|${pane.id}"
    /** 2.3.0: on its card, once the agent has moved on: "Asked 12 min ago; working again". */
    fun movedOn(now: Long): String? = if (!moved) null else
        "Asked ${com.billmongan.herdrdroid.herdr.ago(since, now)}; " + if (working) "working again" else "it has gone on since"
    /** Under the agent's name in a list. */
    fun line(): String = "Waiting on you: " + question.words
}

/**
 * 2.2.33 (the user: "When an agent asks a question in prose in chat have it show as waiting on me with a question in
 * agents list"): which finished agents, on every connected server, ended their message with a question. Kept apart from
 * [Pane.status]: herdr calls such a pane done, there is no dialog to press keys in, and messages go out as always.
 *
 * It lives off screens the app has anyway: the open server's stream, the chat on screen, and the read that follows each
 * finished turn. Only a pane none of those cover is read here, once for each finished turn ([listed]), and one that
 * asks again every [AGAIN_MS] while the app is in front.
 *
 * 2.3.0 (the user: "Prose questions should show up in waiting for you answerable"): a question waits until you write to
 * that pane, answer or dismiss it, a newer one takes its place, or the pane or its session is gone. The agent's further
 * work, another agent's message and a notice do not end it. The log decides where the app has read it, else the screen.
 */
internal class ProseQuestions(private val vm: AppViewModel) {
    private val held = mutableStateMapOf<String, ProseWait>()
    private val prefs by lazy { AppPrefs(vm.getApplication()) }
    private var dismissedMarks by mutableStateOf(AppPrefs(vm.getApplication()).dismissedQuestions)
    /** When each finished turn was last read, by server, pane and occupant. */
    private val looked = HashMap<String, Long>()
    private val jobs = HashMap<String, Job>()

    /** The message last answered in each pane, when, and whether the pane worked since; and answers on their way. */
    private class Answered(val mark: String, val at: Long, var worked: Boolean = false)
    private val answeredMarks = HashMap<String, Answered>()
    /** The panes at work, and when each log was last read here for its turn. */
    private val atWork = HashSet<String>()
    private val logRead = HashMap<String, Long>()
    /** Looks that failed in a row, and when the next one may be: a computer that can't be read isn't asked with every list. */
    private val failedLooks = HashMap<String, Pair<Int, Long>>()
    /** The logs read here, by server, pane and occupant. */
    private val logs = HashMap<String, Log>()
    private class Log(val cursor: String, val items: List<Item>, val times: Map<String, Long>, val offset: Long)
    private val sending = mutableStateMapOf<String, Boolean>()
    private val failures = mutableStateMapOf<String, String>()
    /** Sends one answer: null when it went, else why not. [later] takes a refusal that comes afterwards. */
    internal var deliver: suspend (ProseWait, String, later: (String) -> Unit) -> String? = ::send

    fun failed(w: ProseWait): String? = failures[w.key]

    /** The chat or the list answered what [paneId] asked. */
    fun answered(serverId: String, paneId: String) {
        val key = key(serverId, paneId)
        val w = held.remove(key) ?: return
        answeredMarks[key] = Answered(w.mark, System.currentTimeMillis())
        failures.remove(key)
        vm.refreshWaitingSummaryAndTile()
    }

    /** You sent [text] to that pane yourself, at [at]: it answers what was asked before. */
    fun said(serverId: String, paneId: String, text: String, at: Long) {
        if (text.startsWith("/") || com.billmongan.herdrdroid.herdr.BangCommands.cameByItself(text)) return
        val key = key(serverId, paneId)
        if (key !in sending && held[key]?.let { it.since <= at } == true) answered(serverId, paneId)
    }

    private fun end(key: String) {
        failures.remove(key)
        if (held.remove(key) != null) vm.refreshWaitingSummaryAndTile()
    }

    /** The same agent in the same session. */
    private fun same(serverId: String, a: Pane, b: Pane) = Follows.key(serverId, a) == Follows.key(serverId, b) &&
        (a.sessionId.isNullOrBlank() || b.sessionId.isNullOrBlank() || a.sessionId == b.sessionId)

    /**
     * One answer from the Waiting on you list: the card goes at once, and comes back with the reason if nothing went.
     * 2.3.5, [mustShow], for one tap that answers several: it goes only while the screen still ends with the question.
     * [pick], for a tap on one of its answers: when the question or that answer is gone, nothing goes, and the card is the new one.
     */
    fun answer(w: ProseWait, text: String, pick: TextQuestion.Choice? = null, mustShow: Boolean = false, ended: (Boolean) -> Unit = {}) {
        if (vm.locked || text.isBlank() || w.key in sending || held[w.key]?.mark != w.mark) return ended(false)
        sending[w.key] = true
        failures.remove(w.key)
        fun back(why: String) {
            record(w, text, if (why == UNSURE) com.billmongan.herdrdroid.herdr.Arrival.UNCONFIRMED else com.billmongan.herdrdroid.herdr.Arrival.NOT_SENT)
            if (pick != null && why == CHANGED) {
                // [renew] has put what is asked now in its place.
                looked.remove(Follows.key(w.serverId, w.pane))
                vm.flashNote(if (held[w.key] != null) com.billmongan.herdrdroid.ui.TEXT_QUESTION_NEW else GONE)
                vm.refreshWaitingSummaryAndTile()
                return
            }
            answeredMarks.remove(w.key)
            held[w.key] = w
            failures[w.key] = (if (why == UNSURE) "Not sure it arrived. Check the chat before you send it again." else "Not sent: $why.") + " Your answer: $text"
            looked.remove(Follows.key(w.serverId, w.pane))
            vm.refreshWaitingSummaryAndTile()
        }
        vm.viewModelScope.launch {
            val why = try { deliver(w.copy(mustShow = mustShow, pick = pick), text, ::back) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { "the computer couldn't be reached" }
            sending.remove(w.key)
            if (why == null) answered(w.serverId, w.pane.id) else back(why)
            ended(why == null)
        }
        vm.refreshWaitingSummaryAndTile()
    }

    /** The same words, or the end of a long question whose start one of the two does not show. */
    private fun sameQuestion(a: String, b: String): Boolean {
        val x = TextQuestion.key(a); val y = TextQuestion.key(b)
        return x == y || minOf(x.length, y.length) >= 40 && (x.endsWith(y) || y.endsWith(x))
    }

    /** Whether [screen] still ends with [w]'s question, with no dialog over it. */
    internal fun stillAsks(w: ProseWait, screen: String): Boolean {
        val text = sanitizeLivePaneText(screen)
        if (detectPrompt(text, blocked = false, agent = w.pane.agent) != null) return false
        val drawn = TextQuestion.onScreen(text, canonicalAgent(w.pane.agent.orEmpty())) ?: return false
        return sameQuestion(drawn.question, w.question.question) &&
            // The start of a long message can be above the screen, so it may show fewer questions, and never more.
            drawn.questions.size <= w.question.questions.size &&
            drawn.questions.zip(w.question.questions.takeLast(drawn.questions.size)).all { (a, b) -> sameQuestion(a, b) }
    }

    /**
     * What to send as [text] now that [pane] shows [screen], or null and why nothing may go. 2.3.0: under a question that
     * the agent has moved on from, the answer names it. A dialog, or another question at the end, gets nothing.
     */
    internal suspend fun outgoing(w: ProseWait, pane: Pane, screen: String, text: String, log: suspend () -> List<Item>?): Pair<String?, String> {
        val shown = sanitizeLivePaneText(screen)
        val agent = canonicalAgent(pane.agent.orEmpty())
        if (pane.status == Status.NEEDS_YOU || detectPrompt(shown, blocked = false, agent = pane.agent) != null) return null to DIALOG
        if (w.pick != null) return picked(w, w.pick, pane, shown, log)
        if (pane.atPrompt && stillAsks(w, screen)) return text to ""
        if (w.mustShow) return null to HIDDEN
        if (pane.atPrompt && TextQuestion.onScreen(shown, agent)?.waits == true || TextQuestion.answeredOnScreen(shown, agent, w.question)) return null to CHANGED
        val items = log()
        if (items != null && TextQuestion.has(items, w.question)) {
            val open = TextQuestion.openInLog(items, pane.atPrompt)
            if (open == null || !sameQuestion(open.question.question, w.question.question)) return null to CHANGED
        }
        return TextQuestion.named(w.question, text) to ""
    }

    /**
     * 2.3.5, [outgoing] for a tap on [pick]: found by its words among the answers that are there now, and sent with the number it
     * has there. Under a question that the agent has moved on from, the message names the question and the answer, and no number;
     * an answer that could do harm doesn't go that late, and its card stays.
     */
    private suspend fun picked(w: ProseWait, pick: TextQuestion.Choice, pane: Pane, shown: String, log: suspend () -> List<Item>?): Pair<String?, String> {
        val agent = canonicalAgent(pane.agent.orEmpty())
        // Also for an agent that herdr calls at work: a question at the end of its screen is open.
        val drawn = TextQuestion.onScreen(shown, agent)
        if ((drawn == null || !pane.atPrompt) && w.mustShow) return null to HIDDEN
        TextQuestion.same(w.question, pick, drawn)?.let { return it.send to "" }
        val items = log()
        val open = items?.let { TextQuestion.openInLog(it, pane.atPrompt) }
        if (drawn != null) {
            TextQuestion.offered(w.question, pick, drawn, open?.takeIf { !it.moved }?.question)?.let { return it.send to "" }
            if (drawn.waits || sameQuestion(drawn.question, w.question.question)) return null to CHANGED
        }
        if (w.mustShow) return null to HIDDEN
        if (TextQuestion.answeredOnScreen(shown, agent, w.question)) return null to CHANGED
        val known = items != null && TextQuestion.has(items, w.question)
        // Nothing shows it any more: only a card that said so, or an agent at work, takes an answer that the log can't confirm.
        if (if (known) TextQuestion.same(w.question, pick, open?.question) == null else pane.atPrompt && !w.moved) return null to CHANGED
        val risky = w.question.question + " " + pick.full
        if (com.billmongan.herdrdroid.questions.highRisk(risky) || LATE_RISK.containsMatchIn(risky)) return null to TOO_LATE
        return TextQuestion.named(w.question, pick.label) to ""
    }

    /** The newest screen of each pane that an answer is on its way to, since the look before that answer. */
    private val newest = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Whether a screen the app has read since shows another question, or [w]'s answer under another number than in [out]. */
    private fun overtaken(w: ProseWait, out: String): Boolean {
        val screen = newest[w.key]?.takeIf(String::isNotEmpty) ?: return false
        if (w.pick == null) return false
        val text = sanitizeLivePaneText(screen)
        if (detectPrompt(text, blocked = false, agent = w.pane.agent) != null) return true
        val drawn = TextQuestion.onScreen(text, canonicalAgent(w.pane.agent.orEmpty())) ?: return false
        val now = TextQuestion.offered(w.question, w.pick, drawn, w.question) ?: return drawn.waits
        return now.send != out && out != TextQuestion.named(w.question, w.pick.label)
    }

    /** The question of [w], or the answer tapped, is gone: what [screen] or its log asks now takes its card's place. */
    private suspend fun renew(w: ProseWait, pane: Pane, screen: String) {
        held.remove(w.key)
        answeredMarks.remove(w.key)
        val now = TextQuestion.onScreen(sanitizeLivePaneText(screen), canonicalAgent(pane.agent.orEmpty()))
        if (now?.waits == true) note(w.serverId, pane, now, null)
        else logs[Follows.key(w.serverId, pane)]?.let { logged(w.serverId, pane, it.items, it.times, it.offset) }
    }

    /**
     * On the open server this is an ordinary message, under the ordinary send rules, bound to the session that asked.
     * On another server it goes as a relayed prompt does: same session, no dialog and nothing typed in its box, and idle
     * unless the agent takes messages while it works.
     */
    private suspend fun send(w: ProseWait, text: String, later: (String) -> Unit): String? {
        if (w.serverId == vm.current?.id) {
            val h = vm.clientFor(w.serverId) ?: return "that server is not connected"
            val connection = h.connectionIdentity ?: return "that server is not connected"
            val pane = vm.paneOn(w.serverId, w.pane.id) ?: return "that agent is gone"
            val screen = h.read(pane.id, vm.NOTIFY_READ_LINES, preserveGlyphs = true, expectedConnection = connection)
            newest[w.key] = ""
            val (out, no) = outgoing(w, pane, screen, text) { log(w.serverId, pane, h)?.items }
            if (out == null) { if (w.pick != null && no == CHANGED) renew(w, pane, screen); return no }
            fun denied(): Boolean = overtaken(w, out).also { if (it) vm.viewModelScope.launch { renew(w, pane, newest[w.key].orEmpty()); later(CHANGED) } }
            var refused: String? = null
            vm.sendMessage(pane, out, delivered = { record(w, text, com.billmongan.herdrdroid.herdr.Arrival.ARRIVED) }, failed = { why, mayHaveArrived -> (if (mayHaveArrived) UNSURE else why).let { refused = it; later(it) } },
                bound = AppViewModel.BoundSend(w.pane, out, onDenied = ::denied,
                    admitted = { !vm.locked && vm.current?.id == w.serverId && !overtaken(w, out) }, refusedNote = CHANGED))
            return refused
        }
        val route = vm.promptRelay.bind(w.serverId, w.pane) ?: return "that agent is not reachable, or another session is in its pane"
        newest[w.key] = ""
        val screen = route.port.viewport(route.pane.id, route.connection)
        val (out, no) = outgoing(w, route.pane, screen, text) { vm.clientFor(w.serverId)?.let { log(w.serverId, route.pane, it)?.items } }
        if (out == null) { if (w.pick != null && no == CHANGED) renew(w, route.pane, screen); return no }
        var why: String? = null
        // Force only skips the "is it busy" checks, for an agent whose box takes text while its background work runs.
        return when (vm.promptRelay.send(route, out, refused = { why = it.why }, force = w.pane.backgroundBusy || route.pane.status == Status.WORKING) { !vm.locked && !overtaken(w, out) }) {
            com.billmongan.herdrdroid.herdr.RelayResult.SENT -> null.also { record(w, text, com.billmongan.herdrdroid.herdr.Arrival.ARRIVED) }
            com.billmongan.herdrdroid.herdr.RelayResult.UNCERTAIN -> UNSURE
            else -> if (overtaken(w, out)) CHANGED.also { renew(w, route.pane, newest[w.key].orEmpty()) } else why ?: "it was refused"
        }
    }

    /** For the history of answers ([recordAnswer]). */
    private fun record(w: ProseWait, text: String, arrival: com.billmongan.herdrdroid.herdr.Arrival) {
        if (arrival == com.billmongan.herdrdroid.herdr.Arrival.ARRIVED) com.billmongan.herdrdroid.notify.Reminders.cancel(vm.getApplication(), w.serverId, w.pane.id)
        vm.recordAnswer(w.serverId, w.pane.agentName, w.question.words, text, arrival, server = w.serverLabel)
    }

    private fun key(serverId: String, paneId: String) = "$serverId|$paneId"
    private fun clock() = android.os.SystemClock.elapsedRealtime()

    /** The question [p] waits with, or null once it was answered or dismissed. */
    fun of(serverId: String, p: Pane): ProseWait? {
        val w = held[key(serverId, p.id)] ?: return null
        if (vm.locked || w.key in sending || p.isProbe || !same(serverId, p, w.pane) || dismissed(w.key, w.mark)) return null
        val working = p.status == Status.WORKING && !p.backgroundBusy
        return w.copy(moved = w.moved || working, working = working).takeUnless { vm.pendingSends.any { it.isFor(serverId, p.id) && !it.removable && it.at >= w.since } }
    }

    /** Every pane that waits so, on the servers the app is connected to. */
    fun open(): List<ProseWait> = if (vm.locked || held.isEmpty()) emptyList() else vm.sessions().mapNotNull { s ->
        of(s.server.id, s.pane.copy(status = s.status))?.takeIf { !s.blocked && (it.moved || !s.paneDraft && !s.commandPending) }
    }

    /** How many of [serverId]'s panes wait so; without [AppViewModel.sessions], which asks for the server's state itself. */
    fun waitingOn(serverId: String): Int = held.values.count { w -> w.serverId == serverId && vm.paneOn(serverId, w.pane.id)?.let { of(serverId, it.copy(status = vm.shownStatus(it, serverId))) } != null }

    fun dismissed(serverId: String, paneId: String, q: TextQuestion, item: String?): Boolean = dismissed(key(serverId, paneId), markOf(q, item))

    private fun dismissed(key: String, mark: String): Boolean {
        val was = dismissedMarks.firstOrNull { it.startsWith("$key|") }?.removePrefix("$key|") ?: return false
        val (words, item) = was.split("/", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val (nowWords, nowItem) = mark.split("/", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        return words == nowWords && (item.isEmpty() || nowItem.isEmpty() || item == nowItem)
    }

    /** For this message only, and still after the app starts again. One mark a pane: a hash of the words, never the words. */
    fun dismiss(serverId: String, paneId: String, q: TextQuestion, item: String?) = dismiss(key(serverId, paneId), markOf(q, item))
    fun dismiss(w: ProseWait) = dismiss(w.key, w.mark)

    private fun dismiss(key: String, mark: String) {
        val next = prefs.dismissedQuestions.filterNot { it.startsWith("$key|") }.toSet() + "$key|$mark"
        prefs.dismissedQuestions = next
        dismissedMarks = next
        vm.refreshWaitingSummaryAndTile()
    }

    /**
     * [p] asks [q], read from its log or its screen just now. [moved]: it has said or done something since.
     * [askedAt]: when, on this phone's clock, if the log says it.
     */
    fun note(serverId: String, p: Pane, q: TextQuestion, item: String?, moved: Boolean = false, askedAt: Long? = null) {
        if (!q.waits || p.agent == null) return
        val key = key(serverId, p.id)
        val was = held[key]
        val read = markOf(q, item)
        val same = was?.takeIf { it.mark.substringBefore('/') == read.substringBefore('/') && same(serverId, it.pane, p) }
        // The screen does not know the message's name in the log.
        val mark = if (item == null && same != null) same.mark else read
        if (repliedTo(key, mark, askedAt)) return
        val since = askedAt ?: same?.since ?: System.currentTimeMillis()
        if (same != null && same.mark == mark && same.pane == p && same.moved == moved && same.since == since && TextQuestion.sameChoices(same.question, q)) return
        val label = (vm.servers + listOfNotNull(vm.current)).firstOrNull { it.id == serverId }?.label ?: return
        if (same == null) failures.remove(key)
        held[key] = ProseWait(serverId, label, p, q, mark, since, moved)
        if (same == null) vm.refreshWaitingSummaryAndTile()
    }

    /** Whether you answered this very message. A log read before your answer reached it, and an unchanged screen, still show it. */
    private fun repliedTo(key: String, mark: String, askedAt: Long?): Boolean {
        val a = answeredMarks[key] ?: return false
        if (a.mark.substringBefore('/') != mark.substringBefore('/')) return false
        val then = a.mark.substringAfter('/'); val now = mark.substringAfter('/')
        return when {
            then.isNotEmpty() && now.isNotEmpty() -> then == now
            askedAt != null -> askedAt <= a.at
            else -> !a.worked
        }
    }

    /** The log of [p] was just read: [items], with their [times] on the computer's clock, which is [offset] ms behind this phone's. */
    suspend fun logged(serverId: String, p: Pane, items: List<Item>, times: Map<String, Long>, offset: Long) {
        if (p.agent == null || items.isEmpty()) return
        val open = withContext(Dispatchers.Default) { runCatching { TextQuestion.openInLog(items, p.atPrompt) }.getOrNull() }
        val key = key(serverId, p.id)
        val was = held[key]?.takeIf { same(serverId, it.pane, p) }
        val at = open?.let { times[it.item] }?.plus(offset)
        if (was != null && !TextQuestion.has(items, was.question)) {
            // The screen was ahead of the log, or the question is older than the part of the log that was read.
            val wrote = items.any { TextQuestion.saidByYou(it) && (times[it.key]?.plus(offset) ?: 0L) >= was.since }
            val newer = open != null && (was.mark.substringAfter('/').isNotEmpty() || at != null && at >= was.since)
            if (!wrote && !newer) return
        }
        if (open == null) end(key) else note(serverId, p, open.question, open.item, open.moved, at)
    }

    /** A screen of a pane that is over. Its log decides instead when the app has read as far as this message. */
    suspend fun read(serverId: String, p: Pane, screen: String) {
        newest.replace(key(serverId, p.id), screen)
        if (!p.atPrompt || p.agent == null) return
        looked[Follows.key(serverId, p)] = clock()
        readCommands(serverId, p, screen)
        val items = vm.cardItems(serverId, p.id)
        val (q, item) = withContext(Dispatchers.Default) { runCatching { questionOf(items, screen, p) }.getOrDefault(null to null) }
        if (q?.waits == true) return note(serverId, p, q, item)
        val key = key(serverId, p.id)
        held[key]?.let { was ->
            val text = sanitizeLivePaneText(screen)
            // A dialog over it says nothing about it.
            if (detectPrompt(text, blocked = false, agent = p.agent) != null) return
            if (TextQuestion.answeredOnScreen(text, canonicalAgent(p.agent.orEmpty()), was.question)) return end(key)
            // 2.3.5: a panel or a redrawn screen can hide a question that still waits, so the log decides where it can be read.
            if (!inReadLog(serverId, p, was)) held[key]?.takeIf { it.mark == was.mark }?.let { held[key] = it.copy(moved = true) }
            return
        }
        // The open server's logs are read after each change of status as it is ([AppViewModel.catchUp]), but for the chat left last.
        if (left(serverId, p)) readLog(serverId, p)
    }

    /** Finished turns whose log was read for a command. */
    private val commandsRead = HashSet<String>()

    /**
     * 2.3.5: an agent that asks you to run a command is listed without its chat having been open. Its log is read for that
     * once for each finished turn, and only when [screen] looks like it. Commands are listed for the open server alone.
     */
    private suspend fun readCommands(serverId: String, p: Pane, screen: String) {
        val who = Follows.key(serverId, p)
        if (serverId != vm.current?.id || !p.status.over || vm.paneOnScreen(serverId, p.id) || !ASKS_TO_RUN.containsMatchIn(sanitizeLivePaneText(screen))) return
        val h = vm.clientFor(serverId) ?: return
        val connection = h.connectionIdentity
        if (!commandsRead.add(who)) return
        /** The same finished turn on the same connection, and its chat not open. It may have waited for its slot behind other reads. */
        fun still() = vm.clientFor(serverId) === h && h.connectionIdentity === connection && !vm.paneOnScreen(serverId, p.id) &&
            vm.paneOn(serverId, p.id)?.let { it.status.over && same(serverId, it, p) } == true
        val log = try { if (still()) withContext(com.billmongan.herdrdroid.ssh.StillWanted(::still)) { log(serverId, p, h) } else null } catch (e: CancellationException) { commandsRead.remove(who); throw e }
        // Asked again at the next look.
        if (log == null || !still()) { commandsRead.remove(who); return }
        val dayAgo = System.currentTimeMillis() - 86_400_000L
        vm.readBangCards(serverId, p, log.items.thisSession(), log.times) { r -> (log.times[r.item] ?: 0L) + log.offset > dayAgo }
    }

    /** Whether the log of [p], read now or already in this turn, has what [w] asks: [logged] then said what became of it. */
    private suspend fun inReadLog(serverId: String, p: Pane, w: ProseWait): Boolean {
        readLog(serverId, p)
        return logs[Follows.key(serverId, p)]?.let { TextQuestion.has(it.items, w.question) } == true
    }

    /** The chat that was open last: nothing follows its log while another screen shows. */
    private fun left(serverId: String, p: Pane) = serverId == vm.current?.id && vm.transcriptPane == p.id && !vm.paneOnScreen(serverId, p.id)

    /** Reads what the log of [p] has got since the last time, and decides by it. */
    private suspend fun readLog(serverId: String, p: Pane) {
        val h = vm.clientFor(serverId) ?: return
        val who = Follows.key(serverId, p)
        if (logRead[who]?.let { clock() - it < AGAIN_MS } == true) return
        logRead[who] = clock()
        val log = log(serverId, p, h) ?: return
        if (vm.clientFor(serverId) === h) logged(serverId, p, log.items, log.times, log.offset)
    }

    private suspend fun log(serverId: String, p: Pane, h: com.billmongan.herdrdroid.herdr.Herdr): Log? {
        if (com.billmongan.herdrdroid.herdr.ruleAgent(p.agent) !in vm.readers) return null
        val who = Follows.key(serverId, p)
        val here = serverId == vm.current?.id
        val was = logs[who] ?: if (here) vm.transcriptCache["$serverId|${p.id}"]?.let { Log(it.cursor, it.items, it.logTimes, 0L) } else null
        val r = try { h.transcript(if (here) vm.paneForLogRead(p) else p, was?.cursor.orEmpty(), vm.transcriptScript) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        if (r?.ok != true) { logs.remove(who); return null }
        val before = was?.takeUnless { r.reset }
        val items = Transcript.merge(before?.items.orEmpty(), r.items, r.reset).takeLast(LOG_KEEP)
            .map { if (it is ToolItem) it.copy(input = null, diff = null, patch = null, out = null) else it }
        return Log(r.cursor, items, (before?.times.orEmpty() + Transcript.labelTimesOf(r.items)).filterKeys(Transcript.keysOfItems(items)::contains),
            if (r.hostNow > 0) System.currentTimeMillis() - r.hostNow else 0L).also { logs[who] = it }
    }

    /** A server's list was read: a pane that is gone or holds another session asks nothing, and a finished turn nothing else reads is read once. */
    fun listed(serverId: String, panes: List<Pane>, complete: Boolean) {
        var gone = false
        val live = panes.associateBy { it.id }
        for ((key, w) in held.filterKeys { it.startsWith("$serverId|") }) {
            val now = live[w.pane.id]
            if (if (now == null) complete else !same(serverId, now, w.pane)) { held.remove(key); failures.remove(key); gone = true }
            else if (now?.status == Status.WORKING && !now.atPrompt && !w.moved) held[key] = w.copy(moved = true)
        }
        for (p in panes) {
            val who = Follows.key(serverId, p)
            if (p.atPrompt) { atWork.remove(who); continue }
            looked.remove(who)
            answeredMarks[key(serverId, p.id)]?.worked = true
            if (!atWork.add(who)) continue
            logRead.remove(who)
            commandsRead.remove(who)
            if (!vm.locked && vm.inFront && p.agent != null && left(serverId, p)) vm.viewModelScope.launch { readLog(serverId, p) }
        }
        if (complete) panes.mapTo(HashSet()) { Follows.key(serverId, it) }.let { now -> logs.keys.removeAll { it.startsWith("$serverId|") && it !in now } }
        if (gone) vm.refreshWaitingSummaryAndTile()
        if (vm.locked || !vm.inFront || jobs[serverId]?.isActive == true) return
        if (serverId == vm.current?.id && vm.paneReader.live(clock())) return
        val due = panes.filter { due(serverId, it) }
        if (due.isEmpty()) return
        jobs[serverId] = vm.viewModelScope.launch {
            // The read that follows a finish comes first ([noteFinish]), and is this one too.
            delay(LOOK_AFTER_MS)
            for (p in due) {
                if (vm.locked || !vm.inFront || !vm.serverLive(serverId)) return@launch
                if (!due(serverId, p) || vm.paneOnScreen(serverId, p.id)) continue
                // 2.3.0: a notice had it at work again before its screen was read. Its log still has what it asked.
                val now = vm.paneOn(serverId, p.id)?.takeIf { same(serverId, it, p) } ?: continue
                if (now.status == Status.WORKING && !now.atPrompt) { readLog(serverId, now); continue }
                val h = vm.clientFor(serverId) ?: return@launch
                val connection = h.connectionIdentity ?: return@launch
                val text = try { h.read(p.id, vm.NOTIFY_READ_LINES, preserveGlyphs = true, expectedConnection = connection) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                // 2.3.5: only a look that worked counts ([read] notes it). After a broken connection the question was never found.
                val who = Follows.key(serverId, p)
                if (text != null) failedLooks.remove(who) else {
                    val n = (failedLooks[who]?.first ?: 0) + 1
                    failedLooks[who] = n to clock() + (RETRY_MS shl (n - 1).coerceAtMost(5)).coerceAtMost(AGAIN_MS)
                }
                if (text != null && vm.clientFor(serverId)?.connectionIdentity === connection) read(serverId, p, text)
            }
        }
    }

    private fun due(serverId: String, p: Pane): Boolean {
        if (p.agent == null || p.isProbe || !p.atPrompt) return false
        val who = Follows.key(serverId, p)
        if ((failedLooks[who]?.second ?: 0L) > clock()) return false
        val at = looked[who] ?: return true
        return key(serverId, p.id) in held && clock() - at >= AGAIN_MS
    }

    fun forget(serverId: String) {
        held.keys.filter { it.startsWith("$serverId|") }.forEach(held::remove)
        newest.keys.removeAll { it.startsWith("$serverId|") }
        prefs.dismissedQuestions = prefs.dismissedQuestions.filterNot { it.startsWith("$serverId|") }.toSet()
        dismissedMarks = prefs.dismissedQuestions
        logs.keys.removeAll { it.startsWith("$serverId|") }
    }

    companion object {
        const val DIALOG = "a question or dialog is open in it"
        private const val LOG_KEEP = 600
        /** The answer's write may have reached the computer. */
        const val UNSURE = "unsure"
        const val HIDDEN = "its screen does not show the question now, so answer it here or in its chat"
        const val TOO_LATE = "the agent has gone on since it asked, and this answer could do harm. If you still want it, write it in the chat"
        /** With [com.billmongan.herdrdroid.questions.highRisk], for the words of an answer: "Publishes it", "Yes, delete the old ones". */
        private val LATE_RISK = Regex("""\b(?:delet|remov|publish|releas|deploy|merg|pay|paid|buy|purchas|overwrit|wip|eras|reset|send)\w*""", RegexOption.IGNORE_CASE)
        const val CHANGED = "that question changed or was answered"
        const val GONE = "That question is no longer open, so nothing was sent."
        const val AGAIN_MS = 120_000L
        /** After a look that failed; twice as long after each further one, at most [AGAIN_MS]. */
        private const val RETRY_MS = 5_000L
        private val ASKS_TO_RUN = Regex("""(?im)^\W*! |\brun\b""")
        const val LOOK_AFTER_MS = Follows.SETTLE_MS + 2_000L

        /** The words of the questions as a hash, and the log's name for the message when it has one: the same words asked later are another question. */
        fun markOf(q: TextQuestion, item: String?): String =
            q.questions.joinToString("") { TextQuestion.key(it) }.takeLast(160).let { "${it.length}.${it.hashCode()}" } + "/" + item.orEmpty().replace("|", "_")

        /** What the last message of [p] asks, and its name in the log. Never while a dialog shows. */
        fun questionOf(items: List<Item>?, screen: String, p: Pane): Pair<TextQuestion?, String?> {
            val agent = canonicalAgent(p.agent.orEmpty())
            val text = sanitizeLivePaneText(screen)
            if (detectPrompt(text, blocked = false, agent = p.agent) != null) return null to null
            val drawn = TextQuestion.onScreen(text, agent)
            if (items.isNullOrEmpty()) return drawn to null
            // The log goes further back than the screen: you may have written in this session.
            val yours = drawn?.let { q -> if (q.forAgent && items.any(TextQuestion::saidByYou)) q.copy(forAgent = false) else q }
            val logged = TextQuestion.inLog(items)
            if (logged != null) {
                // The kept log of a pane that was not open may be old: its question counts while the screen has it.
                val tail = TextQuestion.key(logged.question).takeLast(40)
                if (tail in TextQuestion.key(stripAnsi(text))) return logged to (items.last { it is TextItem }).key
                return yours to null
            }
            return yours?.takeUnless { TextQuestion.has(items, it) } to null
        }
    }
}
