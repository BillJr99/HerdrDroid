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
    private val errors = mutableStateMapOf<String, String>()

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
        if (!force && (busy(server) || old != null && SystemClock.elapsedRealtime() - old.at < 30_000)) return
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
                if (command != "stop") {
                    val probe = try { client.tmpProbe(connection, vm.tmpScriptBytes(), privacyOnly = true) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                    val body = config(server, probe, vm.sessions().filter { it.server.id == server }.map { it.pane })
                    if (force || old?.config != body.toString() || info.opt("mode") != body.opt("mode"))
                        client.adviceCall(root, "config", connection, body)
                    saved = body.toString()
                }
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
