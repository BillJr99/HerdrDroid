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
    val id: String,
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
 * the same channel the plugin's `info` check uses. The phone makes the start token, seals it like the other
 * secrets, and writes only its SHA-256 verifier to the plugin's state folder on the server. The token itself
 * travels in the JSON request on stdin, never in an argument, a log or an error.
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

    /** The program's own reply, over the connection this operation started on. Null when it could not be reached. */
    private suspend fun raw(client: Herdr, connection: Any, root: String, command: String, body: JSONObject): JSONObject? {
        val shell = client.pluginCommand(root, "loop.py", command)
        val payload = body.toString().toByteArray(Charsets.UTF_8)
        val result = client.commands?.input(shell, payload, connection)
            ?: client.transport.execInputNow(shell, payload, 20, connection)
        return runCatching { JSONObject(result.out) }.getOrNull()
    }

    private fun saved(server: String): String? = prefs.getString("token_${server}", null)

    /**
     * The 64 lowercase hex characters the phone made at first use, sealed in the vault. The server file holds
     * only their SHA-256, written privately and put in place without following a link. Nothing here is logged.
     */
    private suspend fun ensureToken(server: String, client: Herdr, connection: Any): String? {
        saved(server)?.let { return runCatching { PasswordVault.decrypt(it) }.getOrNull() }
        val token = SecureRandom().let { r -> ByteArray(32).also { r.nextBytes(it) } }
            .joinToString("") { "%02x".format(it) }
        val encrypted = runCatching { PasswordVault.encrypt(token) }.getOrNull() ?: return null
        val verifier = sha256(token.toByteArray(Charsets.US_ASCII))
        val dir = "\$HOME/.local/state/herdr/plugins/${AppPlugin.LOOP.id}"
        val shell = "install -d -m 700 $dir && cat > $dir/.token.tmp && chmod 600 $dir/.token.tmp && mv -f $dir/.token.tmp $dir/token"
        val result = client.commands?.input(shell, verifier.toByteArray(), connection)
            ?: client.transport.execInputNow(shell, verifier.toByteArray(), 10, connection)
        if (result.exit != 0) return null
        prefs.edit().putString("token_${server}", encrypted).apply()
        return token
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
            if (command == "start") {
                val token = ensureToken(server, client, connection)
                if (token == null) {
                    errors[server] = "The start token could not be written. Unlock the app and try again."
                    return null
                }
                // Provisioning suspends: the server, the connection and the lock are checked again before typing.
                if (vm.locked || !vm.serverLive(server) || vm.clientFor(server) !== client ||
                    client.connectionIdentity !== connection
                ) {
                    errors[server] = "The connection changed while the token was written. Try again."
                    return null
                }
                body.put("token", token)
            }
            var out = raw(client, connection, root, command, body)
            // A reinstall or a wiped state folder leaves the phone's token without its verifier. Make a new one once.
            if (command == "start" && out?.optJSONObject("error")?.optString("code") == "token") {
                prefs.edit().remove("token_$server").apply()
                val retry = ensureToken(server, client, connection)
                if (retry != null) {
                    body.put("token", retry)
                    out = raw(client, connection, root, command, body)
                }
            }
            return when {
                out == null -> { errors[server] = "The loop program did not answer."; null }
                out.opt("ok") == true -> { errors.remove(server); reply(out); out }
                else -> {
                    val code = out.optJSONObject("error")?.optString("code")
                    if (code == "changed") refresh(server, true)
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

    /** Asks the program to stop its worker before the plugin is disabled, replaced or removed. */
    suspend fun shutdown(server: String): Boolean {
        if (vm.locked || !vm.serverLive(server)) return false
        val client = vm.clientFor(server) ?: return false
        val connection = client.connectionIdentity ?: return false
        val root = root(client, connection) ?: return false
        val out = runCatching { raw(client, connection, root, "shutdown", JSONObject()) }.getOrNull()
        return out?.opt("ok") == true && out.opt("running") == false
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

    fun stop(server: String, pane: String, id: String?) {
        if (vm.locked || !vm.serverLive(server)) return
        if (busy(server)) return
        jobs[server] = vm.viewModelScope.launch {
            val body = JSONObject().put("pane", pane)
            id?.let { body.put("id", it) }
            send(server, "stop", body) { refresh(server, true) }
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
                nextRound = o.optLong("next_round", 0),
                lastReason = o.optJSONObject("last")?.optString("reason")?.takeIf { it.isNotBlank() },
            )
        }
    }
}
