package com.billmongan.herdrdroid.questions

import android.app.Application
import android.content.Context
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.callPlugin
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.herdr.HerdrError
import com.billmongan.herdrdroid.herdr.NO_CHANNEL
import com.billmongan.herdrdroid.ssh.WriteCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** One marked request: [row] is what was on screen when it was marked. */
internal data class AskAnswer(val row: AskRow, val approve: Boolean)

/** What became of one answer. [done]: the queue took it. Nothing here waits for a tap: see [ApprovalBatch.over]. */
internal data class AskResult(val row: AskRow, val approve: Boolean, val text: String, val done: Boolean = false)

/** An answer to a request. [LATER]: nothing is sent, and it is asked again when the page is opened again. */
internal enum class AskPick { YES, NO, LATER }

internal const val ASK_KEPT = "Not connected. Your answer is kept and goes out when the app is connected again, if the request is still the same."
/** The code never left the phone. */
internal const val ASK_NO_PLACE = "Nothing was sent: the computer took no command from the app just now. Answer again, with a code."
/** How long a long wait stays away once its place was needed. */
private const val PLACE_AGAIN_MS = 30_000L
private const val KEPT = " Your answers are kept."
private val NOT_SENT = setOf(ASK_OFFLINE, ASK_STALE, ASK_NO_PLACE)
internal const val CODE_NOT_SENT = "The computer could not be reached just now, so nothing was sent. Type a code again.$KEPT"
internal const val ASK_ON_ITS_WAY = "An answer to it is already on its way."
internal const val ASK_NO_CODE_WAY = "Nothing was decided. The queue on this computer takes no code from the app. The Approvals plugin can send one there; the Plugins screen has it."

/**
 * The answers to the requests of the approval queues, the same in a chat and in the list. 2.3.0: every request is a card of
 * its own, and a tap sends it unless the server advertises batch codes. Where a server wants a code, the answers for it wait in [pending], so that
 * one code sends all of them. Each answer is for the exact text that was on screen: right before anything goes out the
 * lists are read again. A changed request cancels a frozen confirmation. A code is used for one call and kept nowhere. Nothing
 * here is saved.
 */
