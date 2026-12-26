package com.billmongan.herdrdroid.questions

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.shq
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject

/*
 * 2.2.33: the key behind the 6-digit codes that a server's approval queue asks for. The server makes the key and says it
 * once, over the app's own connection; the contract is in docs/approval-code.md. The key and the codes travel on
 * standard input and output only. Here they are in plain memory while the setup is open: in no log, no saved state, no
 * draft and no notification, and no class that holds them has a toString of its own.
 * 2.3.2: a server without a key can take another server's. That key is only ever in the variables of the one call that
 * moves it, and in no field of this class.
 */

/** What a server says about its code; the app never reads a file for it. */
internal enum class CodeState(val words: String) {
    ASKING("Asking the server…"),
    SET("Set up"),
    NONE("Not set up"),
    NO_QUEUE("This server has no approval queue"),
    NO_TOOL("The code tool was not found on this server"),
    OLD_TOOL("Update the approval tool on the server"),
    REFUSED("The server does not take this login for it"),
    LOCKED("Too many wrong codes. Wait ten minutes, then try again"),
    AWAY("Not connected"),
}

/**
 * [queue] and [tool]: the programs that were found, by their whole path. [id]: which setup the working key is from.
 * [plain]: a tool of the user's own that answers in plain words ([plainStatus]); the app sets nothing up with it.
 * [waits]: this tool is an older one, and the plugin's own is there too but has no key yet.
 */
internal class CodeStatus(val state: CodeState, val queue: String = "", val tool: String = "", val id: String = "", val plain: Boolean = false, val waits: Boolean = false)

private val PLAIN_STATUS = Regex("""key: (present|missing)\r?\nlocked out: (no|yes)\r?\n?""")

/** 2.3.5: the status of a code tool that is older than the plugin's and ignores --json: exactly these two lines, or null. */
internal fun plainStatus(out: String): CodeState? = PLAIN_STATUS.matchEntire(out)?.destructured?.let { (key, locked) ->
    if (key == "missing") CodeState.NONE else if (locked == "yes") CodeState.LOCKED else CodeState.SET
}

/** [CHOOSE]: which server gets the code of this one. */
internal enum class CodeStep { CHOOSE, START, WORKING, KEY, DONE }

/** Another server with a code. [note]: why its key can't be used here; null: it can. [file]: its key is read from a file there. */
internal class CodeSource(val server: Server, val note: String? = null, val file: Boolean = false)

/** 2.3.4: another server that could get a code. [note]: why it can't now; null: it can. [install]: it has no code tool yet. */
internal class CodeTarget(val server: Server, val note: String? = null, val install: Boolean = false)

/** One setup that is on screen. [key] is there only in [CodeStep.KEY], and never when it is copied [from] another server. */
internal class CodeSetup(val server: Server, val replace: Boolean, val step: CodeStep = CodeStep.START, val error: String? = null,
                         val key: String = "", val id: String = "", val from: Server? = null, val file: Boolean = false) {
    fun at(step: CodeStep, error: String? = null, key: String = this.key, id: String = this.id) = CodeSetup(server, replace, step, error, key, id, from, file)
}

private val SETUP_ID = Regex("[A-Za-z0-9_-]{1,64}")
private const val CODE_SECONDS = 20L
private const val CODE_LOGIN = 5
private const val CODE_WRONG = 7
internal const val CODE_BROKE = "The connection broke. Nothing new is active. Start again."
internal const val CODE_USED_THERE = "That code was used already. Wait for the next one and type it."
internal const val CODE_NOT_TAKEN = "That code was not accepted. Wait for the next one and type it."

internal const val CODE_RAN_OUT = "The code ran out before both servers had taken it. Wait for the next one and type it."
/** Said for a server that has a code: the app never takes a key away. */
internal const val RESET_FIRST = "To use another server's code there, first run user-totp reset in a terminal on that server."

/** [key] in groups of four, to type it by hand. */
internal fun keyGroups(key: String): String = key.chunked(4).joinToString(" ")

