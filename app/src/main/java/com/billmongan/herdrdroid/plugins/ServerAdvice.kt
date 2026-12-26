package com.billmongan.herdrdroid.plugins

import android.os.SystemClock
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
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

internal fun adviceActive(info: JSONObject, now: Long) =
    info.opt("ok") == true && info.opt("id") == AppPlugin.ADVICE.id && info.opt("interface") == 1 &&
        info.opt("running") == true && now - info.optLong("last_round", 0) in -15L..90L

private val label = Regex("[A-Za-z0-9._-]{1,64}")

internal fun adviceSettings(mode: AdviceMode, privateNames: List<String>?, publicNames: List<String>) =
    JSONObject().put("mode", mode.key).apply {
        if (privateNames != null) {
            put("private", JSONArray(privateNames))
            if (publicNames.isNotEmpty()) put("agents", JSONArray(publicNames.distinct().sorted()))
        }
    }

internal suspend fun Herdr.adviceCall(root: String, command: String, connection: Any, body: JSONObject = JSONObject()): JSONObject {
    val result = callPlugin(root, "advice.py", command, body, connection, "recommendations", if (command == "stop") 150 else 10)
    check(result.opt("ok") == true) { "The server could not $command the recommendation service." }
    return result
}

internal class ServerAdvice(private val vm: AppViewModel) {
    private data class Check(val connection: Any, val at: Long, val info: JSONObject?, val config: String?)
    private val checks = mutableStateMapOf<String, Check>()
    private val jobs = mutableStateMapOf<String, Job>()
    private val configured = mutableMapOf<String, Long>()
    private val errors = mutableStateMapOf<String, String>()
    /** hd236 "he is looking at it": when a card asked the plugin to pull it, by server, pane and question. */
    private val pulled = mutableMapOf<String, Long>()
    /** The plugin's own open list, by server, for at most thirty seconds. */
    private val waiting = mutableMapOf<String, Pair<Long, Map<String, Map<String, String>>>>()

