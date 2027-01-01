package com.billmongan.herdrdroid.plugins

import com.billmongan.herdrdroid.questions.CODE_TOOL
import com.billmongan.herdrdroid.questions.QUEUE_TOOL
import com.billmongan.herdrdroid.questions.askToolFinder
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
    PYTHON("python3", "Needs Python 3, which is not on this server."),
    /** The Board's own code needs this version. */
    PYTHON_312("python3.12", "Needs Python 3.12 or newer, which is not on this server."),
    /** The code tool starts by itself, without your PATH, so it names its Python. */
    PYTHON_USR("usr-python3", "Needs Python 3 at /usr/bin/python3, which is not on this server."),
    PS("ps", "Needs the ps command, which is not on this server."),
    GIT("git", "Needs Git, which is not on this server."),
    HERMES("hermes", "Needs Hermes, which is not on this server."),
    /** Nothing requires it: without one the plugin has less to do. */
    QUEUE("queue", "This server has no approval queue. Here the plugin gives you one thing: the notice that tells agents how to ask you questions."),
}

/**
 * What in the app belongs to a plugin, and shows under it on the Plugins screen once a server has it. [does] is said before
 * an install turns it on, which only happens to a [perServer] one.
 */
internal enum class PluginSetting(val key: String, val label: String, val does: String, val perServer: Boolean = true) {
    APPROVAL_NOTICE("approval-notice", "Tell agents how you answer", "The app sends each agent there a short notice, when the agent is idle."),
    COORDINATOR_ADVICE("coordinator-advice", "Ask the coordinator for a recommendation",
        "The coordinator can suggest answers to approval requests and open questions. You decide what to send."),
    AUTO_ANSWER_QUESTIONS("auto-answer-questions", "Answer ordinary questions automatically",
        "The server sends the coordinator's recommended answer without asking you again. Both start off."),
    AUTO_ANSWER_APPROVALS("auto-answer-approvals", "Approve commands automatically",
        "The server approves a command the coordinator recommends without asking you again. Both start off."),
    MESSAGE_PAUSE("message-pause", "Pause messages", "Holds automatic messages for 15 minutes.", perServer = false),
    ;

    companion object {
        /** The switch a manifest names. A manifest never names anything else: the parser already refused it. */
        fun forKey(key: String): PluginSetting = entries.firstOrNull { it.key == key }
            ?: throw PluginTomlException("plugins", "unknown setting $key")
    }
}

/**
 * Every plugin folder of this repository, and the code that joins it to its manifest.
 * The list data lives in each plugin's plugin.toml and is read at startup ([PluginSpecs]):
 * [files], [does], [needs], [shows], [settings], [answersInfo], [better] and [home]
 * all come from there, so a test fails when the manifest and the code below disagree.
 */
internal enum class AppPlugin(
    val key: String, val id: String, val label: String, val host: PluginHost,
    val needsText: String,
    /** What the plugin's own program saves on the server and a removal leaves there. */
    val keeps: String = "",
) {
    BOARD("board", "herdrdroid.board", "Board", PluginHost.HERDR, "herdr, Python 3.12 or newer and Git"),
    COGLOAD("cogload", "herdrdroid.cogload", "Coordinator", PluginHost.HERDR, "herdr and Python 3"),
    ADVICE("advice", "herdrdroid.advice", "Coordinator recommendations", PluginHost.HERDR, "herdr and Python 3", keeps = "The recommendation history"),
    LOOP("loop", "herdrdroid.loop", "Loop", PluginHost.HERDR, "herdr and Python 3", keeps = "The start verifier. Turning off, updating or removing Loop ends its loops."),
    HERMES_TELEGRAM("hermes-telegram", "herdrdroid.hermes-telegram", "Hermes Telegram", PluginHost.HERDR,
        "herdr, Python 3 and Hermes"),
    APPROVALS("approvals", "herdrdroid.approvals", "Approvals", PluginHost.HERDR, "herdr and Python 3"),
    APPROVAL_CODE("approval-code", "herdrdroid.approval-code", "Approval code", PluginHost.HERDR, "herdr and Python 3 at /usr/bin/python3",
        keeps = "The key for your codes"),
    APPROVAL_QUEUE("approval-queue", "herdrdroid.approval-queue", "Approval queue", PluginHost.HERDR, "herdr and Python 3 at /usr/bin/python3",
        keeps = "The record of your requests"),
    QUESTIONS("questions", "herdrdroid.questions", "Questions", PluginHost.HERDR, "herdr and Python 3 at /usr/bin/python3",
        keeps = "The record of your questions"),
    HERDR_BRIDGE("herdr-bridge", "herdr-bridge", "Hermes bridge", PluginHost.HERMES, "Hermes");

    /** The manifest, as read at startup. */
    private val spec: PluginSpec get() = PluginSpecs.spec(key)
    /** Every file the plugin ships, as the manifest pins it. */
    val files: List<String> get() = spec.files.map { it.path }
    val does: String get() = spec.description
    val needs: List<PluginNeed> get() = spec.needs
    /** Where the app shows it, which needs no switch. */
    val shows: String get() = spec.shows
    /** The settings shown for this plugin. */
    val settings: List<PluginSetting> get() = spec.settings.map { PluginSetting.forKey(it.key) }
    /** The file that answers `info`, which proves that the plugin runs. */
    val answersInfo: String? get() = spec.answers
    /** What it can do without, but then does less: the row says so. */
    val better: PluginNeed? get() = spec.better
    /** Those of [settings] that an install turns on and a removal turns off. */
    val switches: List<PluginSetting> get() = settings.filter { it == PluginSetting.APPROVAL_NOTICE }
    /** The folder in this repository. */
    val source: String get() = "plugins/$key"
    /** The files that decide which version a copy is: all but the README. */
    val program: List<String> get() = files - "README.md"
    /** The commands that it puts in ~/.local/bin, each a link to one of [files]. */
    val links: List<PluginLink> get() = spec.links
    /** What the app may offer to delete after an uninstall, from the manifest. */
    val leaves: List<String> get() = spec.leaves
    val manifest: String get() = if (host == PluginHost.HERDR) "herdr-plugin.toml" else "plugin.yaml"
    /** The README's row about what it writes on a server. */
    val savesLink: String get() = "https://github.com/BillJr99/HerdrDroid#saves-$key"
    val asset: String get() = "$key-plugin"
    /** The only folder on a server that the app writes to, under the home folder. */
    val home: String get() = spec.home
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

/** The copy of a plugin in this app. [shipped]: "hash file" of every version of its files that this repository ever had. */
internal data class PluginCopy(val version: String?, val hashes: Map<String, String> = emptyMap(), val shipped: Set<String> = emptySet())

internal enum class PluginFiles { SAME, OLD, CHANGED }

/** What the files on a server are, by [found], the hash of each. Null: they could not be read. A missing file is an old copy. */
internal fun compareFiles(found: Map<String, String>, copy: PluginCopy?): PluginFiles? = when {
    copy == null || copy.hashes.isEmpty() || found.isEmpty() -> null
    found == copy.hashes -> PluginFiles.SAME
    found.all { (name, hash) -> copy.hashes[name] == hash || "$hash $name" in copy.shipped } -> PluginFiles.OLD
    else -> PluginFiles.CHANGED
}

internal fun sha256(bytes: ByteArray): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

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
    val version = (entry.opt("version") as? String)?.trim()?.ifBlank { null }
    // Version 1.0.0 predates the enabled flag. A newer incomplete reply cannot establish the user's choice.
    val enabled = entry.opt("enabled") as? Boolean ?: if (!entry.has("enabled") && version == "1.0.0") true else return null
    val actions = entry.optJSONArray("actions") ?: JSONArray()
    return PluginInfo(
        installed = true,
        enabled = enabled,
        root = (entry.opt("plugin_root") as? String)?.takeIf { path ->
            path.startsWith("/") && path.length > 1 && path.length < 4096 && path.none(Char::isISOControl)
        },
        version = version,
        hasInitializeAction = (0 until actions.length()).any { actions.optJSONObject(it)?.opt("id") == "initialize" },
    )
}

