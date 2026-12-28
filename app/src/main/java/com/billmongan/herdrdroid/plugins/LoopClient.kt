package com.billmongan.herdrdroid.plugins

import android.app.Application
import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.shq
import com.billmongan.herdrdroid.store.PasswordVault
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal val AppViewModel.loop: LoopClient get() = loopClient

internal fun AppViewModel.loopGuard(server: String, client: Herdr, connection: Any): () -> Boolean {
    val visit = loopVisit
    val origin = current?.id
    return { !locked && loopVisit == visit && current?.id == origin && serverLive(server) &&
        clientFor(server) === client && client.connectionIdentity === connection }
}

internal fun Pane.loopIdentity() = listOf(agent.orEmpty(), terminalId.orEmpty(), sessionId.orEmpty())

internal data class LoopRow(
    val id: String,
    val pane: String,
    val agent: String,
    val interval: Int,
    val rounds: Int,
    val roundsDone: Int,
    val phrase: String?,
    val goal: String?,
    val nextRound: Long,
    val lastReason: String?,
)

/**
 * 2.3.7: the Loop plugin's page. It reads the program's own `list`, and starts and stops loops through
 * the same channel the plugin's `info` check uses. The phone makes the start token, seals it like the other
 * secrets, and writes only its SHA-256 verifier to the plugin's state folder on the server. The token itself
 * travels in the JSON request on stdin, never in an argument, a log or an error.
 */
internal class LoopClient(private val vm: AppViewModel) {
    private class Page(val rows: List<LoopRow>, val targets: JSONObject?, val running: Boolean, val valid: () -> Boolean)
    private val pages = mutableStateMapOf<String, Page>()
    private val errors = mutableStateMapOf<String, String>()
    private val jobs = mutableStateMapOf<String, Any>()
    private val prefs by lazy { vm.getApplication<Application>().getSharedPreferences("loop", Context.MODE_PRIVATE) }

    private fun page(server: String) = pages[server]?.takeIf { it.valid() }
    fun loops(server: String) = page(server)?.rows.orEmpty()
    fun problem(server: String) = errors[server]
    fun loaded(server: String) = page(server) != null
    fun running(server: String) = page(server)?.running == true
    fun known(server: String) = page(server)?.targets != null
    fun busy(server: String) = server in jobs
    fun eligible(server: String, pane: Pane): Boolean {
        val target = page(server)?.targets?.optJSONArray(pane.id) ?: return false
        return pane.loopIdentity().withIndex().all { (i, part) -> part.isNotBlank() && target.optString(i) == part }
    }

    private fun saved(server: String): String? = prefs.getString("token_${server}", null)

    /**
     * The 64 lowercase hex characters the phone made at first use, sealed in the vault. The server file holds
     * only their SHA-256, written privately and put in place without following a link. Nothing here is logged.
     */
    private suspend fun ensureToken(server: String, client: Herdr, connection: Any, valid: () -> Boolean, renew: Boolean): String? {
        if (!renew) saved(server)?.let { return runCatching { PasswordVault.decrypt(it) }.getOrNull() }
        val token = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val encrypted = runCatching { PasswordVault.encrypt(token) }.getOrNull() ?: return null
        val verifier = sha256(token.toByteArray(Charsets.US_ASCII)).toByteArray()
        val dir = "\"\$HOME/.local/state/herdr/plugins/${AppPlugin.LOOP.id}\""
        val write = """import os, sys, tempfile
with tempfile.NamedTemporaryFile(dir=sys.argv[1], delete=False) as f:
    f.write(sys.stdin.buffer.read())
os.replace(f.name, os.path.join(sys.argv[1], "token"))"""
        val shell = "install -d -m 700 $dir && ${client.PY} -I -B -c ${shq(write)} $dir"
        if (!valid()) return null
        val result = client.commands?.input(shell, verifier, connection)
            ?: client.transport.execInputNow(shell, verifier, 10, connection)
        if (result.exit != 0 || !valid()) return null
        prefs.edit().putString("token_$server", encrypted).apply()
        return token
    }

    private val checked = mutableMapOf<String, Pair<Any, Long>>()
    private val starting = mutableStateMapOf<String, Boolean>()
    fun starting(server: String) = starting[server] == true

    /** One probe per connection per minute. Opening the page or enabling Loop also checks immediately. */
    fun tend(server: String) {
        if (vm.locked || busy(server) || !vm.serverLive(server)) return
        val connection = vm.clientFor(server)?.connectionIdentity ?: return
        val last = checked[server]
        if (last != null && last.first === connection && android.os.SystemClock.elapsedRealtime() - last.second < 60_000L) return
        if (vm.pluginChecks.work(server, AppPlugin.LOOP)?.running == true) return
        checked[server] = connection to android.os.SystemClock.elapsedRealtime()
        request(server, "list")
    }

    fun refresh(server: String, force: Boolean = false) {
        if (force && !busy(server)) pages.remove(server)
        request(server, "list")
    }

