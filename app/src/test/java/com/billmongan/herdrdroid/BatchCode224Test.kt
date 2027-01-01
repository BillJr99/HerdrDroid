package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.questions.AskPick
import com.billmongan.herdrdroid.questions.AskAnswer
import com.billmongan.herdrdroid.ssh.ExecResult
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class BatchCode224Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    internal class Tool : AskSide("fixture-a") {
        var flag: Any? = true
        var onList: () -> Unit = {}
        var beforeAnswer: () -> Unit = {}
        var bytes: ByteArray? = null
        var reply: ExecResult? = null
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            val result = super.immediate(command, timeoutSeconds, expectedConnection)
            if (!result.out.startsWith("{") || !result.out.contains("\"items\"")) return result
            onList()
            return ExecResult(0, JSONObject(result.out).put("batch_code", flag).toString(), "")
        }

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if (" ask-queue " in command) {
                bytes = input
                beforeAnswer()
                reply?.let { return it }
            }
            return super.input(command, input, expectedConnection)
        }
    }

    private fun rig(test: AskRig.(Tool) -> Unit) {
        val tool = Tool()
        AskRig(tool).run { try { test(tool) } finally { close() } }
    }

    @Test fun oneExplicitSendBindsThePicksAndClearsTheInputBuffer() = rig { tool ->
        a.ask("Q-1"); a.ask("Q-2"); a.ask("Q-3")
        val rows = read()
        val batch = vm.waiting.batch
        batch.choose("list", row("Q-1"), AskPick.YES)
        batch.choose("list", row("Q-2"), AskPick.NO)
        batch.choose("list", row("Q-3"), AskPick.YES)
        idle()
        assertTrue(a.decided.isEmpty() && batch.pending.isEmpty())
        batch.sendMarked("list", rows); idle()
        assertEquals(3, batch.pending.size)
        assertTrue(a.answers.isEmpty() && a.decided.isEmpty())
        batch.code("123456"); idle()
        assertEquals(1, a.answers.size)
        assertEquals(listOf("123456\n"), a.stdin)
        assertFalse(a.answers.flatten().any { "123456" in it })
        assertTrue(tool.bytes!!.all { it == 0.toByte() })
        assertEquals(3, batch.results.count { it.done })
        assertTrue(batch.digits(a.server.id).isEmpty())
        assertTrue(batch.pending.isEmpty())
    }

    @Test fun backgroundDuringRecheckDropsTheCodeBeforeTransport() = rig { tool ->
        a.ask("Q-1"); read()
        val batch = vm.waiting.batch
        send(row("Q-1") to true)
        tool.onList = { vm.forgetCodes() }
        batch.type(a.server.id, "123456"); idle()
        assertTrue(a.answers.isEmpty() && a.stdin.isEmpty())
        assertEquals("", batch.digits(a.server.id))
        assertEquals(AskPick.YES, batch.chosen(row("Q-1")))
        assertEquals(1, batch.pending.size)
    }

    @Test fun noFallbackOrRetryWhenTheAdvertisedCommandFails() = rig { tool ->
        a.ask("Q-1"); read()
        var attempts = 0
        tool.beforeAnswer = { attempts++ }
        tool.reply = ExecResult(2, "", "unsupported")
        send(row("Q-1") to true, codes = mapOf(a.server.id to "123456"))
        read(); idle()
        assertEquals(1, attempts)
        assertTrue(a.decided.isEmpty())
        assertFalse(vm.waiting.batch.results.single().done)
        assertTrue(tool.bytes!!.all { it == 0.toByte() })
    }

    @Test fun onlyDenialsNeedNoCode() = rig {
        a.ask("Q-1"); val rows = read()
        val batch = vm.waiting.batch
        batch.choose("list", rows.single(), AskPick.NO)
        assertTrue(a.decided.isEmpty())
        batch.sendMarked("list", rows); idle()
        assertEquals(1, a.decided.size)
        assertTrue(batch.pending.isEmpty() && a.stdin.isEmpty())
    }

    @Test fun absentOrNonBooleanFlagKeepsTheOldFlow() = rig { tool ->
        for ((i, value) in listOf(null, false, "true").withIndex()) {
            tool.flag = value
            a.ask("Q-$i"); read()
            vm.waiting.batch.choose("list", row("Q-$i"), AskPick.YES); idle()
            assertEquals(i + 1, a.decided.size)
        }
    }

    @Test fun refusalKeepsBothPicksAndDiscardsServerTextAndDigits() = rig { tool ->
        a.ask("Q-1"); a.ask("Q-2"); read()
        val batch = vm.waiting.batch
        send(row("Q-1") to true, row("Q-2") to false)
        batch.type(a.server.id, "111")
        vm.forgetCodes()
        assertEquals("", batch.digits(a.server.id))
        tool.reply = ExecResult(7, "", "the code was not accepted: 111111. Nothing changed")
        batch.type(a.server.id, "111111"); idle()
        assertEquals(2, batch.pending.size)
        assertTrue(a.decided.isEmpty())
        assertEquals(AskPick.YES, batch.chosen(row("Q-1")))
        assertEquals(AskPick.NO, batch.chosen(row("Q-2")))
        assertFalse(batch.codeNote!!.contains("111111"))
        assertEquals("", batch.digits(a.server.id))
        assertTrue(tool.bytes!!.all { it == 0.toByte() })
    }

    @Test fun digestChangeEvenForSameCommandRequiresAnotherLook() = rig {
        a.ask("Q-1"); a.ask("Q-2"); read()
        send(row("Q-1") to true, row("Q-2") to true)
        a.items.getValue("Q-1").put("digest", "a".repeat(64))
        vm.waiting.batch.code("123456"); idle()
        assertFalse(a.answers.single().any { it.startsWith("Q-1:") })
        assertNull(vm.waiting.batch.chosen(row("Q-1")))
        assertEquals(1, vm.waiting.batch.results.count { it.done })
    }

    @Test fun partialResultsAndBrokenConnectionsNeverSendAgain() = rig { tool ->
        a.ask("Q-1"); a.ask("Q-2"); read()
        tool.beforeAnswer = { a.items.remove("Q-2") }
        send(row("Q-1") to true, row("Q-2") to false, codes = mapOf(a.server.id to "123456"))
        val batch = vm.waiting.batch
        assertEquals(2, batch.results.size)
        assertEquals(1, batch.results.count { it.done })
        a.ask("Q-3"); read()
        a.answerBreaks = true
        send(row("Q-3") to true, codes = mapOf(a.server.id to "999999"))
        read(); idle()
        assertEquals(2, a.answers.size)
        assertTrue(a.decided.isEmpty() && batch.pending.isEmpty())
        assertTrue(tool.bytes!!.all { it == 0.toByte() })
    }

    @Test fun recommendationsAndTapsCannotReplaceOrGrowThePendingSet() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.ask("Q-3"); read()
        val batch = vm.waiting.batch
        send(row("Q-1") to false, row("Q-2") to true)
        val original = batch.pending
        val callbacks = mutableListOf<Boolean>()
        batch.sendAlone("list", listOf(AskAnswer(row("Q-1"), true), AskAnswer(row("Q-3"), true))) { _, ok -> callbacks += ok }
        idle()
        assertEquals(original, batch.pending)
        assertEquals(listOf(false, false), callbacks)
        batch.choose("list", row("Q-2"), AskPick.LATER)
        batch.choose("list", row("Q-1"), AskPick.YES)
        batch.leave("list")
        assertEquals(original, batch.pending)
        batch.code("123456"); idle()
        assertEquals(2, batch.results.count { it.done })
        assertFalse(batch.results.single { it.row.item.id == "Q-1" }.approve)
        assertFalse(a.answers.single().any { it.startsWith("Q-3:") })
    }

    @Test fun cancellingRestoresSendAndLockClearsAllChoices() = rig {
        a.ask("Q-1"); a.ask("Q-2"); val rows = read()
        val batch = vm.waiting.batch
        send(row("Q-1") to true)
        batch.stopCode()
        assertEquals(row("Q-1").key, batch.markedIn(rows).single().key)
        assertEquals(AskPick.YES, batch.chosen(row("Q-1")))
        batch.sendMarked("list", rows); idle()
        batch.type(a.server.id, "123")
        vm.waiting.locked()
        assertTrue(batch.pending.isEmpty() && batch.markedIn(rows).isEmpty())
        assertTrue(rows.all { batch.chosen(it) == null })
        assertEquals("", batch.digits(a.server.id))
    }

    @Test fun lockWhileMarkedClearsSend() = rig {
        a.ask("Q-1"); val rows = read()
        val batch = vm.waiting.batch
        batch.choose("list", rows.single(), AskPick.YES)
        vm.waiting.locked()
        assertTrue(batch.markedIn(rows).isEmpty())
        assertNull(batch.chosen(rows.single()))
    }

    @Test fun leavingAnotherPageDoesNotDiscardTheCode() = rig { tool ->
        a.ask("Q-1"); read()
        send(row("Q-1") to true)
        tool.onList = { vm.waiting.batch.leave("chat") }
        vm.waiting.batch.code("123456"); idle()
        assertEquals(1, a.answers.size)
    }

    @Test fun changedChoiceAndNotNowApplyBeforeSend() = rig {
        a.ask("Q-1"); a.ask("Q-2"); val rows = read()
        val batch = vm.waiting.batch
        rows.forEach { batch.choose("list", it, AskPick.YES) }
        batch.choose("list", row("Q-1"), AskPick.NO)
        batch.choose("list", row("Q-2"), AskPick.LATER)
        batch.sendMarked("list", rows); idle()
        assertFalse(batch.results.single().approve)
        assertTrue(batch.pending.isEmpty() && a.stdin.isEmpty())
    }

    @Test fun missingResultAndOppositeVerbNeverCountAsSuccess() = rig { tool ->
        a.ask("Q-1"); a.ask("Q-2"); a.ask("Q-3"); read()
        tool.reply = ExecResult(7, "Q-1 approved: ok\nQ-2 approved: ok", "")
        send(row("Q-1") to true, row("Q-2") to false, row("Q-3") to true, codes = mapOf(a.server.id to "123456"))
        val batch = vm.waiting.batch
        assertEquals("Q-1", batch.results.single { it.done }.row.item.id)
        assertEquals(com.billmongan.herdrdroid.questions.ASK_UNSURE, batch.results.single { it.row.item.id == "Q-3" }.text)
        assertNull(batch.chosen(row("Q-2")))
        assertTrue(batch.pending.isEmpty())
    }

    @Test fun flagChangeDropsOnlyThatRequest() = rig { tool ->
        a.ask("Q-1"); read()
        send(row("Q-1") to true)
        tool.flag = false
        vm.waiting.batch.code("123456"); idle()
        assertTrue(a.stdin.isEmpty() && a.decided.isEmpty())
        assertFalse(vm.waiting.batch.results.single().done)
    }

    @Test fun noChannelDoesNotRetry() = rig { tool ->
        a.ask("Q-1"); read()
        var calls = 0
        tool.beforeAnswer = { calls++ }
        tool.reply = ExecResult(-3, "", "")
        send(row("Q-1") to true, codes = mapOf(a.server.id to "123456"))
        assertEquals(1, calls)
        assertEquals(1, vm.waiting.batch.pending.size)
    }

    @Test fun legacyLockoutKeepsTheReason() = rig { tool ->
        tool.flag = false
        a.ask("Q-1"); a.decideExit = 5; read()
        tool.reply = ExecResult(7, "", "the code was not accepted: wait 30 seconds. Nothing changed.")
        send(row("Q-1") to true, codes = mapOf(a.server.id to "123456"))
        assertTrue(vm.waiting.batch.codeNote.orEmpty().contains("wait 30 seconds"))
    }

    @Test fun mixedServersNeedDistinctCodes() = rig {
        a.ask("Q-1"); b.ask("Q-2"); b.decideExit = 5; read()
        val batch = vm.waiting.batch
        send(row("Q-1") to true, row("Q-2", b) to true)
        batch.code("123456"); idle()
        assertEquals(1, a.answers.size)
        batch.code("123456"); idle()
        assertTrue(b.stdin.isEmpty())
        assertEquals(b.server.id, batch.pending.single().row.serverId)
        b.code = "654321"
        batch.code("654321"); idle()
        assertEquals(1, b.answers.size)
        assertTrue(batch.pending.isEmpty())
    }

    @Test fun lockDuringFinalReadCannotSendOrRestorePending() = rig { tool ->
        a.ask("Q-1"); read()
        val batch = vm.waiting.batch
        send(row("Q-1") to true)
        tool.onList = { vm.waiting.locked() }
        batch.code("123456"); idle()
        assertTrue(a.stdin.isEmpty() && batch.pending.isEmpty())
        assertTrue(batch.digits(a.server.id).isEmpty())
    }

    @Test fun refreshDropsChangedRowWithoutReplacingIt() = rig {
        a.ask("Q-1"); a.ask("Q-2"); read()
        val batch = vm.waiting.batch
        send(row("Q-1") to true, row("Q-2") to true)
        a.items.getValue("Q-1").put("digest", "a".repeat(64))
        read()
        assertEquals("Q-2", batch.pending.single().row.item.id)
        assertEquals("Q-1", batch.results.single().row.item.id)
        assertNull(batch.chosen(row("Q-1")))
    }

    @Test fun anotherServerCanUseTheSameDigitsAfterAMinute() = rig {
        a.ask("Q-1"); b.ask("Q-2"); b.decideExit = 5; read()
        val batch = vm.waiting.batch
        send(row("Q-1") to true, row("Q-2", b) to true)
        batch.code("123456"); idle()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(61))
        batch.code("123456"); idle()
        assertEquals(1, b.answers.size)
    }

    @Test fun connectionLossLeavesTheCardAndHistoryUnconfirmed() = rig {
        a.ask("Q-1"); read()
        val request = row("Q-1")
        a.answerBreaks = true
        send(request to true, codes = mapOf(a.server.id to "123456"))
        assertNull(vm.waiting.batch.chosen(request))
        assertEquals(vm.waiting.batch.results.single().text, vm.waiting.noteOf(request))
        val history = answerHistory(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        assertEquals(com.billmongan.herdrdroid.herdr.Arrival.UNCONFIRMED, history.single().arrival)
    }
}
