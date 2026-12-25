package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.cogload.CogloadPrefs
import com.billmongan.herdrdroid.cogload.CoordinatorFile
import com.billmongan.herdrdroid.cogload.coordinatorTarget
import com.billmongan.herdrdroid.cogload.coordinatorTab
import com.billmongan.herdrdroid.diag.CrashReport
import com.billmongan.herdrdroid.diag.PendingCrashReport
import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.herdr.LongText
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class ReportTarget(val server: String, val label: String, val agent: String, val problem: String? = null)

internal fun reportTarget(server: String, label: String, file: CoordinatorFile?, panes: List<Pane>): ReportTarget {
    val pane = file?.target(panes)
    val name = file?.name.orEmpty()
    val problem = when {
        file == null || name.isBlank() || file.paused -> "No coordinator is on duty."
        pane == null -> "The coordinator pane is gone."
        name in file.publicOnly || pane.agent in file.publicOnly -> "This coordinator cannot receive private reports."
        else -> null
    }
    return ReportTarget(server, label, name, problem)
}

internal suspend fun reportMessage(kind: String, text: String, save: suspend (String) -> String): String {
    require(text.isNotBlank())
    val masked = Redact.text(text).replace(Regex("""\b[\w.+-]+@[\w.-]+(?::\d+)?\b"""), "[server redacted]")
    val version = masked.lineSequence().firstOrNull { it.startsWith("app version: ") }
        ?.substringAfter(": ")?.takeIf { it.matches(Regex("[A-Za-z0-9.+_-]{1,64}")) } ?: BuildConfig.VERSION_NAME
    val intro = "HerdrDroid $version $kind report from the phone. Please look into it."
    val message = "$intro\n$masked"
    if (LongText.plan(message) is LongText.Plan.Single) return message
    val path = save(masked)
    return "$intro\nFull report: $path\n" + masked.lineSequence().take(10).joinToString("\n")
}

/** The intent survives a locked start. The normal sealed queue owns the text and the write. */
internal class CrashDelivery(private val vm: AppViewModel) {
    private val app = vm.getApplication<Application>()
    private val prefs = app.getSharedPreferences("crash-delivery", 0)
    private val tickets = mutableStateMapOf<String, JSONObject>()
    private val known = mutableStateMapOf<String, ReportTarget>()
    private val checked = mutableMapOf<String, Any>()
    private val preparing = mutableSetOf<String>()

    init {
        for ((key, value) in prefs.all) {
            val data = runCatching { JSONObject(value as String) }.getOrNull() ?: continue
            if (key.startsWith("target:")) {
                val id = key.removePrefix("target:")
                known[id] = ReportTarget(id, "", data.optString("agent"), data.opt("problem") as? String)
            } else tickets[key] = data
        }
    }

    private fun saved(id: String, panes: List<Pane>): ReportTarget {
        val prefs = app.getSharedPreferences("cogload", 0)
        if (!prefs.contains("coordinator_server_$id") && !prefs.contains("coordinator"))
            return ReportTarget(id, "", "", "No coordinator is known.")
        val name = CogloadPrefs.coordinator(app, id)
        val pane = coordinatorTarget(panes, name)
        return when {
            pane != null -> ReportTarget(id, "", pane.coordinatorTab.ifBlank { pane.agent.orEmpty() })
            panes.isEmpty() && !name.startsWith("#") -> ReportTarget(id, "", name)
            else -> ReportTarget(id, "", "", "The coordinator pane is gone.")
        }
    }

    fun targets(): List<ReportTarget> = (listOfNotNull(vm.current) + vm.servers).distinctBy { it.id }.map { server ->
        val id = server.id
        val panes = if (id == vm.current?.id) vm.panes else vm.serverPanes[id].orEmpty()
        val file = vm.coordinatorSync.files[id]
        when {
            file != null && (panes.isNotEmpty() || vm.serverLive(id)) -> reportTarget(id, server.label, file, panes)
            known[id] != null -> known.getValue(id).copy(label = server.label)
            else -> saved(id, panes).copy(label = server.label)
        }
    }

    fun checked(id: String, panes: List<Pane>, file: CoordinatorFile?, connection: Any) {
        checked[id] = connection
        val target = if (file == null) saved(id, panes) else reportTarget(id, "", file, panes)
        if (known[id] != target) {
            known[id] = target
            prefs.edit().putString("target:$id", JSONObject().put("agent", target.agent).put("problem", target.problem).toString()).apply()
        }
        if (id != vm.current?.id && !vm.locked && !vm.lockUnknown && vm.serverLive(id) &&
            tickets.values.any { it.getString("server") == id && !it.has("sent") && !it.has("error") } &&
            vm.queued.none { it.report != null && it.serverId == id }) {
            vm.switchTo(id, null)
            return
        }
        resume()
    }

