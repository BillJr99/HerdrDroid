package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.questions.PhonePair
import com.billmongan.herdrdroid.questions.PhoneSetup
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PhoneSetupTest {
    private val pair = PhonePair("server", "a".repeat(32), "b".repeat(32), 1800000000L)
    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
    private val secondKey = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private val calls = mutableListOf<String>()
    private val imports = mutableListOf<ByteArray>()
    private var current: PhonePair? = null
    private var live = true
    private var serverTool = pair.tool
    private var lost = false
    private var disconnect = false
    private var cancel = false
    private var listed = pair.phone
    private val setup = PhoneSetup(pair.server, { live }, { serverTool }, { tool, verb, body ->
        assertEquals(pair.tool, tool)
        calls += verb
        val info = JSONObject().put("v", 1).put("tool_id", tool)
        val record = JSONObject().put("phone", listed).put("created", pair.created)
        when (verb) {
            "phone-add" -> info.put("phone", pair.phone).put("routine", key).put("override", secondKey)
            "phone-list" -> info.put("phones", JSONArray().put(record))
            "phone-confirm", "phone-test" -> {
                assertEquals(pair.phone, body!!.getString("phone"))
                assertEquals("routine", body.getJSONObject("routine").getString("key"))
                assertEquals("override", body.getJSONObject("override").getString("key"))
                assertFalse(body.has("code"))
                if (lost) {
                    if (disconnect) live = false
                    throw IOException()
                }
                if (verb == "phone-confirm") info.put("phone", pair.phone).put("created", pair.created)
                else JSONObject().put("v", 1).put("ok", true)
            }
            "phone-remove" -> JSONObject().put("v", 1).put("ok", true)
            else -> error(verb)
        }
    }, { _, first, second -> imports.addAll(listOf(first, second)) },
        { _, purpose, strong ->
            assertEquals(if (current?.created == pair.created) "test" else "confirm", purpose)
            if (strong && cancel) null else JSONObject().put("key", if (strong) "override" else "routine")
        }, { current = it }, { current = null })

    private suspend fun add() = setup.add("Test phone", "0".repeat(6))

    @Test fun confirmBeforeUseAndRemoveOnlyThisPair() = runBlocking {
        add()
        assertEquals(pair, current)
        assertTrue(setup.remove(pair))
        assertNull(current)
        assertEquals(listOf("phone-add", "phone-confirm", "phone-remove"), calls)
    }

    @Test fun lostReplyChecksExactPairAndNeverResends() = runBlocking {
        lost = true
        add()
        assertEquals(pair, current)
        assertEquals(listOf("phone-add", "phone-confirm", "phone-list"), calls)
        assertEquals(2, imports.size)
        imports.forEach { assertArrayEquals(ByteArray(32), it) }
        lost = false
        setup.test(pair)
        assertEquals("phone-test", calls.last())
    }

    @Test fun reconnectDoesNotActivateAnotherPhone() = runBlocking {
        lost = true
        disconnect = true
        assertTrue(runCatching { add() }.isFailure)
        assertEquals(0L, current!!.created)
        live = true
        listed = "c".repeat(32)
        assertTrue(runCatching { setup.recover(current!!) }.isFailure)
        assertNull(current)
        assertEquals(listOf("phone-add", "phone-confirm", "phone-list"), calls)
    }

    @Test fun cancelledFingerprintNeverConfirms() = runBlocking {
        cancel = true
        assertTrue(runCatching { add() }.isFailure)
        assertNull(current)
        assertEquals(listOf("phone-add"), calls)
    }

    @Test fun changedDestinationPreventsTestAndRemovalStillClearsLocalKeys() = runBlocking {
        current = pair
        serverTool = "d".repeat(32)
        assertTrue(runCatching { setup.test(pair) }.isFailure)
        assertFalse(setup.remove(pair))
        assertNull(current)
        assertTrue(calls.isEmpty())
    }
}