internal class ApprovalBatch(
    private val vm: AppViewModel,
    private val waiting: WaitingOnYou,
    private val phoneAnswer: suspend (String, List<AskAnswer>, (String) -> Unit) -> Map<String, String>? =
        { server, group, taken -> vm.phones.answer(server, group, taken) },
) {
    /** By row key, which has the digest in it: another text under the same id has no choice. */
    private val picks = mutableStateMapOf<String, AskPick>()
    // A batch mark is the explicit answer itself. A missing pick never implies a denial.
    fun markedIn(rows: List<AskRow>) = rows.filter { it.batchCode && it.key in picks && !onItsWay(it) }
    // An old footer must not submit choices restored after cancellation, even if all answers match.
    internal data class Selection(val generation: Long, val answers: List<AskAnswer>)
    private var generation by mutableStateOf(0L)
    fun selection(rows: List<AskRow>) = Selection(generation, markedIn(rows).mapNotNull { row ->
        when (picks[row.key]) {
            AskPick.YES -> AskAnswer(row, true)
            AskPick.NO -> AskAnswer(row, false)
            else -> null
        }
    })

    fun sendMarked(place: String, rows: List<AskRow>, shown: Selection) {
        if (vm.locked || !vm.inFront || busy || pending.isNotEmpty() || shown != selection(rows)) return
        enqueue(place, shown.answers, phoneTap = true)
    }

    /** Keep the batch picker when several cards are waiting. Only a tap on this card may skip Send. */
    fun singleTap(row: AskRow): Boolean {
        if (!row.batchCode || row.item.toolId == null) return false
        val shown = waiting.open().singleOrNull() ?: return false
        if (shown.key != row.key || shown.item != row.item) return false
        val pair = vm.phones.pair(row.serverId) ?: return false
        return pair.created > 0 && pair.tool == row.item.toolId
    }

    fun tap(place: String, row: AskRow, pick: AskPick, direct: Boolean) {
        if (vm.locked || !vm.inFront || direct != singleTap(row)) return
        if (direct && (busy || pending.isNotEmpty() || waiting.refusal(row, pick == AskPick.YES) != null)) return
        choose(place, row, pick)
        if (direct && pick == AskPick.YES) {
            val rows = listOf(row)
            sendMarked(place, rows, selection(rows))
        }
    }

    /** Put off with Not now: one line until the page is opened again. */
    private val folded = mutableStateMapOf<String, Boolean>()
    /** Answers that were tapped and are being sent, by note key. */
    private val sending = mutableStateMapOf<String, Boolean>()
    /** Tapped while another answer was being sent: each group goes when that is over. */
    private val next = ArrayDeque<List<AskAnswer>>()
    val results = mutableStateListOf<AskResult>()
    /** Takes the results that are [over] off the screen after a while. */
    private var clearJob: Job? = null
    // Only legacy servers allow edits while waiting for a code.
    private sealed class Phase(val snapshot: List<AskAnswer>, val frozen: Boolean) {
        object Choosing : Phase(emptyList(), false)
        class Confirming(answers: List<AskAnswer>, frozen: Boolean) : Phase(answers, frozen)
        class Sending(answers: List<AskAnswer>, frozen: Boolean) : Phase(answers, frozen)
    }
    private var phase by mutableStateOf<Phase>(Phase.Choosing)
    val busy get() = phase is Phase.Sending
    val frozen get() = phase.frozen
    val pending get() = phase.snapshot
    private fun transition(answers: List<AskAnswer>, sending: Boolean = busy, freeze: Boolean = frozen) {
        phase = when {
            sending -> Phase.Sending(answers, freeze)
            answers.isEmpty() -> Phase.Choosing
            else -> Phase.Confirming(answers, freeze)
        }
    }
    private var active: Job? = null

    fun locked() {
        active?.cancel()
        confirming = emptyList()
        phoneNotes.clear()
        forgetDigits()
        next.clear()
        sending.clear()
        takeBack(pending.map { it.row })
        ends.clear()
        generation++
        picks.clear()
        results.clear()
        codeNote = null
        phase = Phase.Choosing
    }

    var confirming by mutableStateOf<List<AskAnswer>>(emptyList())
        private set
    private val phoneNotes = mutableMapOf<String, String>()
    private var notice by mutableStateOf<String?>(null)
    /** A failed phone prompt belongs only to the server now asking for a code. */
    var codeNote: String?
        get() = notice ?: pending.firstOrNull()?.let { phoneNotes[it.row.serverId] }
        private set(value) { notice = value }
    /** 2.3.2: the code half typed, by the server it is for, so a turn of the phone keeps it. Memory only. */
    private var typed by mutableStateOf("" to "")
    fun digits(server: String): String = typed.second.takeIf { typed.first == server }.orEmpty()
    // A background transition during the final list read must also discard a complete code.
    private var checkingCode: String? = null
    fun forgetDigits() { typed = "" to ""; checkingCode = null }
    /** The code page's field, after each change: the sixth digit sends the code by itself. */
    fun type(server: String, text: String) {
        if (busy || pending.firstOrNull()?.row?.serverId != server) return
        val now = text.filter { it in '0'..'9' }.take(6)
        if (now.length < 6) typed = server to now else { forgetDigits(); code(now) }
    }
    /** Where an answer was tapped: only there the page says what came of it and asks for the code. An answer that waits for the connection has a line of its own. */
    private var from by mutableStateOf<String?>(null)
    fun resultsAt(place: String): List<AskResult> = if (vm.locked || from != place) emptyList() else results.filter { it.text != ASK_KEPT }
    /** The requests that [place] still says something of and that are not in [rows], the open ones there. */
    fun leftOver(place: String, rows: List<AskRow>): List<AskRow> = resultsAt(place).map { it.row }.filter { r -> rows.none { it.noteKey == r.noteKey } }
    fun pendingAt(place: String): List<AskAnswer> = if (vm.locked || from != place) emptyList() else pending
    /** The answer that went, or that has nothing left to be answered again: its request is gone, or the app keeps it. */
    private fun over(r: AskResult): Boolean = r.done || r.text == ASK_KEPT || waiting.current(r.row) == null

    /** The user's own choice alone. */
    fun chosen(row: AskRow): AskPick? = picks[row.key]
    /** The user's own choice, or else what an agent suggests, where that may be marked. */
    fun pickOf(row: AskRow): AskPick? = picks[row.key] ?: suggested(row)
    private fun suggested(row: AskRow): AskPick? {
        val hint = waiting.hintOf(row) ?: return null
        return if (!hint.approve) AskPick.NO else if (!hint.odd && row.item.approveCanBeMarked() && !waiting.hidden(row)) AskPick.YES else null
    }
    /** The answer to [row] is on its way, or waits for a code. */
    fun onItsWay(row: AskRow): Boolean = row.noteKey in sending || pending.any { it.row.key == row.key }
    fun sending(row: AskRow): Boolean = row.noteKey in sending

    /** Put off with Not now. */
    fun putOff(row: AskRow): Boolean = row.key in folded

    /** One tap on an answer of [row]'s card at [place]: it goes at once, or with the code of its server. */
    fun choose(place: String, row: AskRow, pick: AskPick) {
        if (frozen || row.noteKey in sending || pick == AskPick.YES && waiting.hidden(row)) return
        if (row.batchCode) generation++
        if (row.batchCode && pick != AskPick.LATER) {
            takeBack(listOf(row))
            results.removeAll { it.row.noteKey == row.noteKey }
            picks[row.key] = pick
            return
        }
        if (pick != AskPick.LATER) return send(place, listOf(AskAnswer(row, pick == AskPick.YES)))
        takeBack(listOf(row))
        results.removeAll { it.row.noteKey == row.noteKey }
        picks.remove(row.key)
        folded[row.key] = true
    }

    /** The answers to [rows] no longer wait for a code. */
    private fun takeBack(rows: List<AskRow>) {
        val keys = rows.map { it.noteKey }.toSet()
        val (out, stay) = pending.partition { it.row.noteKey in keys }
        if (out.isEmpty()) return
        transition(stay)
        if (stay.isEmpty()) codeNote = null
        if (out.any { it.row.serverId == typed.first }) forgetDigits()
        out.forEach { ends.remove(it.row.noteKey)?.invoke(false) }
    }

    /** [place] was left: the choices stay, but not a code or the wait for one, and what was put off is asked again. */
    fun leave(place: String) {
        unfold(folded.keys.toList())
        // 2.3.5: also while another answer is on its way.
        if (from != place) return
        forgetDigits()
        if (busy) { gone = place; return }
        if (!frozen) stopCode()
        results.removeAll { over(it) }
    }
    /** Left while an answer was on its way: the rest of [leave] follows when that is over. */
    private var gone: String? = null
    /** The place that was just left, until it is sure that it stays so. */
    private var leaving: Pair<String, Job>? = null
    /** [place] is on the screen. */
    fun enter(place: String) {
        if (frozen && place == "list" && from != place) {
            forgetDigits()
            from = place
        }
        if (gone == place) gone = null
        val (old, job) = leaving ?: return
        leaving = null
        job.cancel()
        if (old != place) leave(old)
    }
    /** [place] is off the screen: left, unless it is back at once, as after a turn of the phone or a change of theme. */
    fun exit(place: String) {
        enter(place)
        leaving = place to vm.viewModelScope.launch { delay(BACK_MS); leaving = null; leave(place) }
    }
    /** [keys]: the requests there are. */
    internal fun tidy(keys: Set<String>) {
        picks.keys.filter { it !in keys }.forEach(picks::remove)
        folded.keys.filter { it !in keys }.forEach(folded::remove)
        if (!busy) {
            if (frozen) retainAvailable(pending)
            else takeBack(pending.filter { it.row.key !in keys }.map { it.row })
        }
        if (clearJob?.isActive != true) scheduleClear()
    }

    /** 2.3.4: [old] is listed as [now], the same request with another digest: what was chosen for it stays. */
    internal fun moved(old: AskRow, now: AskRow) {
        if (frozen && pending.any { it.row.key == old.key }) return
        picks.remove(old.key)?.let { picks[now.key] = it }
        folded.remove(old.key)?.let { folded[now.key] = it }
        if (!frozen) transition(pending.map { if (it.row.key == old.key) it.copy(row = now) else it })
    }

    /** The user wants to answer them after all. */
    fun askAgain(rows: List<AskRow>) = unfold(rows.map { it.key })
    private fun unfold(keys: List<String>) = keys.forEach { folded.remove(it) }

    /** 2.3.0: told once for each request of [sendAlone] whether it went. */
    private val ends = HashMap<String, (Boolean) -> Unit>()

    /** Sends [answers] as one tap of the user's, but each on its own: [came] is called once for each. */
    fun sendAlone(place: String, answers: List<AskAnswer>, came: (AskRow, Boolean) -> Unit) {
        if (busy || pending.isNotEmpty()) return answers.forEach { came(it.row, false) }
        takeBack(answers.map { it.row })
        answers.forEach { a -> ends[a.row.noteKey] = { came(a.row, it) } }
        send(place, answers)
    }

    /** Sends [answers], each once. Where a server wants a code, they wait in [pending] for it, with those that wait already. */
    fun send(place: String, answers: List<AskAnswer>) = enqueue(place, answers, phoneTap = false)

    private fun enqueue(place: String, answers: List<AskAnswer>, phoneTap: Boolean) {
        if (frozen) return
        val go = answers.filter { it.row.noteKey !in sending }
        if (go.isEmpty()) return
        if (go.any { it.row.batchCode } && (pending.isNotEmpty() || busy)) return
        generation++
        from = place
        go.forEach { sending[it.row.noteKey] = true; picks[it.row.key] = if (it.approve) AskPick.YES else AskPick.NO }
        // Answering a request again takes the place of what was said of it before.
        results.removeAll { old -> go.any { it.row.noteKey == old.row.noteKey } }
        next.add(go)
        if (!busy) sendNext(phoneTap)
    }

    private fun sendNext(phoneTap: Boolean = false) {
        val chosen = next.removeFirstOrNull() ?: return
        if (pending.isEmpty()) phoneNotes.clear()
        run(chosen) {
            // One that is given again with the same choice, or another, is not in it twice.
            transition(pending.filter { old -> chosen.none { it.row.noteKey == old.row.noteKey } })
            val answers = fit(chosen)
            if (answers.isEmpty()) return@run
            val groups = answers.groupBy { it.row.serverId }
            // Android can show one biometric prompt at a time. A queued retry never gets the tap.
            val replied = if (phoneTap) groups.flatMap { (server, some) ->
                if (some.any { it.approve }) sendByPhone(server, some) else sendTo(server, some)
            } else coroutineScope { groups.map { (server, some) -> async { sendTo(server, some) } }.awaitAll() }.flatten()
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val came = replied.associateBy { it.row.key }
            // In the order of the list, whichever server was first.
            keep(answers.mapNotNull { came[it.row.key] })
            transition(pending + answers.filter { it.row.key !in came })
            // The code page is another server's now.
            if (pending.firstOrNull()?.row?.serverId != typed.first) forgetDigits()
        }
    }

    internal fun stillConfirming(answers: List<AskAnswer>) =
        gone == null && leaving == null && confirming == answers

    private suspend fun sendByPhone(server: String, answers: List<AskAnswer>): List<AskResult> {
        if (vm.locked || !vm.inFront || gone != null || leaving != null) return emptyList()
        val accepted = mutableSetOf<String>()
        confirming = answers
        val result = try {
            phoneAnswer(server, answers) { accepted += it }
        } catch (e: PhoneFallback) {
            e.message?.let { phoneNotes[server] = it }
            null
        } finally {
            confirming = emptyList()
        } ?: return emptyList()
        // An uncertain write is a result. Never offer the same batch for automatic resubmission.
        return answers.map { AskResult(it.row, it.approve, result[it.row.key] ?: ASK_UNSURE, it.row.key in accepted) }
    }

    /** [code] for the first server that waits for one, sent once with all of its answers. */
    fun code(code: String) {
        val server = pending.firstOrNull()?.row?.serverId ?: return
        if (busy || !Regex("[0-9]{6}").matches(code)) return
        val some = pending.filter { it.row.serverId == server }
        phoneNotes.remove(server)
        codeNote = null
        forgetDigits()
        checkingCode = code
        run(some) sendCode@{
            val go: List<AskAnswer>
            val checked: String
            try {
                go = if (frozen) {
                    fit(pending).filter { it.row.serverId == server }
                } else fit(some)
                checked = checkingCode ?: kotlin.run {
                    if (pending.isNotEmpty()) codeNote = CODE_NOT_SENT
                    return@sendCode
                }
            } finally {
                checkingCode = null
            }
            fun without(gone: List<AskAnswer>) = pending.filter { p -> gone.none { it.row.noteKey == p.row.noteKey } }
            if (!frozen) transition(without(some.filter { s -> go.none { it.row.noteKey == s.row.noteKey } }))
            if (go.isEmpty()) return@sendCode
            // Null only when the queue's own tool knows no such answer; an empty map when nothing was sent.
            // Receipts belong only to this call. Lock or cancellation discards them with its coroutine.
            val accepted = mutableSetOf<String>()
            val came = waiting.answerWithCode(server, go.map { it.row to it.approve }, checked) { accepted += it }
                ?: throughPlugin(server, go, checked) { accepted += it }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val refused = came.values.firstOrNull { CODE_REFUSED in it }
            if (refused != null) codeNote = if (go.first().row.batchCode) "Code refused. Nothing sent.$KEPT" else refused.removeSuffix(KEPT) + KEPT
            // 2.3.5: the code never left the phone, so the answers still wait for one, and its box stays open.
            else if (go.all { came[it.row.key] in NOT_SENT }) codeNote = CODE_NOT_SENT
            else {
                transition(without(go))
                keep(go.map { AskResult(it.row, it.approve, came[it.row.key] ?: ASK_ON_ITS_WAY, it.row.key in accepted) })
            }
        }
    }

    /** The code is not given: nothing is sent, and each card takes an answer again. */
    fun stopCode() {
        if (busy) return
        restore(pending)
        takeBack(pending.map { it.row })
    }

    private fun restore(answers: List<AskAnswer>) {
        generation++
        answers.forEach { picks[it.row.key] = if (it.approve) AskPick.YES else AskPick.NO }
    }

    /** Only a fresh list can remove a choice. A code never follows the list to a different server. */
    private fun retainAvailable(snapshot: List<AskAnswer>): List<AskAnswer> {
        val removed = snapshot.mapNotNull { a ->
            waiting.batchChange(a.row, a.approve)?.let { reason ->
                val why = "${a.row.item.id} $reason"
                waiting.note(a.row, why)
                AskResult(a.row, a.approve, why)
            }
        }
        if (removed.isEmpty()) return snapshot
        generation++
        keep(removed)
        val stay = snapshot.filter { a -> removed.none { it.row.key == a.row.key } }
        // A change to the confirmation protocol itself requires a new Send.
        val protocolChanged = removed.any { r ->
            waiting.current(r.row)?.let { it.batchCode != r.row.batchCode } == true
        }
        if (protocolChanged) {
            forgetDigits()
            restore(stay)
            takeBack(pending.map { it.row })
            return emptyList()
        }
        if (pending.isNotEmpty()) {
            if (pending.first().row.serverId != stay.firstOrNull()?.row?.serverId) forgetDigits()
            transition(stay)
            codeNote = removed.joinToString("\n") { it.text }.takeIf { stay.isNotEmpty() }
        }
        return stay
    }

    /** [send], and then what was tapped meanwhile. */
    private fun run(answers: List<AskAnswer>, send: suspend () -> Unit) {
        transition(pending, sending = true, freeze = frozen || answers.any { it.row.batchCode })
        answers.forEach { sending[it.row.noteKey] = true }
        active = vm.viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try { send() } finally {
                transition(pending, sending = false)
                answers.forEach { sending.remove(it.row.noteKey) }
            }
            scheduleClear()
            if (next.isEmpty()) gone?.let { gone = null; leave(it) }
            sendNext()
        }
        active?.start()
    }

    /** Recheck every server in the snapshot before sending any code. */
    private suspend fun fit(answers: List<AskAnswer>): List<AskAnswer> {
        val problems = waiting.recheck(answers.map { it.row to it.approve })
        val available = if (frozen) retainAvailable(answers) else answers
        if (frozen && pending.isNotEmpty() && available.any { it.row.key in problems }) {
            codeNote = CODE_NOT_SENT
            return emptyList()
        }
        val stale = problems.filterValues { frozen || it !in CAN_WAIT }
        val (held, go) = available.partition { it.row.key in stale }
        keep(held.map { a -> val why = stale.getValue(a.row.key); waiting.note(a.row, why); AskResult(a.row, a.approve, waiting.chat.endOf(a.row)?.let { "$it Nothing was sent." } ?: why) })
        if (frozen) return go
        return go.map { it.copy(row = waiting.follow(it.row) ?: it.row) }
    }

    private fun keep(came: List<AskResult>) = came.forEach { r ->
        val end = ends.remove(r.row.noteKey)
        end?.invoke(r.done)
        results.removeAll { it.row.noteKey == r.row.noteKey }
        // The one line of "Answer as recommended" counts those that went; what did not stays to be read.
        if (end == null || !r.done) results += r
        // It is gone or changed, or it turned out that a yes to it is taken only in a terminal.
        if (r.row.batchCode || waiting.current(r.row)?.key != r.row.key || r.approve && waiting.hidden(r.row)) picks.remove(r.row.key)
    }

    /**
     * After a while what is [over] is taken off by itself. An answer that did not go through stays on its card until it is
     * given again or its question is gone. A screen reader gets longer.
     */
    private fun scheduleClear() {
        clearJob?.cancel()
        if (results.none { over(it) }) return
        val am = vm.getApplication<Application>().getSystemService(AccessibilityManager::class.java)
        var ms = if (am.isTouchExplorationEnabled) SPOKEN_RESULTS_MS else RESULTS_MS
        if (Build.VERSION.SDK_INT >= 29) ms = maxOf(ms, am.getRecommendedTimeoutMillis(ms.toInt(), AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS).toLong())
        clearJob = vm.viewModelScope.launch { delay(ms); results.removeAll { over(it) } }
    }

    /** What came of [answers]; those that need a code are not in it. */
    private suspend fun sendTo(server: String, answers: List<AskAnswer>): List<AskResult> {
        val out = mutableListOf<AskResult>()
        val batchCode = answers.any { it.row.batchCode }
        if (batchCode && answers.any { it.approve }) return emptyList()
        if (batchCode || !waiting.needsCode(server)) for (a in answers) {
            var done = false
            val said = waiting.chat.settle(a.row, a.approve) { done = true }
            // The computer takes none of them without a code, so the others are not even tried.
            if (!batchCode && said == ASK_CODE) return out
            out += AskResult(a.row, a.approve, said ?: if (waiting.chat.heldFor(a.row) != null) ASK_KEPT else ASK_ON_ITS_WAY, done)
        }
        return out
    }

    /**
     * The same answers and code through the Approvals plugin, where the app can't give the queue a code itself: the
     * plugin's own settings say what the tool is called there. What came of each, by row key.
     */
    private suspend fun throughPlugin(server: String, answers: List<AskAnswer>, code: String, onTaken: (String) -> Unit): Map<String, String> {
        val stopped = answers.mapNotNull { a -> (if (waiting.busy(a.row)) ASK_ON_ITS_WAY else waiting.refusal(a.row, a.approve))?.let { a.row.key to it } }.toMap()
        val go = answers.filter { it.row.key !in stopped }
        if (go.isEmpty()) return stopped
        fun all(text: String) = stopped + go.associate { waiting.note(it.row, text); it.row.key to text }
        val client = vm.clientFor(server)
        val connection = client?.connectionIdentity ?: return all(ASK_OFFLINE)
        val root = vm.pluginChecks.approvalsRoot(client, connection) ?: return all(ASK_NO_CODE_WAY)
        return waiting.deciding(go.map { it.row }) {
            val reply = try { client.approvalsAnswer(root, connection, go, code) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                if (e is HerdrError && e.exit == NO_CHANNEL) return@deciding all(ASK_NO_PLACE)
                null
            }
            reply?.optJSONObject("error")?.let { return@deciding all(it.optString("message").ifBlank { ASK_TROUBLE }) }
            val rows = reply?.optJSONArray("results") ?: JSONArray()
            val by = (0 until rows.length()).mapNotNull(rows::optJSONObject).associateBy { it.optString("id") }
            stopped + go.associate { a ->
                val o = by[a.row.item.id]
                a.row.key to when (o?.optString("outcome")) {
                    if (a.approve) "approved" else "denied" -> waiting.outcome(a.row, a.approve, 0, client, connection) { onTaken(a.row.key) }
                    "refused" -> ("It was not answered. The computer says: " + inertLine(o.optString("text"))).also { waiting.note(a.row, it) }
                    else -> ASK_UNSURE.also { waiting.note(a.row, it) }
                }
            }
        }
    }

    // ---- the plugin's notice that a queue changed ----

    val advice = CoordinatorAdvice(vm)
    val questionHints = QuestionHints(vm)
    private val watchers = HashMap<String, Job>()
    /** Servers without a working plugin, by the connection they were asked on. */
    private val without = HashMap<String, Any>()

    /** The plugin on [server] was installed or removed: it is asked again. */
    fun lookAgain(server: String) { without.remove(server); waiting.poke() }

    /**
     * Waits at each server that has the plugin until its queue changes, and then has the list read at once instead of at
     * the next turn. One held channel a server, only while the app is in front or watches; without it the turns go on.
     */
    fun tend() {
        for (s in vm.servers) {
            vm.pluginChecks.recommendations.refresh(s.id)
            vm.loopClient.tend(s.id)
        }
        questionHints.tend()
        for (s in vm.servers) {
            val client = vm.clientFor(s.id) ?: continue
            val connection = client.connectionIdentity ?: continue
            advice.tend(s.id)
            if (watchers[s.id]?.isActive == true || without[s.id] === connection || !waiting.fresh(s.id)) continue
            watchers[s.id] = vm.viewModelScope.launch {
                val root = vm.pluginChecks.approvalsRoot(client, connection)
                var mark: String? = null
                while (root != null && (vm.inFront || vm.watching) && vm.serverLive(s.id) && vm.clientFor(s.id)?.connectionIdentity === connection) {
                    val body = JSONObject().put("seconds", WAIT_SECONDS).apply { mark?.let { put("mark", it) } }
                    val reply = try { client.callPlugin(root, SCRIPT, "wait", body, connection, "approvals", WAIT_SECONDS + 30, gives = true) }
                        catch (e: CancellationException) { throw e } catch (e: Exception) {
                            // It gave its place to another command, or found none: it waits again later, and the turns go on.
                            if (e is HerdrError && e.exit == NO_CHANNEL) { delay(PLACE_AGAIN_MS); continue }
                            null
                        }
                    val now = reply?.optString("mark")?.ifBlank { null } ?: break
                    if (now != mark) waiting.poke()
                    // A plugin that answers at once every time must not be asked in a circle.
                    if (mark != null) delay(1_000)
                    mark = now
                }
                if (vm.inFront || vm.watching) without[s.id] = connection
            }
        }
    }

    // ---- the offer to install it ----

    /** Connected servers that have a queue and could have the plugin, and don't. */
    fun offers(): List<Server> = if (vm.locked) emptyList() else vm.servers.filter { s ->
        waiting.fresh(s.id) && s.id !in declined() && vm.pluginChecks.state(s.id, AppPlugin.APPROVALS) == PluginState.Absent(null)
    }

    private fun prefs() = vm.getApplication<Application>().getSharedPreferences("plugins", Context.MODE_PRIVATE)
    private var declinedNow by mutableStateOf<Set<String>?>(null)
    private fun declined(): Set<String> = declinedNow ?: prefs().getStringSet("approvals_no", null).orEmpty().toSet()
    /** "Not now": the list doesn't offer it for [server] again. The Plugins screen still has it. */
    fun decline(server: String) { declinedNow = (declined() + server).also { prefs().edit().putStringSet("approvals_no", it).apply() } }
}

/** Why an answer can't go now, while its request is still the same one: [WaitingOnYou.settle] deals with these. */
private val CAN_WAIT = setOf(ASK_LOCKED, ASK_OFFLINE, ASK_STALE, ASK_MASKED)
private const val WAIT_SECONDS = 50L
private const val BACK_MS = 2_000L
private const val RESULTS_MS = 6_000L
private const val SPOKEN_RESULTS_MS = 15_000L
private val SCRIPT = checkNotNull(AppPlugin.APPROVALS.answersInfo)

/** The plugin's `answer`: one call for all of [answers], the code on standard input. The plugin gives its tool 45 seconds for each. */
private suspend fun Herdr.approvalsAnswer(root: String, connection: Any, answers: List<AskAnswer>, code: String): JSONObject {
    val body = JSONObject().put("code", code).put("answers", JSONArray(answers.map {
        JSONObject().put("id", it.row.item.id).put("digest", it.row.item.digest).put("approve", it.approve)
    }))
    return withContext(WriteCommand.MARK) { callPlugin(root, SCRIPT, "answer", body, connection, "approvals", 60 + 45L * answers.size) }
}
