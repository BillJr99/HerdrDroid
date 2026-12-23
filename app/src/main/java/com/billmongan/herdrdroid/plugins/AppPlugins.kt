package com.billmongan.herdrdroid.plugins

import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.HerdrError
import com.billmongan.herdrdroid.herdr.shq
import com.billmongan.herdrdroid.ssh.ExecResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject

/*
 * 2.2.33: the plugins this repository ships, in one list: what each is for, whether a server has it, and the one
 * installer. The APK carries the files, so an install needs no download on the server and always fits this app.
 */

/** What a plugin runs in, and so which program lists and links it. */
internal enum class PluginHost { HERDR, HERMES }

/** Something a plugin needs on the server; [why] is said when it is missing. */
internal enum class PluginNeed(val key: String, val why: String) {
    PYTHON("python3", "Python 3 is not on this server."),
    GIT("git", "Git is not on this server."),
    HERMES("hermes", "Hermes is not on this server."),
    QUEUE("queue", "This server has no approval queue."),
}

/** Every plugin folder of this repository. A test fails when one is missing here or in the README. */
internal enum class AppPlugin(
    val key: String, val id: String, val label: String, val host: PluginHost, val files: List<String>,
    val does: String, val needsText: String, val needs: List<PluginNeed>,
    /** The file that answers `info`, which proves that the plugin runs. */
    val answersInfo: String? = null,
) {
    BOARD("board", "herdrdroid.board", "Board", PluginHost.HERDR, listOf("board.py", "herdr-plugin.toml", "README.md"),
        "Keeps this server's task board, with its history, and lets the app show and edit it.",
        "herdr, Python 3 and Git", listOf(PluginNeed.PYTHON, PluginNeed.GIT)),
    COGLOAD("cogload", "herdrdroid.cogload", "Coordinator", PluginHost.HERDR, listOf("cogload.py", "herdr-plugin.toml", "README.md"),
        "Gives the Coordinator screen the health of your agents, the message queue and recent decisions.",
        "herdr and Python 3", listOf(PluginNeed.PYTHON), answersInfo = "cogload.py"),
    HERMES_TELEGRAM("hermes-telegram", "herdrdroid.hermes-telegram", "Hermes Telegram", PluginHost.HERDR,
        listOf("hermes_telegram.py", "wsclient.py", "herdr-plugin.toml", "README.md"),
        "Adds a herdr tab where you read and answer Hermes's Telegram conversations.",
        "herdr, Python 3 and Hermes", listOf(PluginNeed.PYTHON, PluginNeed.HERMES)),
    APPROVALS("approvals", "herdrdroid.approvals", "Approvals", PluginHost.HERDR, listOf("approvals.py", "herdr-plugin.toml", "README.md"),
        "Tells the app at once when an approval request comes or goes, and sends your answers with a code where the app can't do that itself.",
        "herdr, Python 3 and an approval queue", listOf(PluginNeed.PYTHON, PluginNeed.QUEUE), answersInfo = "approvals.py"),
    HERDR_BRIDGE("herdr-bridge", "herdr-bridge", "Hermes bridge", PluginHost.HERMES,
        listOf("__init__.py", "bridge.py", "plugin.yaml", "README.md"),
        "Lets herdr and this app answer the approvals and questions that Hermes asks in Telegram.",
        "Hermes", listOf(PluginNeed.HERMES));

    /** The folder in this repository. */
    val source: String get() = (if (host == PluginHost.HERDR) "herdr-plugin/" else "hermes-plugin/") + key
    val manifest: String get() = if (host == PluginHost.HERDR) "herdr-plugin.toml" else "plugin.yaml"
    val asset: String get() = "$key-plugin"
    /** The only folder on a server that the app writes to, under the home folder. */
    val home: String get() = if (host == PluginHost.HERDR) ".local/share/herdrdroid/plugins/$key" else ".hermes/plugins/$key"
    val folder: String get() = "~/$home"
    val shellFolder: String get() = "\"\$HOME/$home\""
}

private val VERSION = Regex("""^\s*version\s*[=:]\s*"?([^"\s]+)"?\s*$""", RegexOption.MULTILINE)

/** The version in a plugin's manifest. */
internal fun manifestVersion(text: String): String? = VERSION.find(text)?.groupValues?.get(1)