internal suspend fun Herdr.now(command: String, connection: Any, seconds: Long = 20): ExecResult =
    commands?.immediate(command, seconds, connection) ?: transport.execNow(command, seconds, connection)

/** The parsed `herdr plugin list --json`, or null when it could not be read. */
private suspend fun Herdr.pluginList(connection: Any): JSONObject? {
    if (backend == Backend.CORE) return null
    val r = now(cmd("plugin", "list", "--json"), connection, 10)
    return if (r.exit != 0) null else runCatching { JSONObject(r.out) }.getOrNull()
}

/** Whether [id] is installed, or null when that could not be read. */
internal suspend fun Herdr.pluginInfo(id: String, connection: Any): PluginInfo? = pluginList(connection)?.let { parsePluginInfo(it, id) }

/** The checksum of every version of the plugins' files that this repository ever had, as shipped with the app. Set when the app starts. */
/**
 * Each plugin's plugin.toml, read once at startup from the APK's assets (HerdrApp sets
 * [read]) and parsed strictly: a bad manifest throws instead of installing anything.
 * Tests run under HerdrApp too, so they read the same files the APK carries.
 */
internal object PluginSpecs {
    @Volatile var read: (String) -> String? = { null }
    private val cache = java.util.concurrent.ConcurrentHashMap<String, PluginSpec>()
    fun spec(key: String): PluginSpec = cache.getOrPut(key) {
        parsePluginToml("plugins/$key/plugin.toml",
            checkNotNull(read(key)) { "no plugin.toml for $key: HerdrApp sets PluginSpecs.read at startup" })
    }
}

internal object ShippedPlugins {
    lateinit var questionHooks: () -> String
    lateinit var loop: () -> ByteArray
    @Volatile var read: () -> String = { "" }
    private val lines by lazy { read().lines() }
    /** Whether [hash] is a version of [name] that came with [plugin] at some time. */
    fun has(plugin: AppPlugin, name: String, hash: String): Boolean = "$hash ${plugin.key}/$name" in lines
    fun of(script: String): List<String> = lines.filter { it.endsWith("/$script") }.map { it.substringBefore(' ') }
}

internal const val PLUGIN_CHANGED = "The plugin's file on this computer is no version that belongs to the app, so it was not run. Put the app's copy back on the Plugins screen."

/**
 * The program that starts a plugin's script. The app runs it over your own login, where an approval queue may take a yes
 * without a code, so a file that somebody changed must not run. It reads the file once, and what it checked is what it runs.
 */
internal fun pluginLauncher(sums: List<String>): String = """import hashlib, json, os, sys
path = os.path.expanduser(sys.argv[1])
sys.argv = [path] + sys.argv[2:]
with open(path, "rb") as f:
    text = f.read()
if hashlib.sha256(text).hexdigest() not in "${sums.joinToString(" ")}".split():
    print(json.dumps({"ok": False, "error": {"code": "changed", "message": "$PLUGIN_CHANGED"}}))
    sys.exit(2)
__file__ = path
exec(compile(text, path, "exec"))
"""

/** How the app starts [script] in [root]: always through [pluginLauncher]. */
internal fun Herdr.pluginCommand(root: String, script: String, command: String): String {
    // An older start accepted a pane ID alone. Pin the request to the version that checks its occupant.
    val sums = if (script == "loop.py") listOf(PluginSpecs.spec("loop").files.single { it.path == script }.sha256)
        else ShippedPlugins.of(script)
    return "HERDR_BIN_PATH=$herdr $PY -I -B -c ${shq(pluginLauncher(sums))} ${shq(root.trimEnd('/') + "/" + script)} $command"
}

/** One command of a plugin's script over the SSH session: JSON in, JSON out. Exit 2 with `ok` false is the plugin's own error. */
internal suspend fun Herdr.callPlugin(root: String, script: String, command: String, body: JSONObject, connection: Any, name: String, seconds: Long = 20, optional: Boolean = false, gives: Boolean = false): JSONObject {
    val shell = pluginCommand(root, script, command)
    val payload = body.toString().toByteArray(Charsets.UTF_8)
    val result = commands?.input(shell, payload, connection) ?: transport.execInputNow(shell, payload, seconds, connection, optional = optional, gives = gives)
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
    data class Unknown(val why: String, val recoveryToken: String? = null) : PluginState
    /**
     * [missing]: why it can't be installed there. [less]: what it does there, when that is not all. [lacks]: what is
     * missing, when the server's package manager can bring all of it.
     */
    data class Absent(val missing: String? = null, val less: String? = null, val lacks: List<PluginNeed> = emptyList()) : PluginState
    /**
     * [own]: the folder, when it is a copy of the user's own and not the app's. [newer]: the version of the app's copy,
     * when that can take its place. [changed]: its files are no version that this repository ever had.
     */
    data class Installed(val version: String?, val enabled: Boolean, val own: String? = null, val newer: String? = null, val changed: Boolean = false,
        val less: String? = null,
        /** The server has a program of this kind that the app did not put there. */
        val theirs: Boolean = false,
        /** The server runs its own non-app approval tool (or a code tool used by it): never moved or replaced. */
        val serverOwn: Boolean = false, val queueing: String? = null) : PluginState
}

