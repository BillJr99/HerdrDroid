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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** One marked request: [row] is what was on screen when it was marked. */
/** [alone]: of "Answer as recommended", where a request that changed holds back only itself. */
internal data class AskAnswer(val row: AskRow, val approve: Boolean, val alone: Boolean = false)

/** What became of one answer. [done]: the queue took it; anything else stays on the screen until it is closed. */
internal data class AskResult(val row: AskRow, val approve: Boolean, val text: String, val done: Boolean = false)

/** What the user chose for a request. [LATER]: nothing is sent, and it is asked again when the page is opened again. */
internal enum class AskPick { YES, NO, LATER }

internal const val ASK_KEPT = "Not connected. Your answer is kept and goes out when the app is connected again, if the request is still the same."
private const val KEPT = " Your answers are kept."
internal const val ASK_ON_ITS_WAY = "An answer to it is already on its way."
internal const val ASK_NO_CODE_WAY = "Nothing was decided. The queue on this computer takes no code from the app. The Approvals plugin can send one there; the Plugins screen has it."

/**
 * 2.2.33: the requests of the approval queues as one form, the same in a chat and in the list: a choice for each, a
 * review, Send, and then, for each server that wants one, a code. The choices belong to the requests and not to a
 * screen, so they are there wherever the form is opened. Each is for the exact text that was on screen: a request that
 * changed has none. Right before anything goes out the lists are read again, and when a chosen request changed, nothing
 * is sent. A code is used for one call and kept nowhere. Nothing here is saved.
 */
internal class ApprovalBatch(private val vm: AppViewModel, private val waiting: WaitingOnYou) {
    /** By row key, which has the digest in it: another text under the same id has no choice. */
    private val picks = mutableStateMapOf<String, AskPick>()
    /** Put off with Not now and sent: one line until the page is opened again. */
    private val folded = mutableStateMapOf<String, Boolean>()
    /** The request each place is at (its note key), or [REVIEW]. */
    private val at = mutableStateMapOf<String, String>()
    val results = mutableStateListOf<AskResult>()
    /** Commands that were on the screen from their first line to their last, by row key. A yes needs it, here and in [answerRecommended]. */
    val read = mutableStateMapOf<String, Boolean>()
    /** Takes the results that went through off the screen after a while. */
    private var clearJob: Job? = null
    /** Answers that wait for a code, one server after the other. */
    var pending by mutableStateOf<List<AskAnswer>>(emptyList())
        private set
    /** Why the last code was not taken. */
    var codeNote by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    /** Where Send was tapped: only there the form says what came of it and asks for the code. An answer that waits for the connection has a line of its own. */
    private var from by mutableStateOf<String?>(null)
    fun resultsAt(place: String): List<AskResult> = if (vm.locked || from != place) emptyList() else results.filter { it.text != ASK_KEPT }
    fun pendingAt(place: String): List<AskAnswer> = if (vm.locked || from != place) emptyList() else pending
    fun closeResults() { clearJob?.cancel(); results.clear() }

    /** The user's own choice, or else what an agent suggests, where that may be marked. */
    fun pickOf(row: AskRow): AskPick? = picks[row.key] ?: suggested(row)
    /** The mark is only a suggestion: the user has not touched this request. */
    fun onlySuggested(row: AskRow): Boolean = row.key !in picks && suggested(row) != null
    private fun suggested(row: AskRow): AskPick? {
        val hint = waiting.hintOf(row) ?: return null
        return if (!hint.approve) AskPick.NO else if (!hint.odd && row.item.approveCanBeMarked() && !waiting.hidden(row)) AskPick.YES else null
    }
    fun pick(row: AskRow, pick: AskPick) {
        if (busy || pick == AskPick.YES && waiting.hidden(row)) return
        stopCode()
        picks[row.key] = pick
    }

    /** The answers chosen in [rows], which are the ones on screen. */
    fun picked(rows: List<AskRow>): List<AskAnswer> = rows.mapNotNull { r -> pickOf(r)?.takeIf { it != AskPick.LATER }?.let { AskAnswer(r, it == AskPick.YES) } }

