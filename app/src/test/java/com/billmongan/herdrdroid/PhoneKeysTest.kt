package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.questions.PhoneKeys
import com.billmongan.herdrdroid.questions.PhonePair
import java.io.File
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PhoneKeysTest {
    private val pair = PhonePair("server", "01".repeat(16), "03".repeat(16), 0)
    private val picks = listOf(listOf("yes", "Q-one", "a".repeat(64)), listOf("no", "Q-two", "b".repeat(64)))

    @Test fun sharedServerVectors() {
        val repo = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
        val vectors = JSONArray(File(repo, "plugins/approval-code/tests/phone-vectors.json").readText())
        assertEquals(6, vectors.length())
        repeat(vectors.length()) { i ->
            val row = vectors.getJSONObject(i)
            val decisions = row.getJSONArray("decisions")
            val items = List(decisions.length()) { n -> List(3) { decisions.getJSONArray(n).getString(it) } }
            val bound = pair.copy(tool = row.getString("tool_id"), phone = row.getString("phone"))
            val bytes = PhoneKeys.encode(bound, row.getString("purpose"), row.getString("key"), row.getLong("at"), items)
            if (row.has("encoded")) assertArrayEquals(row.getString("encoded").toByteArray(), bytes)
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(ByteArray(32) { (row.getInt("K") + it).toByte() }, mac.algorithm))
            assertEquals(row.getString("mac"), PhoneKeys.sign(mac, bytes))
        }
    }

    @Test fun aliasesBindEachServerInstallationPhoneAndRoleButNotConfirmationTime() {
        val alias = pair.alias("routine")
        assertEquals(alias, pair.copy(created = 123).alias("routine"))
        assertNotEquals(alias, pair.copy(server = "two").alias("routine"))
        assertNotEquals(alias, pair.copy(tool = "02".repeat(16)).alias("routine"))
        assertNotEquals(alias, pair.copy(phone = "04".repeat(16)).alias("routine"))
        assertNotEquals(alias, pair.alias("override"))
    }

    @Test fun signedBytesPreserveOrderAndRejectMalformedGroups() {
        fun message(rows: List<List<String>>) = PhoneKeys.encode(pair, "answer", "routine", 100, rows).decodeToString()
        assertNotEquals(message(picks), message(picks.reversed()))
        for (rows in listOf(emptyList(), picks + picks, listOf(picks.first().drop(1)),
            listOf(listOf("yes", "Q-bad", "short")), listOf(listOf("other", "Q-id", "a".repeat(64))))) {
            assertThrows(IllegalArgumentException::class.java) { message(rows) }
        }
        assertThrows(IllegalArgumentException::class.java) { PhoneKeys.encode(pair, "test", "override", 100, picks) }
    }

    @Test fun failedImportWipesBothInputBuffers() {
        val a = ByteArray(32) { 1 }
        val b = ByteArray(31) { 2 }
        assertThrows(IllegalArgumentException::class.java) { PhoneKeys.install(pair, a, b) }
        assertArrayEquals(ByteArray(32), a)
        assertArrayEquals(ByteArray(31), b)
    }
}
