package com.billmongan.herdrdroid.questions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/*
 * 2.2.33: the key behind the 6-digit codes that a server's approval queue asks for. The server makes the key and says it
 * once, over the app's own connection; the contract is in docs/approval-code.md. The key and the codes travel on
 * standard input and output only. Here they are in plain memory while the setup is open: in no log, no saved state, no
 * draft and no notification, and no class that holds them has a toString of its own.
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

/** One setup that is on screen. [key] is there only in [CodeStep.KEY]. */
internal class CodeSetup(val server: Server, val replace: Boolean, val step: CodeStep = CodeStep.START, val error: String? = null,
                         val key: String = "", val id: String = "") {
    fun at(step: CodeStep, error: String? = null, key: String = this.key, id: String = this.id) = CodeSetup(server, replace, step, error, key, id)
}

private const val CODE_SECONDS = 20L
private const val CODE_LOGIN = 5
private const val CODE_WRONG = 7
internal const val CODE_BROKE = "The connection broke. Nothing new is active. Start again."
internal const val CODE_NOT_TAKEN = "That code was not accepted. Wait for the next one and type it."

/** [key] in groups of four, to type it by hand. */
internal fun keyGroups(key: String): String = key.chunked(4).joinToString(" ")

/** What an authenticator reads from the QR code. The app builds it, so nothing else of the server's gets into it. */
internal fun authenticatorLink(key: String, label: String): String =
    "otpauth://totp/HerdrDroid:${java.net.URLEncoder.encode(label, "UTF-8").replace("+", "%20")}?secret=$key&issuer=HerdrDroid&algorithm=SHA1&digits=6&period=30"

internal class ApprovalCode(private val vm: AppViewModel) {
    var status by mutableStateOf<Map<String, CodeStatus>>(emptyMap())
        private set
    private var open by mutableStateOf<CodeSetup?>(null)
    val setup: CodeSetup? get() = open.takeIf { !vm.locked }
    private var ending: Job? = null

    private class Reply(val exit: Int, val json: JSONObject?)

    private suspend fun Herdr.code(connection: Any, serverId: String, input: String, vararg args: String): Reply {
        val command = toolScript(askToolFinder(CODE_TOOL), """exec "${'$'}q" "${'$'}@"""", "approval-code", *args)
        val r: ExecResult = commands?.input(command, input.toByteArray(), connection) ?: ssh.execInputNow(command, input.toByteArray(), CODE_SECONDS, connection)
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
        if (open == null) begin(server) else if (open?.server?.id != server.id && next.none { it.id == server.id }) next.add(server)
    }

    fun begin(server: Server) {
        val state = status[server.id]?.state
        if (vm.locked || state != CodeState.SET && state != CodeState.NONE) return
        open = CodeSetup(server, replace = state == CodeState.SET)
    }

    /** Ends what is on screen. A key that no code confirmed was never active, and the server forgets it. */
    fun close() {
        val id = open?.server?.id
        ending?.cancel(); open = null
        id?.let(::refresh)
        // The server is asked again: it may have got a code meanwhile, or be gone.
        vm.viewModelScope.launch { while (open == null) { val s = next.removeFirstOrNull() ?: break; if (vm.servers.any { it.id == s.id }) offer(s) } }
    }

    /** Has the server make a key: only after the phone's own lock was opened. [code]: the current one, to replace a key. */
    fun create(code: String = "") {
        val s = open ?: return
        if (vm.locked || s.step != CodeStep.START || s.replace && !sixDigits(code)) return
        open = s.at(CodeStep.WORKING)
        run(s) { client, connection ->
            val r = if (s.replace) client.code(connection, s.server.id, "$code\n", "replace") else client.code(connection, s.server.id, "", "create")
            val key = r.json?.optString("key").orEmpty()
            val id = r.json?.optString("id").orEmpty()
            if (r.exit == 0 && Regex("[A-Z2-7]{16,128}").matches(key) && Regex("[A-Za-z0-9_-]{1,64}").matches(id)) {
                val seconds = r.json!!.optLong("expires", 600).coerceIn(30, 3600)
                ending?.cancel()
                ending = vm.viewModelScope.launch {
                    delay(seconds * 1000)
                    if (open?.id == id && open?.step != CodeStep.DONE) open = s.at(CodeStep.START, "The setup ran out of time. Nothing new is active. Start again.", key = "", id = "")
                }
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

    private fun why(exit: Int): String = when {
        exit < 0 -> CODE_BROKE
        exit == 4 -> "A code is already set up on this server. Close this and tap Replace."
        exit == CODE_LOGIN -> "The server does not take this login for it."
        exit == 9 -> "Too many wrong codes. Wait ten minutes, then try again."
        else -> CodeState.OLD_TOOL.words + "."
    }

    /** One call for [s]; what comes back counts only while the same setup is on screen. */
    private fun run(s: CodeSetup, call: suspend (Herdr, Any) -> CodeSetup) {
        val working = open
        vm.viewModelScope.launch {
            val client = vm.clientFor(s.server.id)
            val connection = client?.connectionIdentity
            val next = try { if (client == null || connection == null) s.at(s.step, "The app isn't connected to this server.") else call(client, connection) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { s.at(CodeStep.START, CODE_BROKE, key = "", id = "") }
            if (open === working) { open = next; if (next.step == CodeStep.DONE) refresh(s.server.id) }
        }
    }

}

internal fun sixDigits(code: String) = code.length == 6 && code.all { it in '0'..'9' }
