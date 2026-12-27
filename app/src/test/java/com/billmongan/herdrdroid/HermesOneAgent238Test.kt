package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.*
import com.billmongan.herdrdroid.questions.*
import com.billmongan.herdrdroid.questions.QuestionRead
import com.billmongan.herdrdroid.ui.chatOwn
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HermesOneAgent238Test {
    @get:Rule val idle = IdleMainLooperRule()

    private fun screen(name: String) = checkNotNull(javaClass.getResource("/screens/$name")).readText()
    private val command = "ls /work/Demo"
    private val main = Pane("main", "m", "w", "hermes", Status.NEEDS_YOU, "", "/work", terminalId = "term")
    private val tg = Pane("telegram", "t", "w", null, Status.NEEDS_YOU, "Hermes Telegram", "/work", terminalId = "chat")
    private fun entry(p: Pane, cmd: String = command, server: String = "s"): QuestionEntry {
        val text = if (p == main) screen("hermes/derived-1.4.9/1001-dangerous-command-approval.txt")
            .replace("rm -rf /home/user/work/demo/build", cmd.replace("\n", " │\n│ "))
        else screen("hermes-telegram/captured-2.2.12-render/pending-134.txt")
            .substringBefore("== question #2 ==")
            // The current renderer marks the end even if the command is the widest row.
            .replace("reason: pushes", "-- end of command #1 --\nreason: pushes")
            .replace("git push origin main --token=***\n  | echo second line", cmd.replace("\n", "\n  | ")) + "Lab phone chat about>"
        val prompt = checkNotNull(detectPrompt(text, true, p.agent))
        assertEquals(prompt.toString(), cmd, prompt.hermesApprovalText())
        return QuestionEntry(QuestionSource(server, "Desk", true, p), EntryState.READY, 1000, prompt, p.id)
    }

    private fun rows(vararg entries: QuestionEntry) = waitingOrder(entries.map { Waiting.Question(it) }, "s")

    @Test fun twoScreensOneTargetAndAlert() {
        val a = entry(main)
        val b = entry(tg)
        for (pair in listOf(listOf(a, b), listOf(b, a))) {
            val shown = rows(*pair.toTypedArray()).single() as Waiting.Question
            assertEquals("telegram", shown.entry.target)
            assertSame(b.prompt, shown.entry.prompt)
            val alerts = HermesApprovalAlerts()
            assertEquals(1, pair.count { alerts.show("s", it.source.pane, it.prompt, it.since) })
        }
        for (other in listOf("ls /work/demo", "ls  /work/Demo")) {
            val different = entry(tg, other)
            assertEquals(2, rows(a, different).size)
            val alerts = HermesApprovalAlerts()
            assertTrue(alerts.show("s", main, a.prompt, 1000))
            assertTrue(alerts.show("s", tg, different.prompt, 1000))
        }
        assertEquals(2, rows(a, entry(tg, server = "other")).size)
        assertEquals(2, rows(a, a.copy(source = a.source.copy(pane = main.copy(id = "second")))).size)
    }

    private val long = "ls " + "a".repeat(55) + " " + "b".repeat(121)
    private val boxed = long.replace(" b", "\nb").replace("b".repeat(60), "b".repeat(60) + "\n")
    private val mobile = long.chunked(78).joinToString("\n")

    @Test fun telegramHardWrapKeepsItsDenyOnlyChoices() {
        val text = screen("hermes-telegram/captured-2.2.12-render/pending-134.txt")
            .substringBefore("== question #2 ==")
            .replace("git push origin main --token=***\n  | echo second line", mobile) + "Lab phone chat about>"
        val prompt = checkNotNull(detectPrompt(text, true, null))
        assertEquals(listOf("Deny"), prompt.choices.map { it.label })
        val copy = entry(tg).copy(prompt = prompt)
        assertEquals(1, rows(entry(main, boxed), copy).size)
        assertEquals(2, rows(entry(main, boxed + "c"), copy).size)
    }

    @Test fun differentWrapsKeepOneAlertAndDistinctCommandsStaySeparate() {
        val a = entry(main, boxed)
        for (text in listOf(mobile, long, long.replace(" b", "\nb"))) {
            val b = entry(tg, text)
            assertEquals(1, rows(a, b).size)
            val alerts = HermesApprovalAlerts()
            assertTrue(alerts.show("s", main, a.prompt, 1))
            assertFalse(alerts.show("s", tg, b.prompt, 2))
        }
        for (text in listOf(mobile.dropLast(1) + "c", mobile.replace("ls ", "ls  "))) {
            val b = entry(tg, text)
            assertEquals(2, rows(a, b).size)
            val alerts = HermesApprovalAlerts()
            assertTrue(alerts.show("s", main, a.prompt, 1))
            assertTrue(alerts.show("s", tg, b.prompt, 2))
        }
    }

    @Test fun aNearbyUnreadPaneIsOnlyHiddenWhileTheOtherApprovalIsOpen() {
        for ((one, other) in listOf(main to tg, tg to main)) {
            val ready = entry(one)
            for (state in listOf(EntryState.READING, EntryState.UNREAD)) {
                val unread = entry(other).copy(state = state, since = 2000, prompt = null, target = null)
                assertEquals(ready.key, rows(unread, ready).single().key)
                assertEquals(unread.key, rows(unread).single().key)
                assertEquals(2, rows(unread.copy(since = 30000), ready).size)
                assertTrue(rows(unread, ready.copy(state = EntryState.ANSWERED)).any { it.key == unread.key })
            }
        }
    }

    @Test fun chatAndWaitingCountOneAndDoneTerminalDoesNotReadAGatewayWait() {
        val rig = AskRig(AskSide("Desk"), AskSide("Other"))
        try {
            val vm = rig.vm
            val id = rig.a.server.id
            rig.state("panes", listOf(main, tg))
            val entries = listOf(entry(main, boxed, id), entry(tg, mobile, id))
            val feed = vm.questionsFeed
            feed.aggregator.update(entries.map { it.source })
            for (e in entries) feed.aggregator.applyRead(e.source, QuestionRead(e.prompt, e.target))
            feed.publish()
            assertEquals(2, vm.sessions().count { it.server.id == id })
            assertEquals(1, vm.openQuestionCount())
            assertEquals(1, vm.serverWaitingCount(id))
            for (pane in listOf(main, tg)) assertEquals(0, vm.waitingCount(checkNotNull(vm.chatOwn(pane, null))))
            rig.state("hermesGatewayPrompts", listOf(com.billmongan.herdrdroid.hermes.GatewayPrompt(
                "chat", "telegram", "42", "approval", 1, command = long, digest = "fixture")))
            for (pane in listOf(main, tg)) assertTrue(checkNotNull(vm.chatOwn(pane, "chat")).draws("chat", "42"))
            assertTrue(PrivateMarks(setOf("hermes"), emptySet()).matches(tg))
            val session = vm.sessions().first { it.pane.id == main.id }
            assertFalse(session.copy(pane = main.copy(status = Status.DONE), status = Status.NEEDS_YOU).waitsOnTerminal())
        } finally { rig.close() }
    }
}