private const val PROBE_END = "probe-done"

// ---- the commands that a plugin puts in ~/.local/bin ----

internal const val REPLACED_DIR = "~/.local/share/herdrdroid/replaced"

private fun PluginLink.at() = "\"\$HOME/.local/bin/$name\""
/** Whether the link is there and is the app's: it points to exactly the plugin's own file. */
private fun PluginLink.ours(plugin: AppPlugin) = "{ [ -L ${at()} ] && [ \"\$(readlink ${at()})\" = \"\$HOME/${plugin.home}/$file\" ]; }"

/** Says of each link whether it is the app's, without executing any external command. It only looks. */
internal fun linkProbe(plugin: AppPlugin): String = plugin.links.joinToString("") { l ->
    "${l.ours(plugin)} && echo link-${l.name}; " +
        "for q in ${askToolFinder(l.name)}; do if [ -x \"\$q\" ]; then if [ \"\$q\" = ${l.at()} ] && ${l.ours(plugin)}; then :; else echo theirs-${l.name}; echo server-own-${l.name}; fi; break; fi; done; "
}

/** Said for a link that was not there before. */
private const val LINK_MADE = "link-made"

/** Makes the links and starts each program through its link once, so that a link that does not work is taken back. `ln` never replaces anything. */
internal fun linkCommand(plugin: AppPlugin): String = "sh -c " + shq(plugin.links.joinToString("") { l ->
    val file = "\"\$HOME/${plugin.home}/${l.file}\""
    "n=; chmod 755 $file && mkdir -p \"\$HOME/.local/bin\" || exit 1; ${l.ours(plugin)} || { [ ! -e ${l.at()} ] && [ ! -L ${l.at()} ] && ln -s $file ${l.at()} && n=1; } || { echo 'The link could not be made.' >&2; exit 1; }; " +
        "${l.at()} info </dev/null >/dev/null || { [ -n \"\$n\" ] && ${l.ours(plugin)} && rm ${l.at()}; echo 'The program does not start on this server. It needs Python 3 at /usr/bin/python3.' >&2; exit 1; }; [ -z \"\$n\" ] || echo $LINK_MADE; "
} + "exit 0") + " # link-make"

/** Takes the app's links away, and nothing else that has their names. */
internal fun unlinkCommand(plugin: AppPlugin): String = "sh -c " + shq(plugin.links.joinToString("") { l ->
    "if ${l.ours(plugin)}; then rm ${l.at()} || exit 1; fi; "
} + "exit 0") + " # link-remove"

/** [state], as herdr's list gives it, with what [there] says of the plugin's commands: without them it does nothing. */
private fun withLinks(plugin: AppPlugin, state: PluginState, there: Set<String>?): PluginState {
    if (plugin.links.isEmpty() || there == null) return state
    val serverOwnQueue = "theirs-$QUEUE_TOOL" in there || "theirs-$CODE_TOOL" in there
    if (serverOwnQueue && (plugin == AppPlugin.APPROVAL_QUEUE || plugin == AppPlugin.APPROVAL_CODE)) {
        return when (state) {
            is PluginState.Installed -> state.copy(theirs = true, serverOwn = true, less = null)
            else -> PluginState.Installed(null, true, theirs = true, serverOwn = true)
        }
    }
    val theirs = plugin.links.any { "theirs-${it.name}" in there }
    val linked = plugin.links.all { "link-${it.name}" in there }
    return when {
        state !is PluginState.Installed -> if (theirs) PluginState.Installed(null, true, theirs = true) else state
        theirs -> state.copy(theirs = true, less = null)
        linked -> state
        state.own != null -> state
        else -> PluginState.Absent(less = "Its command is missing from ~/.local/bin. Install puts it back.")
    }
}

/** What the plugins need that is there, one word a line. It only looks. */
private fun pluginProbeCommand(): String = "sh -c " + shq(
    """for p in python3 git ps; do command -v "${'$'}p" >/dev/null 2>&1 && echo "${'$'}p"; done; [ -x /usr/bin/python3 ] && echo usr-python3; """ +
        """python3 -I -c 'import sys; sys.exit(sys.version_info < (3, 12))' >/dev/null 2>&1 && echo python3.12; """ +
        """{ command -v hermes >/dev/null 2>&1 || [ -x "${'$'}HOME/.local/bin/hermes" ]; } && echo hermes; """ +
        """for q in ${askToolFinder(QUEUE_TOOL)}; do [ -x "${'$'}q" ] && echo queue && break; done; """ +
        """[ -L "${'$'}HOME/${AppPlugin.HERDR_BRIDGE.home}" ] && echo bridge-link; ${AppPlugin.entries.joinToString("", transform = ::linkProbe)}echo $PROBE_END""",
)

/** Prints the hash of each program file of the plugins in [roots]. It only looks. */
internal fun pluginHashCommand(roots: Map<AppPlugin, String>): String = "sh -c " + shq(
    """s() { if command -v sha256sum >/dev/null 2>&1; then sha256sum "${'$'}@"; else shasum -a 256 "${'$'}@"; fi 2>/dev/null; }; """ +
        roots.entries.joinToString("") { (p, root) -> "echo @${p.key}; (cd ${if (p.host == PluginHost.HERMES) p.shellFolder else shq(root)} && s ${p.program.joinToString(" ")}); " } + "echo hash-done")

private val HASH_LINE = Regex("""^([0-9a-f]{64}) [ *](\S+)$""")

internal fun parseHashes(out: String): Map<AppPlugin, Map<String, String>> {
    val all = HashMap<AppPlugin, HashMap<String, String>>()
    var at: AppPlugin? = null
    for (line in out.lines()) {
        if (line.startsWith("@")) at = AppPlugin.entries.firstOrNull { it.key == line.drop(1).trim() }
        else HASH_LINE.find(line.trim())?.let { m -> at?.let { all.getOrPut(it, ::HashMap)[m.groupValues[2]] = m.groupValues[1] } }
    }
    return all
}

