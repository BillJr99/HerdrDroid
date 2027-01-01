package com.billmongan.herdrdroid.plugins

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.recordAnswer
import com.billmongan.herdrdroid.herdr.Arrival
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.tmpProbe
import com.billmongan.herdrdroid.paneIsPrivate
import com.billmongan.herdrdroid.questions.AdviceMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Recommendations on approvals came with plugin 1.4.0; every later version has them. */
internal fun supportsPermissions(info: JSONObject): Boolean {
    val (major, minor) = Regex("""(\d{1,4})\.(\d{1,4})\.\d{1,4}""").matchEntire(info.optString("version"))?.destructured ?: return false
    return major.toInt() > 1 || major.toInt() == 1 && minor.toInt() >= 4
}

/** Automatic answers came with plugin 1.5.0; every later version has them. */
internal fun supportsAutoAnswer(info: JSONObject): Boolean {
    val (major, minor) = Regex("""(\d{1,4})\.(\d{1,4})\.\d{1,4}""").matchEntire(info.optString("version"))?.destructured ?: return false
    return major.toInt() > 1 || major.toInt() == 1 && minor.toInt() >= 5
}

/** Worker-side permission notices and named reasons came with plugin 1.7.0. */
internal fun supportsWorkerPermissions(info: JSONObject): Boolean {
    val (major, minor) = Regex("""(\d{1,4})\.(\d{1,4})\.\d{1,4}""").matchEntire(info.optString("version"))?.destructured ?: return false
    return major.toInt() > 1 || major.toInt() == 1 && minor.toInt() >= 7
}

internal fun adviceActive(info: JSONObject, now: Long) =
    info.opt("ok") == true && info.opt("id") == AppPlugin.ADVICE.id && info.opt("interface") == 1 &&
        info.opt("running") == true && now - info.optLong("last_round", 0) in -15L..90L

private val label = Regex("[A-Za-z0-9._-]{1,64}")

internal fun adviceSettings(mode: AdviceMode, privateNames: List<String>?, publicNames: List<String>,
                            autoQuestions: Boolean = false, autoApprovals: Boolean = false, minutes: Int = 10) =
    JSONObject().put("mode", mode.key).apply {
        if (privateNames != null) {
            put("private", JSONArray(privateNames))
            if (publicNames.isNotEmpty()) put("agents", JSONArray(publicNames.distinct().sorted()))
        }
        // Off stays out so an old worker never sees an unknown key.
        if (autoQuestions || autoApprovals) put("auto_minutes", minutes.coerceIn(1, 1440))
        if (autoQuestions) put("auto_answer_questions", true)
        if (autoApprovals) put("auto_answer_approvals", true)
    }

internal suspend fun Herdr.adviceCall(root: String, command: String, connection: Any, body: JSONObject = JSONObject()): JSONObject {
    val result = callPlugin(root, "advice.py", command, body, connection, "recommendations", if (command == "stop") 150 else 10)
    check(result.opt("ok") == true) { "The server could not $command the recommendation service." }
    return result
}

internal const val AUTO_QUESTIONS = "auto_answer_questions"
internal const val AUTO_APPROVALS = "auto_answer_approvals"
internal const val AUTO_MINUTES = "auto_minutes"

/** Only send the fields explicitly changed here, even after reconnecting. */
internal fun automaticPatch(body: JSONObject, changes: Set<String>, minutes: Int): JSONObject {
    body.put("preserve_auto", true)
    for (key in listOf(AUTO_QUESTIONS, AUTO_APPROVALS)) {
        if (key in changes) body.put(key, body.optBoolean(key)) else body.remove(key)
    }
    if (AUTO_MINUTES in changes) body.put(AUTO_MINUTES, minutes) else body.remove(AUTO_MINUTES)
    return body
}

internal fun confirmedAutomatic(body: JSONObject, info: JSONObject, key: String): Boolean =
    body.has(key) && body.opt(key) == info.opt(key)

internal class ServerAdvice(private val vm: AppViewModel) {
    /** 2.3.10: hd238-auto-answer. Both toggles start off on every server. */
    var autoAnswerQuestions by mutableStateOf(vm.prefs.autoAnswerQuestions)
        private set

    var autoAnswerApprovals by mutableStateOf(vm.prefs.autoAnswerApprovals)
        private set

