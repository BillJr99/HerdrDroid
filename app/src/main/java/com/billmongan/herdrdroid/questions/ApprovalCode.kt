package com.billmongan.herdrdroid.questions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Herdr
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
    AWAY("Not connected"),
}

/** [queue] and [tool]: the programs that were found, by their whole path. [id]: which setup the working key is from. */
internal class CodeStatus(val state: CodeState, val queue: String = "", val tool: String = "", val id: String = "")

internal enum class CodeStep { START, WORKING, KEY, DONE }

/** Another server with a code. [note]: why its key can't be used here; null: it can. */
internal class CodeSource(val server: Server, val note: String? = null)

/** One setup that is on screen. [key] is there only in [CodeStep.KEY], and never when it is copied [from] another server. */
internal class CodeSetup(val server: Server, val replace: Boolean, val step: CodeStep = CodeStep.START, val error: String? = null,
                         val key: String = "", val id: String = "", val from: Server? = null) {
    fun at(step: CodeStep, error: String? = null, key: String = this.key, id: String = this.id) = CodeSetup(server, replace, step, error, key, id, from)
}

private val SETUP_ID = Regex("[A-Za-z0-9_-]{1,64}")
/** A key as the plugin's own tool makes them. */
private val COPIED_KEY = Regex("[A-Z2-7]{32}")
private const val CODE_SECONDS = 20L
private const val CODE_LOGIN = 5
private const val CODE_WRONG = 7
internal const val CODE_BROKE = "The connection broke. Nothing new is active. Start again."
internal const val CODE_USED_THERE = "That code was just used on the other server. Wait for the next one and type it."
internal const val CODE_NOT_TAKEN = "That code was not accepted. Wait for the next one and type it."

/** [key] in groups of four, to type it by hand. */
internal fun keyGroups(key: String): String = key.chunked(4).joinToString(" ")