/** [at] with what its files say. Without them, only the version tells. */
private fun judged(at: PluginState.Installed, files: PluginFiles?, copy: PluginCopy?): PluginState.Installed = when (files) {
    PluginFiles.SAME -> at
    PluginFiles.OLD -> at.copy(newer = copy?.version)
    PluginFiles.CHANGED -> at.copy(changed = true, newer = copy?.version?.takeIf { !olderThan(it, at.version) })
    null -> at.copy(newer = copy?.version?.takeIf { olderThan(at.version, it) })
}

private const val HERMES = "H=\$(command -v hermes 2>/dev/null || echo \"\$HOME/.local/bin/hermes\"); \"\$H\""

private const val NO_LIST = "The server's plugin list could not be read."
private const val CORE_ONLY = "This connection uses herdr-core, which runs no herdr plugins."

/** Looks at one server. Each part stands alone, so one that fails leaves the other plugins' states as they are. */
internal suspend fun Herdr.readPlugins(connection: Any, bundled: Map<AppPlugin, PluginCopy>): Map<AppPlugin, PluginState> = coroutineScope {
    suspend fun <T> part(block: suspend () -> T?): T? = try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    // Recover any unfinished switch journal before reporting plugin states.
    val recovery = part { now(PluginSwitch.recoverCommand(this@readPlugins), connection, 60) }
    val blocked = mutableMapOf<String, PluginState.Unknown>()
    if (recovery != null && recovery.exit != 0 && recovery.exit != 127) {
        val result = PluginSwitch.parseResult(recovery.out)
        val failures = result?.optJSONArray("failed") ?: JSONArray()
        for (i in 0 until failures.length()) {
            val failure = failures.optJSONObject(i) ?: continue
            val key = failure.optString("key")
            val left = failure.optJSONArray("left") ?: continue
            val paths = (0 until left.length()).joinToString("\n") { left.optString(it) }
            val token = failure.optString("token").takeIf { it.matches(Regex("[a-f0-9]{64}")) }
            blocked.putIfAbsent(key, PluginState.Unknown(paths, token))
        }
        if (blocked.isEmpty()) {
            val message = result?.optString("message").orEmpty()
            return@coroutineScope AppPlugin.entries.associateWith { PluginState.Unknown(message.ifBlank { "Could not check for an interrupted install." }) }
        }
    }
    val list = async { part { pluginList(connection) } }
    val hermes = async { part { now("$HERMES plugins list --json --user", connection).takeIf { it.exit == 0 }?.let { JSONArray(it.out.trim()) } } }
    val probe = async { part { now(pluginProbeCommand(), connection).out.lines().map { it.trim() }.takeIf { PROBE_END in it }?.toSet() } }
    val there = probe.await()
    fun absent(p: AppPlugin): PluginState = if (there == null) PluginState.Unknown("What this server has could not be read.")
        else p.needs.filter { it.key !in there }.let { lacks ->
            // What no package brings is named first: without it the rest would not help.
            val stuck = lacks.firstOrNull { !it.packaged }
            PluginState.Absent((stuck ?: lacks.firstOrNull())?.why, p.better?.takeIf { it.key !in there }?.why, if (stuck == null) lacks else emptyList())
        }
    val found = AppPlugin.entries.associateWith { p ->
        when {
            p.host == PluginHost.HERMES -> {
                val rows = hermes.await()
                val row = rows?.let { a -> (0 until a.length()).mapNotNull(a::optJSONObject).firstOrNull { it.optString("name") == p.id } }
                val version = row?.optString("version")?.ifBlank { null }
                when {
                    row != null -> PluginState.Installed(version, row.optString("status") == "enabled",
                        own = p.folder.takeIf { there == null || "bridge-link" in there })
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
                        less = p.better?.takeIf { there != null && it.key !in there }?.why)
                    else -> absent(p)
                }
            }
        }
    }.mapValues { (p, state) -> blocked[p.key] ?: withLinks(p, state, there) }
    val roots = found.filterValues { it is PluginState.Installed }.keys.mapNotNull { p ->
        (if (p.host == PluginHost.HERMES) p.folder else list.await()?.let { parsePluginInfo(it, p.id) }?.root)?.let { p to it }
    }.toMap()
    val hashes = if (roots.isEmpty() || bundled.isEmpty()) emptyMap() else part { parseHashes(now(pluginHashCommand(roots), connection).out) }.orEmpty()
    val questions = found[AppPlugin.QUESTIONS] as? PluginState.Installed
    val queueing = if (questions != null && questions.own == null && !questions.theirs)
        questionHook("status", connection) else null
    found.mapValues { (p, state) ->
        if (state is PluginState.Installed && state.theirs) state
        else if (state is PluginState.Installed) judged(if (p == AppPlugin.QUESTIONS) state.copy(queueing = queueing) else state, compareFiles(hashes[p].orEmpty(), bundled[p]), bundled[p]) else state
    }
}

// ---- changing it ----

internal sealed interface PluginInstallResult {
    /** [kept]: the folder with the files that this install replaced; [note]: extra plain note (e.g. git/shared folder left in place). */
    data class Success(val info: PluginInfo, val initialized: Boolean, val kept: String? = null, val note: String? = null) : PluginInstallResult
    /** Nothing was changed: these are in the way, and only the user says whether they may be replaced. */
    data class Asks(val clashes: List<PluginClash>) : PluginInstallResult
    data class Failure(val step: String, val message: String) : PluginInstallResult
}

/** Something on the server that an install would replace and that is not the app's. [id] is made from what was seen, so a yes counts only for that. */
internal data class PluginClash(val id: String, val what: String, val becomes: String, val file: String? = null, val root: String? = null)

/** Sets T to what is at a path: "-" nothing, "link", "other" (a folder or a device), "unread", or the file's hash. */
private const val TOKEN_SH = "t() { if [ -L \"\$1\" ]; then T=link; elif [ ! -e \"\$1\" ]; then T=-; elif [ ! -f \"\$1\" ]; then T=other; else " +
    "T=\$(sha256sum < \"\$1\" 2>/dev/null || shasum -a 256 < \"\$1\" 2>/dev/null || python3 -I -c 'import hashlib,sys; print(hashlib.sha256(sys.stdin.buffer.read()).hexdigest())' < \"\$1\" 2>/dev/null); " +
    "T=\${T%% *}; [ -n \"\$T\" ] || T=unread; fi; }; "