/** Whether [installed] is an older version than [bundled]. A version that is no row of numbers is older when it differs. */
internal fun olderThan(installed: String?, bundled: String?): Boolean {
    if (installed == null || bundled == null || installed == bundled) return false
    val a = installed.split('.').map { it.toIntOrNull() ?: return true }
    val b = bundled.split('.').map { it.toIntOrNull() ?: return true }
    for (i in 0 until maxOf(a.size, b.size)) (a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }).let { if (it != 0) return it < 0 }
    return false
}

/** One plugin in `herdr plugin list --json`. */
internal data class PluginInfo(
    val installed: Boolean,
    val enabled: Boolean,
    val root: String?,
    val version: String?,
    val hasInitializeAction: Boolean = false,
) {
    /** herdr runs the copy that the app put there, and not a folder of the user's own. */
    fun ours(plugin: AppPlugin): Boolean = installed && root?.trimEnd('/')?.endsWith("/" + plugin.home) == true
}

/** [id] in the plugin list, or null when [response] is no such list: that says nothing about what is installed. */
internal fun parsePluginInfo(response: JSONObject, id: String): PluginInfo? {
    val plugins = response.optJSONObject("result")?.optJSONArray("plugins") ?: return null
    val matches = (0 until plugins.length()).mapNotNull { plugins.optJSONObject(it) }.filter { it.opt("plugin_id") == id }
    val entry = matches.singleOrNull() ?: return PluginInfo(installed = matches.isNotEmpty(), enabled = false, root = null, version = null)
    val actions = entry.optJSONArray("actions") ?: JSONArray()
    return PluginInfo(
        installed = true,
        enabled = entry.opt("enabled") == true,
        root = (entry.opt("plugin_root") as? String)?.takeIf { path ->
            path.startsWith("/") && path.length > 1 && path.length < 4096 && path.none(Char::isISOControl)
        },
        version = (entry.opt("version") as? String)?.trim()?.ifBlank { null },
        hasInitializeAction = (0 until actions.length()).any { actions.optJSONObject(it)?.opt("id") == "initialize" },
    )
}

private suspend fun Herdr.now(command: String, connection: Any, seconds: Long = 20): ExecResult =
    commands?.immediate(command, seconds, connection) ?: transport.execNow(command, seconds, connection)

/** The parsed `herdr plugin list --json`, or null when it could not be read. */
private suspend fun Herdr.pluginList(connection: Any): JSONObject? {
    if (backend == Backend.CORE) return null
    val r = now(cmd("plugin", "list", "--json"), connection, 10)
    return if (r.exit != 0) null else runCatching { JSONObject(r.out) }.getOrNull()
}

/** Whether [id] is installed, or null when that could not be read. */
internal suspend fun Herdr.pluginInfo(id: String, connection: Any): PluginInfo? = pluginList(connection)?.let { parsePluginInfo(it, id) }

/** One command of a plugin's script over the SSH session: JSON in, JSON out. Exit 2 with `ok` false is the plugin's own error. */
internal suspend fun Herdr.callPlugin(root: String, script: String, command: String, body: JSONObject, connection: Any, name: String, seconds: Long = 20, optional: Boolean = false): JSONObject {
    val shell = "HERDR_BIN_PATH=$herdr $PY -I -B ${shq(root.trimEnd('/') + "/" + script)} $command"
    val payload = body.toString().toByteArray(Charsets.UTF_8)
    val result = commands?.input(shell, payload, connection) ?: transport.execInputNow(shell, payload, seconds, connection, optional = optional)
    val reply = runCatching { JSONObject(result.out) }.getOrNull()
    if (reply == null || (result.exit == 0) != (reply.opt("ok") == true))
        throw HerdrError("The $name plugin did not return a valid reply.", result.exit)
    return reply
}

// ---- what a server has ----

/** One plugin on one server, as a check that went through found it. */
internal sealed interface PluginState {
    data object Checking : PluginState
    /** The check did not go through: this says nothing about whether the plugin is there. */
    data class Unknown(val why: String) : PluginState
    /** [missing]: why it can't be installed there. */
    data class Absent(val missing: String? = null) : PluginState
    /** [own]: the folder, when it is a copy of the user's own and not the app's. [newer]: the app's version, when that is newer. */
    data class Installed(val version: String?, val enabled: Boolean, val own: String? = null, val newer: String? = null) : PluginState
}

private const val PROBE_END = "probe-done"