    /** [rows] without those that were put off or whose answer waits for the connection. */
    fun asked(rows: List<AskRow>): List<AskRow> = rows.filter { it.key !in folded && waiting.chat.heldFor(it) == null }
    fun putOff(rows: List<AskRow>): List<AskRow> = rows.filter { it.key in folded }
    /** [pick], and on to the next request without one, or to the review. */
    fun choose(place: String, rows: List<AskRow>, row: AskRow, pick: AskPick) {
        pick(row, pick)
        // 2.3.0: one tap for each question, and the last one sends. Only what the user chose here goes that way, and a
        // yes that wants a second look ([askConfirmWhy]) still gets the review.
        if (rows.all { it.key in picks } && rows.none { picks[it.key] == AskPick.YES && askConfirmWhy(it.item) != null }) return send(place, rows)
        val open = rows.indices.filter { pickOf(rows[it]) == null }
        turn(place, rows, open.firstOrNull { it > rows.indexOf(row) } ?: open.firstOrNull() ?: rows.size)
    }
    /** [place] was left: the choices stay, but not the wait for a code, and what was put off is asked again. */
    fun leave(place: String) {
        unfold(folded.keys.toList())
        seen.remove(place)
        if (from == place && !busy) { stopCode(); dropSeen() }
    }
    /** The place that was just left, until it is sure that it stays so. */
    private var leaving: Pair<String, Job>? = null
    /** [place] is on the screen. */
    fun enter(place: String) {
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
        read.keys.filter { it !in keys }.forEach(read::remove)
        folded.keys.filter { it !in keys }.forEach(folded::remove)
    }

    /** The user wants to answer them after all. */
    fun askAgain(rows: List<AskRow>) = unfold(rows.map { it.key })
    private fun unfold(keys: List<String>) = keys.forEach { if (folded.remove(it) != null) picks.remove(it) }

    /** The request each place shows without having been turned to it. */
    private val seen = HashMap<String, String>()
    /** [place] shows [row] now: a suggestion that comes later does not turn the page. */
    fun look(place: String, row: AskRow?) { if (row == null) seen.remove(place) else seen[place] = row.noteKey }

    /**
     * Where [place] is in [rows]: a request, or their number for the review. At first, and when its request is gone, the
     * first one without a choice. One request alone shows its question until the user chooses, also with a suggestion.
     */
    fun page(place: String, rows: List<AskRow>): Int {
        val here = at[place]
        if (here == REVIEW) return rows.size
        return rows.indexOfFirst { it.noteKey == here }.takeIf { it >= 0 } ?: rows.indexOfFirst { it.noteKey == seen[place] && it.key !in picks }.takeIf { it >= 0 }
            ?: rows.indexOfFirst { pickOf(it) == null || rows.size == 1 && it.key !in picks }.takeIf { it >= 0 } ?: rows.size
    }
    fun turn(place: String, rows: List<AskRow>, to: Int) { at[place] = rows.getOrNull(to)?.noteKey ?: REVIEW }

    /** Sends what was chosen in [rows], each once. Where a server wants a code, its answers wait in [pending] for it. */
    fun send(place: String, rows: List<AskRow>) {
        if (busy) return
        stopCode()
        dropSeen()
        from = place
        at.remove(place)
        seen.remove(place)
        deliver(picked(rows), rows.filter { picks[it.key] == AskPick.LATER })
    }

    /** 2.3.0: told once for each request of [sendAlone] whether it went. */
    private val ends = HashMap<String, (Boolean) -> Unit>()

    /** Sends [answers] as they were on screen, as one form does, but each on its own: [came] is called once for each. */
    fun sendAlone(place: String, answers: List<AskAnswer>, came: (Boolean) -> Unit) {
        if (busy) return answers.forEach { came(false) }
        stopCode()
        dropSeen()
        from = place
        answers.forEach { ends[it.row.key] = came }
        deliver(answers, emptyList())
    }

    private fun deliver(chosen: List<AskAnswer>, later: List<AskRow>) {
        // Answering a request again takes the place of what was said of it before.
        results.removeAll { old -> chosen.any { it.row.noteKey == old.row.noteKey } }
        if (chosen.isEmpty()) return later.forEach { folded[it.key] = true }
        run {
            val answers = fit(chosen)
            if (answers.isEmpty()) return@run
            later.forEach { folded[it.key] = true }
            val came = coroutineScope { answers.groupBy { it.row.serverId }.map { (server, some) -> async { sendTo(server, some) } }.awaitAll() }.flatten().associateBy { it.row.key }
            // In the order of the list, whichever server was first.
            keep(answers.mapNotNull { came[it.row.key] })
            pending = answers.filter { it.row.key !in came }
            scheduleClear()
        }
    }