    fun changeAutoAnswerQuestions(server: String, on: Boolean) {
        autoAnswerQuestions = if (on) autoAnswerQuestions + server else autoAnswerQuestions - server
        vm.prefs.autoAnswerQuestions = autoAnswerQuestions
        change(server, AUTO_QUESTIONS)
    }

    fun changeAutoAnswerApprovals(server: String, on: Boolean) {
        autoAnswerApprovals = if (on) autoAnswerApprovals + server else autoAnswerApprovals - server
        vm.prefs.autoAnswerApprovals = autoAnswerApprovals
        change(server, AUTO_APPROVALS)
    }

    private data class Check(val connection: Any, val at: Long, val info: JSONObject?, val config: String?)
    private val checks = mutableStateMapOf<String, Check>()
    private val jobs = mutableStateMapOf<String, Job>()
    private val privacy = mutableStateMapOf<String, Pair<Any, TmpProbeResult?>>()
    private val privacyAt = mutableMapOf<String, Long>()
    private val privacyJobs = mutableMapOf<String, Job>()

    fun probe(server: String) = privacy[server]?.takeIf {
        it.first === vm.clientFor(server)?.connectionIdentity
    }?.second

    suspend fun readPrivacy(server: String, client: Herdr, connection: Any): TmpProbeResult? {
        val result = try { client.tmpProbe(connection, vm.tmpScriptBytes(), privacyOnly = true) }
        catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        if (client.connectionIdentity !== connection) return null
        privacy[server] = connection to result
        privacyAt[server] = SystemClock.elapsedRealtime()
        return result
    }

    /** Reads the private panes in the background when the last read is older than thirty seconds: another phone can change them. */
    fun refreshPrivacy(server: String, client: Herdr, connection: Any) {
        val recent = SystemClock.elapsedRealtime() - (privacyAt[server] ?: Long.MIN_VALUE / 2) < 30_000
        if (privacyJobs[server]?.isActive == true || probe(server) != null && recent) return
        privacyJobs[server] = vm.viewModelScope.launch { readPrivacy(server, client, connection) }
    }

    private val configured = mutableMapOf<String, Long>()
    private val errors = mutableStateMapOf<String, String>()
    /** hd236 "he is looking at it": when a card asked the plugin to pull it, by server, pane and question. */
    private val pulled = mutableMapOf<String, Long>()
    /** The plugin's own open list, by server, for at most thirty seconds. */
    private val waiting = mutableMapOf<String, Pair<Long, Map<String, Map<String, String>>>>()

    private fun status(server: String) = checks[server]?.takeIf { it.connection === vm.clientFor(server)?.connectionIdentity }
    fun installed(server: String) = status(server)?.info != null
    // Only 1.4 distinguishes a permission occurrence from a text-only question.
    fun permissions(server: String): Boolean {
        val check = status(server) ?: return false
        return server !in errors && (check.info == null || supportsPermissions(check.info))
    }
    /** The installed plugin was read and is older than recommendations on approvals. */
    fun outdated(server: String) = status(server)?.info?.let { !supportsPermissions(it) } == true
    /** The installed plugin was read and handles permission dialogs itself (1.7.0+). */
    fun workerPermissions(server: String): Boolean {
        val check = status(server) ?: return false
        return server !in errors && check.info?.let(::supportsWorkerPermissions) == true
    }

    /** True when the active worker already tracks this pane+question so the phone will not send a second notice. */
    fun hasKey(server: String, source: String): Boolean {
        val info = status(server)?.info ?: return false
        return info.optJSONObject("keys")?.has(adviceHash(source)) == true
    }