/** What the plugins need that is there, one word a line. It only looks. */
internal val pluginProbeCommand: String = "sh -c " + shq(
    """for p in python3 git; do command -v "${'$'}p" >/dev/null 2>&1 && echo "${'$'}p"; done; """ +
        """{ command -v hermes >/dev/null 2>&1 || [ -x "${'$'}HOME/.local/bin/hermes" ]; } && echo hermes; """ +
        """for q in "${'$'}(command -v ask-queue)" "${'$'}HOME"/.local/bin/ask-queue "${'$'}HOME"/bin/ask-queue "${'$'}HOME"/.local/bin/*-ask-queue "${'$'}HOME"/bin/*-ask-queue; do [ -x "${'$'}q" ] && echo queue && break; done; """ +
        """[ -L "${'$'}HOME/${AppPlugin.HERDR_BRIDGE.home}" ] && echo bridge-link; echo $PROBE_END""",
)

private const val HERMES = "H=\$(command -v hermes 2>/dev/null || echo \"\$HOME/.local/bin/hermes\"); \"\$H\""

private const val NO_LIST = "The server's plugin list could not be read."
private const val CORE_ONLY = "This connection uses herdr-core, which runs no herdr plugins."

/** Looks at one server. Each part stands alone, so one that fails leaves the other plugins' states as they are. */
internal suspend fun Herdr.readPlugins(connection: Any, bundled: Map<AppPlugin, String?>): Map<AppPlugin, PluginState> = coroutineScope {
    suspend fun <T> part(block: suspend () -> T?): T? = try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    val list = async { part { pluginList(connection) } }
    val hermes = async { part { now("$HERMES plugins list --json --user", connection).takeIf { it.exit == 0 }?.let { JSONArray(it.out.trim()) } } }
    val probe = async { part { now(pluginProbeCommand, connection).out.lines().map { it.trim() }.takeIf { PROBE_END in it }?.toSet() } }
    val there = probe.await()
    fun absent(p: AppPlugin): PluginState = if (there == null) PluginState.Unknown("What this server has could not be read.")
        else PluginState.Absent(p.needs.firstOrNull { it.key !in there }?.why)
    AppPlugin.entries.associateWith { p ->
        when {
            p.host == PluginHost.HERMES -> {
                val rows = hermes.await()
                val row = rows?.let { a -> (0 until a.length()).mapNotNull(a::optJSONObject).firstOrNull { it.optString("name") == p.id } }
                val version = row?.optString("version")?.ifBlank { null }
                when {
                    row != null -> PluginState.Installed(version, row.optString("status") == "enabled",
                        own = p.folder.takeIf { there == null || "bridge-link" in there },
                        newer = bundled[p]?.takeIf { olderThan(version, it) })
                    there != null && PluginNeed.HERMES.key !in there -> absent(p)
                    rows == null -> PluginState.Unknown("Hermes's plugin list could not be read.")
                    else -> absent(p)
                }
            }
            backend == Backend.CORE -> PluginState.Absent(CORE_ONLY)
            else -> {
                val info = list.await()?.let { parsePluginInfo(it, p.id) }
                when {
                    info == null -> PluginState.Unknown(NO_LIST)
                    info.installed -> PluginState.Installed(info.version, info.enabled, own = if (info.ours(p)) null else info.root ?: "another folder",
                        newer = bundled[p]?.takeIf { olderThan(info.version, it) })
                    else -> absent(p)
                }
            }
        }
    }
}

// ---- changing it ----

internal sealed interface PluginInstallResult {
    data class Success(val info: PluginInfo, val initialized: Boolean) : PluginInstallResult
    data class Failure(val step: String, val message: String) : PluginInstallResult
}

private fun ExecResult.said(fallback: String): String {
    val detail = (err + "\n" + out).lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(4).joinToString(" ").take(300)
    return if (detail.isNotBlank()) "$fallback (exit $exit): $detail" else "$fallback (exit $exit)."
}

/** Installs that run now, by connection and plugin: a second tap, or the other screen, starts no second one. */
private val installing = HashSet<Pair<Any, AppPlugin>>()

/**
 * Installs or updates [plugin]: the bundled [files] go to its one folder on the server, herdr (or Hermes) is told to use
 * them, and the result is read back. It uses no sudo and deletes nothing. A folder of the user's own is never written to.
 */
internal suspend fun installPlugin(
    plugin: AppPlugin, herdr: Herdr, connection: Any, files: Map<String, ByteArray>, bundledVersion: String?,
    stillCurrent: () -> Boolean, onProgress: (String) -> Unit,
): PluginInstallResult {
    val mine = connection to plugin
    if (!synchronized(installing) { installing.add(mine) })
        return PluginInstallResult.Failure("Already running", "This plugin is being installed right now.")
    try { return install(plugin, herdr, connection, files, bundledVersion, stillCurrent, onProgress) }
    finally { synchronized(installing) { installing.remove(mine) } }
}