/** What an authenticator reads from the QR code. The app builds it, so nothing else of the server's gets into it. */
internal fun authenticatorLink(key: String, label: String): String =
    "otpauth://totp/HerdrDroid:${java.net.URLEncoder.encode(label, "UTF-8").replace("+", "%20")}?secret=$key&issuer=HerdrDroid&algorithm=SHA1&digits=6&period=30"

/** Prints the plugin's own code tool after "ours", and then the first one that is another file. A link to the plugin's is no other. */
internal fun codeToolsCommand(): String = toolScript("$PLUGIN_CODE_TOOL ${askToolFinder(CODE_TOOL)}",
    """if [ "${'$'}q" -ef $PLUGIN_CODE_TOOL ]; then [ -n "${'$'}n" ] || echo "ours ${'$'}q"; n=1; else echo "${'$'}q"; exit 0; fi""", "find-tool")

internal class ApprovalCode(private val vm: AppViewModel) {
    var status by mutableStateOf<Map<String, CodeStatus>>(emptyMap())
        private set
    /** 2.3.2: the code half typed in the setup, so a turn of the phone keeps it. Memory only; another step starts empty. */
    var typed by mutableStateOf("")
    private var shown by mutableStateOf<CodeSetup?>(null)
    private var open: CodeSetup?
        get() = shown
        set(value) {
            val was = shown
            if (value == null || value.step != was?.step || value.server.id != was.server.id || value.from?.id != was.from?.id) typed = ""
            shown = value
        }
    val setup: CodeSetup? get() = open.takeIf { !vm.locked }
    private var ending: Job? = null
    /** The other servers whose code the open setup could use, once they have answered. */
    var sources by mutableStateOf<List<CodeSource>>(emptyList())
        private set
    /** 2.3.4: the other servers are being asked for a code that this one could use. */
    var looking by mutableStateOf(false)
        private set
    /** 2.3.4: the servers that could get the code of the one in [CodeStep.CHOOSE], and why others can't. */
    var targets by mutableStateOf<List<CodeTarget>>(emptyList())
        private set
    private var shareFile = false
    private val prefs = vm.getApplication<Application>().getSharedPreferences("plugins", Context.MODE_PRIVATE)
    private fun saved(name: String): JSONObject = runCatching { JSONObject(prefs.getString(name, null) ?: "{}") }.getOrDefault(JSONObject())
    /** Whether a server had a code when it last answered. That, and the path of a key file, is all that the phone keeps. */
    private var had by mutableStateOf(saved("code_set").let { o -> o.keys().asSequence().associateWith { o.optBoolean(it) } })
    /** The path of the key file on the server whose code is copied, for a code tool that is not the plugin's. */
    var path by mutableStateOf("")
    /** The phone's clock. */
    var clock: () -> Long = System::currentTimeMillis
    /** Servers that may have a code and did not answer, because they are not connected. */
    var away by mutableStateOf<List<Server>>(emptyList())
        private set
    private var search: Job? = null
    /** The call that has the other server's key in its hands. [sent]: the new server may have got a key in this setup. */
    private class Copying(var sent: Boolean) { var job: Job? = null }
    private var copying: Copying? = null
    /** The code that the other server took, or may have taken before the connection broke. It is sent there only once. */
    private var spent = ""

    private class Reply(val exit: Int, val json: JSONObject?, val out: String = "")

