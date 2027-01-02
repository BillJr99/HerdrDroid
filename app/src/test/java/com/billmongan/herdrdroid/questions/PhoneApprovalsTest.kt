package com.billmongan.herdrdroid.questions

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PhoneApprovalsTest {
    private val tool = "a".repeat(32)
    private val phone = PhonePair("east", tool, "b".repeat(32), 1)
    private fun list(flag: String = "", version: String = "1", id: String = tool) = checkNotNull(parseAskList(
        """{"v":1,"now":100,"batch_code":true,"answer_signed":$version,"tool_id":"$id","items":[
        {"status":"open","id":"Q-a","digest":"${"c".repeat(64)}","cut":false$flag}]}"""
    ))

    @Test fun onlyExplicitFalseAllowsRoutine() {
        assertFalse(list(""","override":false""").items.single().overrideRequired)
        for (field in listOf("", ",\"override\":\"false\"", ""","override":0""", ""","override":true""")) {
            assertTrue(list(field).items.single().overrideRequired)
        }
        for (version in listOf("true", "0", "\"1\"", "1.0")) assertNull(list(version = version).toolId)
        assertNull(list(id = "bad").toolId)
    }

    @Test fun bindingAndOrderedDecisionsMustMatchBeforeAndAfterPrompt() {
        val live = list()
        val row = AskRow("east", "East", live.items.single(), 0, true)
        val picked = AskAnswer(row, true)
        assertTrue(phone.matches(live, listOf(picked)))
        assertFalse(phone.matches(list(id = "f".repeat(32)), listOf(picked)))
        assertFalse(phone.matches(live, listOf(picked.copy(row = row.copy(serverId = "west")))))
        assertFalse(phone.copy(created = 0).matches(live, listOf(picked)))
        assertFalse(phone.matches(live, listOf(picked.copy(row = row.copy(item = row.item.copy(digest = "e".repeat(64)))))))
        assertFalse(phone.matches(live, listOf(picked, picked)))
        assertFalse(phone.matches(list(""","override":false"""), listOf(picked)))
        val other = row.copy(item = row.item.copy(id = "Q-b"))
        val ordered = phoneDecisions(listOf(picked.copy(approve = false), AskAnswer(other, true)))
        assertEquals(listOf("no", "yes"), ordered.map { it.first() })
        assertEquals(listOf("no", "Q-a:" + row.item.digest, "yes", "Q-b:" + row.item.digest), phoneArguments(ordered))
    }

    @Test fun revokedPhoneIsDifferentFromAnExpiredRequestInAPartialBatch() {
        val refused = com.billmongan.herdrdroid.ssh.ExecResult(3, "", "phone unavailable")
        assertTrue(phoneRejected(refused))
        val partial = com.billmongan.herdrdroid.ssh.ExecResult(3, "Q-b approved: ok", "NOT answered: Q-a expired")
        assertFalse(phoneRejected(partial))
    }

    @Test fun clockAndLockoutHaveSeparateMessages() {
        assertEquals("This phone's clock and the server's differ", phoneError(8).message)
        assertNotEquals(phoneError(8).message, phoneError(7).message)
        assertNotEquals(phoneError(9).message, phoneError(7).message)
    }
}
