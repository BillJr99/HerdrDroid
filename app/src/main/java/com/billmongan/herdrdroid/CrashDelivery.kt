package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.cogload.CoordinatorFile
import com.billmongan.herdrdroid.diag.CrashReport
import com.billmongan.herdrdroid.diag.PendingCrashReport
import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.diag.issueNumber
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
    // A crash file says "app version: 2.3.5"; a problem report says "App: HerdrDroid 2.3.5".
    val version = masked.lineSequence().mapNotNull { row ->
        Regex("""(?:app version:|App: HerdrDroid )([A-Za-z0-9.+_-]{1,64})""").find(row)?.groupValues?.get(1)
    }.firstOrNull() ?: BuildConfig.VERSION_NAME
    val intro = "HerdrDroid $version $kind report from the phone. Please look into it."
    val message = "$intro\n$masked"
    if (LongText.plan(message) is LongText.Plan.Single) return message
    val path = save(masked)
    return "$intro\nFull report: $path\n" + masked.lineSequence().take(10).joinToString("\n")
}

/**
 * 2.3.6 slice 5: what one row of the Diagnostics list shows about either kind of report. [at] orders the list,
 * newest first. [state] is what the coordinator ticket says, or null when none was asked for.
 */
internal data class ReportEntry(
    val name: String, val kind: String, val at: Long, val headline: String, val detail: String, val text: String,
    val state: String?, val issue: String? = null, val reviewId: String? = null,
)

