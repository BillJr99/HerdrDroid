package com.billmongan.herdrdroid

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
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.ui.TextQuestion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** At its prompt: finished, or with only background work still running under it. */
internal val Pane.atPrompt: Boolean get() = status.over || backgroundBusy

/** A question a finished agent asked in its message. [mark] names that message ([ProseQuestions.markOf]). */
internal data class ProseWait(val serverId: String, val serverLabel: String, val pane: Pane, val question: TextQuestion, val mark: String, val since: Long) {
    val key: String get() = "$serverId|${pane.id}"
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
 */
internal class ProseQuestions(private val vm: AppViewModel) {
    private val held = mutableStateMapOf<String, ProseWait>()
    private val prefs by lazy { AppPrefs(vm.getApplication()) }
    private var dismissedMarks by mutableStateOf(AppPrefs(vm.getApplication()).dismissedQuestions)
    /** When each finished turn was last read, by server, pane and occupant. */
    private val looked = HashMap<String, Long>()
    private val jobs = HashMap<String, Job>()

    /** Messages already answered, until the pane works again; and answers on their way. */
    private val answeredMarks = HashMap<String, String>()
    private val sending = mutableStateMapOf<String, Boolean>()
    private val failures = mutableStateMapOf<String, String>()
    /** Sends one answer: null when it went, else why not. [later] takes a refusal that comes afterwards. */
    internal var deliver: suspend (ProseWait, String, later: (String) -> Unit) -> String? = ::send

    fun failed(w: ProseWait): String? = failures[w.key]

    /** The chat or the list answered what [paneId] asked. */
    fun answered(serverId: String, paneId: String) {
        val key = key(serverId, paneId)
        val w = held.remove(key) ?: return
        answeredMarks[key] = w.mark
        failures.remove(key)
        vm.refreshWaitingSummaryAndTile()
    }

