package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.cogload.CoordinatorFile
import com.billmongan.herdrdroid.diag.CrashReport
import com.billmongan.herdrdroid.diag.PendingCrashReport
import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.diag.issueNumber
import java.io.File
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
    val path = save(maskReport(text))
    return reportLine(kind, path)
}

private fun reportLine(kind: String, path: String): String {
    require(path.isNotBlank() && path.none { it.isISOControl() })
    return "[FROM:herdrdroid] $kind report: $path"
}

/**
 * 2.3.6 slice 5: what one row of the Diagnostics list shows about either kind of report. [at] orders the list,
 * newest first. [saved] is the server that holds a copy. What the coordinator ticket says is read live, by [name].
 */
internal data class ReportEntry(
    val name: String, val kind: String, val at: Long, val headline: String, val text: String,
    val saved: String? = null, val issue: String? = null, val reviewId: String? = null,
)

/** The reports of both kinds on this phone, newest first. */
internal fun reportEntries(context: android.content.Context, vm: AppViewModel): List<ReportEntry> {
    val crashes = CrashReport.pending(context).map { r ->
        val lines = r.text.lines()
        val version = lines.firstOrNull { it.startsWith("app version: ") }?.substringAfter(": ")?.trim().orEmpty()
            .ifBlank { "unknown version" }
        ReportEntry(r.name, r.kind, r.file.lastModified(), version, r.text,
            issue = CrashReport.issue(r)?.let(::issueNumber))
    }
    val problems = vm.failureReports.kept().map { r ->
        ReportEntry(r.id, "problem", r.lastAt, r.agent, r.text(),
            r.path?.let { vm.servers.firstOrNull { s -> s.id == r.serverId }?.label ?: "its server" }, r.issue?.let(::issueNumber), reviewId = r.id)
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

    private fun snapshot(id: String) = File(app.noBackupFilesDir, "report-$id")

    init {
        val existing = CrashReport.pending(app).map { it.name }.toSet()
        for ((key, value) in prefs.all) {
            val data = runCatching { JSONObject(value as String) }.getOrNull() ?: continue
            if (key.startsWith("target:")) {
                val id = key.removePrefix("target:")
                known[id] = ReportTarget(id, "", data.optString("agent"), data.opt("problem") as? String)
            } else if (data.has("snapshot") || key in existing || vm.failureReports.get(key) != null) {
                if (key.startsWith("export-") && (data.has("sent") || data.has("error"))) prefs.edit().remove(key).apply()
                else tickets[key] = data
            }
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
        tickets.remove(name)?.optString("snapshot")?.takeIf { it.isNotEmpty() }?.let { snapshot(it).delete() }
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

    /** Keep the reviewed bytes, even if the original is edited or the app closes offline. */
    suspend fun submit(name: String, target: ReportTarget, file: ReviewedFile): Boolean {
        if (file.server != null && file.server != target.server) return false
        if (!canRequest(name) || target.problem != null || target !in targets()) return false
        val id = java.util.UUID.randomUUID().toString()
        val copy = snapshot(id)
        try {
            withContext(Dispatchers.IO) { copy.writeBytes(DraftSeal.seal(file.text.toByteArray())) }
            if (!canRequest(name) || target !in targets()) return false
            val ticket = JSONObject().put("server", target.server).put("label", target.label)
                .put("agent", target.agent).put("snapshot", id).put("kind", file.kind).put("pane", file.pane)
            record(name, ticket)
            if (vm.current?.id != target.server && !vm.locked && !vm.lockUnknown && vm.serverLive(target.server))
                vm.switchTo(target.server, null)
            resume()
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        } finally {
            if (tickets[name]?.optString("snapshot") != id) copy.delete()
        }
    }

    private fun allowed(ticket: JSONObject): Boolean {
        val pane = ticket.opt("pane") as? String ?: return true
        val server = ticket.getString("server")
        return vm.paneIsPrivateForReport(server, vm.paneOn(server, pane)) == false
    }

    /** How many tickets are open, so a test can tell one tap from two. */
    internal fun ticketsForTest(): Int = tickets.size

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
            !allowed(data) -> "Waiting for confirmation that this pane is public."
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
        if (data.has("snapshot")) snapshot(data.getString("snapshot")).delete()
    }

    private fun ready(id: String) = vm.current?.id == id && !vm.locked && !vm.lockUnknown && vm.link == Link.CONNECTED &&
        checked[id] != null && checked[id] === vm.herdr?.connectionIdentity && vm.keptTyped.read

    // A saved name alone says nothing about permission to receive a private report.
    private fun currentFile(id: String) = vm.coordinatorSync.files[id]?.takeIf { known[id]?.problem == null }

    fun permits(row: AppViewModel.QueuedPrompt, pane: Pane, explicit: Boolean = false): Boolean {
        val name = row.report ?: return true
        val ticket = tickets[name] ?: return false
        if (ticket.getString("server") != row.serverId || !allowed(ticket) || !ready(row.serverId) || ticket.has("sent") || ticket.has("error") || row.mayHaveSent) return false
        // A pre-upgrade problem report might carry unreviewed pane text inline.
        if (!ticket.has("snapshot") && vm.failureReports.get(name) != null && !row.text.startsWith("[FROM:herdrdroid] ")) return false
        val file = currentFile(row.serverId) ?: return false
        val target = reportTarget(row.serverId, "", file, vm.panes)
        val current = file.target(vm.panes) ?: return false
        return target.problem == null && target.agent == ticket.getString("agent") &&
            current.sameCardOccupant(pane) && (current.status == Status.IDLE || current.status == Status.DONE ||
                explicit && current.status == Status.WORKING && current.agent == "codex")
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
            if (!allowed(ticket) || !preparing.add(name)) continue
            vm.viewModelScope.launch {
                try {
                    // Old tickets have no reviewed copy. Apply the same privacy rule before uploading them.
                    val legacy = if (ticket.has("snapshot")) null else vm.failureReports.get(name)?.let { r ->
                        require(r.serverId == id)
                        PhoneReport("problem", r.text(), id, r.paneId, fromPane = true, publicAtCapture = r.open == true)
                            .preview(vm, "")
                    }
                    val message = withContext(Dispatchers.IO) {
                        if (ticket.has("snapshot")) {
                            val bytes = DraftSeal.open(snapshot(ticket.getString("snapshot")).readBytes())
                            val kind = ticket.getString("kind")
                            val path = client.uploadVerified("$kind.txt", bytes, client.connectionIdentity) {
                                tickets[name] === ticket && ready(id) && allowed(ticket)
                            }.path
                            reportLine(kind, path)
                        } else {
                            val (kind, text) = legacy?.let { it.kind to it.text } ?: checkNotNull(body(name)) { "the report is gone" }
                            reportMessage(kind, text) { client.uploadVerified(name, it.toByteArray()).path }
                        }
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
