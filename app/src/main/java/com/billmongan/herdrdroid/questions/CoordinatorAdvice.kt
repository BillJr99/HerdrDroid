package com.billmongan.herdrdroid.questions

import android.app.Application
import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.cogload.CogloadPrefs
import com.billmongan.herdrdroid.cogload.TypingHold
import com.billmongan.herdrdroid.cogload.coordinatorTab
import com.billmongan.herdrdroid.cogload.readCoordinator
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.callPlugin
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.sendAdvice
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal data class AdviceBatch(val target: Pane, val keys: Set<String>, val notice: String) {
    fun current(open: List<AskRow>) = keys.all { key -> open.any { it.key == key } }
}

internal fun adviceReady(pane: Pane, clear: Boolean): Boolean =
    clear && (pane.status == Status.IDLE || pane.status == Status.DONE) && !pane.backgroundBusy &&
        pane.quotaHold?.active(Instant.now()) != true

/** A notice is indivisible. Drop the entire batch if any request changed while the plugin was reading. */
internal fun adviceBatch(reply: JSONObject, open: List<AskRow>, panes: List<Pane>): AdviceBatch? {
    if (reply.opt("ok") != true) return null
    val target = readCoordinator(reply.optJSONObject("coordinator")?.toString() ?: return null)?.target(panes) ?: return null
    val notice = (reply.opt("notice") as? String)?.takeIf { it.isNotBlank() && it.length <= 8192 } ?: return null
    val items = reply.optJSONArray("items") ?: return null
    if (items.length() !in 1..open.size) return null
    val keys = mutableSetOf<String>()
    for (i in 0 until items.length()) {
        val item = items.optJSONObject(i) ?: return null
        val row = open.singleOrNull { it.item.id == item.opt("id") && it.item.digest == item.opt("digest") } ?: return null
        if (row.item.namesPane(target) || row.item.pane == target.id ||
            row.item.pane.equals(target.coordinatorTab, true) || row.item.tab.equals(target.coordinatorTab, true) ||
            !keys.add(row.key)) return null
    }
    return AdviceBatch(target, keys, notice)
}

/** One attempt per server at a time. The next queue refresh retries a hold, never an uncertain write. */
internal class CoordinatorAdvice(private val vm: AppViewModel) {
    private val jobs = mutableMapOf<String, Job>()
    private val prefs by lazy { vm.getApplication<Application>().getSharedPreferences("coordinator-advice", Context.MODE_PRIVATE) }
    private val askedKeys = mutableStateMapOf<String, Set<String>>()

    /** The requests of [server] that went to the coordinator. */
    fun asked(server: String, keys: Set<String>) { askedKeys[server] = keys }

    fun note(row: AskRow): String? = when {
        vm.locked || !vm.coordinatorAdviceEnabled(row.serverId) || vm.waiting.hintOf(row)?.coordinator == true -> null
        vm.noCoordinator(row.serverId) -> NO_COORDINATOR
        else -> ADVICE_WAITING.takeIf { row.key in askedKeys[row.serverId].orEmpty() }
    }

    fun tend(server: String) {
        fun enabled() = vm.agentMessagingForeground && !vm.locked && vm.coordinatorAdviceEnabled(server) &&
            !CogloadPrefs.quiet(vm.getApplication()) && !TypingHold.held(System.currentTimeMillis()) &&
            vm.waiting.fresh(server)
        if (!enabled() || jobs[server]?.isActive == true) return
        fun open() = vm.waiting.open().filter { it.serverId == server && !vm.waiting.busy(it) }
        val sent = prefs.getStringSet(server, null).orEmpty()
        asked(server, sent)
        val pending = open().filter { it.key !in sent && vm.waiting.hintOf(it)?.coordinator != true }.take(50)
        if (pending.isEmpty()) return
        val client = vm.clientFor(server) ?: return
        val connection = client.connectionIdentity ?: return
        jobs[server] = vm.viewModelScope.launch {
            try {
                val root = vm.pluginChecks.approvalsRoot(client, connection) ?: return@launch
                val items = JSONArray()
                for (row in pending) items.put(JSONObject().put("id", row.item.id).put("digest", row.item.digest))
                val body = JSONObject().put("items", items)
                val reply = client.callPlugin(root, checkNotNull(AppPlugin.APPROVALS.answersInfo), "advice", body,
                    connection, "approvals", optional = true)
                val panes = vm.sessions().filter { it.server.id == server }.map { it.pane }
                val batch = adviceBatch(reply, pending, panes) ?: return@launch
                fun current() = enabled() && vm.clientFor(server)?.connectionIdentity === connection && batch.current(open())
                if (current() && vm.sendAdvice(server, batch, ::current)) {
                    // Persist identifiers only. A request can be visible again after a reconnect.
                    prefs.edit().putStringSet(server, sent + batch.keys).apply()
                    asked(server, sent + batch.keys)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Optional plugin, including an older version. Preserve the ordinary approval flow.
            }
        }
    }
}
