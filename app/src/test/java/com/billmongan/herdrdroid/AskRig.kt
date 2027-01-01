package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.plugins.pluginChecks
import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginFiles
import com.billmongan.herdrdroid.plugins.PluginHost
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.AskRow
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.robolectric.Shadows.shadowOf

/** What the app says of a request whose command changed. */
internal const val COMMAND_CHANGED = "The command is different now. Nothing was decided. Read it again."

/** One made-up server with an approval queue, as its tool answers. */
internal open class AskSide(id: String) : Herdr.Commands {
    val server = Server(id = id, name = id, host = "127.0.0.1", port = 1, user = "fix$id", herdrPath = "/fixture/herdr")
    val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
    override var connection: Any? = Any()
    val client = Herdr(ssh, server.herdrPath, Backend.TUI, null, this)

    /** Id to its row; the whole command of a shortened one is in [whole]. */
    val items = LinkedHashMap<String, JSONObject>()
    val whole = HashMap<String, String>()
    /** Requests whose [whole] answer still hides a part of the command. */
    val masked = HashSet<String>()
    var hasTool = true
    var hasShow = true
    var garbage = false
    /** The exit code of the next decisions; null: the connection breaks after the command left. */
    var decideExit: Int? = 0
    /** An exit code for one request alone. */
    val exits = HashMap<String, Int>()
    /** Runs when a decision arrives, before the tool looks at its digest: a request can change right after the list was read. */
    var beforeDecide: (() -> Unit)? = null
    /** Whether the lists fail too, from a decision that broke on. */
    var downAfterBreak = false
    var lists = 0
    var listFails = false
    /** So many of the next lists fail, and then they come again. */
    var listFailsFor = 0
    var listExit = 0
    val decided = mutableListOf<List<String>>()

    fun ask(id: String, command: String = "touch $id.txt", undo: String = "yes", age: Long = 60, cut: Boolean = false, digest: String = digestOf(id + command),
            tab: String = "tab", summary: String = "Makes $id.", agent: String = "claude") {
        val now = System.currentTimeMillis() / 1000
        items[id] = JSONObject().put("id", id).put("status", "open").put("created", now - age).put("expires", now - age + 86_400)
            .put("pane", "worker").put("tab", tab).put("agent", agent).put("host", "builder").put("cwd", "/work/demo").put("card", "")
            .put("command", command).put("cut", cut).put("summary", summary).put("reason", "The rules ask first.").put("undo", undo).put("digest", digest)
    }

    /** The server's home folder, with real files that the app's own command reads in a real shell. */
    val home: java.io.File by lazy { java.nio.file.Files.createTempDirectory("ask-home").toFile().apply { deleteOnExit() } }
    val hints: java.io.File get() = java.io.File(home, ".local/share/user-suggestions").apply { mkdirs() }
    var hintReads = 0
    var hintsFail = false
    /** Runs right before the suggestions are read. */
    var beforeHints: () -> Unit = {}
    /** An agent leaves a suggestion for the request [id] as it is now. */
    fun suggest(id: String, answer: Any = "yes", by: Any = "helper", reason: Any = "It only makes a file.", digest: String = items.getValue(id).getString("digest"), change: JSONObject.() -> Unit = {}) =
        java.io.File(hints, "$id.json").writeText(JSONObject().put("v", 1).put("id", id).put("digest", digest).put("answer", answer).put("reason", reason).put("by", by).apply(change).toString(2))
    private fun readHints(command: String): ExecResult {
        hintReads++
        beforeHints()
        if (hintsFail) throw java.io.IOException("broken pipe")
        val p = ProcessBuilder("sh", "-c", command).apply { environment()["HOME"] = home.path }.redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        return ExecResult(p.waitFor(), out, "")
    }

    /** The request was decided: as the list then has it. */
    fun end(id: String, status: String, by: String) { items[id]?.put("status", status)?.put("decided_by", by) }

    /** What the tool's terminal answers with after a typed yes or no. */
    var terminalExit = 0
    /** Whether the tool asks for a code after the yes or no. */
    var terminalAsksCode = false
    val terminals = mutableListOf<String>()
    val typedLines = mutableListOf<String>()
    override suspend fun terminal(command: String, expectedConnection: Any, typed: kotlinx.coroutines.channels.ReceiveChannel<String>, onText: (String) -> Unit): Int {
        check(expectedConnection === connection) { "a terminal on another connection" }
        terminals += command
        onText("Q as the tool prints it\r\nType yes to approve it, or no to deny it, and send: ")
        val line = typed.receive().also { typedLines += it }
        val id = Regex("'([^']*)'").findAll(command.substringAfterLast(" ask-queue ")).first().groupValues[1]
        if (line.lowercase() !in setOf("yes", "no")) return 90
        if (terminalAsksCode) { onText("\r\nCode from your authenticator: "); typedLines += typed.receive() }
        if (terminalExit == 0) end(id, if (line.lowercase() == "yes") "approved" else "denied", "shell")
        return terminalExit
    }