/** Says what is in the plugin's folder where an install would write. It only looks. */
internal fun lookCommand(plugin: AppPlugin): String = "sh -c " + shq(TOKEN_SH + "d=${plugin.shellFolder}; if [ -L \"\$d\" ]; then echo dir-link; elif [ -e \"\$d\" ] && [ ! -d \"\$d\" ]; then echo dir-other; fi; " +
    "for f in ${plugin.files.joinToString(" ")}; do t \"\$d/\$f\"; echo \"\$T \$f\"; done; echo look-done") + " # plugin-look"

private val LOOK_TOKEN = Regex("""^(?:-|link|other|unread|[0-9a-f]{64})$""")

/** The look's answer by file, or null when it is not whole or contains an unexpected token. */
internal fun parseLook(plugin: AppPlugin, out: String): Map<String, String>? {
    val lines = out.lines().map { it.trim() }
    if ("look-done" !in lines) return null
    val at = lines.filter { ' ' in it }.associate { it.substringAfter(' ') to it.substringBefore(' ') }
    if (!at.keys.containsAll(plugin.files)) return null
    if (plugin.files.any { !LOOK_TOKEN.matches(at.getValue(it)) }) return null
    return at
}

/** Deletes the plugin's own files, each only while it still has the hash in [names]. What the user changed, and backups, stay. */
internal fun removeFilesCommand(plugin: AppPlugin, names: Map<String, String>): String = "sh -c " + shq(TOKEN_SH + "d=${plugin.shellFolder}; r=0; " +
    names.entries.joinToString("") { (name, hash) -> "t \"\$d/$name\"; [ \"\$T\" != $hash ] || rm -f \"\$d/$name\" \"\$d/.$name.old\" \"\$d/.$name.tmp\" || r=1; " } +
    "rmdir \"\$d\" 2>/dev/null; exit \$r") + " # plugin-files-remove"

internal fun ExecResult.said(fallback: String): String {
    val detail = (err + "\n" + out).lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(4).joinToString(" ").take(300)
    return if (detail.isNotBlank()) "$fallback (exit $exit): $detail" else "$fallback (exit $exit)."
}

/** Installs that run now, by connection and plugin: a second tap, or the other screen, starts no second one. */
private val installing = HashSet<Pair<Any, AppPlugin>>()

/**
 * Installs or updates [plugin]: the bundled [files] go to its one folder on the server, herdr (or Hermes) is told to use
 * them, and the result is read back. It uses no sudo and deletes nothing. A folder of the user's own is never written to.
 * [update] preserves the server's enabled flag even on a phone that has no previous check.
 * [had] is what an update replaces: the switch keeps replaced files in a private backup folder, and a Board
 * must answer with the same store before and after. Whatever else is in the way is asked about before anything is written;
 * [agreed] has the ids of what the user let it replace. [keepReadme] leaves an edited README there. A step that fails takes
 * the steps before it back.
 */
internal suspend fun installPlugin(
    plugin: AppPlugin, herdr: Herdr, connection: Any, files: Map<String, ByteArray>, bundledVersion: String?,
    stillCurrent: () -> Boolean, onProgress: (String) -> Unit, had: PluginState.Installed? = null,
    agreed: Set<String> = emptySet(), keepReadme: Boolean = false, update: Boolean = had != null,
): PluginInstallResult {
    val mine = connection to plugin
    if (!synchronized(installing) { installing.add(mine) })
        return PluginInstallResult.Failure("Already running", "This plugin is being installed right now.")
    try { return install(plugin, herdr, connection, files, bundledVersion, stillCurrent, onProgress, had, agreed, keepReadme, update) }
    finally { synchronized(installing) { installing.remove(mine) } }
}

/** Writes standard input to [file] and fails when it is not the file with [sum]. A broken [file] stays for the next upload to replace: an install never deletes. */
internal fun uploadCommand(file: String, sum: String): String =
    "cat > $file && { h=\$(sha256sum < $file 2>/dev/null || shasum -a 256 < $file 2>/dev/null || " +
        "python3 -I -c 'import hashlib,sys; print(hashlib.sha256(sys.stdin.buffer.read()).hexdigest())' < $file 2>/dev/null); [ \"\${h%% *}\" = $sum ]; } || " +
        "{ echo 'The file did not arrive whole. Nothing was replaced.' >&2; exit 1; }"