    /** [code] for the first server that waits for one, sent once with all of its answers. */
    fun code(code: String) {
        val server = pending.firstOrNull()?.row?.serverId ?: return
        if (busy || !Regex("[0-9]{6}").matches(code)) return
        val some = pending.filter { it.row.serverId == server }
        codeNote = null
        run {
            val go = fit(some)
            pending = pending - (some - go.toSet()).toSet()
            if (go.isEmpty()) return@run
            // Null only when the queue's own tool knows no such answer; an empty map when nothing was sent.
            val came = waiting.answerWithCode(server, go.map { it.row to it.approve }, code) ?: throughPlugin(server, go, code)
            val refused = came.values.firstOrNull { CODE_REFUSED in it }
            if (refused != null) codeNote = refused.removeSuffix(KEPT) + KEPT
            else {
                pending = pending - go.toSet()
                keep(go.map { AskResult(it.row, it.approve, came[it.row.key] ?: ASK_ON_ITS_WAY, waiting.took(it.row)) })
                scheduleClear()
            }
        }
    }

    /** Back from the code to the choices, which stay. */
    fun stopCode() {
        if (busy) return
        val asked = pending.isNotEmpty()
        pending.forEach { ends.remove(it.row.key)?.invoke(false) }
        pending = emptyList()
        codeNote = null
        if (asked) scheduleClear()
    }
    /** The results that need no more reading. One that did not go through is not among them. */
    private fun dropSeen() { results.removeAll { it.done || it.text == ASK_KEPT } }

    private fun run(send: suspend () -> Unit) {
        busy = true
        vm.viewModelScope.launch { try { send() } finally { busy = false } }
    }

    /**
     * Reads the lists as they are now and returns what may go out. When a chosen request changed, no answer of a form
     * goes and no code is used; an answer that goes [AskAnswer.alone] is held back by its own change only. [results] say so.
     */
    private suspend fun fit(answers: List<AskAnswer>): List<AskAnswer> {
        val stale = waiting.recheck(answers.map { it.row to it.approve }).filterValues { it == ASK_CHANGED || it == ASK_GONE }
        if (stale.isEmpty()) return answers
        val held = if (answers.all { it.alone }) answers.filter { it.row.key in stale } else answers
        keep(held.map { a -> AskResult(a.row, a.approve, stale[a.row.key]?.let { why -> waiting.note(a.row, why); waiting.chat.endOf(a.row)?.let { "$it Nothing was sent." } ?: why } ?: ASK_HELD_BACK) })
        return answers - held.toSet()
    }

    private fun keep(came: List<AskResult>) = came.forEach { r ->
        val end = ends.remove(r.row.key)
        end?.invoke(r.done)
        results.removeAll { it.row.noteKey == r.row.noteKey }
        // The one line of "Answer as recommended" counts those that went; what did not stays to be read.
        if (end == null || !r.done) results += r
        // It is gone or changed, or it turned out that a yes to it is taken only in a terminal.
        if (waiting.current(r.row)?.key != r.row.key || r.approve && waiting.hidden(r.row)) picks.remove(r.row.key)
    }

    /**
     * After a while the answers that went through are taken off; one that did not stays until he closes it. Not while a
     * code is still asked for. A screen reader gets longer.
     */
    private fun scheduleClear() {
        clearJob?.cancel()
        if (pending.isNotEmpty() || results.none { it.done }) return
        val am = vm.getApplication<Application>().getSystemService(AccessibilityManager::class.java)
        var ms = if (am.isTouchExplorationEnabled) SPOKEN_RESULTS_MS else RESULTS_MS
        if (Build.VERSION.SDK_INT >= 29) ms = maxOf(ms, am.getRecommendedTimeoutMillis(ms.toInt(), AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS).toLong())
        clearJob = vm.viewModelScope.launch { delay(ms); results.removeAll { it.done } }
    }