    /** The installed plugin was read and takes the automatic-answer settings. Unknown until read, like permissions. */
    fun autoAnswerSupported(server: String): Boolean {
        val check = status(server) ?: return false
        return server !in errors && check.info?.let(::supportsAutoAnswer) == true
    }
    fun running(server: String) = status(server)?.info?.opt("running") == true
    fun busy(server: String) = jobs[server]?.isActive == true
    fun problem(server: String): String? = errors[server] ?: status(server)?.info?.takeIf {
        it.opt("running") != true
    }?.let { info ->
        info.optString("last_error").takeIf { it.isNotBlank() } ?: when (info.optString("stopped_by")) {
            "command" -> "A command stopped the worker."
            "switch" -> "The plugin switch stopped the worker."
            "remove" -> "Removing the plugin stopped the worker."
            else -> null
        }
    }
    fun active(server: String) = status(server)?.info?.let { adviceActive(it, System.currentTimeMillis() / 1000) } == true
    fun handles(server: String) = active(server) || status(server) == null && busy(server)
    /** Give the scanner several rounds. Only take over a card missing from a newer inventory. */
    fun missed(server: String, source: String, since: Long?): Boolean {
        val check = status(server) ?: return false
        if (since == null || check.at - since < 30_000L || !active(server) || server in errors ||
            vm.coordinatorAdvice(server) != AdviceMode.ALWAYS) return false
        val keys = check.info?.optJSONObject("keys") ?: return false
        val hash = adviceHash(source)
        if (!keys.has(hash)) return true
        val id = keys.optString(hash)
        val times = check.info.optJSONObject("times")?.optJSONArray(id) ?: return false
        return check.at - since >= 60_000L && times.optLong(1, -1) == 0L && times.optLong(2, -1) == 0L &&
            check.info.optJSONObject("chat_only")?.has(id) != true
    }

    fun line(server: String): String = errors[server] ?: when {
        active(server) -> "Running. " + status(server)?.info?.optString("last_error").orEmpty()
        running(server) -> "Running. Waiting for a recent check."
        busy(server) -> "Checking recommendations."
        else -> "Stopped."
    }

    private fun key(info: JSONObject, source: String) = info.optJSONObject("keys")?.optString(adviceHash(source)).orEmpty()

    /**
     * hd236 "he is looking at it": a card with no recommendation yet tells the running plugin to ask
     * at once. Once per card a minute, in the background; an older plugin has no `now` and its refusal
     * is ignored. The plugin knows a question by its own id, so its `waiting` list supplies it.
     */
    fun pull(server: String, paneId: String, question: String) {
        val now = SystemClock.elapsedRealtime()
        pulled.entries.removeAll { now - it.value >= 60_000 }
        if (vm.locked || !vm.serverLive(server)) return
        val wanted = question.norm()
        val key = "$server|$paneId|$wanted"
        if (now - (pulled[key] ?: -60_000L) < 60_000L) return
        pulled[key] = now
        val client = vm.clientFor(server) ?: return
        val connection = client.connectionIdentity ?: return
        vm.viewModelScope.launch {
            runCatching {
                val root = client.pluginInfo(AppPlugin.ADVICE.id, connection)?.takeIf { it.installed && it.enabled }?.root
                    ?: return@runCatching
                val id = waitingIds(server, client, connection, root)[paneId]?.get(wanted) ?: return@runCatching
                client.adviceCall(root, "now", connection, JSONObject().put("id", id))
                // The answer lands in the suggestion folder; read it again soon, without a touch.
                delay(1_500)
                vm.waiting.batch.tend()
            }
        }
    }

    private suspend fun waitingIds(server: String, client: Herdr, connection: Any, root: String): Map<String, Map<String, String>> {
        val now = SystemClock.elapsedRealtime()
        waiting[server]?.let { (at, ids) -> if (now - at < 30_000L) return ids }
        val shell = client.pluginCommand(root, "advice.py", "waiting")
        val out = runCatching {
            client.commands?.input(shell, JSONObject().toString().toByteArray(Charsets.UTF_8), connection)?.out
                ?: client.ssh.execNow(shell, 10L, connection).out
        }.getOrNull().orEmpty()
        val ids = mutableMapOf<String, MutableMap<String, String>>()
        var fence = false
        for (line in out.lines()) {
            val t = line.trim()
            when {
                t.startsWith("```") -> if (fence) break else fence = true
                fence && t.startsWith("{") -> {
                    val o = runCatching { JSONObject(t) }.getOrNull() ?: continue
                    val id = o.optString("id").takeIf { it.startsWith("P-") } ?: continue
                    val q = o.optString("question").takeIf { it.isNotBlank() } ?: continue
                    val pane = o.optString("pane")
                    ids.getOrPut(pane) { mutableMapOf() }[q.norm()] = id
                }
            }
        }
        val done = ids.mapValues { (_, v) -> v.toMap() }
        waiting[server] = now to done
        return done
    }

    private fun String.norm() = trim().replace(Regex("""[\s\p{Z}]+"""), " ")

