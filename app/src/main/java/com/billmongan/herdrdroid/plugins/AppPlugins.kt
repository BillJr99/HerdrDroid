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
    data class Unknown(val why: String) : PluginState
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
        val serverOwn: Boolean = false) : PluginState
}

private const val PROBE_END = "probe-done"

// ---- the commands that a plugin puts in ~/.local/bin ----

internal const val REPLACED_DIR = "~/.local/share/herdrdroid/replaced"
private val STAMP_RE = Regex("""[0-9]{8}-[0-9]{6}(?:-[a-f0-9]{4,8})?""")

private fun replaceStamp(): String =
    java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())

private fun PluginLink.at() = "\"\$HOME/.local/bin/$name\""
/** Whether the link is there and is the app's: it points to exactly the plugin's own file. */
private fun PluginLink.ours(plugin: AppPlugin) = "{ [ -L ${at()} ] && [ \"\$(readlink ${at()})\" = \"\$HOME/${plugin.home}/$file\" ]; }"

/** Says of each link whether it is the app's, and whether an external command answers `info` with this plugin's id. It only looks. */
internal fun linkProbe(plugin: AppPlugin): String = plugin.links.joinToString("") { l ->
    val idCheck = """python3 -I -c 'import json,sys; d=json.load(sys.stdin); sys.exit(0 if isinstance(d,dict) and d.get("plugin_id")==sys.argv[1] else 1)' ${shq(plugin.id)}"""
    "${l.ours(plugin)} && echo link-${l.name}; " +
        "for q in ${askToolFinder(l.name)}; do if [ -x \"\$q\" ]; then if [ \"\$q\" = ${l.at()} ] && ${l.ours(plugin)}; then :; else echo theirs-${l.name}; \"\$q\" info </dev/null 2>/dev/null | $idCheck && echo app-id-${l.name} || echo server-own-${l.name}; fi; break; fi; done; "
}

private const val LINK_TAKEN = 3
private const val SERVER_OWN_TOOL = 4

/**
 * Checks fixed paths ~/.local/bin/<name> and ~/bin/<name> without following symlinks.
 * Requires any existing external command to answer `info` with the expected plugin_id.
 * For approval-queue and approval-code, also refuses if the server runs its own non-app queue tool.
 */
internal fun checkForeignLinksCommand(plugin: AppPlugin): String {
    val pairs = plugin.links.joinToString(" ") { shq("${it.name}:${it.file}") }
    val checkQueue = if (plugin == AppPlugin.APPROVAL_QUEUE || plugin == AppPlugin.APPROVAL_CODE) "1" else "0"
    val queueMsg = if (plugin == AppPlugin.APPROVAL_CODE) "Used by this server's own approval tool. The app leaves it as it is."
        else "This server uses its own approval tool. The app leaves it as it is."
    val py = """import glob, json, os, subprocess, sys
home = os.environ.get("HOME", "")
phome, pid, check_q, q_home, q_id, q_msg = sys.argv[1:7]
def has_id(path, expected):
    if not (os.path.isfile(path) and os.access(path, os.X_OK)):
        return False
    try:
        r = subprocess.run([path, "info"], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=5)
        if r.returncode != 0:
            return False
        d = json.loads(r.stdout.decode("utf-8", "replace"))
        return isinstance(d, dict) and d.get("plugin_id") == expected
    except Exception:
        return False
def find_tool(default):
    short = default[5:] if default.startswith("user-") else default
    dirs = [os.path.join(home, ".local/bin"), os.path.join(home, "bin"), "/usr/local/bin", "/opt/homebrew/bin", "/usr/bin", "/bin"]
    cands = [os.path.join(d, default) for d in dirs] + [os.path.join(d, short) for d in dirs]
    for rel in (".local/bin", "bin"):
        cands.extend(sorted(glob.glob(os.path.join(home, rel, f"*-{short}"))))
    for p in cands:
        if os.path.isfile(p) and os.access(p, os.X_OK):
            return p
    return None
if check_q == "1":
    q_ours = os.path.join(home, q_home, "$QUEUE_TOOL")
    qp = find_tool("$QUEUE_TOOL")
    if qp and not (os.path.islink(qp) and os.readlink(qp) == q_ours):
        if not has_id(qp, q_id):
            sys.stderr.write(q_msg + "\n")
            sys.exit($SERVER_OWN_TOOL)
for spec in sys.argv[7:]:
    name, fname = spec.split(":", 1)
    ours = os.path.join(home, phome, fname)
    for rel in (".local/bin", "bin"):
        p = os.path.join(home, rel, name)
        if not os.path.lexists(p):
            continue
        if os.path.islink(p) and os.readlink(p) == ours:
            continue
        if os.path.isdir(p) and not os.path.islink(p):
            sys.stderr.write(f"Something else has the name {name} in ~/{rel}. The app leaves it as it is.\n")
            sys.exit($LINK_TAKEN)
        if not has_id(p, pid):
            sys.stderr.write(f"Something else has the name {name} in ~/{rel}. The app leaves it as it is.\n")
            sys.exit($LINK_TAKEN)
"""
    return "python3 -I -c ${shq(py)} ${shq(plugin.home)} ${shq(plugin.id)} $checkQueue ${shq(AppPlugin.APPROVAL_QUEUE.home)} ${shq(AppPlugin.APPROVAL_QUEUE.id)} ${shq(queueMsg)} $pairs # link-foreign-check"
}