/** What an authenticator reads from the QR code. The app builds it, so nothing else of the server's gets into it. */
internal fun authenticatorLink(key: String, label: String): String =
    "otpauth://totp/HerdrDroid:${java.net.URLEncoder.encode(label, "UTF-8").replace("+", "%20")}?secret=$key&issuer=HerdrDroid&algorithm=SHA1&digits=6&period=30"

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
    /** Servers that may have a code and did not answer, because they are not connected. */
    var away by mutableStateOf<List<Server>>(emptyList())
        private set
    private var search: Job? = null
    /** The call that has the other server's key in its hands. */
    private var copying: Job? = null
    /** The code that the other server just took. It would still pass on this one, and prove nothing new. */
    private var spent = ""

    private class Reply(val exit: Int, val json: JSONObject?)

    private suspend fun Herdr.code(connection: Any, serverId: String, input: String, vararg args: String): Reply {
        val command = toolScript(askToolFinder(CODE_TOOL), """exec "${'$'}q" "${'$'}@"""", "approval-code", *args)
        val bytes = input.toByteArray()
        val r: ExecResult = try { commands?.input(command, bytes, connection) ?: ssh.execInputNow(command, bytes, CODE_SECONDS, connection) }
            finally { bytes.fill(0) }
        return Reply(r.exit, runCatching { JSONObject(r.out) }.getOrNull()?.takeIf { it.optInt("v") == 1 })
    }

    /** Where a tool is on the server; blank: nowhere. */
    private suspend fun Herdr.where(connection: Any, tool: String): String {
        val command = toolScript(askToolFinder(tool), """printf "%s" "${'$'}q"; exit 0""", "find-tool")
        val r = commands?.immediate(command, CODE_SECONDS, connection) ?: ssh.execNow(command, CODE_SECONDS, connection)
        if (r.exit != 0 && r.exit != NO_ASK_QUEUE) throw java.io.IOException("not read")
        return r.out.trim().takeIf { r.exit == 0 }.orEmpty()
    }

    fun refresh(serverId: String) {
        vm.viewModelScope.launch {
            if (serverId !in status) status = status + (serverId to CodeStatus(CodeState.ASKING))
            check(serverId)
        }
    }

    /** What the server says now. */
    suspend fun check(serverId: String): CodeStatus = look(serverId).also { status = status + (serverId to it) }

    private suspend fun look(serverId: String): CodeStatus {
        val client = vm.clientFor(serverId)
        val connection = client?.connectionIdentity ?: return CodeStatus(CodeState.AWAY)
        return try {
            val queue = client.where(connection, QUEUE_TOOL)
            val tool = client.where(connection, CODE_TOOL)
            // The code tool also serves "Run as me", so it counts without a queue (2.3.0).
            if (tool.isEmpty()) return CodeStatus(if (queue.isEmpty()) CodeState.NO_QUEUE else CodeState.NO_TOOL, queue)
            val r = client.code(connection, serverId, "", "status", "--json")
            val state = when {
                r.exit < 0 -> CodeState.AWAY
                r.exit == CODE_LOGIN -> CodeState.REFUSED
                r.exit != 0 || r.json == null -> CodeState.OLD_TOOL
                else -> when (r.json.optString("code")) { "set" -> CodeState.SET; "none", "pending" -> CodeState.NONE; else -> CodeState.OLD_TOOL }
            }
            CodeStatus(state, queue, tool, r.json?.optString("id").orEmpty())
        } catch (e: CancellationException) { throw e } catch (_: Exception) { CodeStatus(CodeState.AWAY) }
    }

    /** Servers whose setup opens when the one on screen is closed. */
    private val next = ArrayDeque<Server>()

    /** After an install on [server]: opens the setup when the server says that it has no code. A code that is there is left alone. */
    suspend fun offer(server: Server) {
        if (check(server.id).state != CodeState.NONE) return
        // The phone may have locked itself during a long install: the setup opens after the unlock.
        if (vm.locked) snapshotFlow { vm.locked }.first { !it }
        if (open == null) begin(server) else if (open?.server?.id != server.id && next.none { it.id == server.id }) next.add(server)
    }

    fun begin(server: Server) {
        val state = status[server.id]?.state
        if (vm.locked || state != CodeState.SET && state != CodeState.NONE) return
        open = CodeSetup(server, replace = state == CodeState.SET)
        search?.cancel()
        sources = emptyList(); away = emptyList(); looking = state == CodeState.NONE
        if (state == CodeState.NONE) search = vm.viewModelScope.launch {
            val found = findSources(server)
            sources = found
            // A server that was never looked at may have one too.
            away = vm.servers.filter { it.id != server.id && !answered(it.id) && vm.pluginChecks.known(it.id, AppPlugin.APPROVAL_CODE) != false }
            looking = false
        }
    }

    private fun answered(serverId: String) = vm.serverLive(serverId) && status[serverId]?.state.let { it != null && it != CodeState.AWAY }

    private enum class Copies { YES, OLD, NO }

    /** Whether the code tool on [serverId] is the plugin's, and one that can copy a key. Null: it did not answer. */
    private suspend fun copies(serverId: String): Copies? {
        val client = vm.clientFor(serverId)
        val connection = client?.connectionIdentity ?: return null
        val r = try { client.code(connection, serverId, "", "info") } catch (e: CancellationException) { throw e } catch (_: Exception) { return null }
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
            else when (copies(s.id)) {
                null -> null
                Copies.NO -> CodeSource(s, "${s.label} has a code tool of its own, which can't give its code to another server.")
                Copies.OLD -> CodeSource(s, "To use the code from ${s.label}, update the Approval code plugin there first.")
                Copies.YES -> when (here.await()) {
                    null -> null
                    Copies.NO -> CodeSource(s, "${to.label} has a code tool of its own, which can't take the code from ${s.label}.")
                    Copies.OLD -> CodeSource(s, "To use the code from ${s.label}, update the Approval code plugin on ${to.label} first.")
                    Copies.YES -> CodeSource(s)
                }
            }
        } }.awaitAll().filterNotNull()
    }

    /** Goes on with the key of [source] instead of a new one. */
    fun use(source: Server) {
        val s = open ?: return
        if (vm.locked || s.replace || s.step != CodeStep.START || sources.none { it.server.id == source.id && it.note == null }) return
        open = CodeSetup(s.server, replace = false, from = source)
    }

    /** Has the other server give its key for [code], a current one of its own, and hands it on. It does not work there before [confirm]. */
    fun copy(code: String) {
        val s = open ?: return
        val from = s.from ?: return
        if (vm.locked || s.step != CodeStep.START || !sixDigits(code)) return
        open = s.at(CodeStep.WORKING)
        val working = open
        copying = run(s) { client, connection ->
            val other = vm.clientFor(from.id)
            val there = other?.connectionIdentity
            if (other == null || there == null) return@run s.at(CodeStep.START, "The app isn't connected to ${from.label}.")
            val given = other.code(there, from.id, "$code\n", "export")
            if (given.exit != 0) return@run s.at(CodeStep.START, when (given.exit) {
                CODE_WRONG -> CODE_NOT_TAKEN
                3 -> "${from.label} has no code any more."
                else -> why(given.exit, from)
            })
            val key = given.json?.optString("key").orEmpty()
            if (!COPIED_KEY.matches(key)) return@run s.at(CodeStep.START, why(2, from))
            spent = code
            // It was closed, or the app locked, while the other server answered.
            if (vm.locked || open !== working) return@run s.at(CodeStep.START)
            val taken = client.code(connection, s.server.id, "$key\n", "import")
            val id = taken.json?.optString("id").orEmpty()
            if (taken.exit == 0 && SETUP_ID.matches(id)) { endLater(s, id, taken.json!!.optLong("expires", 600)); s.at(CodeStep.KEY, id = id) }
            else s.at(CodeStep.START, if (taken.exit == 4) "${s.server.label} already has a code. Nothing was changed there." else why(taken.exit))
        }
    }

    /** Ends a copy and has the server delete a key that it has not confirmed. */
    private fun dropCopy(s: CodeSetup) {
        val was = copying
        copying = null; spent = ""
        vm.viewModelScope.launch {
            was?.cancelAndJoin()
            val client = vm.clientFor(s.server.id)
            val connection = client?.connectionIdentity ?: return@launch
            try { client.code(connection, s.server.id, "", "forget") } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
    }

    /** The app was locked: a copy that still has the key in its hands stops. Once the server has it, only the code is missing. */
    fun locked() {
        val s = open?.takeIf { it.from != null && it.step == CodeStep.WORKING && it.id.isEmpty() } ?: return
        open = s.at(CodeStep.START, "The app was locked, so the copy stopped. Nothing new is active. Start again.")
        dropCopy(s)
    }

    /** Ends what is on screen. A key that no code confirmed was never active, and the server forgets it. */
    fun close() {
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
            val r = if (s.replace) client.code(connection, s.server.id, "$code\n", "replace") else client.code(connection, s.server.id, "", "create")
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
        open = s.at(CodeStep.WORKING)
        run(s) { client, connection ->
            val r = try { client.code(connection, s.server.id, "$code\n", "confirm", s.id) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { Reply(-1, null) }
            when {
                r.exit == 0 || r.exit < 0 && look(s.server.id).id == s.id -> { ending?.cancel(); s.at(CodeStep.DONE, key = "") }
                r.exit < 0 -> s.at(CodeStep.KEY, "The connection broke. Type the next code.")
                r.exit == CODE_WRONG -> s.at(CodeStep.KEY, CODE_NOT_TAKEN)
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

    /** One call for [s]; what comes back counts only while the same setup is on screen. */
    private fun run(s: CodeSetup, call: suspend (Herdr, Any) -> CodeSetup): Job {
        val working = open
        return vm.viewModelScope.launch {
            val client = vm.clientFor(s.server.id)
            val connection = client?.connectionIdentity
            val next = try { if (client == null || connection == null) s.at(s.step, "The app isn't connected to this server.") else call(client, connection) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { s.at(CodeStep.START, CODE_BROKE, key = "", id = "") }
            if (open === working) { open = next; if (next.step == CodeStep.DONE) refresh(s.server.id) }
        }
    }

}

internal fun sixDigits(code: String) = code.length == 6 && code.all { it in '0'..'9' }