    /** The code that the tool takes now, once; null: it knows no codes. */
    var code: String? = "123456"
    /** What came over standard input, and the arguments of each answer. */
    val stdin = mutableListOf<String>()
    val answers = mutableListOf<List<String>>()
    var answerBreaks = false
    /** Whether the lists fail once a code has arrived. */
    var downAfterCode = false
    /** Whether the computer names its private panes; until it does, no coordinator's words show. */
    var saysPrivacy = false
    /** Every other command, such as one that types into a pane. */
    val others = mutableListOf<String>()
    override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
        if ("# key-file" in command) {
            check(expectedConnection === connection) { "a key file on another connection" }
            codeTool.fileReads += command
            if (codeTool.gateAt == "key-file") codeTool.gate?.await()
            return codeTool.file
        }
        if (" approval-code " in command) {
            val text = input.decodeToString()
            if ("'${codeTool.gateAt}'" in command) codeTool.gate?.await()
            return codeTool.answer(command, text)
        }
        if (saysPrivacy && command.endsWith(" - privacy")) return ExecResult(0, """{"ok":true,"agents":[],"tmp":[],"private":["hermes"]}""", "")
        if (" ask-queue " !in command) return plugins.input(command, input) ?: ExecResult(0, "", "").also { others += command }
        check(expectedConnection === connection) { "an answer on another connection" }
        val args = Regex("'([^']*)'").findAll(command.substringAfterLast(" ask-queue ")).map { it.groupValues[1] }.toList()
        stdin += input.decodeToString()
        answers += args
        if (downAfterCode) listFails = true
        if (answerBreaks) throw java.io.IOException("broken pipe")
        val now = code ?: return ExecResult(2, "", "usage: demo-ask-queue")
        check(args.take(2) == listOf("answer", "-"))
        if (input.decodeToString() != "$now\n") return ExecResult(7, "", "demo-ask-queue: the code was not accepted: it is wrong, too old or already used. Nothing changed.\n")
        code = "used"
        val out = StringBuilder(); val err = StringBuilder()
        var yes = false
        var exit = 0
        for (w in args.drop(2)) {
            if (w == "yes" || w == "no") { yes = w == "yes"; continue }
            val (id, digest) = w.split(':')
            val item = items[id]
            fun no(n: Int, why: String) { if (exit == 0) exit = n; err.append("NOT answered: $id $why\n") }
            when {
                item == null || item.getString("digest") != digest -> no(3, "has changed or is gone. Look at the list again.")
                item.getString("status") != "open" -> no(4, "is already decided: ${item.getString("status")}")
                yes && item.optBoolean("masked") -> no(6, "has a masked part, so it is approved only in a terminal")
                else -> { end(id, if (yes) "approved" else "denied", "code"); out.append("$id ${if (yes) "approved" else "denied"}: $id, worker. Made up.\n") }
            }
        }
        return ExecResult(exit, out.toString(), err.toString())
    }

    val codeTool = FakeCodeTool()

    fun pane() = Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/work", tabLabel = "worker", scrollOffset = 0, terminalId = "t-${server.id}")

    override suspend fun bulk(command: String): ExecResult { others += command; return ExecResult(0, "", "") }

    /** The server's plugin side: what `herdr plugin list` and the look for needs answer. */
    val plugins = FakePlugins()

    override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
        plugins.immediate(command)?.let { return it }
        if (" suggestions " in command) return readHints(command)
        if ("user-suggestions" in command && "P-[0-9a-f]" in command) {
            val folder = java.io.File(home, ".local/share/user-suggestions/coordinator")
            val files = folder.listFiles { f -> f.name.matches(Regex("(?:P-[0-9a-f]{16}|[0-9a-f]{32})[.]json")) }
                ?.sortedByDescending { it.lastModified() } ?: emptyList()
            return ExecResult(0, files.joinToString("") {
                "coordinator/${it.name.removeSuffix(".json")} ${it.lastModified()} ${it.readText().replace("\n", "").replace("\r", "")}\n"
            }, "")
        }
        if (" find-tool " in command) return codeTool.find(command, hasTool)
        if (" ask-queue " !in command) { others += command; return ExecResult(0, "", "") }
        check(expectedConnection === connection) { "a queue command on another connection" }
        val args = Regex("'([^']*)'").findAll(command.substringAfterLast(" ask-queue ")).map { it.groupValues[1] }.toList()
        val now = System.currentTimeMillis() / 1000
        if (args.first() == "list") { lists++; if (listFails || listFailsFor-- > 0) throw java.io.IOException("broken pipe") }
        if (!hasTool) return ExecResult(127, "", "")
        return when (args.first()) {
            "list" -> if (listExit != 0) ExecResult(listExit, "", "the queue has a problem") else ExecResult(0, if (garbage) "Welcome to builder\n{" else JSONObject().put("v", 1).put("now", now).put("items", JSONArray(items.values)).toString(), "")
            "show" -> {
                val item = items[args[1]]
                when {
                    !hasShow -> ExecResult(2, "", "unknown command")
                    item == null || item.getString("digest") != args[3] -> ExecResult(3, "", "")
                    else -> ExecResult(0, JSONObject().put("v", 1).put("now", now).put("item",
                        JSONObject(item.toString()).put("command", whole.getValue(args[1])).put("cut", false).apply { if (args[1] in masked) put("masked", true) }).toString(), "")
                }
            }
            "decide" -> {
                decided += args.drop(1)
                val moved = beforeDecide?.let { it(); items[args[1]]?.getString("digest") != args[4] } == true
                val exit = exits[args[1]] ?: 3.takeIf { moved } ?: decideExit ?: run { if (downAfterBreak) listFails = true; throw java.io.IOException("broken pipe") }
                if (exit == 0) end(args[1], if (args[2] == "approve") "approved" else "denied", args[6])
                if (exit == 4 && items[args[1]]?.getString("status") == "open") items.remove(args[1])
                ExecResult(exit, "", "")
            }
            else -> ExecResult(2, "", "")
        }
    }

    companion object {
        fun digestOf(text: String) = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/** The made-up server's code tool, as docs/approval-code.md has it. Its codes are made up too: a key's code is in [codeOf]. */
internal class FakeCodeTool {
    var there = true
    /** An older tool that knows none of the commands. */
    var old = false
    /** 2.3.5: a tool of the user's own that ignores --json: what its status prints. It has no other command of these. */
    var plain: String? = null
    /** An older tool of that kind that lies beside the plugin's own: what its status prints, and its commands. */
    var beside: String? = null
    val besideRan = mutableListOf<String>()
    var active: String? = null
    var pending: String? = null
    /** The connection breaks at the next command of this name, before or after it was done. */
    var breaksBefore: String? = null
    var breaksAfter: String? = null
    var exit: Int? = null
    var made = 0
    val commands = mutableListOf<String>()
    val finders = mutableListOf<String>()
    fun keyOf(id: String) = "ABCDEFGH234567" + "ABCDEFGHJKLMNPQR"[id.last().digitToInt()] + "ABCDEFGHJKLMNPQRS"
    fun codeOf(id: String) = "70000" + id.last()
    /** The next code of the same key. */
    fun nextCodeOf(id: String) = "80000" + id.last()
    /** 2.3.2: whether it is the plugin's own, and whether that one is new enough to copy a key. */
    var ours = true
    var copies = true
    /** The setup elsewhere whose key waits here. */
    var copied: String? = null
    /** 2.3.4: the code that the other server took, when this one takes it too. Null: it ran out on the way. */
    var alsoTakes: String? = null
    /** 2.3.4: what reading the key file gives, and each read. */
    var file = ExecResult(22, "", "")
    val fileReads = mutableListOf<String>()
    /** What the next command of the name [gateAt] waits for. */
    var gateAt = ""
    var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    fun find(command: String, queue: Boolean): ExecResult {
        finders += command
        val name = if ("user-ask-queue" in command || "ask-queue" in command) "user-ask-queue" else "user-totp"
        if (beside != null && name == "user-totp") return ExecResult(0, "ours /home/dev/.local/share/herdrdroid/plugins/approval-code/user-totp\n$BESIDE\n", "")
        return if (if (name == "user-totp") there else queue) ExecResult(0, "/home/dev/bin/$name", "") else ExecResult(127, "", "")
    }
    fun answer(command: String, input: String): ExecResult {
        val args = Regex("'([^']*)'").findAll(command.substringAfterLast(" approval-code ")).map { it.groupValues[1] }.toList()
        if (BESIDE in command) { besideRan += args[0]; return if (args[0] == "status") ExecResult(0, beside.orEmpty(), "") else ExecResult(2, "", "usage") }
        commands += command
        if (breaksBefore == args[0]) { breaksBefore = null; throw java.io.IOException("broken pipe") }
        if (old) return ExecResult(2, "", "usage")
        plain?.let { return if (args[0] == "status") ExecResult(0, it, "") else ExecResult(2, "", "usage") }
        exit?.let { exit = null; return ExecResult(it, "", "no") }
        fun json(vararg p: Pair<String, Any>) = ExecResult(0, JSONObject().put("v", 1).apply { p.forEach { put(it.first, it.second) } }.toString(), "")
        fun key(): ExecResult { val id = "s${++made}"; pending = id; return json("key" to keyOf(id), "id" to id, "expires" to 600) }
        val r = when (args[0]) {
            "info" -> if (!ours) ExecResult(2, "", "usage") else json("ok" to true, "plugin_id" to "herdrdroid.approval-code", *(if (copies) arrayOf("copies" to true) else emptyArray()))
            "export" -> if (active == null) ExecResult(3, "", "") else if (input != codeOf(active!!) + "\n") ExecResult(7, "", "") else json("key" to keyOf(active!!))
            "import" -> if (active != null) ExecResult(4, "", "") else {
                copied = (0..9).map { "s$it" }.first { keyOf(it) + "\n" == input }; pending = "c${++made}"; json("id" to pending!!, "expires" to 600)
            }
            "forget" -> { if (copied != null) { pending = null; copied = null }; json("ok" to true) }
            "status" -> active?.let { json("code" to "set", "id" to it) } ?: json("code" to if (pending != null) "pending" else "none")
            "create" -> if (active != null) ExecResult(4, "", "") else key()
            "replace" -> if (input != codeOf(active!!) + "\n") ExecResult(7, "", "") else key()
            "confirm" -> if (pending != args[1]) ExecResult(3, "", "") else if (input != (copied?.let(::nextCodeOf) ?: codeOf(args[1])) + "\n" && (copied == null || input != "$alsoTakes\n")) ExecResult(7, "", "")
                else { active = pending; pending = null; copied = null; json("code" to "set", "id" to args[1]) }
            else -> ExecResult(2, "", "usage")
        }
        if (breaksAfter == args[0]) { breaksAfter = null; throw java.io.IOException("broken pipe") }
        return r
    }
}

private const val BESIDE = "/home/dev/bin/demo-totp"

/** herdr's and Hermes's plugin commands on a made-up server. */
internal class FakePlugins {
    /** [files]: what its files are. Null: the app's for the app's version, else an older version of them. */
    class Entry(var version: String, var enabled: Boolean, var root: String, var files: PluginFiles? = null)
    /** Whether the hashes of the files can be read. */
    var hashWorks = true
    val herdr = LinkedHashMap<String, Entry>()
    /** Null: `hermes plugins list` fails. */
    var hermes: String? = "[]"
    var there = setOf("python3", "git", "hermes", "queue")
    /** Needs that are missing although python3 is there. */
    var lacks = emptySet<String>()
    /** What the look for a package manager answers, and what came of an install with it. */
    var needsLook = "has-sudo\nsudo\nmanager-apt-get\npython 3 12\nlook-end"
    var needsEnd = ExecResult(0, "Setting up python3\npython-at /usr/bin/python3\n", "")
    var needsBreak = false
    /** What an install waits for. */
    var needsGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    /** What an install does on the server. */
    var onNeeds: () -> Unit = { there = there + "python3"; lacks = emptySet() }
    val needsRan = mutableListOf<String>()
    var listWorks = false
    var questionsOn = false
    /** The app's own commands in ~/.local/bin, and the names that a program of the user's own has. */
    val links = mutableSetOf<String>()
    val theirs = mutableSetOf<String>()
    /** Foreign non-plugin files occupying ~/.local/bin/<name>: left alone and refused. */
    val foreignLinks = mutableSetOf<String>()
    /** Server-owned approval tools (e.g. "user-ask-queue") that do not answer info with this app's plugin_id. */
    val serverOwn = mutableSetOf<String>()
    /** Those of [theirs] that are older than the app's, and the app's programs that lie beside one. */
    val older = mutableSetOf<String>()
    val beside = mutableSetOf<String>()
    var linkMakeError: String? = null
    var programError: String? = null
    var moveLinksError: String? = null
    var moveFolderError: String? = null
    var endCheckError: String? = null
    /** What # folder-move reports ("moved-folder", "moved-link", "kept-git", "kept-shared"). */
    var moveFolderOutcome: String = "moved-folder"
    val movedLinks = mutableSetOf<String>()
    var movedFolder: String? = null
    private var snapshotRoot: String? = null
    /** What stands in the plugins' folders and is not the app's: "KEY/NAME" to what a look says of it. */
    val edited = mutableMapOf<String, String>()
    var probeWorks = true
    var disableFails = false
    var linkError: String? = null
    /** What the next plugin list waits for. */
    var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    /** Leftover paths still on the server, as "$HOME/..." full words. */
    val leftoverPresent = mutableSetOf<String>()
    /** Leftover paths that are links, and are left alone. */
    val leftoverLinks = mutableSetOf<String>()
    /** Leftover paths whose removal fails: they stay and are said. */
    val leftoverStuck = mutableSetOf<String>()
    /** The next leftover removal breaks the connection instead. */
    var leftoverBreak = false
    val ran = mutableListOf<String>()
    val uploaded = LinkedHashMap<String, ByteArray>()
    /** Answers a plugin's own script: its command and the request. */
    var script: (String, JSONObject) -> JSONObject? = { command, _ -> if (command == "info") JSONObject().put("ok", true) else null }
    /** Runs a command on a real shell instead of the fake, for tests that use the shipped program. */
    var real: ((String, ByteArray) -> ExecResult?)? = null
    /** A plugin command whose real answer is not JSON, such as the advice `waiting` list. */
    var raw: ((String, JSONObject) -> String?)? = null

    private fun asset(name: String) = ApplicationProvider.getApplicationContext<Application>().assets.open(name).use { it.readBytes() }
    private fun hashes(p: AppPlugin): String {
        val now = p.program.associateWith { com.billmongan.herdrdroid.plugins.sha256(asset("${p.asset}/$it")) }
        val shipped = asset("shipped.sha256").toString(Charsets.UTF_8).lines().filter { "${p.key}/" in it }.map { it.substringBefore(' ') to it.substringAfter('/') }
        val e = herdr[p.id]
        val same = e == null || e.version == com.billmongan.herdrdroid.plugins.manifestVersion(asset("${p.asset}/${p.manifest}").toString(Charsets.UTF_8))
        return when (e?.files ?: if (same) PluginFiles.SAME else PluginFiles.OLD) {
            PluginFiles.SAME -> now
            PluginFiles.OLD -> now.mapValues { (name, hash) -> shipped.firstOrNull { it.second == name && it.first != hash }?.first ?: hash }
            PluginFiles.CHANGED -> now.mapValues { "0".repeat(64) }
        }.map { "${it.value}  ${it.key}" }.joinToString("\n")
    }

    private fun linkNames(command: String) = AppPlugin.entries.flatMap { it.links }.map { it.name }.filter { "/.local/bin/$it" in command || "'$it:" in command }
    suspend fun immediate(command: String): ExecResult? {
        real?.invoke(command, ByteArray(0))?.let { return it }
        raw?.invoke(command.substringAfterLast(' '), JSONObject())?.let { return ExecResult(0, it, "") }
        return when {
        "# question-hooks " in command -> {
            when (command.substringAfterLast(' ')) {
                "on" -> questionsOn = true
                "off" -> questionsOn = false
            }
            ExecResult(0, if (questionsOn) "already" else if (command.endsWith(" status")) "off" else "ok", "")
        }
        "# needs-look" in command -> ExecResult(0, needsLook, "")
        "# needs-install" in command -> {
            needsRan += command
            needsGate?.await()
            if (needsBreak) throw java.io.IOException("broken pipe")
            onNeeds(); needsEnd
        }
        "# switch-recover" in command -> ExecResult(0, "{\"ok\": true, \"recovered\": []}\n", "")
        "# switch-stage" in command || "# switch-stage-clean" in command -> { ran += command; ExecResult(0, "", "") }
        "# plugin-switch " in command -> {
            ran += command
            val key = command.substringAfter("# plugin-switch ").trim()
            val p = AppPlugin.entries.first { it.key == key }
            val isApproval = p == AppPlugin.APPROVAL_QUEUE || p == AppPlugin.APPROVAL_CODE
            if (isApproval && "user-ask-queue" in serverOwn) {
                val msg = if (p == AppPlugin.APPROVAL_CODE) "Used by this server's own approval tool. The app leaves it as it is."
                    else "This server uses its own approval tool. The app leaves it as it is."
                ExecResult(4, JSONObject().put("ok", false).put("step", "Checking approval tools").put("message", msg).toString() + "\n", "")
            } else if (p.links.any { it.name in foreignLinks }) {
                val bad = p.links.first { it.name in foreignLinks }.name
                ExecResult(3, JSONObject().put("ok", false).put("step", "Checking ~/.local/bin").put("message", "Something else has the name $bad in ~/.local/bin. The app leaves it as it is.").toString() + "\n", "")
            } else if (programError != null) {
                ExecResult(1, JSONObject().put("ok", false).put("step", "Checking new copy").put("restored", true).put("message", "$programError Everything is again as it was.").toString() + "\n", "")
            } else if (linkError != null) {
                ExecResult(1, JSONObject().put("ok", false).put("step", "Linking plugin").put("restored", true).put("message", "$linkError Everything is again as it was.").toString() + "\n", "")
            } else if (linkMakeError != null) {
                ExecResult(1, JSONObject().put("ok", false).put("step", "Adding command").put("restored", true).put("message", "$linkMakeError Everything is again as it was.").toString() + "\n", "")
            } else if (endCheckError != null && isApproval) {
                ExecResult(1, JSONObject().put("ok", false).put("step", "Checking approval tools").put("restored", true).put("message", "$endCheckError Everything is again as it was.").toString() + "\n", "")
            } else if (moveFolderError != null && herdr[p.id]?.root?.endsWith("/${p.home}") == false) {
                ExecResult(1, JSONObject().put("ok", false).put("step", "Moving old copy").put("restored", true).put("message", "$moveFolderError Everything is again as it was.").toString() + "\n", "")
            } else {
                // Check Board store continuity via script callback if configured.
                if (p == AppPlugin.BOARD && herdr[p.id] != null) {
                    val oldRoot = herdr.getValue(p.id).root
                    ran += "'$oldRoot/board.py' info"
                    val oldStore = script("info", JSONObject())?.optString("store_id").orEmpty()
                    ran += "'/home/dev/${p.home}/board.py' info"
                    val newStore = script("info", JSONObject())?.optString("store_id").orEmpty()
                    if (oldStore.isNotEmpty() && newStore != oldStore) {
                        return ExecResult(1, JSONObject().put("ok", false).put("step", "Checking the board").put("restored", true).put("message", "The new copy does not open the same board. Everything is again as it was.").toString() + "\n", "")
                    }
                } else if (p.answersInfo != null) {
                    val reply = script("info", JSONObject())
                    if (reply?.opt("ok") != true) {
                        val msg = reply?.optJSONObject("error")?.optString("message").orEmpty().ifBlank { "Plugin info failed." }
                        return ExecResult(1, JSONObject().put("ok", false).put("step", "Verifying plugin").put("restored", true).put("message", "$msg Everything is again as it was.").toString() + "\n", "")
                    }
                }
                val oldEntry = herdr[p.id]
                val outside = oldEntry != null && !oldEntry.root.endsWith("/${p.home}")
                var movedAny = false
                if (outside) {
                    if (moveFolderOutcome == "moved-folder" || moveFolderOutcome == "moved-link") {
                        movedFolder = oldEntry!!.root
                        movedAny = true
                    }
                }
                for (l in p.links) {
                    if (l.name in theirs) { theirs -= l.name; movedLinks += l.name; movedAny = true }
                    links += l.name
                }
                val replacedFiles = edited.keys.any { it.startsWith("${p.key}/") }
                edited.keys.removeAll { it.startsWith("${p.key}/") }
                val ver = uploaded["${p.key}/${p.manifest}"]?.let { com.billmongan.herdrdroid.plugins.manifestVersion(it.toString(Charsets.UTF_8)) } ?: "1.0.0"
                val keepOff = "\"update\":true" in command && !outside &&
                    (if (p.host == PluginHost.HERMES) "\"status\":\"disabled\"" in hermes.orEmpty() else oldEntry?.enabled == false)
                if (p.host == PluginHost.HERMES) {
                    hermes = """[{"name":"${p.id}","status":"${if (keepOff) "disabled" else "enabled"}","version":"$ver"}]"""
                } else {
                    herdr[p.id] = Entry(ver, !keepOff, "/home/dev/${p.home}", PluginFiles.SAME)
                }
                val keptReason = if (outside) when (moveFolderOutcome) { "kept-git" -> "git"; "kept-shared" -> "shared"; else -> "" } else ""
                val backup = "~/.local/share/herdrdroid/replaced/${p.key}-20270101-101500-demo"
                val keptPath = if (movedAny) backup else if (replacedFiles) "$backup/ours-prev" else ""
                ExecResult(0, JSONObject().put("ok", true).put("version", ver).put("enabled", !keepOff).put("root", "/home/dev/${p.home}").put("kept", keptPath).put("kept_reason", keptReason).put("moved_any", movedAny).toString() + "\n", "")
            }
        }
        "# link-make" in command -> { ran += command; linkMakeError?.let { ExecResult(1, "", it) } ?: ExecResult(0, if (links.containsAll(linkNames(command))) "" else "link-made\n", "").also { links += linkNames(command) } }
        "# link-remove" in command -> { ran += command; links -= linkNames(command).toSet(); ExecResult(0, "", "") }
        "# plugin-look" in command -> { val p = AppPlugin.entries.first { "/${it.home}\"" in command }
            ExecResult(0, p.files.joinToString("\n") { "${edited["${p.key}/$it"] ?: "-"} $it" } + "\nlook-done", "") }
        "# plugin-place" in command -> { ran += command; val p = AppPlugin.entries.first { "/${it.home}\"" in command }
            val here = edited.filterKeys { it.startsWith(p.key + "/") && "/" + it.substringAfter('/') + "\"" in command }
            if (here.values.any { "= $it ]" !in command }) ExecResult(9, "", "changed during the install") else {
                edited -= here.keys
                // herdr reads the manifest in the folder, so a copy that is linked there has the new version at once.
                herdr[p.id]?.takeIf { it.root.endsWith("/" + p.home) }?.let { e ->
                    uploaded["${p.key}/${p.manifest}"]?.let { e.version = com.billmongan.herdrdroid.plugins.manifestVersion(it.toString(Charsets.UTF_8))!!; e.files = PluginFiles.SAME }
                }
                ExecResult(0, "", "")
            } }
        "# plugin-undo" in command || "# plugin-files-remove" in command -> { ran += command; ExecResult(0, "", "") }
        "grep -qF" in command && "'unlink'" in command -> { ran += command; herdr.remove(command.substringAfter("'unlink' '").substringBefore('\'')); ExecResult(0, "", "") }
        "'plugin' 'list'" in command -> {
            val open = gate; gate = null; open?.await()
            if (!listWorks) ExecResult(1, "", "no server") else ExecResult(0, JSONObject().put("result", JSONObject().put("plugins", JSONArray(herdr.map { (id, e) ->
                JSONObject().put("plugin_id", id).put("version", e.version).put("enabled", e.enabled).put("plugin_root", e.root)
            }))).toString(), "")
        }
        "plugins list --json" in command -> hermes?.let { ExecResult(0, it, "") } ?: ExecResult(1, "", "broken")
        "probe-done" in command -> if (probeWorks) ExecResult(0, (there + (if ("python3" in there) setOf("python3.12", "usr-python3", "ps") else emptySet()) - lacks + links.map { "link-$it" } + theirs.map { "theirs-$it" } + serverOwn.map { "server-own-$it" } + older.map { "older-$it" } + beside.map { "beside-$it" } + "probe-done").joinToString("\n"), "") else ExecResult(1, "", "")
        " plugin link " in command -> { ran += command; linkError?.let { ExecResult(1, "", it) } ?: run {
            val key = command.substringAfterLast('/').trim('"', '\'')
            val text = uploaded.getValue("$key/herdr-plugin.toml").toString(Charsets.UTF_8)
            val source = if (" plugin link \"" in command) "/home/dev/.local/share/herdrdroid/plugins/$key" else command.substringAfter(" plugin link ").trim('\'')
            herdr[Regex("""^id = "(.+)"""", RegexOption.MULTILINE).find(text)!!.groupValues[1]] = Entry(com.billmongan.herdrdroid.plugins.manifestVersion(text)!!, true, source)
            ExecResult(0, "{}", "")
        } }
        "'plugin' 'unlink'" in command -> { ran += command; herdr.remove(command.substringAfterLast(' ').trim('\'')); ExecResult(0, "{}", "") }
        "'plugin' 'disable'" in command -> if (disableFails) ExecResult(1, "", "disable failed") else { ran += command; herdr[command.substringAfterLast(' ').trim('\'')]?.enabled = false; ExecResult(0, "{}", "") }
        "'plugin' 'enable'" in command -> { ran += command; herdr[command.substringAfterLast(' ').trim('\'')]?.enabled = true; ExecResult(0, "{}", "") }
        "hash-done" in command -> if (!hashWorks) ExecResult(1, "", "") else ExecResult(0, AppPlugin.entries.filter { "echo @${it.key};" in command }.joinToString("\n") { p -> "@${p.key}\n" + hashes(p) }, "")
        " plugins " in command -> {
            ran += command
            if (" enable " in command) hermes = """[{"name":"herdr-bridge","status":"enabled","version":"${com.billmongan.herdrdroid.plugins.manifestVersion(uploaded.getValue("herdr-bridge/plugin.yaml").toString(Charsets.UTF_8))}"}]"""
            if (" disable " in command) hermes = """[{"name":"herdr-bridge","status":"disabled","version":"1.0.0"}]"""
            ExecResult(0, "", "")
        }
        "backup-" in command -> { ran += command; ExecResult(0, "backup-20260102-030405\n", "") }
        "mkdir -p" in command || command.startsWith("mv -f ") -> { ran += command; ExecResult(0, "", "") }
        "# leftover " in command -> {
            ran += command
            if (leftoverBreak) { leftoverBreak = false; throw java.io.IOException("broken pipe") }
            val full = "\$HOME/" + command.substringAfter("# leftover ").trim()
            when {
                full in leftoverLinks -> ExecResult(3, "", "a link, left alone")
                full in leftoverStuck -> ExecResult(1, "", "still there")
                else -> { leftoverPresent -= full; ExecResult(0, "", "") }
            }
        }
        else -> null
        }
    }

    fun input(command: String, input: ByteArray): ExecResult? {
        real?.invoke(command, input)?.let { return it }
        // The app's own look for a Board changes nothing.
        if (" -I -B -c " in command && "hashlib.sha256(text)" !in command) return null
        if (" -I -B " !in command && !command.startsWith("cat > ")) return null
        if (command.startsWith("cat > ")) {
            val target = command.substringBefore(" && ").removePrefix("cat > ").replace("\"", "")
            val keyName = if ("/.stage-" in target) {
                val after = target.substringAfter("/.stage-")
                val file = after.substringAfterLast('/')
                val pluginKey = AppPlugin.entries.first { after.startsWith("${it.key}-") }.key
                "$pluginKey/$file"
            } else {
                target.substringAfter("plugins/").replace("/.", "/").removeSuffix(".tmp")
            }
            uploaded[keyName] = input
            return ExecResult(0, "", "")
        }
        ran += command
        val body = JSONObject(input.toString(Charsets.UTF_8))
        raw?.invoke(command.substringAfterLast(' '), body)?.let { return ExecResult(0, it, "") }
        val reply = script(command.substringAfterLast(' '), body) ?: throw java.io.IOException("broken pipe")
        return ExecResult(if (reply.opt("ok") == true) 0 else 2, reply.toString(), "")
    }
}

/** The open server [a] and a watched server [b] in one view model. */
internal class AskRig(val a: AskSide = AskSide("fixture-a"), val b: AskSide = AskSide("fixture-b")) {
    val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>()).apply { noticeLoopAllowed = false }

    fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

    private val fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, { })

    init {
        field("herdr").set(vm, a.client)
        state("current", a.server)
        state("servers", listOf(a.server, b.server))
        state("panes", listOf(a.pane()))
        seed(error = null)
        field("fleet").set(vm, fleet)
        field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
        field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
        vm.screen = Screen.Questions
        // The Plugins screen folds its cards; the tests of what is in them see them unfolded.
        vm.pluginChecks.unfolded = com.billmongan.herdrdroid.plugins.AppPlugin.entries.map { it.key }.toSet()
        idle()
    }

    /** The watcher's last look at [b]: its panes, or why it could not be reached. */
    fun seed(error: String?) =
        fleet.seedForTest(b.server, b.ssh, b.client, FleetState(b.server, if (error == null) listOf(b.pane()) else emptyList(), error, System.currentTimeMillis()))

    fun idle() = shadowOf(Looper.getMainLooper()).idle()
    fun read(): List<AskRow> { runBlocking { vm.waiting.round() }; return vm.waiting.open() }
    fun row(id: String, side: AskSide = a) = vm.waiting.open().single { it.item.id == id && it.serverId == side.server.id }
    /** What came of the last [decide]. */
    var said: String? = null
    fun decide(row: AskRow, approve: Boolean = true) { vm.viewModelScope.launch { vm.waiting.settle(row, approve)?.let { said = it } }; idle() }
    /** Sends [picks] together, as those that were tapped while another was on its way, and types each code of [codes] once, where one is asked for. Returns what came of these, not of earlier ones that still show. */
    fun send(vararg picks: Pair<AskRow, Boolean>, codes: Map<String, String> = emptyMap(), place: String = "list"): List<String> {
        val batch = vm.waiting.batch
        batch.send(place, picks.map { (r, yes) -> com.billmongan.herdrdroid.questions.AskAnswer(r, yes) }); idle()
        for (i in codes) batch.pending.firstOrNull()?.row?.serverId?.let(codes::get)?.let { batch.code(it); idle() }
        val these = picks.map { it.first.noteKey }
        return batch.results.filter { it.row.noteKey in these }.map { it.text }
    }

    fun close() {
        vm.questionsFeed.hide()
        vm.viewModelScope.cancel()
        idle()
    }

    /** The open server's coordinator file names [name], and a pane with that tab is there. */
    fun coordinator(name: String = "lead") {
        state("panes", listOf(a.pane(), com.billmongan.herdrdroid.herdr.Pane("p9", "t9", "w1", "codex",
            com.billmongan.herdrdroid.herdr.Status.IDLE, "", "/work", tabLabel = name, terminalId = "t9")))
        vm.coordinatorSync.files[a.server.id] = com.billmongan.herdrdroid.cogload.CoordinatorFile(name = name)
        // The card shows a coordinator's words only once the recommendations plugin and the private
        // panes have been read, as they are before any hint is drawn.
        adviceChecked()
    }

    /** The app has read the recommendations plugin and the private panes of [a], as it does before it shows a coordinator's words. */
    fun adviceChecked() {
        a.saysPrivacy = true
        val advice = vm.pluginChecks.recommendations
        advice.refresh(a.server.id, force = true)
        runBlocking { advice.readPrivacy(a.server.id, a.client, checkNotNull(a.connection)) }
        val end = System.nanoTime() + 8_000_000_000L
        while (!advice.permissions(a.server.id) && System.nanoTime() < end) { idle(); Thread.sleep(2) }
        check(advice.permissions(a.server.id)) { "the plugin was not read: ${advice.line(a.server.id)}" }
    }
}