/** Read-only end check after replacing approval-queue or approval-code: verifies queue `info` and code `status`. */
internal fun endCheckCommand(plugin: AppPlugin): String {
    val py = """import glob, json, os, subprocess, sys
home = os.environ.get("HOME", "")
q_id = sys.argv[1]
def find_tool(default):
    short = default[5:] if default.startswith("user-") else default
    dirs = [os.path.join(home, ".local/bin"), os.path.join(home, "bin"), "/usr/local/bin", "/opt/homebrew/bin", "/usr/bin", "/bin"]
    cands = [os.path.join(d, default) for d in dirs] + [os.path.join(d, short) for d in dirs]
    for rel in (".local/bin", "bin"):
        cands.extend(sorted(glob.glob(os.path.join(home, rel, f"*-{short}"))))
    for p in cands:
        if os.path.isfile(p) and os.access(p, os.X_OK):
            return p
    return None
qp = find_tool("$QUEUE_TOOL")
if qp:
    r = subprocess.run([qp, "info"], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=10)
    if r.returncode != 0:
        sys.stderr.write("Approval queue did not answer info after replacement.\n")
        sys.exit(1)
    try:
        d = json.loads(r.stdout.decode("utf-8", "replace"))
    except Exception:
        d = None
    if not isinstance(d, dict) or d.get("plugin_id") != q_id:
        sys.stderr.write("Approval queue returned an unexpected plugin_id after replacement.\n")
        sys.exit(1)
cp = find_tool("$CODE_TOOL")
if cp:
    r = subprocess.run([cp, "status"], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=10)
    if r.returncode != 0:
        sys.stderr.write("Approval code tool did not answer status after replacement.\n")
        sys.exit(1)
"""
    return "python3 -I -c ${shq(py)} ${shq(AppPlugin.APPROVAL_QUEUE.id)} # end-check ${plugin.key}"
}

/** Checks that the newly placed program in the app's plugin folder starts and answers read-only `info`. */
internal fun checkNewProgramCommand(plugin: AppPlugin): String = "sh -c " + shq(plugin.links.joinToString("") { l ->
    val file = "\"\$HOME/${plugin.home}/${l.file}\""
    "chmod 755 $file && $file info </dev/null >/dev/null || { echo 'The program does not start on this server. It needs Python 3 at /usr/bin/python3.' >&2; exit 1; }; "
} + "exit 0") + " # program-check"

/**
 * Moves external copies of [plugin]'s commands in ~/.local/bin and ~/bin into
 * ~/.local/share/herdrdroid/replaced/<plugin>-<stamp>/ without following symlinks, writing where.txt.
 * With [restore] = true, moves them back.
 */
internal fun moveOldLinksCommand(plugin: AppPlugin, stamp: String, restore: Boolean = false): String {
    require(STAMP_RE.matches(stamp))
    val pairs = plugin.links.joinToString(" ") { shq("${it.name}:${it.file}") }
    val mode = if (restore) "restore" else "move"
    val py = """import os, sys
home = os.environ.get("HOME", "")
key, phome, stamp, mode = sys.argv[1:5]
rep = os.path.join(home, ".local/share/herdrdroid/replaced", f"{key}-{stamp}")
note = os.path.join(rep, "where.txt")
if mode == "move":
    moved = []
    for spec in sys.argv[5:]:
        name, fname = spec.split(":", 1)
        ours = os.path.join(home, phome, fname)
        for tag, rel in (("local-bin", ".local/bin"), ("bin", "bin")):
            src = os.path.join(home, rel, name)
            if not os.path.lexists(src):
                continue
            if os.path.islink(src) and os.readlink(src) == ours:
                continue
            os.makedirs(rep, mode=0o700, exist_ok=True)
            dst = os.path.join(rep, f"{tag}-{name}")
            os.rename(src, dst)
            moved.append(src)
    if moved:
        with open(note, "a", encoding="utf-8") as f:
            for m in moved:
                f.write(f"Moved from {m}\n")
        print("moved-links")
else:
    if os.path.isdir(rep):
        for spec in sys.argv[5:]:
            name, _ = spec.split(":", 1)
            for tag, rel in (("local-bin", ".local/bin"), ("bin", "bin")):
                dst = os.path.join(rep, f"{tag}-{name}")
                src = os.path.join(home, rel, name)
                if os.path.lexists(dst) and not os.path.lexists(src):
                    os.rename(dst, src)
        if os.path.isfile(note) and not [x for x in os.listdir(rep) if x != "where.txt"]:
            os.remove(note)
        try:
            os.rmdir(rep)
        except OSError:
            pass
"""
    val tag = if (restore) "link-restore" else "link-move"
    return "python3 -I -c ${shq(py)} ${shq(plugin.key)} ${shq(plugin.home)} ${shq(stamp)} $mode $pairs # $tag"
}