    /** One answer from the Waiting on you list: the card goes at once, and comes back with the reason if nothing went. */
    fun answer(w: ProseWait, text: String) {
        if (vm.locked || text.isBlank() || w.key in sending || held[w.key]?.mark != w.mark) return
        sending[w.key] = true
        failures.remove(w.key)
        fun back(why: String) {
            answeredMarks.remove(w.key)
            held[w.key] = w
            failures[w.key] = (if (why == UNSURE) "Not sure it arrived. Check the chat before you send it again." else "Not sent: $why.") + " Your answer: $text"
            looked.remove(Follows.key(w.serverId, w.pane))
            vm.refreshWaitingSummaryAndTile()
        }
        vm.viewModelScope.launch {
            val why = try { deliver(w, text, ::back) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { "the computer couldn't be reached" }
            sending.remove(w.key)
            if (why == null) answered(w.serverId, w.pane.id) else back(why)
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
     * On the open server this is an ordinary message, under the ordinary send rules, bound to the session that asked.
     * On another server it goes as a relayed prompt does: same session, idle, no dialog and nothing typed in its box.
     */
    private suspend fun send(w: ProseWait, text: String, later: (String) -> Unit): String? {
        if (w.serverId == vm.current?.id) {
            val h = vm.clientFor(w.serverId) ?: return "that server is not connected"
            val connection = h.connectionIdentity ?: return "that server is not connected"
            val pane = vm.paneOn(w.serverId, w.pane.id) ?: return "that agent is gone"
            val screen = h.read(pane.id, vm.NOTIFY_READ_LINES, preserveGlyphs = true, expectedConnection = connection)
            if (!pane.atPrompt || !stillAsks(w, screen)) return CHANGED
            var refused: String? = null
            vm.sendMessage(pane, text, failed = { why, mayHaveArrived -> (if (mayHaveArrived) UNSURE else why).let { refused = it; later(it) } },
                bound = AppViewModel.BoundSend(w.pane, text, admitted = { !vm.locked && vm.current?.id == w.serverId }, refusedNote = CHANGED))
            return refused
        }
        val route = vm.promptRelay.bind(w.serverId, w.pane) ?: return "that agent is not reachable, or another session is in its pane"
        if (!stillAsks(w, route.port.viewport(route.pane.id, route.connection))) return CHANGED
        var why: String? = null
        // Force only skips the "is it busy" checks, for an agent whose box takes text while its background work runs.
        return when (vm.promptRelay.send(route, text, refused = { why = it.why }, force = w.pane.backgroundBusy) { !vm.locked }) {
            com.billmongan.herdrdroid.herdr.RelayResult.SENT -> null
            com.billmongan.herdrdroid.herdr.RelayResult.UNCERTAIN -> UNSURE
            else -> why ?: "it was refused"
        }
    }

    private fun key(serverId: String, paneId: String) = "$serverId|$paneId"
    private fun clock() = android.os.SystemClock.elapsedRealtime()

    /** The question [p] waits with, or null once it works, was answered or was dismissed. */
    fun of(serverId: String, p: Pane): ProseWait? {
        val w = held[key(serverId, p.id)] ?: return null
        if (vm.locked || w.key in sending || !p.atPrompt || p.isProbe || Follows.key(serverId, p) != Follows.key(serverId, w.pane) || dismissed(w.key, w.mark)) return null
        return w.takeUnless { vm.pendingSends.any { it.isFor(serverId, p.id) && !it.removable && it.at >= w.since } }
    }

    /** Every pane that waits so, on the servers the app is connected to. */
    fun open(): List<ProseWait> = if (vm.locked || held.isEmpty()) emptyList() else vm.sessions().mapNotNull { s ->
        of(s.server.id, s.pane.copy(status = s.status))?.takeIf { !s.blocked && !s.paneDraft && !s.commandPending }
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

    /** [q] is what [p]'s last message asks, read from its log or its screen just now; null when it asks nothing. */
    fun note(serverId: String, p: Pane, q: TextQuestion?, item: String?) {
        val key = key(serverId, p.id)
        looked[Follows.key(serverId, p)] = clock()
        val was = held[key]
        if (q != null && answeredMarks[key] == markOf(q, item)) return
        if (q == null || !q.waits || p.agent == null) {
            if (held.remove(key) != null) vm.refreshWaitingSummaryAndTile()
            return
        }
        val mark = markOf(q, item)
        val same = was?.takeIf { it.mark.substringBefore('/') == mark.substringBefore('/') && Follows.key(serverId, it.pane) == Follows.key(serverId, p) }
        if (same != null && same.mark == mark && same.pane == p) return
        val label = (vm.servers + listOfNotNull(vm.current)).firstOrNull { it.id == serverId }?.label ?: return
        held[key] = ProseWait(serverId, label, p, q, mark, same?.since ?: System.currentTimeMillis())
        if (same == null) vm.refreshWaitingSummaryAndTile()
    }

    /** A screen of a pane that is over. Its log decides instead when the app has read as far as this message. */
    suspend fun read(serverId: String, p: Pane, screen: String) {
        if (!p.atPrompt || p.agent == null) return
        val items = vm.cardItems(serverId, p.id)
        val (q, item) = withContext(Dispatchers.Default) { runCatching { questionOf(items, screen, p) }.getOrDefault(null to null) }
        note(serverId, p, q, item)
    }

    /** A server's list was read: what works again asks nothing, and a finished turn nothing else reads is read once. */
    fun listed(serverId: String, panes: List<Pane>, complete: Boolean) {
        var gone = false
        val live = panes.associateBy { it.id }
        for ((key, w) in held.filterKeys { it.startsWith("$serverId|") }) {
            val now = live[w.pane.id]
            if (if (now == null) complete else !now.atPrompt || Follows.key(serverId, now) != Follows.key(serverId, w.pane)) { held.remove(key); gone = true }
        }
        panes.filter { !it.atPrompt }.forEach {
            looked.remove(Follows.key(serverId, it))
            answeredMarks.remove(key(serverId, it.id))
            failures.remove(key(serverId, it.id))
        }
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
                val h = vm.clientFor(serverId) ?: return@launch
                val connection = h.connectionIdentity ?: return@launch
                val text = try { h.read(p.id, vm.NOTIFY_READ_LINES, preserveGlyphs = true, expectedConnection = connection) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                looked[Follows.key(serverId, p)] = clock()
                if (text != null && vm.clientFor(serverId)?.connectionIdentity === connection) read(serverId, p, text)
            }
        }
    }

    private fun due(serverId: String, p: Pane): Boolean {
        if (p.agent == null || p.isProbe || !p.atPrompt) return false
        val at = looked[Follows.key(serverId, p)] ?: return true
        return key(serverId, p.id) in held && clock() - at >= AGAIN_MS
    }

    fun forget(serverId: String) {
        held.keys.filter { it.startsWith("$serverId|") }.forEach(held::remove)
        prefs.dismissedQuestions = prefs.dismissedQuestions.filterNot { it.startsWith("$serverId|") }.toSet()
        dismissedMarks = prefs.dismissedQuestions
    }

    companion object {
        /** The answer's write may have reached the computer. */
        const val UNSURE = "unsure"
        const val CHANGED = "that question changed or was answered"
        const val AGAIN_MS = 120_000L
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
            val logged = TextQuestion.inLog(items)
            if (logged != null) {
                // The kept log of a pane that was not open may be old: its question counts while the screen has it.
                val tail = TextQuestion.key(logged.question).takeLast(40)
                if (tail in TextQuestion.key(stripAnsi(text))) return logged to (items.last { it is TextItem }).key
                return drawn to null
            }
            return drawn?.takeUnless { TextQuestion.has(items, it) } to null
        }
    }
}