private suspend fun install(
    plugin: AppPlugin, herdr: Herdr, connection: Any, files: Map<String, ByteArray>, bundledVersion: String?,
    stillCurrent: () -> Boolean, onProgress: (String) -> Unit, had: PluginState.Installed?, agreed: Set<String>, keepReadme: Boolean, update: Boolean,
): PluginInstallResult {
    var stageId: String? = null
    suspend fun cleanupAndFail(step: String, message: String): PluginInstallResult.Failure {
        if (stillCurrent()) {
            stageId?.let { sid -> runCatching { herdr.now(PluginSwitch.cleanStageCommand(plugin, sid), connection, 20) } }
        }
        return PluginInstallResult.Failure(step, message)
    }
    suspend fun disconnected() = cleanupAndFail("Connection", "The server connection changed while installing. Reconnect and retry.")
    if (plugin.host == PluginHost.HERDR && herdr.backend == Backend.CORE)
        return cleanupAndFail("Backend", "herdr-core cannot run Herdr plugins. Switch this server to the herdr backend first.")
    plugin.files.firstOrNull { files[it]?.isNotEmpty() != true }?.let { return cleanupAndFail("Bundle", "Bundled plugin file $it is missing.") }

    if (!stillCurrent()) return disconnected()
    onProgress("Checking for unfinished changes...")
    if (had?.serverOwn == true)
        return cleanupAndFail("Checking plugin", "This server uses its own approval tool.")
    val rec = herdr.now(PluginSwitch.recoverCommand(herdr, plugin), connection, 40)
    if (rec.exit != 0) {
        val rj = PluginSwitch.parseResult(rec.out)
        return cleanupAndFail("Recovering previous install", rj?.optString("message")?.ifBlank { null } ?: rec.said("An interrupted install could not be restored"))
    }

    onProgress("Looking at what is there...")
    val looked = herdr.now(lookCommand(plugin), connection).out
    val movingBridge = plugin == AppPlugin.HERDR_BRIDGE && had?.own == plugin.folder && "dir-link" in looked
    if (!movingBridge && "dir-link" in looked) return cleanupAndFail("Looking at the server", "${plugin.folder} is a link to another folder, which the app leaves alone. Nothing was changed.")
    val saw = if (movingBridge) plugin.files.associateWith { "-" } else parseLook(plugin, looked) ?: return cleanupAndFail("Looking at the server", "${plugin.folder} could not be read. Nothing was changed.")
    if ("dir-other" in looked) return cleanupAndFail("Looking at the server", "${plugin.folder} is not a folder. Nothing was changed.")
    saw.entries.firstOrNull { it.value == "other" }?.let { return cleanupAndFail("Looking at the server", "${plugin.folder}/${it.key} is not a file. Nothing was changed.") }
    val was = if (plugin.host == PluginHost.HERMES) null
        else herdr.pluginInfo(plugin.id, connection) ?: return cleanupAndFail("Looking at the server", "$NO_LIST Nothing was changed.")
    val toStage = plugin.files.filter { !(keepReadme && it == "README.md") }.associateWith { sha256(files.getValue(it)) }
    val clashes = saw.filter { (name, at) -> at != "-" && at != toStage[name] && !ShippedPlugins.has(plugin, name, at) && !(keepReadme && name == "README.md") }.map { (name, at) ->
        PluginClash("$name $at", "${plugin.folder}/$name " + (if (at == "link") "is a link of your own" else if (at == "unread") "can't be read" else "was changed, or is not from the app"), "the app's $name", file = name)
    }
    val changed = had?.changed == true && had.own == null
    clashes.filter { it.id !in agreed && !(changed && it.file != null) }.let { if (it.isNotEmpty()) return PluginInstallResult.Asks(it) }

    if (update && was?.installed == true && !was.ours(plugin))
        return cleanupAndFail("Checking plugin", "Use Install to replace an external copy.")
    plugin.answersInfo?.let { script ->
        if (!ShippedPlugins.has(plugin, script, toStage.getValue(script)))
            return cleanupAndFail("Checking bundle", PLUGIN_CHANGED)
    }
    if (was?.installed == true && !was.ours(plugin) && had?.own != was.root) {
        val root = was.root ?: return cleanupAndFail("Checking plugin", "The old plugin folder could not be verified.")
        val clash = PluginClash("root $root", root, plugin.folder, root = root)
        if (clash.id !in agreed) return PluginInstallResult.Asks(listOf(clash))
    }
    val restartLoop = plugin == AppPlugin.LOOP && was?.installed == true && (update || !was.ours(plugin) || toStage.any { (name, hash) -> saw[name] != hash })
    if (restartLoop) {
        stopLoops(herdr, connection, stillCurrent)?.let { return cleanupAndFail("Stopping loops", it) }
        if (!stillCurrent()) return disconnected()
    }

    val sid = java.util.UUID.randomUUID().toString()
    stageId = sid
    onProgress("Preparing staging folder...")
    val prep = herdr.now(PluginSwitch.prepareStageCommand(plugin, sid), connection)
    if (prep.exit != 0) return cleanupAndFail("Preparing staging folder", prep.said("Could not prepare staging folder"))
    val stagePath = PluginSwitch.stageDir(plugin, sid)
    toStage.entries.forEachIndexed { index, (name, sum) ->
        if (!stillCurrent()) return disconnected()
        onProgress("Uploading $name (${index + 1}/${toStage.size})...")
        val command = uploadCommand("$stagePath/$name", sum)
        val put = herdr.commands?.input(command, files.getValue(name), connection) ?: herdr.transport.execInputNow(command, files.getValue(name), 30, connection)
        if (put.exit != 0) return cleanupAndFail("Uploading $name", put.said("Could not upload $name"))
    }
    if (!stillCurrent()) return disconnected()

    val initialize = plugin != AppPlugin.BOARD && !update
    onProgress("Verifying and switching ${plugin.label} plugin...")
    val sw = herdr.now(PluginSwitch.switchCommand(herdr, plugin, sid, toStage, update, keepReadme, bundledVersion, initialize, saw, was), connection, 120)
    stageId = null
    val res = PluginSwitch.parseResult(sw.out)
    if (sw.exit != 0 || res?.opt("ok") != true) {
        val step = res?.optString("step")?.ifBlank { null } ?: "Installing plugin"
        val msg = res?.optString("message")?.ifBlank { null } ?: sw.said("Could not install ${plugin.label}")
        return cleanupAndFail(step, msg)
    }
    val movedKept = res.optString("kept").ifBlank { null }
    val note = when (res.optString("kept_reason")) {
        "git" -> "The old folder is a git checkout, so it was only unregistered and left in place."
        "shared" -> "The old folder holds other files, so it was only unregistered and left in place."
        else -> null
    }
    val info = PluginInfo(
        installed = true,
        enabled = res.optBoolean("enabled", true),
        root = res.optString("root").ifBlank { null },
        version = res.optString("version").ifBlank { bundledVersion },
    )
    if (plugin == AppPlugin.QUESTIONS && info.enabled) {
        val issue = herdr.questionHook("on", connection)
        if (issue != null) return PluginInstallResult.Failure("Questions installed", issue)
    }
    return PluginInstallResult.Success(info, res.optBoolean("initialized"), movedKept, note)
}

/** What a tap on a plugin's row can do. */
internal enum class PluginAct(val label: String) { INSTALL("Install"), UPDATE("Update"), ENABLE("Turn on"), DISABLE("Turn off"), REMOVE("Remove") }

private fun switchCommand(herdr: Herdr, plugin: AppPlugin, act: PluginAct): String = when {
    plugin.host == PluginHost.HERMES && act == PluginAct.ENABLE -> "$HERMES plugins enable --no-allow-tool-override ${plugin.id}"
    plugin.host == PluginHost.HERMES -> "$HERMES plugins disable ${plugin.id}"
    act == PluginAct.DISABLE -> herdr.cmd("plugin", "disable", plugin.id)
    else -> herdr.cmd("plugin", if (act == PluginAct.ENABLE) "enable" else "unlink", plugin.id)
}

/** Turns [plugin] on, or takes it out of herdr or Hermes, with the files and links that an install put there. Null when it worked, else the server's words. */
private const val LOOP_STOP_FAILED = "Loops may still run. Check the server and retry shutdown before removing files."
private const val LOOP_LEFT = "The connection or screen changed. Check Loop again."

/** The installed files may be edited. Run only the APK copy, with no import from that folder. */
private suspend fun stopLoops(herdr: Herdr, connection: Any, current: () -> Boolean): String? {
    val command = "${herdr.PY} -I -B - shutdown"
    return try {
        val code = ShippedPlugins.loop()
        if (!current()) return LOOP_LEFT
        val result = herdr.commands?.input(command, code, connection) ?: herdr.transport.execInputNow(command, code, 20, connection)
        val reply = JSONObject(result.out)
        if (result.exit == 0 && reply.opt("ok") == true && reply.opt("running") == false) null else LOOP_STOP_FAILED
    } catch (e: CancellationException) { throw e } catch (_: Exception) { LOOP_STOP_FAILED }
}