/**
 * Records the currently registered external plugin_root of [plugin] in a private pending file on the server
 * using only fixed app arguments (zero server text in any shell command).
 */
internal fun snapshotOldRootCommand(herdr: Herdr, plugin: AppPlugin, stamp: String): String {
    require(STAMP_RE.matches(stamp))
    val py = """import json, os, sys
home = os.environ.get("HOME", "")
pid, key, phome, stamp = sys.argv[1:5]
ours = os.path.normpath(os.path.join(home, phome))
data = json.load(sys.stdin)
plugins = (data.get("result") or {}).get("plugins") or []
root = ""
for p in plugins:
    if p.get("plugin_id") == pid:
        r = (p.get("plugin_root") or "").strip()
        if r and os.path.normpath(r) != ours:
            root = r
        break
base = os.path.join(home, ".local/share/herdrdroid/replaced")
os.makedirs(base, mode=0o700, exist_ok=True)
pend = os.path.join(base, f".pending-{key}-{stamp}")
if root:
    fd = os.open(pend, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        f.write(root)
    print("snapshot-saved")
"""
    return "${herdr.cmd("plugin", "list", "--json")} | python3 -I -c ${shq(py)} ${shq(plugin.id)} ${shq(plugin.key)} ${shq(plugin.home)} ${shq(stamp)} # root-snapshot"
}

/**
 * Moves the previously registered standalone plugin folder (or symlink, without following it) to
 * ~/.local/share/herdrdroid/replaced/<plugin>-<stamp>/ with where.txt.
 * Git checkouts and folders holding extra files are left untouched and reported via stdout.
 * With [restore] = true, moves a moved copy back to its original path.
 */
