package com.billmongan.herdrdroid.questions

import android.app.Application
import android.content.Context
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
internal data class AskAnswer(val row: AskRow, val approve: Boolean)

/** What became of one answer. */
internal data class AskResult(val row: AskRow, val approve: Boolean, val text: String)

internal const val ASK_CODE_FIELD = "This computer wants a code from your authenticator with your answers. Type it below, then send them."
internal const val ASK_ON_ITS_WAY = "An answer to it is already on its way."
internal const val ASK_LEFT_OUT = "Not sent yet: it needs a code."
internal const val ASK_NO_CODE_WAY = "Nothing was decided. The queue on this computer takes no code from the app. The Approvals plugin can send one there; Settings, Plugins has it."

/**
 * 2.2.33: several requests, from any of the servers, answered with one tap. Each has its own mark, and each answer
 * carries the digest of the request as it was marked. The lists are read once more first; when a marked request changed, it is named and nothing is sent. The answers go over
 * the app's own login, with one code for all of a server's answers where that server asks for one. A code is used for
 * one call and kept nowhere. Nothing here is saved, and nothing is sent again by itself.
 */
internal class ApprovalBatch(private val vm: AppViewModel, private val waiting: WaitingOnYou) {
    /** By row key, which has the digest in it: another text under the same id has no mark. */
    private val marks = mutableStateMapOf<String, Boolean>()
    val results = mutableStateListOf<AskResult>()
    var busy by mutableStateOf(false)
        private set

    fun markOf(row: AskRow): Boolean? = marks[row.key]
    fun mark(row: AskRow, approve: Boolean?) { if (busy) return; if (approve == null) marks.remove(row.key) else marks[row.key] = approve }

    /** The marked requests of [rows], which are the ones on screen. */
    fun picked(rows: List<AskRow>): List<AskAnswer> = rows.mapNotNull { r -> marks[r.key]?.let { AskAnswer(r, it) } }

    /** Sends [answers], each once. [codes]: by server, for those that want one. */
    fun send(answers: List<AskAnswer>, codes: Map<String, String> = emptyMap()) {
        if (busy || answers.isEmpty()) return
        busy = true
        results.clear()
        vm.viewModelScope.launch {
            try {
                // The lists as they are now. When a marked request changed, no answer goes out and no code is used.
                val stale = waiting.recheck(answers.map { it.row to it.approve }).filterValues { it == ASK_CHANGED || it == ASK_GONE }
                if (stale.isNotEmpty()) return@launch answers.forEach { a ->
                    results += AskResult(a.row, a.approve, stale[a.row.key]?.also { waiting.note(a.row, it); marks.remove(a.row.key) } ?: ASK_HELD_BACK)
                }
                val came = coroutineScope {
                    answers.groupBy { it.row.serverId }.map { (server, some) -> async { sendTo(server, some, codes[server]) } }.awaitAll()
                }.flatten().associateBy { it.row.key }
                // In the order of the list, whichever server was first.
                answers.mapNotNull { came[it.row.key] }.forEach { r ->
                    results += r
                    if (waiting.current(r.row)?.key != r.row.key) marks.remove(r.row.key)
                }
            } finally { busy = false }
        }
    }

    private suspend fun sendTo(server: String, answers: List<AskAnswer>, code: String?): List<AskResult> {
        if (waiting.needsCode(server)) return if (code == null) left(answers) else {
            // Null only when the queue's own tool knows no such answer; an empty map when nothing was sent.
            val came = waiting.answerWithCode(server, answers.map { it.row to it.approve }, code) ?: throughPlugin(server, answers, code)
            answers.map { AskResult(it.row, it.approve, came[it.row.key] ?: ASK_ON_ITS_WAY) }
        }
        val out = mutableListOf<AskResult>()
        for ((i, a) in answers.withIndex()) {
            val said = waiting.settle(a.row, a.approve)
            // The computer takes none of them without a code, so the others are not even tried.
            if (said == ASK_CODE) return out + left(answers.drop(i))
            out += AskResult(a.row, a.approve, said ?: ASK_ON_ITS_WAY)
        }
        return out
    }

    private fun left(answers: List<AskAnswer>) = answers.map { AskResult(it.row, it.approve, ASK_LEFT_OUT) }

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
    /** "Not now": the list doesn't offer it for [server] again. Settings still has it. */
    fun decline(server: String) { declinedNow = (declined() + server).also { prefs().edit().putStringSet("approvals_no", it).apply() } }
}

private const val WAIT_SECONDS = 50L
private val SCRIPT = checkNotNull(AppPlugin.APPROVALS.answersInfo)

/** The plugin's `answer`: one call for all of [answers], the code on standard input. The plugin gives its tool 45 seconds for each. */
private suspend fun Herdr.approvalsAnswer(root: String, connection: Any, answers: List<AskAnswer>, code: String, tool: String): JSONObject {
    val body = JSONObject().put("code", code).put("answers", JSONArray(answers.map {
        JSONObject().put("id", it.row.item.id).put("digest", it.row.item.digest).put("approve", it.approve)
    })).apply { if (tool.isNotBlank()) put("tool", tool) }
    return callPlugin(root, SCRIPT, "answer", body, connection, "approvals", 60 + 45L * answers.size)
}
