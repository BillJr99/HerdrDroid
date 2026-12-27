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

    private fun status(server: String) = checks[server]?.takeIf { it.connection === vm.clientFor(server)?.connectionIdentity }
    fun installed(server: String) = status(server)?.info != null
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
    fun line(server: String): String = errors[server] ?: when {
        active(server) -> "Running. " + status(server)?.info?.optString("last_error").orEmpty()
        running(server) -> "Running. Waiting for a recent check."
        busy(server) -> "Checking recommendations."
        else -> "Stopped."
    }

    private fun key(info: JSONObject, source: String) = info.optJSONObject("keys")?.optString(adviceHash(source)).orEmpty()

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