internal fun moveOldFolderCommand(plugin: AppPlugin, stamp: String, restore: Boolean = false): String {
    require(STAMP_RE.matches(stamp))
    val mode = if (restore) "restore" else "move"
    val allowed = plugin.files.joinToString(" ") { shq(it) }
    val py = """import os, shutil, sys
home = os.environ.get("HOME", "")
key, phome, stamp, mode = sys.argv[1:5]
allowed = set(sys.argv[5:]) | {"__pycache__", ".DS_Store", "README.md", "plugin.toml", "plugin.json"}
base = os.path.join(home, ".local/share/herdrdroid/replaced")
pend = os.path.join(base, f".pending-{key}-{stamp}")
rep = os.path.join(base, f"{key}-{stamp}")
orig = os.path.join(rep, "original")
note = os.path.join(rep, "where.txt")
ours = os.path.normpath(os.path.join(home, phome))
def is_git(path):
    cur = os.path.abspath(path)
    while True:
        if os.path.exists(os.path.join(cur, ".git")):
            return True
        parent = os.path.dirname(cur)
        if parent == cur:
            return False
        cur = parent
if mode == "move":
    if not os.path.isfile(pend):
        sys.exit(0)
    with open(pend, "r", encoding="utf-8") as f:
        src = f.read().strip()
    if not src or os.path.normpath(src) in (ours, os.path.normpath(home)) or not os.path.lexists(src):
        os.remove(pend)
        sys.exit(0)
    if os.path.islink(src):
        os.makedirs(rep, mode=0o700, exist_ok=True)
        os.rename(src, orig)
        with open(note, "a", encoding="utf-8") as f:
            f.write(f"Moved from {src}\n")
        os.remove(pend)
        print("moved-link")
    elif os.path.isdir(src):
        if is_git(src):
            os.remove(pend)
            print("kept-git")
        elif any(e not in allowed and not e.startswith("backup-") for e in os.listdir(src)):
            os.remove(pend)
            print("kept-shared")
        else:
            os.makedirs(rep, mode=0o700, exist_ok=True)
            shutil.move(src, orig)
            with open(note, "a", encoding="utf-8") as f:
                f.write(f"Moved from {src}\n")
            os.remove(pend)
            print("moved-folder")
    else:
        os.remove(pend)
else:
    if os.path.isfile(pend):
        os.remove(pend)
    if os.path.lexists(orig) and os.path.isfile(note):
        src = ""
        with open(note, "r", encoding="utf-8") as f:
            for line in f:
                if line.startswith("Moved from "):
                    src = line[len("Moved from "):].strip()
        if src and not os.path.lexists(src):
            shutil.move(orig, src)
        if not [x for x in os.listdir(rep) if x != "where.txt"]:
            os.remove(note)
        try:
            os.rmdir(rep)
        except OSError:
            pass
"""
    val tag = if (restore) "folder-restore" else "folder-move"
    return "python3 -I -c ${shq(py)} ${shq(plugin.key)} ${shq(plugin.home)} ${shq(stamp)} $mode $allowed # $tag"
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
    val serverOwnQueue = "server-own-$QUEUE_TOOL" in there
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
    }.mapValues { (p, state) -> withLinks(p, state, there) }
    val roots = found.filterValues { it is PluginState.Installed }.keys.mapNotNull { p ->
        (if (p.host == PluginHost.HERMES) p.folder else list.await()?.let { parsePluginInfo(it, p.id) }?.root)?.let { p to it }
    }.toMap()
    val hashes = if (roots.isEmpty() || bundled.isEmpty()) emptyMap() else part { parseHashes(now(pluginHashCommand(roots), connection).out) }.orEmpty()
    found.mapValues { (p, state) ->
        if (state is PluginState.Installed && state.theirs) state
        else if (state is PluginState.Installed) judged(state, compareFiles(hashes[p].orEmpty(), bundled[p]), bundled[p]) else state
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

/** The look's answer by file, or null when it is not whole. */
internal fun parseLook(plugin: AppPlugin, out: String): Map<String, String>? {
    val lines = out.lines().map { it.trim() }
    if ("look-done" !in lines) return null
    val at = lines.filter { ' ' in it }.associate { it.substringAfter(' ') to it.substringBefore(' ') }
    return at.takeIf { it.keys.containsAll(plugin.files) }
}

/**
 * Puts the uploaded [names] in place when each target still is what the look [saw], and else touches nothing. The file that
 * was there stays beside it as .NAME.old, for [undoFilesCommand].
 */
internal fun placeCommand(plugin: AppPlugin, names: List<String>, saw: Map<String, String>): String = "sh -c " + shq(TOKEN_SH + "d=${plugin.shellFolder}; " +
    names.joinToString("") { "t \"\$d/$it\"; [ \"\$T\" = ${saw.getValue(it)} ] || { echo '$it changed on the server during the install. Nothing was replaced.' >&2; exit 9; }; " } +
    names.joinToString("") { (if (saw[it] == "-") "" else "mv -f \"\$d/$it\" \"\$d/.$it.old\" && ") + "mv -f \"\$d/.$it.tmp\" \"\$d/$it\" || exit 1; " } +
    plugin.answersInfo?.let { "chmod 755 \"\$d/$it\" || exit 1; " }.orEmpty() + "exit 0") + " # plugin-place"

/** Takes [placeCommand] and the uploads back: only a file that this install wrote, by its hash in [wrote], is taken away. */
internal fun undoFilesCommand(plugin: AppPlugin, wrote: Map<String, String>, saw: Map<String, String>): String = "sh -c " + shq(TOKEN_SH + "d=${plugin.shellFolder}; r=0; " +
    wrote.entries.joinToString("") { (name, hash) ->
        val back = if (saw[name] == "-") "t \"\$d/$name\"; [ \"\$T\" != $hash ] || rm -f \"\$d/$name\" || r=1; "
            else "t \"\$d/$name\"; if [ \"\$T\" = $hash ] || [ \"\$T\" = - ]; then t \"\$d/.$name.old\"; if [ \"\$T\" = ${saw[name]} ]; then mv -f \"\$d/.$name.old\" \"\$d/$name\" || r=1; else r=1; fi; fi; "
        back + "rm -f \"\$d/.$name.tmp\"; "
    } + "rmdir \"\$d\" 2>/dev/null; exit \$r") + " # plugin-undo"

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
 * [had] is what an update replaces: a changed copy in the app's folder is kept beside the new one first, and a Board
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

/** Only the bridge link moves (never following it) into ~/.local/share/herdrdroid/replaced/herdr-bridge-<stamp>/. */
internal fun backupBridgeCommand(stamp: String, restore: Boolean = false): String {
    require(STAMP_RE.matches(stamp))
    val bridge = AppPlugin.HERDR_BRIDGE
    val dir = bridge.shellFolder
    val rep = "\"\$HOME/.local/share/herdrdroid/replaced/${bridge.key}-$stamp\""
    return if (restore) "test -L $rep/original && test ! -e $dir && test ! -L $dir && mv $rep/original $dir && { rm -f $rep/where.txt; rmdir $rep 2>/dev/null || true; }"
    else "test -L $dir && mkdir -p -m 700 \"\$HOME/.local/share/herdrdroid/replaced\" && mkdir -m 700 $rep && mv $dir $rep/original && printf 'Moved from %s\\n' $dir > $rep/where.txt"
}

private suspend fun install(
    plugin: AppPlugin, herdr: Herdr, connection: Any, files: Map<String, ByteArray>, bundledVersion: String?,
    stillCurrent: () -> Boolean, onProgress: (String) -> Unit, had: PluginState.Installed?, agreed: Set<String>, keepReadme: Boolean, update: Boolean,
): PluginInstallResult {
    /** What takes the steps so far back, the newest first. */
    val undo = ArrayDeque<String>()
    suspend fun failed(step: String, message: String): PluginInstallResult.Failure {
        if (undo.isEmpty() || !stillCurrent()) return PluginInstallResult.Failure(step, message)
        val back = undo.map { try { herdr.now(it, connection, 40).exit == 0 } catch (e: CancellationException) { throw e } catch (_: Exception) { false } }.all { it }
        return PluginInstallResult.Failure(step, "$message " + if (back) "Everything is again as it was." else "Not all of it could be taken back. Look in ${plugin.folder}.")
    }
    suspend fun disconnected() = failed("Connection", "The server connection changed while installing. Reconnect and retry.")
    if (plugin.host == PluginHost.HERDR && herdr.backend == Backend.CORE)
        return failed("Backend", "herdr-core cannot run Herdr plugins. Switch this server to the herdr backend first.")
    plugin.files.firstOrNull { files[it]?.isNotEmpty() != true }?.let { return failed("Bundle", "Bundled plugin file $it is missing.") }

    if (!stillCurrent()) return disconnected()
    if (plugin.links.isNotEmpty()) herdr.now(checkForeignLinksCommand(plugin), connection).let {
        if (it.exit != 0) return failed("Checking ~/.local/bin", it.said("Something else has the name of its command in ~/.local/bin. The app leaves it as it is."))
    }
    onProgress("Looking at what is there...")
    val looked = herdr.now(lookCommand(plugin), connection).out
    val movingBridge = plugin == AppPlugin.HERDR_BRIDGE && "dir-link" in looked
    if (!movingBridge && "dir-link" in looked) return failed("Looking at the server", "${plugin.folder} is a link to another folder, which the app leaves alone. Nothing was changed.")
    // The new directory will be empty. Never compare or replace files through the old link.
    val saw = if (movingBridge) plugin.files.associateWith { "-" } else parseLook(plugin, looked) ?: return failed("Looking at the server", "${plugin.folder} could not be read. Nothing was changed.")
    if ("dir-other" in looked) return failed("Looking at the server", "${plugin.folder} is not a folder. Nothing was changed.")
    saw.entries.firstOrNull { it.value == "other" }?.let { return failed("Looking at the server", "${plugin.folder}/${it.key} is not a file. Nothing was changed.") }
    val was = if (plugin.host == PluginHost.HERMES) null
        else herdr.pluginInfo(plugin.id, connection) ?: return failed("Looking at the server", "$NO_LIST Nothing was changed.")
    val bridge = if (plugin.host == PluginHost.HERMES) herdr.readPlugins(connection, emptyMap())[plugin] else null
    if (bridge is PluginState.Unknown) return failed("Looking at the server", bridge.why)
    val wasOn = (bridge as? PluginState.Installed)?.enabled == true
    val outsideHerdr = was != null && was.installed && !was.ours(plugin)
    val keepOff = update && !outsideHerdr && !movingBridge && (if (was != null) was.installed && !was.enabled else bridge is PluginState.Installed && !wasOn)
    val clashes = saw.filter { (name, at) -> at != "-" && !ShippedPlugins.has(plugin, name, at) && !(keepReadme && name == "README.md") }.map { (name, at) ->
        PluginClash("$name $at", "${plugin.folder}/$name " + (if (at == "link") "is a link of your own" else if (at == "unread") "can't be read" else "was changed, or is not from the app"), "the app's $name", file = name)
    }
    val changed = had?.changed == true && had.own == null
    clashes.filter { it.id !in agreed && !(changed && it.file != null) }.let { if (it.isNotEmpty()) return PluginInstallResult.Asks(it) }
    val sums = plugin.files.filter { !(keepReadme && it == "README.md") }.associateWith { sha256(files.getValue(it)) }.filter { (name, sum) -> saw[name] != sum }
    val stamp = replaceStamp()
    val replacedPath = "$REPLACED_DIR/${plugin.key}-$stamp"
    val before = if (plugin == AppPlugin.BOARD && was?.installed == true) was.root else null
    val store = before?.let { herdr.boardStore(it, connection) }
    if (before != null && outsideHerdr && store == null)
        return failed("Checking the board", "Could not identify the original board. Its folder is still in use.")
    if (outsideHerdr) {
        val snap = herdr.now(snapshotOldRootCommand(herdr, plugin, stamp), connection)
        if (snap.exit != 0) return failed("Preparing replacement", snap.said("Could not read the current plugin registration"))
        undo.addFirst(moveOldFolderCommand(plugin, stamp, restore = true))
    }
    val restartLoop = plugin == AppPlugin.LOOP && was?.installed == true && (update || sums.isNotEmpty())
    if (restartLoop) {
        stopLoops(herdr, connection, stillCurrent)?.let { return failed("Stopping loops", it) }
        if (!stillCurrent()) return disconnected()
        if (was?.enabled == true) {
            val off = herdr.now(herdr.cmd("plugin", "disable", plugin.id), connection)
            if (off.exit != 0) return failed("Stopping Loop", off.said("Could not turn off Loop"))
        }
        if (!stillCurrent()) return disconnected()
    }
    onProgress("Creating plugin folder on server...")
    val dir = plugin.shellFolder
    var kept: String? = null
    var note: String? = null
    if (movingBridge) {
        if (!stillCurrent()) return disconnected()
        val movedBridge = herdr.now(backupBridgeCommand(stamp), connection)
        if (movedBridge.exit != 0) return failed("Moving the bridge link", "Could not move the original link to $replacedPath.")
        kept = replacedPath
        undo.addFirst(backupBridgeCommand(stamp, restore = true))
    }
    val mkdir = herdr.now("if [ -L $dir ]; then echo 'It is a link to another folder, which the app leaves alone.' >&2; exit 1; fi; mkdir -p $dir", connection)
    if (mkdir.exit != 0) return failed("Creating plugin folder", mkdir.said("Could not create ${plugin.folder}"))
    undo.addFirst(undoFilesCommand(plugin, sums, saw))
    if (changed || clashes.any { it.file != null }) {
        onProgress("Keeping a copy of the changed files...")
        if (!stillCurrent()) return disconnected()
        val copy = herdr.now("cd $dir && b=backup-\$(date +%Y%m%d-%H%M%S) && mkdir \"\$b\" && for f in ${plugin.files.joinToString(" ")}; do [ ! -e \"\$f\" ] && [ ! -L \"\$f\" ] || cp -P -p \"\$f\" \"\$b/\" || exit 1; done && echo \"\$b\"", connection)
        if (copy.exit != 0) return failed("Keeping the changed files", copy.said("Nothing was replaced. The copy could not be made"))
        kept = plugin.folder + "/" + copy.out.trim().lines().last()
    }
    sums.entries.forEachIndexed { index, (name, sum) ->
        if (!stillCurrent()) return disconnected()
        onProgress("Uploading $name (${index + 1}/${sums.size})...")
        val command = uploadCommand("$dir/.$name.tmp", sum)
        val put = herdr.commands?.input(command, files.getValue(name), connection) ?: herdr.transport.execInputNow(command, files.getValue(name), 30, connection)
        if (put.exit != 0) return failed("Uploading $name", put.said("Could not upload $name"))
    }
    if (!stillCurrent()) return disconnected()
    // Only once every file is there and whole, so that a lost connection leaves the old copy as it was.
    val moved = herdr.now(placeCommand(plugin, sums.keys.toList(), saw), connection)
    if (moved.exit != 0) return failed("Replacing the files", moved.said("Could not put the new files in place"))
    if (!stillCurrent()) return disconnected()

    // Order: check new copy starts and reads the same store (read-only info), then register, then move old copies.
    if (plugin.host == PluginHost.HERDR) {
        onProgress("Checking new copy...")
        plugin.answersInfo?.let { script ->
            val infoError = try {
                val reply = herdr.callPlugin(plugin.folder, script, "info", JSONObject(), connection, plugin.label)
                if (reply.opt("ok") != true) reply.optJSONObject("error")?.optString("message").orEmpty().ifBlank { "The plugin did not answer `info`." }
                else if (before != null) {
                    val newStore = reply.optString("store_id").ifBlank { null }
                    if (newStore == null || store != null && newStore != store) "The new copy does not open the same board." else null
                } else null
            } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: "The plugin did not answer `info`." }
            if (infoError != null) return failed("Checking new copy", infoError)
        }
        if (plugin.links.isNotEmpty()) {
            val prog = herdr.now(checkNewProgramCommand(plugin), connection)
            if (prog.exit != 0) return failed("Checking new copy", prog.said("The program does not start on this server"))
        }
        if (!stillCurrent()) return disconnected()
    }

    if (plugin.host == PluginHost.HERMES) {
        if (!wasOn) undo.addFirst("$HERMES plugins disable ${plugin.id}")
        return when (val done = enableInHermes(plugin, herdr, connection, bundledVersion, !keepOff, onProgress)) {
            is PluginInstallResult.Success -> done.copy(kept = kept)
            is PluginInstallResult.Failure -> failed(done.step, done.message)
            is PluginInstallResult.Asks -> done
        }
    }

    checkNotNull(was)
    undo.addAll(0, when {
        !was.installed -> listOf("if ${herdr.cmd("plugin", "list", "--json")} | grep -qF ${shq("\"" + plugin.id + "\"")}; then ${herdr.cmd("plugin", "unlink", plugin.id)}; fi")
        else -> listOfNotNull(was.root?.takeIf { !was.ours(plugin) }?.let { "${herdr.herdr} plugin link ${shq(it)}" }, herdr.cmd("plugin", "disable", plugin.id).takeIf { !was.enabled })
    })
    if (herdr.pluginInfo(plugin.id, connection)?.ours(plugin) != true) {
        if (keepOff) return failed("Checking plugin folder", "The plugin registration changed. Refresh and try again.")
        onProgress("Linking ${plugin.label} plugin in Herdr...")
        // No option before the path: herdr 0.9.5 rejects it ("unknown option: PATH"). Linking enables
        // the plugin by default, and the step below enables it if herdr left it disabled.
        if (!stillCurrent()) return disconnected()
        val link = herdr.now("${herdr.herdr} plugin link $dir", connection)
        if (link.exit != 0 && herdr.pluginInfo(plugin.id, connection)?.ours(plugin) != true)
            return failed("Linking plugin", link.said("Could not link ${plugin.id}"))
    }
    if (!stillCurrent()) return disconnected()
    val linked = herdr.pluginInfo(plugin.id, connection) ?: return failed("Verifying plugin", "Could not read `herdr plugin list --json`.")
    if (!linked.installed) return failed("Linking plugin", "Herdr did not register ${plugin.id}.")
    if (!stillCurrent()) return disconnected()
    if (keepOff && linked.enabled) {
        val off = herdr.now(herdr.cmd("plugin", "disable", plugin.id), connection)
        if (off.exit != 0) return failed("Restoring plugin setting", off.said("Could not keep the plugin off"))
    } else if (!keepOff && !linked.enabled) {
        onProgress("Enabling ${plugin.label} plugin...")
        val on = herdr.now(herdr.cmd("plugin", "enable", plugin.id), connection)
        if (on.exit != 0) return failed("Enabling plugin", on.said("Could not enable ${plugin.id}"))
    }
    if (!stillCurrent()) return disconnected()
    onProgress("Verifying installation...")
    val now = herdr.pluginInfo(plugin.id, connection)
    if (now == null || !now.installed || now.enabled == keepOff || now.root == null || !now.ours(plugin))
        return failed("Verifying plugin", "The ${plugin.label} plugin does not have the expected state in `herdr plugin list --json`.")
    if (bundledVersion != null && now.version != null && now.version != bundledVersion)
        return failed("Verifying plugin", "Installed plugin version is ${now.version} (at ${now.root}), expected v$bundledVersion.")

    // Move external commands (if any) and install our link in ~/.local/bin.
    if (plugin.links.isNotEmpty()) {
        if (!stillCurrent()) return disconnected()
        undo.addFirst(moveOldLinksCommand(plugin, stamp, restore = true))
        val movedLinks = herdr.now(moveOldLinksCommand(plugin, stamp), connection)
        if (movedLinks.exit != 0) return failed("Moving old command", movedLinks.said("Could not move the old command"))
        if ("moved-links" in movedLinks.out) kept = replacedPath
        if (!stillCurrent()) return disconnected()
        val made = herdr.now(linkCommand(plugin), connection)
        if (LINK_MADE in made.out) undo.addFirst(unlinkCommand(plugin))
        if (made.exit != 0) return failed("Adding its command", made.said("Could not add the command in ~/.local/bin"))
        if (plugin == AppPlugin.APPROVAL_QUEUE || plugin == AppPlugin.APPROVAL_CODE) {
            if (!stillCurrent()) return disconnected()
            val endCheck = herdr.now(endCheckCommand(plugin), connection)
            if (endCheck.exit != 0) return failed("Checking approval tools", endCheck.said("Approval tools did not pass the end check"))
        }
    }

    // Move standalone external plugin folder (git checkouts and shared folders are only unregistered).
    if (outsideHerdr) {
        if (!stillCurrent()) return disconnected()
        val movedOld = herdr.now(moveOldFolderCommand(plugin, stamp), connection)
        if (movedOld.exit != 0) return failed("Moving old copy", movedOld.said("Could not move the old plugin folder"))
        when {
            "moved-folder" in movedOld.out || "moved-link" in movedOld.out -> kept = replacedPath
            "kept-git" in movedOld.out -> note = "The old folder is a git checkout, so it was only unregistered and left in place."
            "kept-shared" in movedOld.out -> note = "The old folder holds other files, so it was only unregistered and left in place."
        }
    }

    // The Board has its own first-time setup, which looks for an existing board before it makes one. An update sets nothing up again.
    val initialize = linked.hasInitializeAction && plugin != AppPlugin.BOARD && !update
    if (initialize) {
        if (!stillCurrent()) return disconnected()
        onProgress("Initializing ${plugin.label} plugin...")
        val init = herdr.now(herdr.cmd("plugin", "action", "invoke", "initialize", "--plugin", plugin.id), connection)
        if (init.exit != 0) return failed("Initializing plugin", init.said("Could not run initialize action"))
    }
    return PluginInstallResult.Success(now, initialize, kept, note)
}