    private fun status(server: String) = checks[server]?.takeIf { it.connection === vm.clientFor(server)?.connectionIdentity }
    fun installed(server: String) = status(server)?.info != null
    fun running(server: String) = status(server)?.info?.opt("running") == true
    fun busy(server: String) = jobs[server]?.isActive == true
    fun active(server: String) = status(server)?.info?.let { adviceActive(it, System.currentTimeMillis() / 1000) } == true
    fun handles(server: String) = active(server) || status(server) == null && busy(server)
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
        com.billmongan.herdrdroid.diag.DiagLog.log("pull", "enter pane=$paneId q=${question.take(24)}", server)
        if (vm.locked || !vm.serverLive(server)) { com.billmongan.herdrdroid.diag.DiagLog.log("pull", "locked or not live", server); return }
        val wanted = question.norm()
        val key = "$server|$paneId|$wanted"
        val now = SystemClock.elapsedRealtime()
        if (now - (pulled[key] ?: -60_000L) < 60_000L) { com.billmongan.herdrdroid.diag.DiagLog.log("pull", "throttled", server); return }
        pulled[key] = now
        val client = vm.clientFor(server) ?: run { com.billmongan.herdrdroid.diag.DiagLog.log("pull", "no client", server); return }
        val connection = client.connectionIdentity ?: run { com.billmongan.herdrdroid.diag.DiagLog.log("pull", "no connection", server); return }
        vm.viewModelScope.launch {
            runCatching {
                val root = client.pluginInfo(AppPlugin.ADVICE.id, connection)?.takeIf { it.installed && it.enabled }?.root
                    ?: run { com.billmongan.herdrdroid.diag.DiagLog.log("pull", "no plugin root", server); return@runCatching }
                com.billmongan.herdrdroid.diag.DiagLog.log("pull", "root=$root", server)
                val id = waitingIds(server, client, connection, root)[paneId]?.get(wanted) ?: run { com.billmongan.herdrdroid.diag.DiagLog.log("pull", "no id", server); return@runCatching }
                com.billmongan.herdrdroid.diag.DiagLog.log("pull", "id=$id", server)
                client.adviceCall(root, "now", connection, JSONObject().put("id", id))
                com.billmongan.herdrdroid.diag.DiagLog.log("pull", "now ok", server)
                // The answer lands in the suggestion folder; read it again soon, without a touch.
                delay(1_500)
                vm.waiting.batch.tend()
            }.onFailure { com.billmongan.herdrdroid.diag.DiagLog.log("pull", "error ${it.javaClass.simpleName}: ${it.message}", server) }
        }
    }

    private suspend fun waitingIds(server: String, client: Herdr, connection: Any, root: String): Map<String, Map<String, String>> {
        val now = SystemClock.elapsedRealtime()
        waiting[server]?.let { (at, ids) -> if (now - at < 30_000L) return ids }
        val shell = client.pluginCommand(root, "advice.py", "waiting")
        val out = runCatching {
            client.commands?.input(shell, ByteArray(0), connection)?.out ?: client.ssh.execNow(shell, 10L, connection).out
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

    fun progress(server: String, source: String): String? {
        val info = status(server)?.info ?: return null
        val t = info.optJSONObject("times")?.optJSONArray(key(info, source)) ?: return null
        return adviceProgress(t.optLong(1), System.currentTimeMillis() / 1000)
    }

    fun asked(server: String, source: String, author: String): Boolean {
        val info = status(server)?.info ?: return false
        val names = info.optJSONObject("routes")?.optJSONArray(key(info, source)) ?: return false
        return (0 until names.length()).any { names.optString(it) == adviceHash(author) }
    }

    private fun config(server: String, probe: TmpProbeResult?, panes: List<Pane>): JSONObject {
        val names = (probe as? TmpProbeResult.Supported)?.probe?.privateAgents
        val agents = panes.filter {
            !it.isProbe && vm.paneIsPrivate(server, it, probe) == false &&
                vm.paneIsPrivate(server, it.copy(tabLabel = it.serverTabLabel ?: it.tabLabel), probe) == false
        }.mapNotNull { it.agent?.takeIf(label::matches) }
        return adviceSettings(vm.coordinatorAdvice(server), names, agents)
    }

    fun refresh(server: String, force: Boolean = false, command: String = "info") {
        if (vm.locked || !vm.serverLive(server)) return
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
            try {
                errors.remove(server)
                val plugin = client.pluginInfo(AppPlugin.ADVICE.id, connection)
                val root = plugin?.takeIf { it.installed && it.enabled }?.root ?: return@launch
                info = client.adviceCall(root, "info", connection)
                logAdvice(old?.info, info, server)
                if (command != "stop" && (force || old?.config == null || old.info?.opt("mode") != info.opt("mode") ||
                        SystemClock.elapsedRealtime() - (configured[server] ?: 0) >= 30_000)) {
                    val probe = try { client.tmpProbe(connection, vm.tmpScriptBytes(), privacyOnly = true) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                    val body = config(server, probe, vm.sessions().filter { it.server.id == server }.map { it.pane })
                    if (force || old?.config != body.toString() || info.opt("mode") != body.opt("mode"))
                        client.adviceCall(root, "config", connection, body)
                    saved = body.toString()
                    configured[server] = SystemClock.elapsedRealtime()
                } else saved = old?.config
                if (command != "info") {
                    info = client.adviceCall(root, command, connection)
                    check(info.opt("running") == (command == "start"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                errors[server] = "Could not check or change recommendations. Check the connection and try again."
            } finally {
                if (vm.clientFor(server)?.connectionIdentity === connection)
                    checks[server] = Check(connection, SystemClock.elapsedRealtime(), info, saved)
                jobs.remove(server)
            }
        }
    }
}

internal fun adviceHash(value: String) = com.billmongan.herdrdroid.herdr.sha256Hex(value.toByteArray())

internal fun adviceProgress(asked: Long, now: Long): String =
    if (asked <= 0) "Recommendation on its way"
    else "Recommendation on its way (coordinator asked ${(now - asked).coerceAtLeast(0)} s ago)"

private fun logAdvice(old: JSONObject?, info: JSONObject, server: String) {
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
        com.billmongan.herdrdroid.diag.DiagLog.log("advice", "seen=$seen asked=$asked answered=$answered", server)
    }
    if (changed && elapsed.isNotEmpty()) {
        elapsed.sort()
        fun percentile(p: Int) = elapsed[(elapsed.size * p + 99) / 100 - 1]
        com.billmongan.herdrdroid.diag.DiagLog.log("advice",
            "answered=${elapsed.size} p50=${percentile(50)}s p90=${percentile(90)}s", server)
    }
}