private suspend fun install(
    plugin: AppPlugin, herdr: Herdr, connection: Any, files: Map<String, ByteArray>, bundledVersion: String?,
    stillCurrent: () -> Boolean, onProgress: (String) -> Unit,
): PluginInstallResult {
    fun failed(step: String, message: String) = PluginInstallResult.Failure(step, message)
    fun disconnected() = failed("Connection", "The server connection changed while installing. Reconnect and retry.")
    if (plugin.host == PluginHost.HERDR && herdr.backend == Backend.CORE)
        return failed("Backend", "herdr-core cannot run Herdr plugins. Switch this server to the herdr backend first.")
    plugin.files.firstOrNull { files[it]?.isNotEmpty() != true }?.let { return failed("Bundle", "Bundled plugin file $it is missing.") }

    if (!stillCurrent()) return disconnected()
    onProgress("Creating plugin folder on server...")
    val dir = plugin.shellFolder
    val mkdir = herdr.now("if [ -L $dir ]; then echo 'It is a link to another folder, which the app leaves alone.' >&2; exit 1; fi; mkdir -p $dir", connection)
    if (mkdir.exit != 0) return failed("Creating plugin folder", mkdir.said("Could not create ${plugin.folder}"))
    plugin.files.forEachIndexed { index, name ->
        if (!stillCurrent()) return disconnected()
        onProgress("Uploading $name (${index + 1}/${plugin.files.size})...")
        val command = "cat > $dir/.$name.tmp && mv -f $dir/.$name.tmp $dir/$name" + if (name == plugin.answersInfo) " && chmod 755 $dir/$name" else ""
        val put = herdr.commands?.input(command, files.getValue(name), connection) ?: herdr.transport.execInputNow(command, files.getValue(name), 30, connection)
        if (put.exit != 0) return failed("Uploading $name", put.said("Could not upload $name"))
    }
    if (!stillCurrent()) return disconnected()
    if (plugin.host == PluginHost.HERMES) return enableInHermes(plugin, herdr, connection, bundledVersion, onProgress)

    if (herdr.pluginInfo(plugin.id, connection)?.ours(plugin) != true) {
        onProgress("Linking ${plugin.label} plugin in Herdr...")
        // No option before the path: herdr 0.9.5 rejects it ("unknown option: PATH"). Linking enables
        // the plugin by default, and the step below enables it if herdr left it disabled.
        val link = herdr.now("${herdr.herdr} plugin link $dir", connection)
        if (link.exit != 0 && herdr.pluginInfo(plugin.id, connection)?.ours(plugin) != true)
            return failed("Linking plugin", link.said("Could not link ${plugin.id}"))
    }
    if (!stillCurrent()) return disconnected()
    val linked = herdr.pluginInfo(plugin.id, connection) ?: return failed("Verifying plugin", "Could not read `herdr plugin list --json`.")
    if (!linked.installed) return failed("Linking plugin", "Herdr did not register ${plugin.id}.")
    if (!linked.enabled) {
        onProgress("Enabling ${plugin.label} plugin...")
        val on = herdr.now(herdr.cmd("plugin", "enable", plugin.id), connection)
        if (on.exit != 0) return failed("Enabling plugin", on.said("Could not enable ${plugin.id}"))
    }
    // The Board has its own first-time setup, which looks for an existing board before it makes one.
    val initialize = linked.hasInitializeAction && plugin != AppPlugin.BOARD
    if (initialize) {
        if (!stillCurrent()) return disconnected()
        onProgress("Initializing ${plugin.label} plugin...")
        val init = herdr.now(herdr.cmd("plugin", "action", "invoke", "initialize", "--plugin", plugin.id), connection)
        if (init.exit != 0) return failed("Initializing plugin", init.said("Could not run initialize action"))
    }
    if (!stillCurrent()) return disconnected()
    onProgress("Verifying installation...")
    val now = herdr.pluginInfo(plugin.id, connection)
    if (now == null || !now.installed || !now.enabled || now.root == null)
        return failed("Verifying plugin", "The ${plugin.label} plugin is not listed as enabled in `herdr plugin list --json`.")
    if (bundledVersion != null && now.version != null && now.version != bundledVersion)
        return failed("Verifying plugin", "Installed plugin version is ${now.version} (at ${now.root}), expected v$bundledVersion.")
    plugin.answersInfo?.let { script ->
        val error = try {
            val reply = herdr.callPlugin(now.root, script, "info", JSONObject(), connection, plugin.label)
            if (reply.opt("ok") == true) null else reply.optJSONObject("error")?.optString("message").orEmpty().ifBlank { "The plugin did not answer `info`." }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: "The plugin did not answer `info`." }
        if (error != null) return failed("Verifying plugin", error)
    }
    return PluginInstallResult.Success(now, initialize)
}