internal suspend fun switchPlugin(plugin: AppPlugin, act: PluginAct, herdr: Herdr, connection: Any, current: () -> Boolean = { true }): String? {
    // The tab that the install opened goes with it. Its program must be asked before herdr forgets the plugin; a tab that stays does no harm.
    val info = if ((act == PluginAct.REMOVE || act == PluginAct.DISABLE) && plugin.host == PluginHost.HERDR) herdr.pluginInfo(plugin.id, connection) else null
    if ((act == PluginAct.REMOVE || act == PluginAct.DISABLE) && plugin == AppPlugin.ADVICE) {
        val root = info?.root ?: return "Could not find the recommendation service to stop it."
        val reply = herdr.callPlugin(root, "advice.py", "stop", JSONObject().put("source", if (act == PluginAct.DISABLE) "switch" else "remove"), connection, "recommendations", 150)
        if (reply.optJSONObject("error")?.optString("code") == "changed") return PLUGIN_CHANGED
        if (reply.opt("ok") != true || reply.opt("running") != false) return "Could not confirm that the recommendation service stopped."
    }
    if ((act == PluginAct.REMOVE || act == PluginAct.DISABLE) && plugin == AppPlugin.LOOP) {
        if (info?.root == null) return LOOP_STOP_FAILED
        stopLoops(herdr, connection, current)?.let { return it }
    }
    if (!current()) return LOOP_LEFT
    if (plugin == AppPlugin.QUESTIONS && act in setOf(PluginAct.DISABLE, PluginAct.REMOVE)) {
        if (info == null) return "Could not check which copy of Questions is installed."
        if (info.ours(plugin)) herdr.questionHook("off", connection)?.let { return it }
    }
    if (act == PluginAct.REMOVE && plugin.links.isNotEmpty()) herdr.now(unlinkCommand(plugin), connection).let {
        if (it.exit != 0) return it.said("Nothing was removed. The command in ~/.local/bin could not be deleted")
    }
    if (act == PluginAct.REMOVE && plugin == AppPlugin.HERMES_TELEGRAM) try {
        info?.root?.let { herdr.callPlugin(it, "hermes_telegram.py", "close", JSONObject(), connection, plugin.label) }
    } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    if (!current()) return LOOP_LEFT
    herdr.now(switchCommand(herdr, plugin, act), connection, 40).let { if (it.exit != 0) return it.said("${act.label} didn't work") }
    if (plugin == AppPlugin.QUESTIONS && act == PluginAct.ENABLE) return herdr.questionHook("on", connection)
    if (act != PluginAct.REMOVE || plugin.host == PluginHost.HERDR && info?.ours(plugin) != true) return null
    val looked = herdr.now(lookCommand(plugin), connection).out
    val ours = parseLook(plugin, looked).orEmpty().filter { (name, at) -> ShippedPlugins.has(plugin, name, at) }
    if ("dir-link" in looked || ours.isEmpty()) return null
    if (!current()) return LOOP_LEFT
    return herdr.now(removeFilesCommand(plugin, ours), connection).let { if (it.exit == 0) null else it.said("The plugin is off, but not all of its files in ${plugin.folder} could be deleted") }
}

/** A manifest path without its trailing slashes, which the shell must never see. */
internal fun trimmedLeaf(path: String): String = path.trimEnd('/')

/**
 * Whether [path] from [plugin]'s manifest may be deleted as a leftover: the same rule the manifest check
 * enforces, compared after the trim. A link hiding behind a trailing slash does not pass.
 */
internal fun leafAllowed(plugin: AppPlugin, path: String): Boolean {
    val t = trimmedLeaf(path)
    if (t.isEmpty()) return false
    val parts = t.split('/')
    if (parts.any { it.isEmpty() || it == "." } || !LEAF_RE.matches(t) || ".." in parts) return false
    return t == plugin.home || t == ".local/state/herdr-${plugin.key}" ||
        t == ".local/state/herdr/plugins/${plugin.id}" || t.startsWith(".local/state/herdr/plugins/${plugin.id}/")
}

/**
 * The shell that removes one leftover [path] (already trimmed). Every folder from $HOME down to the leaf
 * must be no link, else nothing runs and the shell says the link is left alone; with no $HOME it does
 * nothing and says that. The rm is one quoted word, never a glob, and a read-back says what is left.
 */
internal fun removeLeftoverCommand(path: String): String {
    val quoted = "\"\$HOME/$path\""
    return "H=\${HOME%/}; if [ -z \"\$H\" ]; then echo 'no HOME, left alone'; exit 4; fi; " +
        "if [ -L \"\$H\" ]; then echo 'a link, left alone'; exit 3; fi; " +
        "d=$quoted; while :; do " +
        "if [ -L \"\$d\" ]; then echo 'a link, left alone'; exit 3; fi; " +
        "[ \"\$d\" = \"\$H\" ] && break; " +
        "d=\$(dirname \"\$d\"); case \"\$d/\" in \"\$H\"/*) ;; *) echo 'a link, left alone'; exit 3;; esac; " +
        "done; " +
        "rm -rf $quoted; test ! -e $quoted && test ! -L $quoted || { echo 'still there'; exit 1; } # leftover $path"
}

/**
 * What removing a plugin's `leaves` left behind: [kept] names every path still there and counts as a failure;
 * [leftAlone] names links that were deliberately left alone and said, which does not.
 */
internal data class LeftoverResult(
    val removed: List<String>, val kept: List<String>, val leftAlone: List<String> = emptyList(),
    val failure: String? = null,
)

/**
 * Deletes every `leaves` path of an uninstalled [plugin], one quoted word per command, never a glob, never
 * following a link (a link is refused and said). Reads each path back and says what is left. Throws when the
 * connection breaks, so the caller says that instead of a half-done list.
 */