    fun observed(server: String, pane: Pane, digest: String): Long? {
        val terminal = pane.terminalId ?: return null
        val seq = pane.stateChangeSeq ?: return null
        if (!active(server)) return null
        val row = status(server)?.info?.optJSONObject("dialogs")?.optJSONArray(adviceHash(pane.id)) ?: return null
        if (row.optString(0) != adviceHash("$terminal:$seq") || row.optString(1) != digest) return null
        return row.optLong(2).takeIf { it > 0 }
    }

    fun askAgain(server: String, source: String) {
        val info = status(server)?.info ?: return
        val id = key(info, source)
        val sent = info.optJSONObject("chat_only")?.optLong(id) ?: return
        if (sent <= 0 || vm.locked || !active(server) || !vm.coordinatorAdviceEnabled(server)) return
        val client = vm.clientFor(server) ?: return
        val connection = client.connectionIdentity ?: return
        vm.viewModelScope.launch {
            runCatching {
                val root = client.pluginInfo(AppPlugin.ADVICE.id, connection)?.takeIf { it.installed && it.enabled }?.root
                    ?: return@runCatching
                if (!vm.locked && vm.coordinatorAdviceEnabled(server) && status(server)?.info === info)
                    client.adviceCall(root, "now", connection, JSONObject().put("again", id).put("sent", sent))
            }
        }
    }

    fun progress(server: String, source: String): String? {
        val info = status(server)?.info ?: return null
        val id = key(info, source)
        if (info.optJSONObject("chat_only")?.has(id) == true) return com.billmongan.herdrdroid.questions.ADVICE_CHAT_ONLY
        val code = info.optJSONObject("reasons")?.optString(id).orEmpty()
        if (code.isNotBlank() && !code.startsWith("sent ")) return adviceReasonLine(code)
        val t = info.optJSONObject("times")?.optJSONArray(id) ?: return null
        val askedBy = info.optJSONObject("asked_by")?.optString(id).orEmpty()
        return adviceProgress(t.optLong(1), System.currentTimeMillis() / 1000, askedBy)
    }

    /** hd-advice-coverage-1231: named reason for a skipped, rejected, or waiting item (never the question's words). */
    fun reason(server: String, source: String, paneId: String? = null): String? {
        val info = status(server)?.info ?: return null
        val reasons = info.optJSONObject("reasons") ?: return null
        val id = if (source.isNotBlank()) key(info, source) else ""
        val code = (if (id.isNotBlank()) reasons.optString(id) else "")
            .ifBlank { if (!paneId.isNullOrBlank()) reasons.optString(adviceHash(paneId)) else "" }
        if (code.isBlank() || code.startsWith("sent ")) return null
        return adviceReasonLine(code)
    }

    /** hd-waiting-speed-1231: the plugin says when no coordinator could take the notice, and for how long. */
    fun stalled(server: String, source: String): String? {
        val info = status(server)?.info ?: return null
        val row = info.optJSONObject("stalled")?.optJSONObject(key(info, source)) ?: return null
        return stalledLine(row, System.currentTimeMillis() / 1000)
    }

    fun asked(server: String, source: String, author: String): Boolean {
        val info = status(server)?.info ?: return false
        val names = info.optJSONObject("routes")?.optJSONArray(key(info, source)) ?: return false
        return (0 until names.length()).any { names.optString(it) == adviceHash(author) }
    }

    data class PrivatePanes(val names: List<String>, val panes: List<String>, val unreadable: String?)

    private val privateReads = mutableMapOf<String, Any>()

    fun readOnThisConnection(server: String) = privateReads[server]?.let {
        it === vm.clientFor(server)?.connectionIdentity
    } == true

