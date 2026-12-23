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

/** A question a finished agent asked in its message. [mark] names that message ([ProseQuestions.markOf]). */
internal data class ProseWait(val serverId: String, val serverLabel: String, val pane: Pane, val question: TextQuestion, val mark: String, val since: Long) {
    val key: String get() = "$serverId|${pane.id}"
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

    private fun key(serverId: String, paneId: String) = "$serverId|$paneId"
    private fun clock() = android.os.SystemClock.elapsedRealtime()

    /** The question [p] waits with, or null once it works, was answered or was dismissed. */
    fun of(serverId: String, p: Pane): ProseWait? {
        val w = held[key(serverId, p.id)] ?: return null
        if (vm.locked || !p.status.over || p.isProbe || Follows.key(serverId, p) != Follows.key(serverId, w.pane) || dismissed(w.key, w.mark)) return null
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
        if (q == null || !q.waits || p.agent == null) {
            if (held.remove(key) != null) vm.refreshWaitingSummaryAndTile()
            return
        }
        val mark = markOf(q, item)
        val same = was?.takeIf { it.mark.substringBefore('/') == mark.substringBefore('/') && Follows.key(serverId, it.pane) == Follows.key(serverId, p) }
        if (same != null && same.mark == mark && same.pane == p) return
        val label = vm.servers.firstOrNull { it.id == serverId }?.label ?: return
        held[key] = ProseWait(serverId, label, p, q, mark, same?.since ?: System.currentTimeMillis())
        if (same == null) vm.refreshWaitingSummaryAndTile()
    }

    /** A screen of a pane that is over. Its log decides instead when the app has read as far as this message. */
    suspend fun read(serverId: String, p: Pane, screen: String) {
        if (!p.status.over || p.agent == null) return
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
            if (if (now == null) complete else !now.status.over || Follows.key(serverId, now) != Follows.key(serverId, w.pane)) { held.remove(key); gone = true }
        }
        panes.filter { !it.status.over }.forEach { looked.remove(Follows.key(serverId, it)) }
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
        if (p.agent == null || p.isProbe || !p.status.over) return false
        val at = looked[Follows.key(serverId, p)] ?: return true
        return key(serverId, p.id) in held && clock() - at >= AGAIN_MS
    }

    fun forget(serverId: String) {
        held.keys.filter { it.startsWith("$serverId|") }.forEach(held::remove)
        prefs.dismissedQuestions = prefs.dismissedQuestions.filterNot { it.startsWith("$serverId|") }.toSet()
        dismissedMarks = prefs.dismissedQuestions
    }

    companion object {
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

/** Without a pane's own row: the words for "Waiting on you" in a list. */
internal fun ProseWait.line(): String = "Waiting on you: " + question.words