    /** What came of [answers]; those that need a code are not in it. */
    private suspend fun sendTo(server: String, answers: List<AskAnswer>): List<AskResult> {
        val out = mutableListOf<AskResult>()
        if (!waiting.needsCode(server)) for (a in answers) {
            val said = waiting.chat.settle(a.row, a.approve)
            // The computer takes none of them without a code, so the others are not even tried.
            if (said == ASK_CODE) return out
            out += AskResult(a.row, a.approve, said ?: if (waiting.chat.heldFor(a.row) != null) ASK_KEPT else ASK_ON_ITS_WAY, waiting.took(a.row))
        }
        return out
    }

    /**
     * The same answers and code through the Approvals plugin, where the app can't give the queue a code itself: the
     * plugin's own settings say what the tool is called there. What came of each, by row key.
     */
    private suspend fun throughPlugin(server: String, answers: List<AskAnswer>, code: String): Map<String, String> {
        val stopped = answers.mapNotNull { a -> (if (waiting.busy(a.row)) ASK_ON_ITS_WAY else waiting.refusal(a.row, a.approve))?.let { a.row.key to it } }.toMap()
        val go = answers.filter { it.row.key !in stopped }
        if (go.isEmpty()) return stopped
        fun all(text: String) = stopped + go.associate { waiting.note(it.row, text); it.row.key to text }
        val client = vm.clientFor(server)
        val connection = client?.connectionIdentity ?: return all(ASK_OFFLINE)
        val root = vm.pluginChecks.approvalsRoot(client, connection) ?: return all(ASK_NO_CODE_WAY)
        return waiting.deciding(go.map { it.row }) {
            val reply = try { client.approvalsAnswer(root, connection, go, code, vm.approvalTool(server)) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            reply?.optJSONObject("error")?.let { return@deciding all(it.optString("message").ifBlank { ASK_TROUBLE }) }
            val rows = reply?.optJSONArray("results") ?: JSONArray()
            val by = (0 until rows.length()).mapNotNull(rows::optJSONObject).associateBy { it.optString("id") }
            stopped + go.associate { a ->
                val o = by[a.row.item.id]
                a.row.key to when (o?.optString("outcome")) {
                    if (a.approve) "approved" else "denied" -> waiting.outcome(a.row, a.approve, 0, client, connection)
                    "refused" -> ("It was not answered. The computer says: " + inertLine(o.optString("text"))).also { waiting.note(a.row, it) }
                    else -> ASK_UNSURE.also { waiting.note(a.row, it) }
                }
            }
        }
    }

    // ---- the plugin's notice that a queue changed ----

    private val advice = CoordinatorAdvice(vm)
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
            val client = vm.clientFor(s.id) ?: continue
            val connection = client.connectionIdentity ?: continue
            advice.tend(s.id)
            if (watchers[s.id]?.isActive == true || without[s.id] === connection || !waiting.fresh(s.id)) continue
            watchers[s.id] = vm.viewModelScope.launch {
                val root = vm.pluginChecks.approvalsRoot(client, connection)
                var mark: String? = null
                while (root != null && (vm.inFront || vm.watching) && vm.serverLive(s.id) && vm.clientFor(s.id)?.connectionIdentity === connection) {
                    val body = JSONObject().put("seconds", WAIT_SECONDS).apply { mark?.let { put("mark", it) }; vm.approvalTool(s.id).ifBlank { null }?.let { put("tool", it) } }
                    val reply = try { client.callPlugin(root, SCRIPT, "wait", body, connection, "approvals", WAIT_SECONDS + 30, optional = true) }
                        catch (e: CancellationException) { throw e } catch (_: Exception) { null }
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

private const val REVIEW = "review"
private const val WAIT_SECONDS = 50L
private const val BACK_MS = 2_000L
private const val RESULTS_MS = 6_000L
private const val SPOKEN_RESULTS_MS = 15_000L
private val SCRIPT = checkNotNull(AppPlugin.APPROVALS.answersInfo)

/** The plugin's `answer`: one call for all of [answers], the code on standard input. The plugin gives its tool 45 seconds for each. */
private suspend fun Herdr.approvalsAnswer(root: String, connection: Any, answers: List<AskAnswer>, code: String, tool: String): JSONObject {
    val body = JSONObject().put("code", code).put("answers", JSONArray(answers.map {
        JSONObject().put("id", it.row.item.id).put("digest", it.row.item.digest).put("approve", it.approve)
    })).apply { if (tool.isNotBlank()) put("tool", tool) }
    return callPlugin(root, SCRIPT, "answer", body, connection, "approvals", 60 + 45L * answers.size)
}