    private fun record(name: String, data: JSONObject) {
        tickets[name] = data
        prefs.edit().putString(name, data.toString()).apply()
    }

    fun request(report: PendingCrashReport, target: ReportTarget) {
        if (target.problem != null || report.name in tickets || target !in targets()) return
        record(report.name, JSONObject().put("server", target.server).put("agent", target.agent))
        if (vm.current?.id != target.server && !vm.locked && !vm.lockUnknown && vm.serverLive(target.server))
            vm.switchTo(target.server, null)
        resume()
    }

    fun status(name: String): String? {
        val data = tickets[name] ?: return null
        val agent = data.getString("agent")
        val row = vm.queued.firstOrNull { it.report == name }
        return when {
            data.has("sent") -> "Sent to $agent " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(data.getLong("sent")))
            data.has("error") -> "Could not be sent. " + data.getString("error")
            row?.mayHaveSent == true -> "Delivery uncertain. Check the chat before sending again."
            row?.note != null -> "Waiting for $agent. " + row.note
            vm.locked || vm.lockUnknown -> "Waiting for unlock."
            vm.current?.id != data.getString("server") || vm.link != Link.CONNECTED -> "Waiting for a connection to $agent."
            else -> "Waiting in the queue for $agent."
        }
    }

    fun finish(name: String, error: String? = null) {
        val old = tickets[name] ?: return
        if (old.has("sent") || error != null && old.has("error")) return
        val data = JSONObject(old.toString())
        if (error == null) data.put("sent", System.currentTimeMillis()) else data.put("error", error)
        record(name, data)
    }

    private fun ready(id: String) = vm.current?.id == id && !vm.locked && !vm.lockUnknown && vm.link == Link.CONNECTED &&
        checked[id] != null && checked[id] === vm.herdr?.connectionIdentity && vm.keptTyped.read

    private fun currentFile(id: String): CoordinatorFile? {
        vm.coordinatorSync.files[id]?.let { return it }
        val target = saved(id, vm.panes)
        if (target.problem != null) return null
        val pane = coordinatorTarget(vm.panes, CogloadPrefs.coordinator(app, id)) ?: return null
        return CoordinatorFile(target.agent, pane.id)
    }

    fun permits(row: AppViewModel.QueuedPrompt, pane: Pane): Boolean {
        val name = row.report ?: return true
        val ticket = tickets[name] ?: return false
        if (!ready(row.serverId) || ticket.has("sent") || ticket.has("error") || row.mayHaveSent) return false
        val file = currentFile(row.serverId) ?: return false
        val target = reportTarget(row.serverId, "", file, vm.panes)
        val current = file.target(vm.panes) ?: return false
        return target.problem == null && target.agent == ticket.getString("agent") &&
            current.id == pane.id && (current.status == Status.IDLE || current.status == Status.DONE)
    }

    fun resume() {
        if (tickets.isEmpty()) return
        val id = vm.current?.id ?: return
        if (!ready(id)) return
        val client = vm.herdr ?: return
        val file = currentFile(id)
        val target = reportTarget(id, "", file, vm.panes)
        for ((name, data) in tickets.toMap()) {
            if (data.has("sent") || data.has("error") || data.getString("server") != id) continue
            if (target.problem != null || data.getString("agent") != target.agent) {
                finish(name, target.problem ?: "The coordinator changed.")
                vm.queued.firstOrNull { it.report == name && !it.inFlight() }?.let { vm.leaveQueue(it.id) }
                continue
            }
            if (vm.queued.any { it.report == name } || !preparing.add(name)) continue
            vm.viewModelScope.launch {
                try {
                    val pane = file?.target(vm.panes)
                    if (pane == null) return@launch
                    val message = withContext(Dispatchers.IO) {
                        val report = CrashReport.pending(app).first { it.name == name }
                        reportMessage(report.kind, report.text) { client.uploadVerified(name, it.toByteArray()).path }
                    }
                    if (!ready(id) || vm.herdr !== client || tickets[name] !== data) return@launch
                    if (currentFile(id)?.target(vm.panes)?.id != pane.id ||
                        !vm.enqueue(pane.id, message, onServer = id, startedPane = pane, report = name))
                        finish(name, "The coordinator is no longer available.")
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (ready(id)) finish(name, "The report could not be read or saved on the server.")
                } finally {
                    preparing.remove(name)
                }
            }
        }
    }
}