    fun start(server: String, pane: Pane, prompt: String, interval: Int, rounds: Int?, phrase: String?,
               replace: String?, goal: String? = null) {
        if (!running(server) || !eligible(server, pane)) return
        val body = JSONObject().put("pane", pane.id).put("occupant", JSONArray(pane.loopIdentity()))
            .put("interval", interval)
        // A goal loop reads the board each round, so it sends no prompt of its own. Its owner is
        // the label the card menu already filtered by, so the page and the worker agree.
        if (goal != null) body.put("goal", goal).put("owner", pane.tabLabel) else body.put("prompt", prompt)
        rounds?.let { body.put("rounds", it) }
        phrase?.takeIf { it.isNotBlank() }?.let { body.put("phrase", it) }
        replace?.let { body.put("replace", true).put("id", it) }
        request(server, "start", body)
    }

    fun stop(server: String, row: LoopRow) {
        if (row in loops(server)) request(server, "stop", JSONObject().put("pane", row.pane).put("id", row.id))
    }

    fun stopAll(server: String, shown: List<LoopRow>) {
        if (shown.isNotEmpty() && shown == loops(server))
            request(server, "stop-all", JSONObject().put("ids", JSONObject(shown.associate { it.pane to it.id })))
    }

    private fun request(server: String, command: String, body: JSONObject = JSONObject()) {
        if (vm.locked || busy(server)) return
        val client = vm.clientFor(server)
        val connection = client?.connectionIdentity
        if (client == null || connection == null || !vm.serverLive(server)) {
            pages.remove(server)
            errors[server] = "Offline. Reconnect to check Loop."
            return
        }
        val current = vm.loopGuard(server, client, connection)
        jobs[server] = connection
        vm.viewModelScope.launch {
            try {
                val info = client.pluginInfo(AppPlugin.LOOP.id, connection)
                val root = info?.takeIf { it.installed && it.enabled }?.root
                if (root == null) {
                    pages.remove(server)
                    errors[server] = "Could not reach Loop. Check that it is on."
                    return@launch
                }
                suspend fun call(action: String, data: JSONObject): JSONObject {
                    val shell = client.pluginCommand(root, "loop.py", action)
                    val input = data.toString().toByteArray()
                    check(current())
                    val result = client.commands?.input(shell, input, connection)
                        ?: client.transport.execInputNow(shell, input, 20, connection)
                    check(current())
                    val out = JSONObject(result.out)
                    check((result.exit == 0) == (out.opt("ok") == true))
                    return out
                }
                var refusal: String? = null
                if (command != "list") {
                    suspend fun change(renew: Boolean): JSONObject {
                        check(current())
                        if (command == "start") {
                            val token = ensureToken(server, client, connection, current, renew)
                                ?: error("Verifier unavailable")
                            body.put("token", token)
                        }
                        return call(command, body)
                    }
                    var out = change(false)
                    if (command == "start" && out.optJSONObject("error")?.optString("code") == "token") out = change(true)
                    if (out.opt("ok") != true) refusal = out.optJSONObject("error")?.optString("message") ?: "Loop refused."
                }
                var out = call("list", JSONObject())
                if (out.opt("ok") == true && out.opt("running") == false &&
                    out.optString("version") == PluginSpecs.spec("loop").version &&
                    info?.ours(AppPlugin.LOOP) == true && vm.pluginChecks.work(server, AppPlugin.LOOP)?.running != true) {
                    starting[server] = true
                    val fresh = client.pluginInfo(AppPlugin.LOOP.id, connection)
                    check(fresh == info && current())
                    call("ensure", JSONObject())
                    // Only a fresh list can confirm the lock. Never infer success from the launch.
                    out = call("list", JSONObject())
                }
                if (out.opt("ok") != true || out.optString("version") != PluginSpecs.spec("loop").version) {
                    pages.remove(server)
                    errors[server] = "Could not verify Loop. Update it on the Plugins screen."
                    return@launch
                }
                pages[server] = Page(parse(out.getJSONArray("loops")), out.optJSONObject("targets"), out.getBoolean("running"), current)
                if (refusal == null) errors.remove(server) else errors[server] = refusal
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                pages.remove(server)
                errors[server] = "Could not confirm the result. Read the loops again."
            } finally {
                starting.remove(server)
                jobs.remove(server)
            }
        }
    }

    private fun parse(array: org.json.JSONArray?): List<LoopRow> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val pane = o.optString("pane")
            if (pane.isBlank()) return@mapNotNull null
            LoopRow(
                id = o.optString("id"),
                pane = pane,
                agent = o.optString("agent"),
                interval = o.optInt("interval", 0),
                rounds = o.optInt("rounds", 0),
                roundsDone = o.optInt("rounds_done", 0),
                phrase = if (o.isNull("phrase")) null else o.optString("phrase").takeIf { it.isNotBlank() },
                goal = if (o.isNull("goal")) null else o.optString("goal").takeIf { it.isNotBlank() },
                nextRound = o.optLong("next_round", 0),
                lastReason = o.optJSONObject("last")?.optString("reason")?.takeIf { it.isNotBlank() },
            )
        }
    }
}
