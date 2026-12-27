package com.billmongan.herdrdroid.plugins

import android.app.Application
import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.store.PasswordVault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.security.SecureRandom

/** One loop on one pane, as the program's `list` reports it. */
private val allLoops = java.util.WeakHashMap<AppViewModel, LoopClient>()

internal val AppViewModel.loop: LoopClient
    get() = synchronized(allLoops) { allLoops.getOrPut(this) { LoopClient(this) } }

internal data class LoopRow(
    val pane: String,
    val agent: String,
    val interval: Int,
    val rounds: Int,
    val roundsDone: Int,
    val phrase: String?,
    val nextRound: Long,
    val lastReason: String?,
)

/**
 * 2.3.7: the Loop plugin's page. It reads the program's own `list`, and starts and stops loops through
 * the same channel the plugin's `info` check uses. The start token is made here, sealed like the other
 * secrets on the phone, and written to the plugin's state folder on the server.
 */
internal class LoopClient(private val vm: AppViewModel) {
    private val rows = mutableStateMapOf<String, List<LoopRow>>()
    private val errors = mutableStateMapOf<String, String>()
    private val jobs = mutableStateMapOf<String, Job>()
    private val prefs by lazy { vm.getApplication<Application>().getSharedPreferences("loop", Context.MODE_PRIVATE) }

    fun loops(server: String): List<LoopRow> = rows[server].orEmpty()
    fun problem(server: String): String? = errors[server]
    fun busy(server: String) = jobs[server]?.isActive == true

    private suspend fun root(client: Herdr, connection: Any): String? =
        client.pluginInfo(AppPlugin.LOOP.id, connection)?.takeIf { it.installed && it.enabled }?.root

    /** The program's own reply, including its own refusal. Null when it could not be reached. */
    private suspend fun raw(server: String, command: String, body: JSONObject = JSONObject()): JSONObject? {
        val client = vm.clientFor(server) ?: return null
        val connection = client.connectionIdentity ?: return null
        val root = root(client, connection) ?: return null
        val shell = client.pluginCommand(root, "loop.py", command)
        val payload = body.toString().toByteArray(Charsets.UTF_8)
        val result = client.commands?.input(shell, payload, connection)
            ?: client.transport.execInputNow(shell, payload, 20, connection)
        return runCatching { JSONObject(result.out) }.getOrNull()
    }

    private fun saved(server: String): String? = prefs.getString("token_${server}", null)

    /** Makes the token at first use and writes it to the plugin's state folder, mode 0600. Never logged. */
    private suspend fun ensureToken(server: String, client: Herdr, connection: Any): String? {
        saved(server)?.let { return runCatching { PasswordVault.decrypt(it) }.getOrNull() }
        val token = SecureRandom().let { r -> ByteArray(32).also { r.nextBytes(it) } }
            .joinToString("") { "%02x".format(it) }
        val encrypted = runCatching { PasswordVault.encrypt(token) }.getOrNull() ?: return null
        prefs.edit().putString("token_${server}", encrypted).apply()
        val dir = "\$HOME/.local/state/herdr/plugins/${AppPlugin.LOOP.id}"
        val path = "$dir/token"
        runCatching { client.now("mkdir -p $dir", connection, 10) }
        val shell = "cat > $path && chmod 600 $path"
        val result = client.commands?.input(shell, token.toByteArray(), connection)
            ?: client.transport.execInputNow(shell, token.toByteArray(), 10, connection)
        return if (result.exit == 0) token else null
    }

    private suspend fun send(
        server: String, command: String, body: JSONObject = JSONObject(),
        reply: (JSONObject) -> Unit = {},
    ): JSONObject? {
        if (vm.locked || !vm.serverLive(server)) return null
        val client = vm.clientFor(server) ?: return null
        val connection = client.connectionIdentity ?: return null
        val root = root(client, connection)
        if (root == null) {
            if (vm.pluginChecks.state(server, AppPlugin.LOOP) is PluginState.Installed)
                errors[server] = "Can't reach the plugin. Refresh the plugin list."
            return null
        }
        return try {
            if (command == "start" && ensureToken(server, client, connection) == null) {
                errors[server] = "The start token could not be written. Unlock the app and try again."
                return null
            }
            val out = raw(server, command, body)
            when {
                out == null -> { errors[server] = "The loop program did not answer."; null }
                out.opt("ok") == true -> { errors.remove(server); reply(out); out }
                else -> {
                    errors[server] = out.optJSONObject("error")?.optString("message").orEmpty()
                        .ifBlank { "The loop program refused." }
                    null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            errors[server] = "The loop program did not answer."
            null
        }
    }

    fun refresh(server: String, force: Boolean = false) {
        if (vm.locked || !vm.serverLive(server)) return
        if (!force && busy(server)) return
        jobs[server] = vm.viewModelScope.launch {
            val out = send(server, "list")
            if (out != null) rows[server] = parse(out.optJSONArray("loops"))
        }
    }

    fun start(server: String, pane: String, prompt: String, interval: Int, rounds: Int?, phrase: String?, replace: Boolean) {
        if (vm.locked || !vm.serverLive(server)) return
        if (busy(server)) return
        jobs[server] = vm.viewModelScope.launch {
            val body = JSONObject().put("pane", pane).put("prompt", prompt).put("interval", interval)
            rounds?.let { body.put("rounds", it) }
            phrase?.takeIf { it.isNotBlank() }?.let { body.put("phrase", it) }
            if (replace) body.put("replace", true)
            send(server, "start", body) { refresh(server, true) }
        }
    }

    fun stop(server: String, pane: String) {
        if (vm.locked || !vm.serverLive(server)) return
        if (busy(server)) return
        jobs[server] = vm.viewModelScope.launch {
            send(server, "stop", JSONObject().put("pane", pane)) { refresh(server, true) }
        }
    }

    private fun parse(array: org.json.JSONArray?): List<LoopRow> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val pane = o.optString("pane")
            if (pane.isBlank()) return@mapNotNull null
            LoopRow(
                pane = pane,
                agent = o.optString("agent"),
                interval = o.optInt("interval", 0),
                rounds = o.optInt("rounds", 0),
                roundsDone = o.optInt("rounds_done", 0),
                phrase = o.optString("phrase").takeIf { it.isNotBlank() },
                nextRound = o.optLong("next_round", 0),
                lastReason = o.optJSONObject("last")?.optString("reason")?.takeIf { it.isNotBlank() },
            )
        }
    }
}