/** The reports of both kinds on this phone, newest first. */
internal fun reportEntries(context: android.content.Context, vm: AppViewModel): List<ReportEntry> {
    val crashes = CrashReport.pending(context).map { r ->
        val lines = r.text.lines()
        val version = lines.firstOrNull { it.startsWith("app version: ") }?.substringAfter(": ")?.trim().orEmpty()
            .ifBlank { "unknown version" }
        ReportEntry(r.name, r.kind, r.file.lastModified(), version,
            lines.dropWhile { it.isNotBlank() }.firstOrNull { it.isNotBlank() }.orEmpty().trim(),
            r.text, vm.crashDelivery.status(r.name), CrashReport.issue(r)?.let(::issueNumber))
    }
    val problems = vm.failureReports.kept().map { r ->
        ReportEntry(r.id, "problem", r.lastAt, r.agent,
            r.lines.firstOrNull { it.isNotBlank() }?.trim().orEmpty().ifBlank { r.title }, r.text(),
            vm.crashDelivery.status(r.id), r.issue?.let(::issueNumber), reviewId = r.id)
    }
    return (crashes + problems).sortedByDescending { it.at }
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
        val existing = CrashReport.pending(app).map { it.name }.toSet()
        for ((key, value) in prefs.all) {
            val data = runCatching { JSONObject(value as String) }.getOrNull() ?: continue
            if (key.startsWith("target:")) {
                val id = key.removePrefix("target:")
                known[id] = ReportTarget(id, "", data.optString("agent"), data.opt("problem") as? String)
            } else if (key in existing || vm.failureReports.get(key) != null) tickets[key] = data
            else prefs.edit().remove(key).apply()
        }
    }

    /** The kind and text a ticket sends, or null when its report is gone. */
    internal fun body(name: String): Pair<String, String>? = when {
        name.startsWith("crash-") || name.startsWith("freeze-") ->
            CrashReport.pending(app).firstOrNull { it.name == name }?.let { it.kind to it.text }
        // A kept report holds what the review showed: lines taken out stayed out, the sentence went along.
        else -> vm.failureReports.get(name)?.let { "problem" to Redact.text(it.text()) }
    }

    fun forget(name: String) {
        tickets.remove(name)
        prefs.edit().remove(name).apply()
        vm.queued.firstOrNull { it.report == name && !it.leaving && !it.inFlight() }?.let { vm.leaveQueue(it.id) }
    }

    fun canRequest(name: String) = tickets[name]?.has("error") != false &&
        vm.queued.none { it.report == name && (it.leaving || it.inFlight() || it.mayHaveSent) }

    private fun unknown(id: String) = ReportTarget(id, "", "", "Cannot verify who may receive private reports.")

    fun targets(): List<ReportTarget> = (listOfNotNull(vm.current) + vm.servers).distinctBy { it.id }.map { server ->
        val id = server.id
        val panes = if (id == vm.current?.id) vm.panes else vm.serverPanes[id].orEmpty()
        val file = vm.coordinatorSync.files[id]
        when {
            file != null && (panes.isNotEmpty() || vm.serverLive(id)) -> reportTarget(id, server.label, file, panes)
            known[id] != null -> known.getValue(id).copy(label = server.label)
            else -> unknown(id).copy(label = server.label)
        }
    }

    fun checked(id: String, panes: List<Pane>, file: CoordinatorFile?, connection: Any) {
        checked[id] = connection
        val target = if (file == null) unknown(id) else reportTarget(id, "", file, panes)
        if (known[id] != target) {
            known[id] = target
            prefs.edit().putString("target:$id", JSONObject().put("agent", target.agent).put("problem", target.problem).toString()).apply()
        }
        resume()
    }

    private fun record(name: String, data: JSONObject) {
        tickets[name] = data
        prefs.edit().putString(name, data.toString()).apply()
    }

    fun request(report: PendingCrashReport, target: ReportTarget) = request(report.name, target)

    /** 2.3.6 slice 5: the same delivery for a kept problem report. Nothing is sent until [resume]. */
    fun request(name: String, target: ReportTarget) {
        if (body(name) == null) return
        if (target.problem != null || !canRequest(name) || target !in targets()) return
        record(name, JSONObject().put("server", target.server).put("label", target.label).put("agent", target.agent))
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
            vm.current?.id != data.getString("server") -> "Waiting. It is sent when you open ${data.optString("label", data.getString("server"))}."
            known[data.getString("server")]?.problem != null -> "Waiting. " + known[data.getString("server")]?.problem
            data.has("changed") -> "Goes to $agent now."
            row?.note != null -> "Waiting for $agent. " + row.note
            vm.locked || vm.lockUnknown -> "Waiting for unlock."
            vm.link != Link.CONNECTED -> "Waiting for a connection to $agent."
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

    // A saved name alone says nothing about permission to receive a private report.
    private fun currentFile(id: String) = vm.coordinatorSync.files[id]?.takeIf { known[id]?.problem == null }

    fun permits(row: AppViewModel.QueuedPrompt, pane: Pane): Boolean {
        val name = row.report ?: return true
        val ticket = tickets[name] ?: return false
        if (!ready(row.serverId) || ticket.has("sent") || ticket.has("error") || row.mayHaveSent) return false
        val file = currentFile(row.serverId) ?: return false
        val target = reportTarget(row.serverId, "", file, vm.panes)
        val current = file.target(vm.panes) ?: return false
        return target.problem == null && target.agent == ticket.getString("agent") &&
            current.sameCardOccupant(pane) && (current.status == Status.IDLE || current.status == Status.DONE)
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
            val row = vm.queued.firstOrNull { it.report == name }
            if (row != null && (row.leaving || row.inFlight() || row.mayHaveSent)) continue
            if (target.problem != null) continue
            val pane = file?.target(vm.panes) ?: continue
            val ticket = if (data.getString("agent") == target.agent) data else
                JSONObject(data.toString()).put("agent", target.agent).put("changed", true).also { record(name, it) }
            if (row != null) {
                if (row.occupant?.sameCardOccupant(pane) != true) vm.updateQueued(row.id) {
                    it.copy(paneId = pane.id, writtenFor = pane, occupant = pane, agentAway = false, note = null)
                }
                continue
            }
            if (!preparing.add(name)) continue
            vm.viewModelScope.launch {
                try {
                    val message = withContext(Dispatchers.IO) {
                        val (kind, text) = checkNotNull(body(name)) { "the report is gone" }
                        reportMessage(kind, text) { client.uploadVerified(name, it.toByteArray()).path }
                    }
                    if (!ready(id) || vm.herdr !== client || tickets[name] !== ticket) return@launch
                    val latest = currentFile(id)
                    if (latest?.target(vm.panes)?.sameCardOccupant(pane) != true ||
                        reportTarget(id, "", latest, vm.panes) != target) return@launch
                    if (!vm.enqueue(pane.id, message, onServer = id, startedPane = pane, report = name))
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