private suspend fun enableInHermes(plugin: AppPlugin, herdr: Herdr, connection: Any, bundledVersion: String?, onProgress: (String) -> Unit): PluginInstallResult {
    onProgress("Checking the files with Hermes...")
    val valid = herdr.now("$HERMES plugins validate ${plugin.shellFolder}", connection, 40)
    if (valid.exit != 0) return PluginInstallResult.Failure("Checking plugin", valid.said("Hermes did not accept the files"))
    onProgress("Enabling ${plugin.label}...")
    val on = herdr.now("$HERMES plugins enable --no-allow-tool-override ${plugin.id}", connection, 40)
    if (on.exit != 0) return PluginInstallResult.Failure("Enabling plugin", on.said("Could not enable ${plugin.id}"))
    onProgress("Verifying installation...")
    val now = herdr.readPlugins(connection, emptyMap())[plugin] as? PluginState.Installed
    if (now?.enabled != true || bundledVersion != null && now.version != null && now.version != bundledVersion)
        return PluginInstallResult.Failure("Verifying plugin", "Hermes does not list ${plugin.id} as enabled in this version.")
    return PluginInstallResult.Success(PluginInfo(true, true, null, now.version), false)
}

/** What a tap on a plugin's row can do. */
internal enum class PluginAct(val label: String) { INSTALL("Install"), UPDATE("Update"), ENABLE("Turn on"), REMOVE("Remove") }

private fun switchCommand(herdr: Herdr, plugin: AppPlugin, act: PluginAct): String = when {
    plugin.host == PluginHost.HERMES && act == PluginAct.ENABLE -> "$HERMES plugins enable --no-allow-tool-override ${plugin.id}"
    plugin.host == PluginHost.HERMES -> "$HERMES plugins disable ${plugin.id}"
    else -> herdr.cmd("plugin", if (act == PluginAct.ENABLE) "enable" else "unlink", plugin.id)
}

/** Turns [plugin] on, or takes it out of herdr or Hermes. Its files stay. Null when it worked, else the server's words. */
internal suspend fun switchPlugin(plugin: AppPlugin, act: PluginAct, herdr: Herdr, connection: Any): String? =
    herdr.now(switchCommand(herdr, plugin, act), connection, 40).let { if (it.exit == 0) null else it.said("${act.label} didn't work") }

/** Everything that [act] will do, for the one question before it starts. */
internal fun pluginConfirmation(plugin: AppPlugin, act: PluginAct, state: PluginState, server: String, user: String, version: String?): String {
    val who = if (user.isBlank()) "" else " as $user"
    val hermes = plugin.host == PluginHost.HERMES
    val program = if (hermes) "Hermes" else "herdr"
    val command = if (hermes) "hermes plugins" else "herdr plugin"
    val restart = if (hermes) "\n\nHermes loads the change the next time its gateway restarts. The app does not restart it." else ""
    return when (act) {
        PluginAct.INSTALL, PluginAct.UPDATE -> {
            val own = (state as? PluginState.Installed)?.own
            "The app copies version ${version ?: "in this app"} of the ${plugin.label} plugin to $server$who. It writes ${plugin.files.dropLast(1).joinToString(", ")} and ${plugin.files.last()} into ${plugin.folder}, and nothing else.\n\nThen it runs:\n" +
                (if (hermes) "$command validate ${plugin.folder}\n$command enable --no-allow-tool-override ${plugin.id}"
                    else "$command link ${plugin.folder}" + if (plugin.answersInfo != null) "\npython3 ${plugin.folder}/${plugin.answersInfo} info" else "") +
                (if (own != null) "\n\n$program uses your own copy now, in $own. It will use the app's copy after this. Your folder stays as it is." else "") +
                "\n\nIt uses no sudo and deletes nothing." + restart
        }
        PluginAct.ENABLE -> "The plugin is on $server but turned off. The app runs $command enable ${plugin.id}$who." + restart
        PluginAct.REMOVE -> "The app runs $command ${if (hermes) "disable" else "unlink"} ${plugin.id} on $server$who. $program stops using the plugin. Its files stay in ${plugin.folder}, and you can install it again here." + restart
    }
}