/** The identity of the board that the copy in [root] opens, or null when it does not answer. */
private suspend fun Herdr.boardStore(root: String, connection: Any): String? =
    try { callPlugin(root, "board.py", "info", JSONObject(), connection, "Board").optString("store_id").ifBlank { null } }
    catch (e: CancellationException) { throw e } catch (_: Exception) { null }

private suspend fun enableInHermes(plugin: AppPlugin, herdr: Herdr, connection: Any, bundledVersion: String?, enable: Boolean, onProgress: (String) -> Unit): PluginInstallResult {
    onProgress("Checking the files with Hermes...")
    val valid = herdr.now("$HERMES plugins validate ${plugin.shellFolder}", connection, 40)
    if (valid.exit != 0) return PluginInstallResult.Failure("Checking plugin", valid.said("Hermes did not accept the files"))
    if (enable) {
        onProgress("Enabling ${plugin.label}...")
        val on = herdr.now("$HERMES plugins enable --no-allow-tool-override ${plugin.id}", connection, 40)
        if (on.exit != 0) return PluginInstallResult.Failure("Enabling plugin", on.said("Could not enable ${plugin.id}"))
    }
    onProgress("Verifying installation...")
    val now = herdr.readPlugins(connection, emptyMap())[plugin] as? PluginState.Installed
    if (now == null || now.own != null || now.enabled != enable || bundledVersion != null && now.version != null && now.version != bundledVersion)
        return PluginInstallResult.Failure("Verifying plugin", "Hermes does not list ${plugin.id} in the expected state and version.")
    return PluginInstallResult.Success(PluginInfo(true, enable, null, now.version), false)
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
    if (act == PluginAct.REMOVE && plugin.links.isNotEmpty()) herdr.now(unlinkCommand(plugin), connection).let {
        if (it.exit != 0) return it.said("Nothing was removed. The command in ~/.local/bin could not be deleted")
    }
    if (act == PluginAct.REMOVE && plugin == AppPlugin.HERMES_TELEGRAM) try {
        info?.root?.let { herdr.callPlugin(it, "hermes_telegram.py", "close", JSONObject(), connection, plugin.label) }
    } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    if (!current()) return LOOP_LEFT
    herdr.now(switchCommand(herdr, plugin, act), connection, 40).let { if (it.exit != 0) return it.said("${act.label} didn't work") }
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
    val restart = if (plugin == AppPlugin.LOOP && act in setOf(PluginAct.DISABLE, PluginAct.REMOVE, PluginAct.UPDATE))
        "\n\nThis ends every loop on $server. A prompt already sent cannot be recalled."
    else if (hermes) "\n\nHermes loads the change the next time its gateway restarts. The app does not restart it." else ""
    return when (act) {
        PluginAct.INSTALL, PluginAct.UPDATE -> {
            val had = state as? PluginState.Installed
            val own = had?.own
            val replacing = had?.theirs == true || own != null
            listOfNotNull(
                "The app copies version ${version ?: "in this app"} of the ${plugin.label} plugin to $server$who. It writes ${plugin.files.dropLast(1).joinToString(", ")} and ${plugin.files.last()} into ${plugin.folder}${if (plugin.links.isEmpty()) "" else ", and puts a link to its program in ~/.local/bin"}, and nothing else.",
                if (replacing) buildString {
                    append("This replaces the existing copy on $server")
                    if (own != null) append(" (currently at $own)")
                    if (had?.theirs == true) append(" and its command in ~/.local/bin or ~/bin")
                    append(". The old copy moves (never deleted) to $REPLACED_DIR/${plugin.key}-<date-time>/ with a note of where it came from. A git checkout or a folder holding other files is only unregistered and left in place. Your requests, keys, cards, and settings stay as they are.")
                } else null,
                "Then it runs:\n" + if (hermes) "$command validate ${plugin.folder}\n$command enable --no-allow-tool-override ${plugin.id}"
                    else "$command link ${plugin.folder}" + if (plugin.answersInfo != null) "\npython3 ${plugin.folder}/${plugin.answersInfo} info" else "",
                "This copy was changed on $server, and the app's copy does not have those changes.".takeIf { had?.changed == true },
                "The app first keeps the changed files in a folder named backup and the time, inside ${plugin.folder}.".takeIf { had?.changed == true && own == null },
                "The cards and their history stay where they are. The new version has no \"todo\" column: a card there is shown in \"backlog\", and an agent that still writes \"todo\" gets \"backlog\". If the new copy does not open the same board, the install stops and puts everything back.".takeIf { plugin == AppPlugin.BOARD && (act == PluginAct.UPDATE || replacing) },
                "If you set a coordinator, the app asks it about approval requests and open questions by default. You can turn this off for each server under Coordinator recommendations.".takeIf { PluginSetting.COORDINATOR_ADVICE in plugin.settings },
                turnsOn(plugin, server).takeIf { act == PluginAct.INSTALL },
                "Then it opens the Hermes Telegram tab in herdr.".takeIf { plugin == AppPlugin.HERMES_TELEGRAM && act == PluginAct.INSTALL },
                "If something of your own is in the way, the app asks you before it writes anything. If a step fails, it takes the steps before it back.",
                "The plugin's own install uses no sudo and deletes nothing of yours.",
            ).joinToString("\n\n") + restart
        }
        PluginAct.DISABLE -> when (plugin) {
            AppPlugin.APPROVAL_CODE -> "The app will stop generating approval codes for $server. Your key stays on the server."
            AppPlugin.APPROVAL_QUEUE -> "The app will stop showing approval requests from $server. Your requests stay on the server."
            else -> "Turn off ${plugin.label} on $server? Its files and settings stay on the server." + restart
        }
        PluginAct.ENABLE -> "The plugin is on $server but turned off. The app runs $command enable ${plugin.id}$who." + restart
        PluginAct.REMOVE -> "The app runs $command ${if (hermes) "disable" else "unlink"} ${plugin.id} on $server$who. $program stops using the plugin. ${if (plugin.links.isEmpty()) "" else "The app also deletes its own link in ~/.local/bin. "}${if (plugin == AppPlugin.HERMES_TELEGRAM) "The app also closes its tab in herdr. " else ""}Then it deletes the plugin's own files. A file that you changed stays in ${plugin.folder}, and so does a backup. You can install it again here. Its settings stay as they are, and show again if you install it again." +
            (if (plugin.keeps.isEmpty()) "" else " ${plugin.keeps} stays on the server too, and works again after a new install.") + restart
    }
}
