package com.billmongan.herdrdroid.questions

import androidx.fragment.app.FragmentActivity
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.store.Server
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** One setup, test or removal, pinned to the settings row and its SSH connection. */
internal class PhoneSetup(
    private val server: String,
    private val allowed: () -> Boolean,
    private val tool: suspend () -> String?,
    private val call: suspend (String, String, JSONObject?) -> JSONObject,
    private val install: suspend (PhonePair, ByteArray, ByteArray) -> Unit,
    private val proof: suspend (PhonePair, String, Boolean) -> JSONObject?,
    private val save: (PhonePair) -> Unit,
    private val clear: () -> Unit
) {
    companion object {
        fun forServer(vm: AppViewModel, s: Server, activity: FragmentActivity?): PhoneSetup {
            val phones = vm.phones
            var expected = phones.pair(s.id)
            val connection = vm.clientFor(s.id)?.connectionIdentity
            fun allowed() = connection != null && vm.clientFor(s.id)?.connectionIdentity === connection &&
                phones.pair(s.id) == expected && phones.allowed(s.id)
            return PhoneSetup(s.id, ::allowed, { phones.tool(s.id) },
                { id, verb, body -> phones.call(s.id, id, verb, body) },
                { pair, first, second -> withContext(Dispatchers.IO) { PhoneKeys.install(pair, first, second) } },
                { pair, purpose, strong ->
                    activity?.let { PhoneKeys.proof(it, s.label, pair, purpose, strong, emptyList(), ::allowed) }
                }, { phones.save(it); expected = it }, { if (phones.pair(s.id) == expected) phones.remove(s.id) })
        }
    }

    private suspend fun destination(pair: PhonePair? = null): String {
        if (!allowed()) throw PhoneFallback("Connect to this server and try again.")
        val id = tool() ?: throw PhoneFallback("Update Approval queue and Approval code on this server first.")
        if (!allowed() || !id.matches(Regex("[0-9a-f]{32}")) || pair != null && (pair.server != server || pair.tool != id))
            throw PhoneFallback("The server changed. Check the connection and set up this phone again.")
        return id
    }

    private fun body(id: String) = JSONObject().put("v", 1).put("tool_id", id)
    private fun PhonePair.body() = body(tool).put("phone", phone)

    private suspend fun proofs(pair: PhonePair, purpose: String): JSONObject {
        val message = pair.body()
        for (key in listOf("routine", "override")) {
            destination(pair)
            val signed = proof(pair, purpose, key == "override")
                ?: throw PhoneFallback("Phone check cancelled or unavailable. You can still use a 6-digit code.")
            message.put(key, signed)
        }
        return message
    }

    suspend fun add(name: String, code: String) {
        require(code.matches(Regex("[0-9]{6}")) && name.isNotBlank() && name.length <= 64)
        val id = destination()
        val answer = call(id, "phone-add", body(id).put("name", name).put("code", code))
        check(allowed() && answer.opt("v") == 1 && answer.opt("tool_id") == id)
        val pair = PhonePair(server, id, answer.getString("phone"), 0)
        // Pending metadata allows a reconnect to check activation without replaying the code.
        save(pair)
        val message = try {
            importKeys(pair, answer)
            proofs(pair, "confirm").also { check(allowed()) }
        } catch (e: Exception) {
            clear()
            throw e
        }
        val result = try {
            call(id, "phone-confirm", message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!allowed()) throw PhoneFallback("Reconnect and check setup before trying again.")
            return recover(pair, e)
        }
        check(allowed() && result.opt("v") == 1 && result.opt("tool_id") == id && result.opt("phone") == pair.phone)
        save(pair.copy(created = result.getLong("created").also { check(it > 0) }))
    }

    private suspend fun importKeys(pair: PhonePair, answer: JSONObject) {
        val decoder = Base64.getDecoder()
        val first = decoder.decode(answer.remove("routine") as String)
        try {
            val second = decoder.decode(answer.remove("override") as String)
            try {
                check(first.size == 32 && second.size == 32 && !first.contentEquals(second))
                install(pair, first, second)
            } finally { second.fill(0) }
        } finally { first.fill(0) }
    }

    suspend fun recover(pair: PhonePair, failure: Exception? = null) {
        require(pair.created == 0L)
        val result = call(destination(pair), "phone-list", null)
        check(allowed() && result.opt("v") == 1 && result.opt("tool_id") == pair.tool)
        val phones = result.getJSONArray("phones")
        for (i in 0 until phones.length()) {
            val info = phones.getJSONObject(i)
            if (info.opt("phone") == pair.phone) {
                save(pair.copy(created = info.getLong("created").also { check(it > 0) }))
                return
            }
        }
        clear()
        throw (failure as? PhoneFallback ?: PhoneFallback("The server did not activate this phone. Start setup again."))
    }

    suspend fun test(pair: PhonePair) {
        require(pair.created > 0)
        val message = proofs(pair, "test")
        check(allowed())
        val result = call(pair.tool, "phone-test", message)
        check(allowed() && result.opt("v") == 1 && result.opt("ok") == true)
    }

    suspend fun remove(pair: PhonePair): Boolean = try {
        val result = call(destination(pair), "phone-remove", pair.body())
        result.opt("v") == 1 && result.opt("ok") == true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    } finally {
        clear()
    }
}