internal suspend fun removeLeftovers(
    plugin: AppPlugin, herdr: Herdr, connection: Any,
    stillCurrent: () -> Boolean, onProgress: (String) -> Unit,
): LeftoverResult {
    // Unlinking Loop outside the app can leave its worker running without an installed plugin.
    if (plugin == AppPlugin.LOOP) {
        stopLoops(herdr, connection, stillCurrent)?.let { return LeftoverResult(emptyList(), emptyList(), failure = it) }
    }
    val removed = mutableListOf<String>()
    val kept = mutableListOf<String>()
    val leftAlone = mutableListOf<String>()
    for (path in PluginSpecs.spec(plugin.key).leaves) {
        val trimmed = trimmedLeaf(path)
        if (!leafAllowed(plugin, path)) {
            kept += "$path (not allowed, left alone)"
            continue
        }
        if (!stillCurrent()) throw java.io.IOException("The server connection changed during removal. Reconnect and retry.")
        onProgress("Removing $trimmed...")
        val said = herdr.now(removeLeftoverCommand(trimmed), connection)
        if (said.exit == 0) removed += trimmed
        else if (said.exit == 3) leftAlone += "$trimmed (a link, left alone)"
        else if (said.exit == 4) kept += "$trimmed (no HOME, left alone)"
        else kept += trimmed
    }
    return LeftoverResult(removed, kept, leftAlone)
}

/** What an install of [plugin] turns on in the app, or null when it has no switch. */
private fun turnsOn(plugin: AppPlugin, server: String): String? = plugin.switches.takeIf { it.isNotEmpty() }
    ?.joinToString("\n") { "This also turns on, for $server: ${it.label}. ${it.does}" }

/** Everything that [act] will do, for the one question before it starts. */
internal fun pluginConfirmation(plugin: AppPlugin, act: PluginAct, state: PluginState, server: String, user: String, version: String?): String {
    val who = if (user.isBlank()) "" else " as $user"
    val hermes = plugin.host == PluginHost.HERMES
    val program = if (hermes) "Hermes" else "herdr"
    val command = if (hermes) "hermes plugins" else "herdr plugin"
    val restart = if (plugin == AppPlugin.QUESTIONS) {
        when {
            act == PluginAct.DISABLE || act == PluginAct.REMOVE -> "\n\nOnly the Questions hook added by this app is removed from ~/.claude/settings.json."
            act == PluginAct.UPDATE && state is PluginState.Installed && !state.enabled -> "\n\nQuestions stays off. No agent settings change."
            else -> "\n\n$QUESTION_HOOK_NOTICE"
        }
    } else if (plugin == AppPlugin.LOOP && (act in setOf(PluginAct.DISABLE, PluginAct.REMOVE, PluginAct.UPDATE) || state is PluginState.Installed))
        "\n\nThis ends every loop on $server. A prompt already sent cannot be recalled."
    else if (hermes) "\n\nHermes loads the change the next time its gateway restarts. The app does not restart it." else ""
    return when (act) {
        PluginAct.INSTALL, PluginAct.UPDATE -> {
            val had = state as? PluginState.Installed
            val own = had?.own
            val replacing = had?.theirs == true || own != null
            listOfNotNull(
                "The app copies version ${version ?: "in this app"} of the ${plugin.label} plugin to $server$who. It writes ${plugin.files.dropLast(1).joinToString(", ")} and ${plugin.files.last()} into ${plugin.folder}${if (plugin.links.isEmpty()) "" else ", and puts a link to its program in ~/.local/bin"}.",
                if (replacing) buildString {
                    append("This replaces the existing copy on $server")
                    if (own != null) append(" (currently at $own)")
                    if (had?.theirs == true) append(" and its command in ~/.local/bin or ~/bin")
                    append(". The old copy moves (never deleted) to $REPLACED_DIR/${plugin.key}-<date-time>/ with a note of where it came from. A git checkout or a folder holding other files is only unregistered and left in place. Your requests, keys, cards, and settings stay as they are.")
                } else null,
                "Then it runs:\n" + if (hermes) "$command validate ${plugin.folder}\n$command enable --no-allow-tool-override ${plugin.id}"
                    else "$command link ${plugin.folder}" + if (plugin.answersInfo != null) "\npython3 ${plugin.folder}/${plugin.answersInfo} info" else "",
                "This copy was changed on $server, and the app's copy does not have those changes.".takeIf { had?.changed == true },
                "The app keeps the changed files under $REPLACED_DIR.".takeIf { had?.changed == true && own == null },
                "The cards and their history stay where they are. The new version has no \"todo\" column: a card there is shown in \"backlog\", and an agent that still writes \"todo\" gets \"backlog\". If the new copy does not open the same board, the install stops and puts everything back.".takeIf { plugin == AppPlugin.BOARD && (act == PluginAct.UPDATE || replacing) },
                "If you set a coordinator, the app asks it about approval requests and open questions by default. You can turn this off for each server under Coordinator recommendations.".takeIf { PluginSetting.COORDINATOR_ADVICE in plugin.settings },
                turnsOn(plugin, server).takeIf { act == PluginAct.INSTALL },
                "Then it opens the Hermes Telegram tab in herdr.".takeIf { plugin == AppPlugin.HERMES_TELEGRAM && act == PluginAct.INSTALL },
                if (plugin == AppPlugin.QUESTIONS) "If the app cannot add the hook, Questions stays installed. You can set up the hook by hand."
                else "If something of your own is in the way, the app asks you before it writes anything. If a step fails, it takes the steps before it back.",
                "The plugin's own install uses no sudo and deletes nothing of yours.",
            ).joinToString("\n\n") + restart
        }
        PluginAct.DISABLE -> when (plugin) {
            AppPlugin.QUESTIONS -> "Turn off Questions on $server?" + restart
            AppPlugin.APPROVAL_CODE -> "The app will stop generating approval codes for $server. Your key stays on the server."
            AppPlugin.APPROVAL_QUEUE -> "The app will stop showing approval requests from $server. Your requests stay on the server."
            else -> "Turn off ${plugin.label} on $server? Its files and settings stay on the server." + restart
        }
        PluginAct.ENABLE -> "The plugin is on $server but turned off. The app runs $command enable ${plugin.id}$who." + restart
        PluginAct.REMOVE -> "The app runs $command ${if (hermes) "disable" else "unlink"} ${plugin.id} on $server$who. $program stops using the plugin. ${if (plugin.links.isEmpty()) "" else "The app also deletes its own link in ~/.local/bin. "}${if (plugin == AppPlugin.HERMES_TELEGRAM) "The app also closes its tab in herdr. " else ""}Then it deletes the plugin's own files. A file that you changed stays in ${plugin.folder}, and so does a backup. You can install it again here. Its settings stay as they are, and show again if you install it again." +
            (if (plugin.keeps.isEmpty()) "" else " ${plugin.keeps} stays on the server too, and works again after a new install.") + restart
    }
}
