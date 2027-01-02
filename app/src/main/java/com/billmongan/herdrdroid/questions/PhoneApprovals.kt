package com.billmongan.herdrdroid.questions

import android.app.Application
import android.util.AtomicFile
import androidx.compose.runtime.mutableStateMapOf
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.sha256Hex
import com.billmongan.herdrdroid.ssh.WriteCommand
import java.io.File
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class PhoneFallback(message: String) : Exception(message)

internal fun phoneError(exit: Int) = PhoneFallback(when (exit) {
    3 -> "This phone is no longer paired. Set up phone approvals again."
    7 -> "The server did not accept the code or phone signature."
    8 -> "This phone's clock and the server's differ"
    9 -> "Too many attempts. Wait ten minutes."
    else -> "Check phone setup and the connection to this server."
})

internal fun phoneRejected(reply: com.billmongan.herdrdroid.ssh.ExecResult): Boolean =
    reply.exit in setOf(5, 7, 8, 9, NO_ASK_QUEUE) ||
        (reply.exit == 3 && reply.out.isBlank() && reply.err.lineSequence().none { it.startsWith("NOT answered: ") })

internal fun PhonePair.matches(live: AskList, answers: List<AskAnswer>): Boolean =
    created > 0 && live.toolId == tool && live.batchCode && answers.size in 1..50 &&
        answers.distinctBy { it.row.item.id }.size == answers.size && answers.all { (row, _) ->
            row.serverId == server && row.batchCode && row.item.toolId == tool && row.item in live.items
        }

internal fun phoneDecisions(answers: List<AskAnswer>) = answers.map { (row, yes) ->
    listOf(if (yes) "yes" else "no", row.item.id, row.item.digest)
}

internal fun phoneArguments(decisions: List<List<String>>) = decisions.flatMap { (word, id, digest) ->
    listOf(word, "$id:$digest")
}

private suspend fun Herdr.phoneInput(connection: Any, command: String, body: JSONObject) = withContext(WriteCommand.MARK) {
    val bytes = (body.toString() + "\n").toByteArray()
    try {
        commands?.input(command, bytes, connection) ?: ssh.execInputNow(command, bytes, 15L, connection)
    } finally {
        bytes.fill(0)
    }
}

internal class PhoneApprovals(private val vm: AppViewModel) {
    var host: WeakReference<FragmentActivity>? = null
    private val pairs = mutableStateMapOf<String, PhonePair>()
    private val directory = vm.getApplication<Application>().noBackupFilesDir
    private fun file(server: String) = AtomicFile(File(directory, "phone-" + sha256Hex(server.toByteArray())))

    init {
        for (server in vm.servers) runCatching {
            val info = JSONObject(file(server.id).readFully().decodeToString())
            pairs[server.id] = PhonePair(server.id, info.getString("tool"), info.getString("phone"), info.getLong("created"))
        }
    }

    fun pair(server: String) = pairs[server]

    fun save(pair: PhonePair) {
        val info = JSONObject().put("tool", pair.tool).put("phone", pair.phone).put("created", pair.created)
        val target = file(pair.server)
        val stream = target.startWrite()
        try {
            stream.write(info.toString().toByteArray())
            target.finishWrite(stream)
        } catch (e: Exception) {
            target.failWrite(stream)
            throw e
        }
        pairs.put(pair.server, pair)?.takeIf { it.phone != pair.phone || it.tool != pair.tool }?.let(::erase)
    }

    private fun erase(pair: PhonePair) {
        vm.viewModelScope.launch(Dispatchers.IO) { runCatching { PhoneKeys.delete(pair) } }
    }

    fun remove(server: String) {
        file(server).delete()
        pairs.remove(server)?.let(::erase)
    }

    fun allowed(server: String) = vm.inFront && !vm.locked && vm.serverLive(server) && vm.servers.any { it.id == server }

    private suspend fun read(client: Herdr, connection: Any): AskList? = try {
        client.askQueueList(connection).takeIf { it.exit == 0 }?.let { parseAskList(it.out) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    suspend fun tool(server: String): String? {
        if (!allowed(server)) return null
        val client = vm.clientFor(server) ?: return null
        val connection = client.connectionIdentity ?: return null
        return read(client, connection)?.toolId?.takeIf { allowed(server) && client.connectionIdentity === connection }
    }

    suspend fun call(server: String, tool: String, verb: String, body: JSONObject? = null): JSONObject {
        val client = vm.clientFor(server) ?: throw phoneError(-1)
        val connection = client.connectionIdentity ?: throw phoneError(-1)
        if (!allowed(server) || read(client, connection)?.toolId != tool || !allowed(server) ||
            vm.clientFor(server)?.connectionIdentity !== connection) throw phoneError(-1)
        val reply = if (verb == "phone-list") {
            val command = askQueueCommand(verb, "--json")
            client.commands?.immediate(command, 15L, connection) ?: client.ssh.execNow(command, 15L, connection)
        } else {
            require(verb in setOf("phone-add", "phone-test", "phone-confirm", "phone-remove"))
            require(body != null && body.optString("tool_id") == tool)
            client.phoneInput(connection, askQueueCommand(verb, "-"), body)
        }
        if (reply.exit != 0) throw phoneError(reply.exit)
        if (!allowed(server) || vm.clientFor(server)?.connectionIdentity !== connection) throw phoneError(-1)
        return JSONObject(reply.out).also { if (it.opt("v") != 1) throw phoneError(-1) }
    }

    suspend fun answer(server: String, answers: List<AskAnswer>, onTaken: (String) -> Unit): Map<String, String>? {
        val pair = pair(server)?.takeIf { it.created > 0 } ?: return null
        val activity = host?.get() ?: return null
        val client = vm.clientFor(server) ?: return null
        val connection = client.connectionIdentity ?: return null
        val waiting = vm.waiting
        fun ready() = allowed(server) && pair == this.pair(server) && host?.get() === activity &&
            waiting.batch.stillConfirming(answers) &&
            vm.clientFor(server)?.connectionIdentity === connection && answers.all { (row, yes) ->
                waiting.refusal(row, yes) == null && !waiting.busy(row) &&
                    (!yes || !waiting.wholeOf(row).isNullOrBlank())
            }
        suspend fun checkCards() {
            if (!ready() || read(client, connection)?.let { pair.matches(it, answers) } != true || !ready())
                throw PhoneFallback("Check this server's setup and review the current requests before using a code.")
        }
        checkCards()
        val decisions = phoneDecisions(answers)
        val proof = PhoneKeys.proof(activity, answers.first().row.serverLabel, pair, "answer",
            answers.any { it.row.item.overrideRequired }, decisions, ::ready) ?: return null
        checkCards()
        val command = askQueueCommand("answer-signed", "-", *phoneArguments(decisions).toTypedArray())
        return waiting.deciding(answers.map { it.row }) {
            val reply = try {
                client.phoneInput(connection, command, proof)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (reply != null && phoneRejected(reply)) throw phoneError(reply.exit)
            answers.associate { (row, yes) ->
                val exit = reply?.let { answeredExit(it, row.item.id, yes) }
                row.key to waiting.outcome(row, yes, exit, client, connection) { onTaken(row.key) }
            }
        }
    }
}