    suspend fun privatePanes(server: String, change: JSONObject? = null): PrivatePanes? {
        val client = vm.clientFor(server) ?: return null
        val connection = client.connectionIdentity ?: return null
        return try {
            val root = client.pluginInfo(AppPlugin.ADVICE.id, connection)?.takeIf { it.installed && it.enabled }?.root ?: return null
            val command = if (change == null) "private-get" else "private-set"
            val out = client.adviceCall(root, command, connection, change ?: JSONObject())
            if (client.connectionIdentity !== connection || out.optString("error").isNotBlank()) return null
            fun strings(key: String): List<String> {
                val values = out.getJSONArray(key)
                return List(values.length()) { requireNotNull((values.opt(it) as? String)?.takeIf(String::isNotBlank)) }
            }
            PrivatePanes(strings("names"), strings("panes"), null).also { privateReads[server] = connection }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private val pendingAuto = mutableStateMapOf<String, Set<String>>()

    private fun changes(server: String) = pendingAuto[server] ?: vm.prefs.autoIds(server, "settings")

    private fun saveChanges(server: String, fields: Set<String>) {
        pendingAuto[server] = fields
        vm.prefs.saveAutoIds(server, "settings", fields)
    }

    fun change(server: String, field: String) {
        saveChanges(server, changes(server) + field)
        refresh(server, true)
    }

    fun effective(server: String, key: String, local: Boolean): Boolean =
        if (key in changes(server)) local else checks[server]?.info?.opt(key) as? Boolean ?: local

    fun minutes(server: String): Int =
        if (AUTO_MINUTES in changes(server)) vm.prefs.autoMinutes(server)
        else checks[server]?.info?.optInt(AUTO_MINUTES, vm.prefs.autoMinutes(server)) ?: vm.prefs.autoMinutes(server)

    fun awaitingConfirmation(server: String) = changes(server).isNotEmpty()

    private fun automatic(e: QuestionEntry): JSONObject? {
        val server = e.source.serverId
        val prompt = e.prompt ?: return null
        val row = checks[server]?.info?.optJSONObject("automatic")?.optJSONObject(e.source.pane.id) ?: return null
        return row.takeIf {
            it.optString("question").norm() == prompt.question.norm() &&
                it.optString("id").matches(Regex("[0-9a-f]{64}")) &&
                it.optString("answer") in prompt.choices.map { c -> c.label }
        }
    }

    fun countdown(e: QuestionEntry): String? {
        val row = automatic(e) ?: return null
        val server = e.source.serverId
        val check = checks[server] ?: return null
        if (row.optString("id") in vm.prefs.autoIds(server, "hold"))
            return "Keep waiting is pending until the server confirms."
        if (!vm.serverLive(server)) return "Offline. The server may still answer automatically."
        val seconds = (row.optLong("remaining") - (SystemClock.elapsedRealtime() - check.at) / 1000).coerceAtLeast(0)
        return "Automatic answer in ${seconds / 60}m ${seconds % 60}s: ${row.optString("answer")}"
    }

    fun keepWaiting(e: QuestionEntry) {
        val server = e.source.serverId
        val id = automatic(e)?.optString("id") ?: return
        vm.prefs.saveAutoIds(server, "hold", vm.prefs.autoIds(server, "hold") + id)
        refresh(server, true)
    }

    private fun mergeHistory(server: String, info: JSONObject) {
        val events = info.optJSONArray("auto_history") ?: return
        val seen = vm.prefs.autoIds(server, "history").toMutableSet()
        val live = mutableSetOf<String>()
        for (i in 0 until events.length()) {
            val event = events.optJSONObject(i) ?: continue
            val id = event.optString("id")
            if (!id.matches(Regex("[0-9a-f]{64}"))) continue
            live.add(id)
            if (!seen.add(id)) continue
            vm.recordAnswer(server, event.optString("agent"), event.optString("question"),
                "Answered automatically: " + event.optString("answer"),
                if (event.optBoolean("cleared")) Arrival.ARRIVED else Arrival.UNCONFIRMED,
                at = event.optLong("at") * 1000)
        }
        if (live != vm.prefs.autoIds(server, "history")) vm.prefs.saveAutoIds(server, "history", live)
    }

    private fun config(server: String, probe: TmpProbeResult?, panes: List<Pane>): JSONObject {
        val names = (probe as? TmpProbeResult.Supported)?.probe?.privateAgents
        val agents = panes.filter {
            !it.isProbe && vm.paneIsPrivate(server, it, probe) == false &&
                vm.paneIsPrivate(server, it.copy(tabLabel = it.serverTabLabel ?: it.tabLabel), probe) == false
        }.mapNotNull { it.agent?.takeIf(label::matches) }
        return adviceSettings(vm.coordinatorAdvice(server), names, agents,
            autoQuestions = server in autoAnswerQuestions, autoApprovals = server in autoAnswerApprovals, minutes = vm.prefs.autoMinutes(server))
    }

    fun refresh(server: String, force: Boolean = false, command: String = "info") {
        if (vm.locked || !vm.serverLive(server)) return
        if (!force && vm.pluginChecks.work(server, AppPlugin.ADVICE)?.running == true) return
        val client = vm.clientFor(server) ?: return
        val connection = client.connectionIdentity ?: return
        val old = status(server)
        if (!force && (busy(server) || old != null && SystemClock.elapsedRealtime() - old.at < (if (old.info != null && vm.coordinatorAdvice(server) == AdviceMode.ALWAYS) 4_000L else 30_000L))) return
        if (busy(server)) {
            if (force) {
                jobs[server]?.invokeOnCompletion { vm.viewModelScope.launch { refresh(server, true, command) } }
            }
            return
        }
        jobs[server] = vm.viewModelScope.launch {
            var info: JSONObject? = null
            var saved: String? = null
            var starting = false
            try {
                errors.remove(server)
                val plugin = client.pluginInfo(AppPlugin.ADVICE.id, connection)
                // The switch stopped it here or on another phone. There is no worker to check and nothing to
                // refresh, so never leave a "Can't check" beside the Off switch.
                if (plugin != null && plugin.installed && !plugin.enabled) {
                    errors.remove(server)
                    return@launch
                }
                if (plugin == null || !plugin.installed || plugin.root == null) {
                    if (vm.pluginChecks.state(server, AppPlugin.ADVICE) is PluginState.Installed &&
                        !vm.pluginChecks.off(server, AppPlugin.ADVICE)) errors[server] = "Can't check. Refresh the plugin list."
                    return@launch
                }
                val root = plugin.root
                info = client.adviceCall(root, "info", connection)
                logAdvice(old?.info, info, server)
                if (supportsAutoAnswer(info)) {
                    mergeHistory(server, info)
                    for (id in vm.prefs.autoIds(server, "hold")) {
                        client.adviceCall(root, "keep-waiting", connection, JSONObject().put("id", id))
                        vm.prefs.saveAutoIds(server, "hold", vm.prefs.autoIds(server, "hold") - id)
                    }
                }
                if (command != "stop" && (force || awaitingConfirmation(server) || old?.config == null || old.info?.opt("mode") != info.opt("mode") ||
                        SystemClock.elapsedRealtime() - (configured[server] ?: 0) >= 30_000)) {
                    val probe = readPrivacy(server, client, connection)
                    val body = config(server, probe, vm.sessions().filter { it.server.id == server }.map { it.pane })
                    val fields = changes(server)
                    if (supportsAutoAnswer(info)) automaticPatch(body, fields, vm.prefs.autoMinutes(server))
                    if (force || fields.isNotEmpty() || old?.config != body.toString() || info.opt("mode") != body.opt("mode")) {
                        client.adviceCall(root, "config", connection, body)
                        if (fields.isNotEmpty() && supportsAutoAnswer(info)) {
                            val verified = client.adviceCall(root, "info", connection)
                            val latest = config(server, probe, emptyList())
                            automaticPatch(latest, changes(server), vm.prefs.autoMinutes(server))
                            val confirmed = fields.filter { confirmedAutomatic(body, verified, it) && confirmedAutomatic(body, latest, it) }
                            if (client.connectionIdentity === connection) saveChanges(server, changes(server) - confirmed.toSet())
                            info = verified
                        }
                    }
                    saved = body.toString()
                    configured[server] = SystemClock.elapsedRealtime()
                } else saved = old?.config
                val action = if (command == "info" && info.opt("running") == false) "start" else command
                if (action != "info") {
                    // A second phone can turn it off while configuration is in flight.
                    if (action == "start" && client.pluginInfo(AppPlugin.ADVICE.id, connection)?.takeIf {
                            it.installed && it.enabled && it.root == root
                        } == null) {
                        errors[server] = "Can't check. Refresh the plugin list."
                        return@launch
                    }
                    starting = action == "start"
                    info = client.adviceCall(root, action, connection)
                    if (action == "start" && info.opt("running") != true)
                        errors[server] = info.optString("last_error").ifBlank { "The worker did not start." }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A switch that arrived mid-check outranks the failure: the plugin is off now.
                if (!vm.pluginChecks.off(server, AppPlugin.ADVICE))
                    errors[server] = if (starting) "The start command failed."
                    else "Can't check. Check the connection and try again."
            } finally {
                if (vm.clientFor(server)?.connectionIdentity === connection)
                    checks[server] = Check(connection, SystemClock.elapsedRealtime(), info, saved)
                jobs.remove(server)
            }
        }
    }
}

internal fun adviceHash(value: String) = com.billmongan.herdrdroid.herdr.sha256Hex(value.toByteArray())

internal fun adviceProgress(asked: Long, now: Long, askedBy: String = ""): String {
    if (asked <= 0) return com.billmongan.herdrdroid.questions.ADVICE_SOON
    val who = askedBy.takeIf { it.isNotBlank() } ?: "coordinator"
    return "Recommendation on its way ($who asked ${(now - asked).coerceAtLeast(0)} s ago)"
}

/** hd-advice-coverage-1231: plain-English card note for each fixed plugin reason code. */
internal fun adviceReasonLine(code: String): String = when {
    code == "private pane" -> com.billmongan.herdrdroid.questions.ADVICE_PRIVATE
    code == "secret in the text" -> "Not sent to the coordinator: the text looks private or secret."
    code == "too long" -> "Not sent to the coordinator: the question is too long."
    code == "no options" -> "Not sent to the coordinator: no choices are in view."
    code == "cut" -> "Not sent to the coordinator: part of the prompt is cut off."
    code == "waiting for coordinator" -> "Waiting for an eligible coordinator."
    code == "dialog changed" -> "Waiting: the prompt changed on screen."
    code == "covered by approval request" -> "Covered by the open approval request."
    code == "file rejected (too long reason)" -> "The coordinator's recommendation reason was too long; asked to shorten it."
    code == "file rejected (wrong digest)" -> "The coordinator's recommendation did not match this prompt; asked to fix it."
    code == "file rejected (wrong option)" -> "The coordinator's recommendation did not match a valid choice; asked to fix it."
    code == "file rejected (wrong version)" -> "The coordinator's recommendation used the wrong format; asked to fix it."
    code.startsWith("file rejected") -> "The coordinator's recommendation file was rejected; asked to fix it."
    code.startsWith("sent ") -> "Recommendation on its way (coordinator $code)"
    else -> "Not sent to the coordinator: $code."
}

/** hd-waiting-speed-1231: the stall row is the plugin's own reason and elapsed seconds, never the item's text. */
internal fun stalledLine(row: JSONObject, now: Long): String {
    val seconds = (now - row.optLong("since", 0)).coerceAtLeast(0)
    val pane = row.optString("pane").takeIf { it.isNotBlank() } ?: "coordinator"
    return when (row.optString("reason")) {
        "menu" -> "The $pane is in its own menu ($seconds s)."
        "busy" -> "The $pane is busy ($seconds s)."
        else -> "No coordinator can take this yet ($seconds s)."
    }
}

private fun logAdvice(old: JSONObject?, info: JSONObject, server: String) {
    val counts = info.optJSONObject("counts")
    if (counts != null && (counts.toString() != old?.optJSONObject("counts")?.toString() ||
            info.optString("list_error") != old?.optString("list_error"))) {
        val fields = listOf("working", "phone_permissions", "blocked_unread", "excluded", "invalid_rows", "no_queue",
            "list_failed", "messaging", "unresolved", "invalid_name", "excluded_source", "excluded_request")
        com.billmongan.herdrdroid.diag.DiagLog.log("advice", "server list_error=${info.optString("list_error").isNotEmpty()} " + fields.joinToString(" ") { "$it=${counts.optInt(it)}" }, server)
    }
    val times = info.optJSONObject("times") ?: return
    val previous = old?.optJSONObject("times")
    val elapsed = mutableListOf<Long>()
    var changed = false
    for (key in times.keys()) {
        val t = times.optJSONArray(key) ?: continue
        val seen = t.optLong(0)
        val asked = t.optLong(1)
        val answered = t.optLong(2)
        if (answered >= seen && seen > 0) elapsed += answered - seen
        if (previous?.optJSONArray(key)?.toString() == t.toString()) continue
        changed = true
        com.billmongan.herdrdroid.diag.DiagLog.log("advice", "server seen=$seen asked=$asked answered=$answered", server)
    }
    if (changed && elapsed.isNotEmpty()) {
        elapsed.sort()
        fun percentile(p: Int) = elapsed[(elapsed.size * p + 99) / 100 - 1]
        com.billmongan.herdrdroid.diag.DiagLog.log("advice",
            "answered=${elapsed.size} p50=${percentile(50)}s p90=${percentile(90)}s", server)
    }
}