    /** [tool]: a tool by its whole path. Without it, the plugin's own if that is there, else the one that is found. */
    private suspend fun Herdr.code(connection: Any, tool: String, input: String, vararg args: String): Reply {
        val command = toolScript(if (tool.isEmpty()) PLUGIN_CODE_TOOL + " " + askToolFinder(CODE_TOOL) else shq(tool), """exec "${'$'}q" "${'$'}@"""", "approval-code", *args)
        val bytes = input.toByteArray()
        val r: ExecResult = try { commands?.input(command, bytes, connection) ?: ssh.execInputNow(command, bytes, CODE_SECONDS, connection) }
            finally { bytes.fill(0) }
        return Reply(r.exit, runCatching { JSONObject(r.out) }.getOrNull()?.takeIf { it.optInt("v") == 1 }, r.out)
    }

    /** Where a tool is on the server; blank: nowhere. */
    private suspend fun Herdr.where(connection: Any, tool: String): String {
        val command = toolScript(askToolFinder(tool), """printf "%s" "${'$'}q"; exit 0""", "find-tool")
        val r = commands?.immediate(command, CODE_SECONDS, connection) ?: ssh.execNow(command, CODE_SECONDS, connection)
        if (r.exit != 0 && r.exit != NO_ASK_QUEUE) throw java.io.IOException("not read")
        return r.out.trim().takeIf { r.exit == 0 }.orEmpty()
    }

    /** The plugin's own code tool on the server, and the first other one; blank for what is not there. */
    private suspend fun Herdr.codeTools(connection: Any): Pair<String, String> {
        val command = codeToolsCommand()
        val r = commands?.immediate(command, CODE_SECONDS, connection) ?: ssh.execNow(command, CODE_SECONDS, connection)
        if (r.exit != 0 && r.exit != NO_ASK_QUEUE) throw java.io.IOException("not read")
        val (ours, others) = r.out.lines().map { it.trim() }.filter { it.isNotEmpty() }.partition { it.startsWith("ours ") }
        return ours.firstOrNull()?.removePrefix("ours ").orEmpty() to others.firstOrNull().orEmpty()
    }

    fun refresh(serverId: String) {
        vm.viewModelScope.launch {
            if (serverId !in status) status = status + (serverId to CodeStatus(CodeState.ASKING))
            check(serverId)
        }
    }

    /** What the server says now. */
    suspend fun check(serverId: String): CodeStatus = look(serverId).also {
        status = status + (serverId to it)
        val has = when (it.state) { CodeState.SET, CodeState.LOCKED -> true; CodeState.NONE, CodeState.NO_TOOL, CodeState.NO_QUEUE -> false; else -> had[serverId] }
        if (has != null && has != had[serverId]) {
            had = (had + (serverId to has)).filterKeys { id -> vm.servers.any { s -> s.id == id } }
            prefs.edit().putString("code_set", JSONObject(had as Map<*, *>).toString()).apply()
        }
    }

    /** The other servers that have a code, as far as the app knows, for the choice beside Create. A server that is away counts too. */
    fun holders(server: Server): List<Server> = vm.servers.filter { it.id != server.id && if (answered(it.id)) status[it.id]?.state == CodeState.SET else had[it.id] == true }

    private suspend fun look(serverId: String): CodeStatus {
        if (vm.pluginChecks.off(serverId, AppPlugin.APPROVAL_CODE)) return CodeStatus(CodeState.NO_TOOL)
        val client = vm.clientFor(serverId)
        val connection = client?.connectionIdentity ?: return CodeStatus(CodeState.AWAY)
        return try {
            val queue = client.where(connection, QUEUE_TOOL)
            val (ours, other) = client.codeTools(connection)
            // The code tool also serves "Run as me", so it counts without a queue (2.3.0).
            if (ours.isEmpty() && other.isEmpty()) return CodeStatus(if (queue.isEmpty()) CodeState.NO_QUEUE else CodeState.NO_TOOL, queue)
            val mine = if (ours.isEmpty()) null else client.askStatus(connection, queue, ours)
            if (mine != null && (mine.state != CodeState.NONE || other.isEmpty())) return mine
            // Until the plugin's tool has a key, the older one goes on.
            val old = client.askStatus(connection, queue, other)
            if (mine == null) old
            else if (old.state == CodeState.SET || old.state == CodeState.LOCKED) CodeStatus(old.state, queue, other, old.id, old.plain, waits = true)
            else mine
        } catch (e: CancellationException) { throw e } catch (_: Exception) { CodeStatus(CodeState.AWAY) }
    }

    private suspend fun Herdr.askStatus(connection: Any, queue: String, tool: String): CodeStatus {
        val r = code(connection, tool, "", "status", "--json")
        val plain = if (r.exit == 0 && r.json == null) plainStatus(r.out) else null
        val state = plain ?: when {
            r.exit < 0 -> CodeState.AWAY
            r.exit == CODE_LOGIN -> CodeState.REFUSED
            r.exit != 0 || r.json == null -> CodeState.OLD_TOOL
            else -> when (r.json.optString("code")) { "set" -> CodeState.SET; "none", "pending" -> CodeState.NONE; else -> CodeState.OLD_TOOL }
        }
        return CodeStatus(state, queue, tool, r.json?.optString("id").orEmpty(), plain != null)
    }

    /** Servers whose setup opens when the one on screen is closed. */
    private val next = ArrayDeque<Server>()

    /** After an install on [server]: opens the setup when the server says that it has no code. A code that is there is left alone. */
    suspend fun offer(server: Server) {
        if (check(server.id).let { !it.waits && (it.state != CodeState.NONE || it.plain) }) return
        // The phone may have locked itself during a long install: the setup opens after the unlock.
        if (vm.locked) snapshotFlow { vm.locked }.first { !it }
        if (open == null) begin(server) else if (open?.server?.id != server.id && next.none { it.id == server.id }) next.add(server)
    }

    /** [pick]: the server whose code was chosen already. */
    fun begin(server: Server, pick: Server? = null) {
        val now = status[server.id]
        // The plugin's tool has no key, whatever the older one has.
        val state = if (now?.waits == true) CodeState.NONE else now?.state
        if (vm.locked || state != CodeState.SET && state != CodeState.NONE || now?.plain == true && !now.waits) return
        // Its dialog belongs to the plugin's card.
        vm.pluginChecks.fold(AppPlugin.APPROVAL_CODE, true)
        open = CodeSetup(server, replace = state == CodeState.SET)
        search?.cancel()
        sources = emptyList(); away = emptyList(); looking = state == CodeState.NONE
        if (state == CodeState.NONE) search = vm.viewModelScope.launch {
            val found = findSources(server)
            // Then the key of the older tool here, from its file.
            sources = found + listOfNotNull(CodeSource(server, file = true).takeIf { now?.waits == true })
            away = vm.servers.filter { it.id != server.id && !answered(it.id) && had[it.id] ?: (vm.pluginChecks.known(it.id, AppPlugin.APPROVAL_CODE) != false) }
            looking = false
            if (pick != null && open?.server?.id == server.id) use(pick)
        }
    }

    fun answered(serverId: String) = vm.serverLive(serverId) && status[serverId]?.state.let { it != null && it != CodeState.AWAY && it != CodeState.ASKING }

    /** 2.3.4: starts with the server that has the code, and asks which other one gets it. */
    fun share(from: Server) {
        if (vm.locked || status[from.id]?.state != CodeState.SET) return
        search?.cancel()
        val choosing = CodeSetup(from, replace = false, step = CodeStep.CHOOSE)
        open = choosing
        targets = emptyList(); looking = true
        search = vm.viewModelScope.launch {
            val tool = copies(from.id, status[from.id]?.tool.orEmpty())
            val found = if (tool == Copies.YES || tool == Copies.NO) findTargets(from) else emptyList()
            if (open !== choosing) return@launch
            shareFile = tool == Copies.NO
            if (tool == null) open = choosing.at(CodeStep.CHOOSE, "The app isn't connected to ${from.label}.")
            if (tool == Copies.OLD) open = choosing.at(CodeStep.CHOOSE, "Update the Approval code plugin on ${from.label} first.")
            targets = found; looking = false
        }
    }

    private suspend fun findTargets(from: Server): List<CodeTarget> = coroutineScope {
        vm.servers.filter { it.id != from.id }.map { s -> async {
            if (!vm.serverLive(s.id)) return@async CodeTarget(s, "Not connected. Connect it first.")
            when (val state = check(s.id).state) {
                CodeState.SET -> CodeTarget(s, "It already has a code. $RESET_FIRST")
                CodeState.NO_TOOL, CodeState.NO_QUEUE -> CodeTarget(s, "It does not have the Approval code plugin yet.", install = true)
                CodeState.NONE -> when (copies(s.id)) {
                    Copies.YES -> CodeTarget(s)
                    Copies.OLD -> CodeTarget(s, "Update the Approval code plugin there first.")
                    Copies.NO -> CodeTarget(s, "It has a code tool of its own, which can't take a code from another server.")
                    null -> CodeTarget(s, "It did not answer.")
                }
                else -> CodeTarget(s, state.words + ".")
            }
        } }.awaitAll()
    }

    /** Goes on from [CodeStep.CHOOSE] with [target]: the same copy as from the other side. */
    fun shareWith(target: Server) {
        val s = open ?: return
        if (vm.locked || s.step != CodeStep.CHOOSE || targets.none { it.server.id == target.id && it.note == null }) return
        copyFrom(s.server, target, shareFile)
    }

    /** The plugin's own question for [target], which has none yet. Its setup offers the code after the install. */
    fun installOn(target: Server) {
        close()
        vm.pluginChecks.askNeeds(target.id, AppPlugin.APPROVAL_CODE)
    }

    private fun copyFrom(from: Server, to: Server, file: Boolean) {
        copying = null; spent = ""
        path = if (file) saved("key_file").optString(from.id) else ""
        open = CodeSetup(to, replace = false, from = from, file = file)
    }

    private enum class Copies { YES, OLD, NO }

    /** Whether the code tool on [serverId] is the plugin's, and one that can copy a key. Null: it did not answer. */
    private suspend fun copies(serverId: String, tool: String = ""): Copies? {
        val client = vm.clientFor(serverId)
        val connection = client?.connectionIdentity ?: return null
        val r = try { client.code(connection, tool, "", "info") } catch (e: CancellationException) { throw e } catch (_: Exception) { return null }
        return when {
            r.exit < 0 -> null
            r.exit != 0 || r.json?.optString("plugin_id") != AppPlugin.APPROVAL_CODE.id -> Copies.NO
            else -> if (r.json.opt("copies") == true) Copies.YES else Copies.OLD
        }
    }

    private suspend fun findSources(to: Server): List<CodeSource> = coroutineScope {
        val here = async { copies(to.id) }
        vm.servers.filter { it.id != to.id && vm.serverLive(it.id) }.map { s -> async {
            if (check(s.id).state != CodeState.SET) null
            else when (val there = copies(s.id, status[s.id]?.tool.orEmpty())) {
                null -> null
                Copies.OLD -> CodeSource(s, "To use the code from ${s.label}, update the Approval code plugin there first.")
                else -> when (here.await()) {
                    null -> null
                    Copies.NO -> CodeSource(s, "${to.label} has a code tool of its own, which can't take the code from ${s.label}.")
                    Copies.OLD -> CodeSource(s, "To use the code from ${s.label}, update the Approval code plugin on ${to.label} first.")
                    Copies.YES -> CodeSource(s, file = there == Copies.NO)
                }
            }
        } }.awaitAll().filterNotNull()
    }

    /** Goes on with the key of [source] instead of a new one. */
    fun use(source: Server) {
        val s = open ?: return
        val found = sources.firstOrNull { it.server.id == source.id && it.note == null } ?: return
        if (vm.locked || s.replace || s.step != CodeStep.START) return
        copyFrom(found.server, s.server, found.file)
    }

    /** A key on its way, or why there is none. It has no toString of its own, so nothing prints it. */
    private class Got(val key: String? = null, val error: String? = null)

    /** The plugin's own tool on [from] gives the key for a current code. */
    private suspend fun exported(other: Herdr, there: Any, from: Server, code: String): Got {
        val given = other.code(there, status[from.id]?.tool.orEmpty(), "$code\n", "export")
        if (given.exit != 0) return Got(error = when (given.exit) {
            CODE_WRONG -> CODE_NOT_TAKEN
            3 -> "${from.label} has no code any more."
            else -> why(given.exit, from)
        })
        return given.json?.optString("key").orEmpty().let { if (COPIED_KEY.matches(it)) Got(it) else Got(error = why(2, from)) }
    }

    /** Reads the key file at [path] on [from] once. The phone checks [code] against it, so a wrong one stops here. */
    private suspend fun fromFile(other: Herdr, there: Any, from: Server, to: Server, path: String, code: String): Got {
        val command = keyFileCommand(path)
        val r = other.commands?.input(command, ByteArray(0), there) ?: other.ssh.execInputNow(command, ByteArray(0), CODE_SECONDS, there)
        if (r.exit != 0) return Got(error = if (r.exit < 0) CODE_BROKE else keyFileProblem(r.exit, from.label))
        val key = keyIn(r.out) ?: return Got(error = NO_KEY_IN_FILE)
        return if (codeFits(key, code, clock())) Got(key) else Got(error = "That code does not fit the key in the file, or it ran out. Nothing was sent to ${to.label}. Wait for the next one and type it.")
    }

    /** Has the other server give its key for [code], a current one of its own, and hands it on. It does not work there before a code. */
    fun copy(code: String) {
        val s = open ?: return
        val from = s.from ?: return
        if (vm.locked || s.step != CodeStep.START || !sixDigits(code)) return
        val file = path.trim()
        if (s.file) {
            if (!keyPathAllowed(file)) { open = s.at(CodeStep.START, BAD_KEY_PATH); return }
            prefs.edit().putString("key_file", saved("key_file").put(from.id, file).toString()).apply()
        } else if (code == spent) { open = s.at(CodeStep.START, CODE_USED_THERE); return }
        open = s.at(CodeStep.WORKING)
        val working = open
        // The new server takes the same code once, so one is enough unless it ran out on the way.
        val copy = Copying(sent = copying?.sent == true).also { copying = it }
        copy.job = run(s, onward = { send(code, it, first = true) }) { client, connection ->
            val other = vm.clientFor(from.id)
            val there = other?.connectionIdentity
            if (other == null || there == null) return@run s.at(CodeStep.START, "The app isn't connected to ${from.label}.")
            spent = code
            val got = if (s.file) fromFile(other, there, from, s.server, file, code) else exported(other, there, from, code)
            // A refusal took no code. After a broken connection nobody knows.
            if (got.key == null && got.error != CODE_BROKE) spent = ""
            val key = got.key ?: return@run s.at(CodeStep.START, got.error)
            // It was closed, or the app locked, while the other server answered.
            if (vm.locked || open !== working) return@run s.at(CodeStep.START)
            copy.sent = true
            val taken = client.code(connection, "", "$key\n", "import")
            val id = taken.json?.optString("id").orEmpty()
            if (taken.exit == 0 && SETUP_ID.matches(id)) { endLater(s, id, taken.json!!.optLong("expires", 600)); s.at(CodeStep.KEY, id = id) }
            else s.at(CodeStep.START, if (taken.exit == 4) "${s.server.label} already has a code. Nothing was changed there. $RESET_FIRST" else why(taken.exit))
        }
    }

    /** Ends a copy and has the server delete a key that it got and has not confirmed. Another phone's copy may wait there, so not without one. */
    private fun dropCopy(s: CodeSetup) {
        val was = copying
        copying = null
        vm.viewModelScope.launch {
            was?.job?.cancelAndJoin()
            if (was?.sent != true) return@launch
            val client = vm.clientFor(s.server.id)
            val connection = client?.connectionIdentity ?: return@launch
            try { client.code(connection, "", "", "forget") } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
    }

    /** The app was locked: a copy that still has the key in its hands stops. Once the server has it, only the code is missing. */
    fun locked() {
        val s = open?.takeIf { it.from != null && it.step == CodeStep.WORKING && it.id.isEmpty() } ?: return
        open = s.at(CodeStep.START, "The app was locked, so the copy stopped. Nothing new is active. Start again.")
        dropCopy(s)
    }

    /** A server is checking a code, which may turn the key on: the setup waits for the answer. */
    val confirming: Boolean get() = open?.let { it.step == CodeStep.WORKING && it.id.isNotEmpty() } == true

    /** Ends what is on screen. A key that no code confirmed was never active, and the server forgets it. */
    fun close() {
        if (confirming) return
        val was = open
        ending?.cancel(); open = null; spent = ""
        if (was?.from != null && was.step != CodeStep.DONE) dropCopy(was)
        was?.server?.id?.let(::refresh)
        // The server is asked again: it may have got a code meanwhile, or be gone.
        vm.viewModelScope.launch { while (open == null) { val s = next.removeFirstOrNull() ?: break; if (vm.servers.any { it.id == s.id }) offer(s) } }
    }

    /** Ends [s] when the server's own time for it is over. */
    private fun endLater(s: CodeSetup, id: String, seconds: Long) {
        ending?.cancel()
        ending = vm.viewModelScope.launch {
            delay(seconds.coerceIn(30, 3600) * 1000)
            if (open?.id == id && open?.step != CodeStep.DONE) open = s.at(CodeStep.START, "The setup ran out of time. Nothing new is active. Start again.", key = "", id = "")
        }
    }

    /** Has the server make a key: only after the phone's own lock was opened. [code]: the current one, to replace a key. */
    fun create(code: String = "") {
        val s = open ?: return
        if (vm.locked || s.step != CodeStep.START || s.from != null || s.replace && !sixDigits(code)) return
        open = s.at(CodeStep.WORKING)
        run(s) { client, connection ->
            val r = if (s.replace) client.code(connection, "", "$code\n", "replace") else client.code(connection, "", "", "create")
            val key = r.json?.optString("key").orEmpty()
            val id = r.json?.optString("id").orEmpty()
            if (r.exit == 0 && Regex("[A-Z2-7]{16,128}").matches(key) && SETUP_ID.matches(id)) {
                endLater(s, id, r.json!!.optLong("expires", 600))
                s.at(CodeStep.KEY, key = key, id = id)
            } else s.at(CodeStep.START, when (r.exit) {
                CODE_WRONG -> CODE_NOT_TAKEN
                else -> why(r.exit)
            })
        }
    }

    /** Only a right code from the authenticator makes the new key the working one. */
    fun confirm(code: String) {
        val s = open ?: return
        if (vm.locked || s.step != CodeStep.KEY || !sixDigits(code)) return
        if (s.from != null && code == spent) { open = s.at(CodeStep.KEY, CODE_USED_THERE); return }
        send(code, s)
    }

    /** [first]: the code that the other server took, tried once. The screen stays as it is meanwhile: nobody has to type for it. */
    private fun send(code: String, s: CodeSetup, first: Boolean = false) {
        open = s.at(CodeStep.WORKING)
        run(s) { client, connection ->
            val r = try { client.code(connection, "", "$code\n", "confirm", s.id) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { Reply(-1, null) }
            when {
                r.exit == 0 || r.exit < 0 && look(s.server.id).id == s.id -> { ending?.cancel(); s.at(CodeStep.DONE, key = "") }
                r.exit < 0 -> s.at(CodeStep.KEY, "The connection broke. Type the next code.")
                r.exit == CODE_WRONG -> s.at(CodeStep.KEY, if (first) CODE_RAN_OUT else CODE_NOT_TAKEN)
                else -> s.at(CodeStep.START, if (r.exit == 3) "This setup is over. Nothing new is active. Start again." else why(r.exit), key = "", id = "")
            }
        }
    }

    private fun why(exit: Int, other: Server? = null): String = when {
        exit < 0 -> CODE_BROKE
        exit == 4 -> "A code is already set up on this server. Close this and tap Replace."
        exit == CODE_LOGIN -> "The server does not take this login for it."
        exit == 9 -> "Too many wrong codes. Wait ten minutes, then try again."
        other != null -> "${other.label} did not give its code. Update the Approval code plugin there and try again."
        else -> CodeState.OLD_TOOL.words + "."
    }

    /** One call for [s]; what comes back counts only while the same setup is on screen. [onward]: goes on by itself where a code would be asked for. */
    private fun run(s: CodeSetup, onward: ((CodeSetup) -> Unit)? = null, call: suspend (Herdr, Any) -> CodeSetup): Job {
        val working = open
        return vm.viewModelScope.launch {
            val client = vm.clientFor(s.server.id)
            val connection = client?.connectionIdentity
            val next = try { if (client == null || connection == null) s.at(s.step, "The app isn't connected to this server.") else call(client, connection) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { s.at(CodeStep.START, CODE_BROKE, key = "", id = "") }
            if (open !== working) return@launch
            if (onward != null && next.step == CodeStep.KEY && !vm.locked) return@launch onward(next)
            open = next
            if (next.step == CodeStep.DONE) refresh(s.server.id)
        }
    }

}

internal fun sixDigits(code: String) = code.length == 6 && code.all { it in '0'..'9' }
