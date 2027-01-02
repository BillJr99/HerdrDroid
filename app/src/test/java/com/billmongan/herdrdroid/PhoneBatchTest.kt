package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.questions.ASK_UNSURE
import com.billmongan.herdrdroid.questions.ApprovalBatch
import com.billmongan.herdrdroid.questions.AskAnswer
import com.billmongan.herdrdroid.questions.AskPick
import com.billmongan.herdrdroid.questions.PhoneFallback
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PhoneBatchTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun rig(test: AskRig.() -> Unit) {
        AskRig(BatchCode224Test.Tool("first"), BatchCode224Test.Tool("second")).run {
            try { test() } finally { close() }
        }
    }

    @Test fun onlyTheVisibleSendCanSignAndTheSnapshotMustStillMatch() = rig {
        a.ask("Q-1")
        val rows = read()
        val row = rows.single()
        var calls = 0
        val batch = ApprovalBatch(vm, vm.waiting) { _, _, _ -> calls++; null }
        batch.sendAlone("list", listOf(AskAnswer(row, true))) { _, _ -> }
        idle()
        assertEquals(1, batch.pending.size)
        batch.stopCode()
        val old = batch.selection(rows)
        batch.choose("list", row, AskPick.NO)
        batch.choose("list", row, AskPick.YES)
        batch.sendMarked("list", rows, old)
        idle()
        assertTrue(batch.pending.isEmpty())
        vm.foreground = false
        batch.sendMarked("list", rows, batch.selection(rows))
        idle()
        assertEquals(0, calls)
        vm.foreground = true
        a.ask("Q-1", command = "make test")
        batch.sendMarked("list", rows, batch.selection(rows))
        idle()
        assertEquals(0, calls)
        assertTrue(batch.pending.isEmpty())
    }

    @Test fun perServerPromptsRunInOrderAndOnlyTheFailedServerWaitsForCode() = rig {
        a.ask("Q-1"); b.ask("Q-1"); a.ask("Q-2")
        read()
        val rows = listOf(row("Q-1", b), row("Q-1"), row("Q-2"))
        val calls = mutableListOf<String>()
        val batch = ApprovalBatch(vm, vm.waiting) { server, group, taken ->
            calls += "start $server"
            yield()
            calls += "end $server"
            assertTrue(group.all { it.row.serverId == server })
            if (server == a.server.id) throw PhoneFallback("This phone's clock and the server's differ")
            group.associate { taken(it.row.key); it.row.key to "Approved" }
        }
        rows.forEach { batch.choose("list", it, if (it.item.id == "Q-2") AskPick.NO else AskPick.YES) }
        batch.sendMarked("list", rows, batch.selection(rows))
        idle()
        assertEquals(listOf("start second", "end second", "start first", "end first"), calls)
        assertEquals(listOf(true, false), batch.pending.map { it.approve })
        assertTrue(batch.pending.all { it.row.serverId == a.server.id })
        assertTrue(batch.codeNote.orEmpty().contains("clock"))
        assertTrue(batch.results.single().done)
        assertTrue(b.answers.isEmpty())
    }

    @Test fun oneTapRequiresTheSamePairedQueueAndVisibleCard() {
        val side = object : AskSide("paired") {
            var tool = "a".repeat(32)
            override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): com.billmongan.herdrdroid.ssh.ExecResult {
                val result = super.immediate(command, timeoutSeconds, expectedConnection)
                if (!result.out.startsWith("{") || !result.out.contains("\"items\"")) return result
                val listed = org.json.JSONObject(result.out).put("batch_code", true).put("answer_signed", 1).put("tool_id", tool)
                return com.billmongan.herdrdroid.ssh.ExecResult(0, listed.toString(), "")
            }
        }
        AskRig(side).run {
            try {
                a.ask("Q-1")
                a.items.getValue("Q-1").put("override", false)
                val row = read().single()
                val pair = com.billmongan.herdrdroid.questions.PhonePair(a.server.id, side.tool, "b".repeat(32), 1)
                var calls = 0
                val batch = ApprovalBatch(vm, vm.waiting) { _, answers, _ ->
                    calls++
                    assertFalse(answers.single().row.item.overrideRequired)
                    null
                }
                vm.phones.save(pair.copy(created = 0))
                assertFalse(batch.singleTap(row))
                vm.phones.save(pair)
                assertTrue(batch.singleTap(row))
                side.tool = "f".repeat(32)
                read()
                batch.tap("list", row, AskPick.YES, direct = true)
                idle()
                assertEquals(0, calls)
                side.tool = pair.tool
                val fresh = read().single()
                batch.tap("list", fresh, AskPick.YES, direct = true)
                idle()
                assertEquals(1, calls)
                assertEquals(1, batch.pending.size)
            } finally {
                vm.phones.remove(a.server.id)
                close()
            }
        }
    }

    @Test fun uncertainWriteNeverFallsBackOrRetries() = rig {
        a.ask("Q-1")
        val rows = read()
        var calls = 0
        val batch = ApprovalBatch(vm, vm.waiting) { _, group, _ ->
            calls++
            group.associate { it.row.key to ASK_UNSURE }
        }
        batch.choose("list", rows.single(), AskPick.YES)
        batch.sendMarked("list", rows, batch.selection(rows))
        idle()
        assertEquals(1, calls)
        assertTrue(batch.pending.isEmpty())
        assertEquals(ASK_UNSURE, batch.results.single().text)
        assertTrue(a.answers.isEmpty())
    }
}
