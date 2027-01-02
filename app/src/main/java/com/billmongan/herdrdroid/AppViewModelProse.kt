package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.questions.readBangCards
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.away.over
import com.billmongan.herdrdroid.herdr.AnswerLog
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
    val moved: Boolean = false, val working: Boolean = false, val mustShow: Boolean = false, val pick: TextQuestion.Choice? = null, val draft: String = "") {
    /** One pane's key: what the per-pane maps ([ProseQuestions.sending], [ProseQuestions.newest]) hang off. */
    val paneKey: String get() = "$serverId|${pane.id}"
    /** 2.3.24: the card's key, one per question, so two questions asked on one pane keep two cards. */
    val key: String get() = "$paneKey|" + mark.substringBefore('/')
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
 * its card, dismiss it, or the pane or its session is gone. The agent's further work, another agent's message, a notice and,
 * since 2.3.24, any other message of yours or a newer question do not end it. The log decides where the app has read it, else the screen.
 */
internal class ProseQuestions(private val vm: AppViewModel) {
    private val held = mutableStateMapOf<String, ProseWait>()
    private val prefs by lazy { AppPrefs(vm.getApplication()) }
    private var dismissedMarks by mutableStateOf(AppPrefs(vm.getApplication()).dismissedQuestions)
    /** When each finished turn was last read, by server, pane and occupant. */
    private val looked = HashMap<String, Long>()
    private val jobs = HashMap<String, Job>()

    /** The message last answered in each pane, when, and whether the pane worked since; and answers on their way. */
    private class Answered(val mark: String, val at: Long, var worked: Boolean = false, val session: String? = null,
        /** What the card sent, so that a bare "Yes" in the log is known as its answer. */ val text: String? = null)
    private val answeredMarks = HashMap<String, Answered>()
    /** The panes at work, and when each log was last read here for its turn. */
    private val atWork = HashSet<String>()
    private val logRead = HashMap<String, Long>()
    /** Looks that failed in a row, and when the next one may be: a computer that can't be read isn't asked with every list. */
    private class FailedLooks(val connection: Any?, val times: Int, val next: Long)
    private val failedLooks = HashMap<String, FailedLooks>()
    /** The logs read here, by server, pane and occupant. */
    private val logs = HashMap<String, Log>()
    private class Log(val cursor: String, val items: List<Item>, val times: Map<String, Long>, val offset: Long)
    private val sending = mutableStateMapOf<String, Boolean>()
    private val failures = mutableStateMapOf<String, String>()
    /** Sends one answer: null when it went, else why not. [later] takes a refusal that comes afterwards. */
    internal var deliver: suspend (ProseWait, String, later: (String) -> Unit) -> String? = ::send

    fun failed(w: ProseWait): String? = failures[w.key]

    fun checking(server: String, pane: String) = key(server, pane) in sending

    /** Both views own the same answer while Chat suspends to check the transcript. */
    suspend fun checkChat(server: String, pane: String, check: suspend () -> Unit) {
        val key = key(server, pane)
        if (key in sending) return
        sending[key] = true
        try { check() } finally { sending.remove(key) }
    }

    /** The chat or the list answered [w]: its card goes. */
    fun answered(w: ProseWait, text: String? = null) {
        val sent = proseCards(w.pane.id, paneCards(w.serverId, w.pane.id).sortedBy { it.since }).entries.firstOrNull { it.value.key == w.key }
        if (held.remove(w.key) == null) return
        if (sent != null) vm.waiting.cardLine.sent(w.paneKey, sent.key)
        answeredMarks[w.key] = Answered(w.mark, System.currentTimeMillis(), session = w.pane.sessionId, text = text)
        failures.remove(w.key)
        vm.refreshWaitingSummaryAndTile()
    }

    /** 2.3.24: the chat answered the question [q] asked on that pane, with [text]. */
    fun answered(serverId: String, paneId: String, q: TextQuestion, item: String?, text: String) {
        (held[cardKey(serverId, paneId, markOf(q, item))] ?: otherReading(serverId, paneId, q, item))
            ?.takeIf { w -> vm.paneOn(serverId, paneId)?.let { same(serverId, w.pane, it) } != false }?.let { answered(it, text) }
    }

    /** 2.3.24: the chat's own view of [repliedTo]. */
    fun repliedTo(serverId: String, paneId: String, q: TextQuestion, item: String?): Boolean =
        markOf(q, item).let { repliedTo(cardKey(serverId, paneId, it), it, null, vm.paneOn(serverId, paneId)?.sessionId) }

    /** 2.3.24: [items] has your answer to [q] after its last asking: one that names it, or the words that its card sent. */
    fun answeredIn(items: List<Item>?, serverId: String, paneId: String, q: TextQuestion): Boolean =
        items != null && TextQuestion.ownAnswerInLog(items, q, answeredMarks[cardKey(serverId, paneId, markOf(q, null))]?.text)

    /**
     * The card of the same question in its other reading. A screen can begin in the middle of a question or of its list, and
     * the log has all of it: one card, never two. [item] is null for a reading from the screen.
     */
    private fun otherReading(serverId: String, paneId: String, q: TextQuestion, item: String?): ProseWait? =
        paneCards(serverId, paneId).firstOrNull { w ->
            val (whole, part) = if (item == null) w.question to q else q to w.question
            (item == null || w.mark.endsWith("/")) && TextQuestion.asks(whole, part, exact = false) &&
                (part.clipped || TextQuestion.key(whole.question) == TextQuestion.key(part.question)) &&
                (TextQuestion.sameChoices(whole, part) || !part.wholeList && (part.clipped || part.choices.isNotEmpty()) &&
                    TextQuestion.sameChoices(whole.copy(choices = whole.choices.takeLast(part.choices.size)), part))
        }

    /** 2.3.5: that answer did not go after all: what the pane asks is found again. */
    fun unanswered(serverId: String, paneId: String, q: TextQuestion, item: String?) {
        answeredMarks.remove(cardKey(serverId, paneId, markOf(q, item)))
        looked.keys.removeAll { it.startsWith("$serverId|$paneId|") }
    }

    /** You sent [text] to that pane yourself, at [at]: it ends only the card whose question it names (2.3.24). */
    fun said(serverId: String, paneId: String, text: String, at: Long) {
        if (text.startsWith("/") || com.billmongan.herdrdroid.herdr.BangCommands.cameByItself(text)) return
        held.values.filter { it.serverId == serverId && it.pane.id == paneId && it.since <= at && TextQuestion.namesIt(it.question, text) }
            .forEach { answered(it, text) }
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
        if (vm.locked || text.isBlank() || w.paneKey in sending || held[w.key]?.mark != w.mark) return ended(false)
        sending[w.paneKey] = true
        failures.remove(w.key)
        /** What this send ended the card with, and whether it was refused since: a refusal can come before or after the end. */
        var mine: Answered? = null
        var refused = false
        fun back(why: String) {
            refused = true
            record(w, if (why == UNSURE) typed[w.key] ?: text else text, if (why == UNSURE) com.billmongan.herdrdroid.herdr.Arrival.UNCONFIRMED else com.billmongan.herdrdroid.herdr.Arrival.NOT_SENT)
            if (why == CHANGED) {
                // 2.3.24: refused at the send's own last look, when [answered] had ended the card already. Nothing went, so it is back.
                // An answer that went from the chat meanwhile has its own mark, and keeps the card away.
                if (mine != null && answeredMarks[w.key] === mine) {
                    answeredMarks.remove(w.key)
                    if (held[w.key] == null) held[w.key] = w
                }
                if (pick == null && AnswerLog.plainAnswer(w.question.message, text)) {
                    val now = held[w.key]
                    if (now != null && now.pane.sameCardOccupant(w.pane)) {
                        held[w.key] = now.copy(draft = text)
                        failures[w.key] = "The question changed. Check your answer."
                    } else vm.putBackInDraft(w.serverId, w.pane.id, text)
                }
                // [renew] leaves this card and files what is asked now behind it.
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
            sending.remove(w.paneKey)
            if (why != null) back(why)
            else if (!refused && held[w.key] != null) {
                answered(w, text) // also when its message was asked again meanwhile: [repliedTo] tells a later one apart
                mine = answeredMarks[w.key]
            }
            ended(!refused)
        }
        vm.refreshWaitingSummaryAndTile()
    }

    /** The newest screen of each pane that an answer is on its way to, since the send read it. */
    private val newest = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** What went, or was about to, as the answer to each question. */
    private val typed = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * The question of [w], or the answer tapped, is gone. 2.3.24: the card stays, so what [screen] or its log asks
     * now takes a second card behind it instead of taking its place.
     */
    private suspend fun renew(w: ProseWait, pane: Pane, screen: String) {
        val now = TextQuestion.onScreen(sanitizeLivePaneText(screen), canonicalAgent(pane.agent.orEmpty()))
        val log = logs[Follows.key(w.serverId, pane)]
        if (now?.waits == true) note(w.serverId, pane, now, null)
        else if (log != null) logged(w.serverId, pane, log.items, log.times, log.offset)
    }

    /**
     * On the open server this is an ordinary message, under the ordinary send rules, bound to the session that asked.
     * On another server it goes as a relayed prompt does: same session, no dialog and nothing typed in its box, and idle
     * unless the agent takes messages while it works. 2.3.5: a first look finds what can't go; [answerNow] then decides
     * on the screen that the send itself reads. [again]: a screen that came right before the write starts it over, once.
     */
    private suspend fun send(w: ProseWait, text: String, later: (String) -> Unit): String? = send(w, text, later, again = true)

    private suspend fun send(w: ProseWait, text: String, later: (String) -> Unit, again: Boolean): String? {
        val visit = vm.answerVisit
        val origin = vm.current?.id
        fun present() = !vm.locked && vm.answerVisit == visit && vm.current?.id == origin &&
            (w.serverId != origin || vm.liveSession(w.pane.id)?.herdrStale != true) &&
            vm.paneOn(w.serverId, w.pane.id)?.sameCardOccupant(w.pane) == true
        var refused: String? = null
        var last = ""
        newest.remove(w.paneKey)
        typed.remove(w.key)
        var read: suspend () -> List<Item>? = { null }
        // A tap reads the log before the screen, so what is on the screen is the newer of the two.
        var before: List<Item>? = null
        val check = AnswerCheck(w.question, w.pick, text, w.mustShow) { again -> if (again || w.pick == null) read() else before }
        lateinit var fresh: suspend () -> String
        val written = TypedProseCheck(w, text, ::present, { fresh().also { last = it } }, { read() })
        suspend fun checked(pane: Pane, screen: String): Pair<String?, String> =
            if (w.pick == null) written.over(pane, screen) else check.over(pane, screen)
        suspend fun at(screen: String, pane: Pane): String? {
            newest[w.paneKey] = ""
            last = screen
            val (out, no) = checked(pane, screen)
            if (out == null) refused = no else typed[w.key] = out
            return out
        }
        /** A screen that the app has read since the send's own says otherwise. */
        fun overtaken(): Boolean {
            val screen = newest[w.paneKey]?.takeIf(String::isNotEmpty) ?: return false
            if (w.pick == null) return !written.still(screen)
            return check.still(vm.paneOn(w.serverId, w.pane.id) ?: w.pane, screen).first != typed[w.key]
        }
        if (w.serverId == vm.current?.id) {
            val h = vm.clientFor(w.serverId) ?: return "that server is not connected"
            val connection = h.connectionIdentity ?: return "that server is not connected"
            val pane = vm.paneOn(w.serverId, w.pane.id) ?: return "that agent is gone"
            read = { log(w.serverId, pane, h)?.items }
            if (w.pick != null) before = read()
            fresh = { h.read(pane.id, vm.NOTIFY_READ_LINES, preserveGlyphs = true, expectedConnection = connection) }
            val screen = fresh()
            val (out, no) = checked(pane, screen)
            if (out == null) { if (no == CHANGED && present()) renew(w, pane, last.ifEmpty { screen }); return no }
            fun denied(): Boolean {
                val no = refused
                if (no == null && !overtaken()) return false
                vm.viewModelScope.launch {
                    if (w.pick != null && no == null && again) return@launch send(w, text, later, again = false)?.let(later) ?: Unit
                    if (present() && (no ?: CHANGED) == CHANGED) renew(w, pane, newest[w.paneKey].orEmpty().ifEmpty { last })
                    later(no ?: CHANGED)
                }
                return true
            }
            var failed: String? = null
            vm.sendMessage(pane, out, delivered = { record(w, typed[w.key] ?: out, com.billmongan.herdrdroid.herdr.Arrival.ARRIVED) },
                failed = { why, mayHaveArrived -> (if (mayHaveArrived) UNSURE else why).let { failed = it; later(it) } },
                bound = AppViewModel.BoundSend(w.pane, out, onDenied = ::denied, atScreen = ::at,
                    admitted = { present() && !overtaken() }, refusedNote = CHANGED))
            return failed
        }
        val route = vm.promptRelay.bind(w.serverId, w.pane) ?: return "that agent is not reachable, or another session is in its pane"
        read = { vm.clientFor(w.serverId)?.let { h -> log(w.serverId, route.pane, h)?.items } }
        if (w.pick != null) before = read()
        fresh = { route.port.viewport(route.pane.id, route.connection) }
        val screen = fresh()
        val (out, no) = checked(route.pane, screen)
        if (out == null) { if (no == CHANGED && present()) renew(w, route.pane, last.ifEmpty { screen }); return no }
        var why: String? = null
        // Force only skips the "is it busy" checks, for an agent whose box takes text while its background work runs.
        return when (vm.promptRelay.send(route, out, refused = { why = it.why }, force = w.pane.backgroundBusy || route.pane.status == Status.WORKING, atScreen = ::at) { present() && !overtaken() }) {
            com.billmongan.herdrdroid.herdr.RelayResult.SENT -> null.also { record(w, typed[w.key] ?: out, com.billmongan.herdrdroid.herdr.Arrival.ARRIVED) }
            com.billmongan.herdrdroid.herdr.RelayResult.UNCERTAIN -> UNSURE
            else -> when {
                refused == null && overtaken() -> if (w.pick != null && again) send(w, text, later, again = false) else CHANGED.also { renew(w, route.pane, newest[w.paneKey].orEmpty()) }
                else -> refused?.also { if (present() && it == CHANGED) renew(w, route.pane, last) } ?: why ?: "it was refused"
            }
        }
    }

    /** For the history of answers ([recordAnswer]). */
    private fun record(w: ProseWait, text: String, arrival: com.billmongan.herdrdroid.herdr.Arrival) {
        if (arrival == com.billmongan.herdrdroid.herdr.Arrival.ARRIVED) com.billmongan.herdrdroid.notify.Reminders.cancel(vm.getApplication(), w.serverId, w.pane.id)
        if (arrival == com.billmongan.herdrdroid.herdr.Arrival.ARRIVED && w.pick == null)
            received(w.serverId, w.pane, w.question, w.mark.substringAfter('/'))
        vm.recordAnswer(w.serverId, w.pane.agentName, w.question.words, text, arrival, server = w.serverLabel)
    }

    private fun key(serverId: String, paneId: String) = "$serverId|$paneId"
    /** 2.3.24: the card for the question [mark] names on that pane. Two questions on one pane keep two cards. */
    private fun cardKey(serverId: String, paneId: String, mark: String) = "$serverId|$paneId|" + mark.substringBefore('/')
    private fun clock() = android.os.SystemClock.elapsedRealtime()

    /** [w] still waits on [p], as the screen and the lists see it. */
    private fun visible(serverId: String, p: Pane, w: ProseWait): ProseWait? {
        if (vm.locked || w.paneKey in sending || p.isProbe || !same(serverId, p, w.pane) || dismissed(w.key, w.mark) || receivedBefore(w.key, p, w.question, w.mark)) return null
        if (vm.cardCache.get(serverId, p.id, p)?.prompt?.openCodePermission == true) return null
        val working = p.status == Status.WORKING && !p.backgroundBusy
        // 2.3.24: another message on its way leaves the card; only a send that names this question hides it.
        val hiding = vm.pendingSends.any { it.isFor(serverId, p.id) && !it.removable && it.at >= w.since && TextQuestion.namesIt(w.question, it.text) }
        return w.copy(moved = w.moved || working, working = working).takeUnless { hiding }
    }

    /** The cards [p] waits with, oldest first. */
    fun cardsOf(serverId: String, p: Pane): List<ProseWait> =
        held.values.filter { it.serverId == serverId && it.pane.id == p.id }.sortedBy { it.since }.mapNotNull { visible(serverId, p, it) }

    /** Every card held for that pane, shown or not: what the log and the screen read each one against. */
    fun paneCards(serverId: String, paneId: String): List<ProseWait> = held.values.filter { it.serverId == serverId && it.pane.id == paneId }.toList()

    /** The oldest question [p] waits with, or null once it was answered or dismissed. */
    fun of(serverId: String, p: Pane): ProseWait? = cardsOf(serverId, p).firstOrNull()

    /** Every card that waits so, on the servers the app is connected to, oldest first. */
    fun open(): List<ProseWait> = if (vm.locked || held.isEmpty()) emptyList() else vm.sessions().flatMap { s ->
        cardsOf(s.server.id, s.pane.copy(status = s.status)).filter { !s.blocked && (it.moved || !s.paneDraft && !s.commandPending) }
    }

    /** How many of [serverId]'s cards wait so; without [AppViewModel.sessions], which asks for the server's state itself. */
    fun waitingOn(serverId: String): Int = held.values.count { w ->
        w.serverId == serverId && vm.paneOn(serverId, w.pane.id)?.let { visible(serverId, it.copy(status = vm.shownStatus(it, serverId)), w) } != null
    }

    // Only confirmed deliveries with a log item can be distinguished from the same words asked later.
    fun received(serverId: String, pane: Pane, q: TextQuestion, item: String?) {
        if (item.isNullOrBlank() || pane.sessionId.isNullOrBlank()) return
        dismiss("sent|" + cardKey(serverId, pane.id, markOf(q, item)), receipt(pane, q, markOf(q, item)))
    }

    private fun receipt(pane: Pane, q: TextQuestion, mark: String): String {
        val parts = listOf(pane.agent, pane.sessionId, pane.terminalId, mark, q.questions, q.choices.map { it.full })
        return com.billmongan.herdrdroid.herdr.sha256Hex(org.json.JSONArray(parts).toString().toByteArray())
    }

    private fun receivedBefore(key: String, pane: Pane, q: TextQuestion, mark: String) =
        dismissedMarks.any { it.startsWith("sent|$key|") } && "sent|$key|${receipt(pane, q, mark)}" in dismissedMarks

    fun dismissed(serverId: String, paneId: String, q: TextQuestion, item: String?): Boolean {
        val mark = markOf(q, item)
        val key = cardKey(serverId, paneId, mark)
        return dismissed(key, mark) || vm.paneOn(serverId, paneId)?.let { receivedBefore(key, it, q, mark) } == true
    }

    private fun dismissed(key: String, mark: String): Boolean {
        // Up to 2.3.23 one mark was kept for a pane, with another hash: the message's name in the log still tells.
        val message = mark.substringAfter('/')
        val paneKey = key.substringBeforeLast('|').substringBeforeLast('|') + "|"
        if (message.isNotEmpty() && dismissedMarks.any { it.startsWith(paneKey) && '|' !in it.removePrefix(paneKey) && it.endsWith("/$message") }) return true
        val was = dismissedMarks.firstOrNull { it.startsWith("$key|") }?.removePrefix("$key|") ?: return false
        val (words, item) = was.split("/", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val (nowWords, nowItem) = mark.split("/", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        return words == nowWords && (item.isEmpty() || nowItem.isEmpty() || item == nowItem)
    }

    /** For this message only, and still after the app starts again. One mark a card: a hash of the words, never the words. */
    fun dismiss(serverId: String, paneId: String, q: TextQuestion, item: String?) = dismiss(cardKey(serverId, paneId, markOf(q, item)), markOf(q, item))
    fun dismiss(w: ProseWait) = dismiss(w.key, w.mark)

    private fun dismiss(key: String, mark: String) {
        // 2.3.24: one mark a question, so the marks of a pane are kept to a number, those of its held cards first.
        val paneKey = key.removePrefix("sent|").substringBeforeLast('|').substringBeforeLast('|') + "|"
        val (mine, rest) = prefs.dismissedQuestions.filterNot { it.startsWith("$key|") }.partition { it.removePrefix("sent|").startsWith(paneKey) }
        val next = rest.toSet() + mine.sortedByDescending { m -> held.keys.any { m.removePrefix("sent|").startsWith("$it|") } }.take(MARKS_KEPT - 1) + "$key|$mark"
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
        val key = cardKey(serverId, p.id, markOf(q, item))
        val other = if (held[key] == null) otherReading(serverId, p.id, q, item)?.takeIf { same(serverId, it.pane, p) } else null
        if (other != null && item == null) return note(serverId, p, other.question, other.mark.substringAfter('/').ifEmpty { null }, moved, askedAt)
        if (other != null) held.remove(other.key)
        // The screen can still show a question that the log has your answer to.
        if (item == null && held[key] == null && answeredIn(vm.cardItems(serverId, p.id), serverId, p.id, q)) return
        val was = held[key]
        val read = markOf(q, item)
        val same = was?.takeIf { it.mark.substringBefore('/') == read.substringBefore('/') && same(serverId, it.pane, p) }
        // The screen does not know the message's name in the log.
        val mark = if (item == null && same != null) same.mark else read
        if (repliedTo(key, mark, askedAt, p.sessionId)) return
        // 2.3.5: the difference between the clocks is measured anew with each read. A few ms made two cards change places in the list.
        val since = same?.since?.takeIf { askedAt == null || kotlin.math.abs(askedAt - it) < SAME_TIME_MS || (same.mark != read && same.question.sameAsk(q)) } ?: askedAt ?: System.currentTimeMillis()
        // 2.3.5: "Should I proceed?" again, about something else, is not the same. A screen may show less of what is known.
        val kept = when {
            same != null && TextQuestion.sameChoices(same.question, q) && TextQuestion.showsPartOf(same.question, q) -> same.question
            same != null && same.question.sameAsk(q) -> q.copy(
                items = q.items.ifEmpty { same.question.items },
                tables = q.tables.ifEmpty { same.question.tables },
                recommended = q.recommended ?: same.question.recommended,
            )
            else -> q
        }
        if (same != null && same.mark == mark && same.pane == p && same.moved == moved && same.since == since && kept === same.question) return
        val label = (vm.servers + listOfNotNull(vm.current)).firstOrNull { it.id == serverId }?.label ?: return
        if (same == null) failures.remove(key)
        held[key] = ProseWait(serverId, label, p, kept, mark, since, moved,
            draft = same?.takeIf { (it.mark == mark || it.question.sameAsk(q)) && it.pane.sameCardOccupant(p) }?.draft ?: other?.draft.orEmpty())
        if (same == null) vm.refreshWaitingSummaryAndTile()
    }

    /** Whether you answered this very message. A log read before your answer reached it, and an unchanged screen, still show it. */
    private fun repliedTo(key: String, mark: String, askedAt: Long?, session: String?): Boolean {
        val a = answeredMarks[key] ?: return false
        if (a.mark.substringBefore('/') != mark.substringBefore('/')) return false
        val then = a.mark.substringAfter('/'); val now = mark.substringAfter('/')
        return when {
            then.isNotEmpty() && now.isNotEmpty() -> then == now || a.session != null && a.session == session && newerItem(then, now)
            askedAt != null -> askedAt <= a.at
            else -> !a.worked
        }
    }

    /** Claude c<offset>.<n>, pi p<offset>.<n>, others g/o/x/k/m<offset>, OpenCode oc<id>.<n> (id not ordered). */
    private val LOG_NAME = Regex("""^([a-z])(\d+)(?:\.(\d+))?$""")

    /** [x] stands after [y] by its offset and block number, or it is not a name we can order. */
    private fun newerItem(x: String, y: String): Boolean {
        val mx = LOG_NAME.find(x) ?: return false
        val my = LOG_NAME.find(y) ?: return false
        if (mx.groupValues[1] != my.groupValues[1]) return false
        val ox = mx.groupValues[2].toLong(); val oy = my.groupValues[2].toLong()
        if (ox != oy) return ox > oy
        return (mx.groupValues[3].ifEmpty { "0" }).toLong() > (my.groupValues[3].ifEmpty { "0" }).toLong()
    }

    /** The log of [p] was just read: [items], with their [times] on the computer's clock, which is [offset] ms behind this phone's. */
    suspend fun logged(serverId: String, p: Pane, items: List<Item>, times: Map<String, Long>, offset: Long) {
        if (p.agent == null || items.isEmpty()) return
        // hd236 B4: while herdr still names the session the pane was in before a restart, the log is
        // not the one the running process writes, so its last sentence is never a question.
        if (vm.liveSession(p.id)?.herdrStale == true) return
        // 2.3.24: a card ends only on the answer that names its own question, so a question the agent has
        // gone past stays until it is answered, dismissed, or the pane is gone. A newer question adds a card.
        paneCards(serverId, p.id).filter { same(serverId, it.pane, p) && answeredIn(items, serverId, p.id, it.question) }.forEach { end(it.key) }
        val open = withContext(Dispatchers.Default) { runCatching { TextQuestion.openInLog(items, p.atPrompt, p.agent) }.getOrNull() }
        if (open == null) return
        note(serverId, p, open.question, open.item, open.moved, times[open.item]?.plus(offset))
    }

    /** A screen of a pane that is over. Its log decides instead when the app has read as far as this message. */
    suspend fun read(serverId: String, p: Pane, screen: String) {
        newest.replace(key(serverId, p.id), screen)
        if (!p.atPrompt || p.agent == null) return
        looked[Follows.key(serverId, p)] = clock()
        // 2.3.6 row 63: this screen's log decides, on any connected server, whether the turn asked you to
        // run something; [readCommands] keeps it to one read per finished turn.
        readCommands(serverId, p, screen)
        val items = vm.cardItems(serverId, p.id)
        val (q, item) = withContext(Dispatchers.Default) { runCatching { questionOf(items, screen, p) }.getOrDefault(null to null) }
        val text = sanitizeLivePaneText(screen)
        val agent = canonicalAgent(p.agent.orEmpty())
        val mine = paneCards(serverId, p.id).filter { same(serverId, it.pane, p) }
        // A dialog over it says nothing about it.
        if (mine.isNotEmpty() && detectPrompt(text, blocked = false, agent = p.agent) != null) return
        // 2.3.24: only the card whose own question this answer names ends; any other message leaves every card.
        mine.filter { TextQuestion.ownAnswerOnScreen(text, agent, it.question) }.forEach { end(it.key) }
        if (q?.waits == true) return note(serverId, p, q, item)
        for (w in mine.filter { held[it.key] == it }) {
            // 2.3.5: a panel or a redrawn screen can hide a question that still waits, so the log decides where it can be read.
            if (!inReadLog(serverId, p, w)) held[w.key]?.takeIf { it.mark == w.mark }?.let { held[w.key] = it.copy(moved = true) }
        }
        // The open server's logs are read after each change of status as it is ([AppViewModel.catchUp]), but for the chat left last.
        if (mine.isEmpty() && left(serverId, p)) readLog(serverId, p)
    }

    /** How often each agent was seen to start work, and the turn whose log was last read for a command. */
    private val turns = HashMap<String, Int>()
    private val commandsRead = HashMap<String, Int>()

    /**
     * 2.3.5: an agent that asks you to run a command is listed without its chat having been open. Its log is read for that
     * once for each finished turn, and only when [screen] looks like it. 2.3.6: on every connected server, not only the
     * one that is open.
     */
    private suspend fun readCommands(serverId: String, p: Pane, screen: String) {
        val who = Follows.key(serverId, p)
        if (!p.status.over || vm.paneOnScreen(serverId, p.id) || vm.paneIsPrivateForReport(serverId, p) == true ||
            !ASKS_TO_RUN.containsMatchIn(sanitizeLivePaneText(screen))) return
        val h = vm.clientFor(serverId) ?: return
        val connection = h.connectionIdentity
        val turn = turns[who] ?: 0
        if (commandsRead.put(who, turn) == turn) return
        fun again() { commandsRead.remove(who, turn) }
        /** The same finished turn on the same connection, and its chat not open. It may have waited for its slot behind other reads. */
        fun still() = (turns[who] ?: 0) == turn && vm.clientFor(serverId) === h && h.connectionIdentity === connection && !vm.paneOnScreen(serverId, p.id) &&
            vm.paneOn(serverId, p.id)?.let { it.status.over && same(serverId, it, p) } == true
        val log = try { if (still()) withContext(com.billmongan.herdrdroid.ssh.StillWanted(::still)) { log(serverId, p, h) } else null } catch (e: CancellationException) { again(); throw e }
        // Asked again at the next look.
        if (log == null || !still()) return again()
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
            answeredMarks.filterKeys { it.startsWith("${key(serverId, p.id)}|") }.values.forEach { it.worked = true }
            if (!atWork.add(who)) continue
            logRead.remove(who)
            failedLooks.remove(who)
            turns[who] = (turns[who] ?: 0) + 1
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
                val turn = turns[Follows.key(serverId, p)]
                val text = try { h.read(p.id, vm.NOTIFY_READ_LINES, preserveGlyphs = true, expectedConnection = connection) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                // 2.3.5: only a look that worked counts ([read] notes it). After a broken connection the question was never found.
                val who = Follows.key(serverId, p)
                // It worked and finished again meanwhile: this is the screen of the turn before, and the new one is still to be read.
                if (turns[who] != turn) continue
                if (text != null) failedLooks.remove(who) else {
                    val n = (failedLooks[who]?.takeIf { it.connection === connection }?.times ?: 0) + 1
                    failedLooks[who] = FailedLooks(connection, n, clock() + (RETRY_MS shl (n - 1).coerceAtMost(5)).coerceAtMost(AGAIN_MS))
                }
                if (text != null && vm.clientFor(serverId)?.connectionIdentity === connection) read(serverId, p, text)
            }
        }
    }

    private fun due(serverId: String, p: Pane): Boolean {
        if (p.agent == null || p.isProbe || !p.atPrompt) return false
        val who = Follows.key(serverId, p)
        if (failedLooks[who]?.let { it.next > clock() && it.connection === vm.clientFor(serverId)?.connectionIdentity } == true) return false
        val at = looked[who] ?: return true
        return held.keys.any { it.startsWith("${key(serverId, p.id)}|") } && clock() - at >= AGAIN_MS
    }

    fun forget(serverId: String) {
        held.keys.filter { it.startsWith("$serverId|") }.forEach(held::remove)
        newest.keys.removeAll { it.startsWith("$serverId|") }
        prefs.dismissedQuestions = prefs.dismissedQuestions.filterNot { it.startsWith("$serverId|") || it.startsWith("sent|$serverId|") }.toSet()
        dismissedMarks = prefs.dismissedQuestions
        logs.keys.removeAll { it.startsWith("$serverId|") }
    }

    companion object {
        const val DIALOG = "a question or dialog is open in it"
        private const val LOG_KEEP = 600
        private const val MARKS_KEPT = 50
        /** The answer's write may have reached the computer. */
        const val UNSURE = "unsure"
        const val HIDDEN = "its screen does not show the question now, so answer it here or in its chat"
        const val TOO_LATE = "the agent has gone on since it asked, and this answer could do harm. Open the chat to answer"
        const val CHANGED = "that question changed or was answered"
        const val GONE = "That question is no longer open, so nothing was sent."
        const val AGAIN_MS = 120_000L
        /** After a look that failed; twice as long after each further one, at most [AGAIN_MS]. */
        private const val RETRY_MS = 5_000L
        /** Two readings of one message's time this close are the same time. */
        private const val SAME_TIME_MS = 5_000L
        private val ASKS_TO_RUN = Regex("""(?im)^\W*! |\brun\b""")
        const val LOOK_AFTER_MS = Follows.SETTLE_MS + 2_000L

        /** The words of the questions as a hash, and the log's name for the message when it has one: the same words asked later are another question. */
        fun markOf(q: TextQuestion, item: String?): String {
            val words = q.questions.joinToString("") { TextQuestion.key(it) }
            val list = q.choices.joinToString(";") { TextQuestion.key(it.send) + "=" + TextQuestion.key(it.full) }
            return "${words.length}.${words.hashCode()}|${list.length}.${list.hashCode()}/" + item.orEmpty().replace("|", "_")
        }

        /** What the last message of [p] asks, and its name in the log. Never while a dialog shows. */
        fun questionOf(items: List<Item>?, screen: String, p: Pane): Pair<TextQuestion?, String?> {
            val agent = canonicalAgent(p.agent.orEmpty())
            val text = sanitizeLivePaneText(screen)
            if (detectPrompt(text, blocked = false, agent = p.agent) != null) return null to null
            val drawn = TextQuestion.onScreen(text, agent)
            if (items.isNullOrEmpty()) return drawn to null
            // The log goes further back than the screen: you may have written in this session.
            val yours = drawn?.let { q -> if (q.forAgent && !TextQuestion.agentsOnly(items)) q.copy(forAgent = false) else q }
            val logged = TextQuestion.inLog(items, agent)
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
