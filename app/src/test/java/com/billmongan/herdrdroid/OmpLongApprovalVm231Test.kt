package com.billmongan.herdrdroid

import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.OMP_PART_NOTE
import com.billmongan.herdrdroid.herdr.OMP_STEER
import com.billmongan.herdrdroid.herdr.OmpLongApproval
import com.billmongan.herdrdroid.herdr.OmpLongApproval.COMMAND
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.PromptMemo
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.3.1: an Oh My Pi approval of a long command, answered from the chat and from Waiting on you while its times move. */
@RunWith(AndroidJUnit4::class)
class OmpLongApprovalVm231Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    @Before fun fresh() = PromptMemo.clear()

    private fun input(c: String) = JSONObject().put("command", c).toString(1)
    private fun log(command: String) = JSONObject().put("ok", true).put("cur", JSONObject().put("off", 1)).put("reset", true).put("items", JSONArray().put(
        JSONObject().put("k", "c1").put("t", "tool").put("id", "c1").put("name", "bash").put("title", "bash").put("kind", "execute")
            .put("input", input(command)).put("state", "run"))).toString()
    private val noLog = """{"ok":false,"why":"no log"}"""

    /** [chatLog]: the chat has read the open call; [log]: what the computer's log says when it is read. */
    private fun on(width: Int = 93, status: Status = Status.NEEDS_YOU, chatLog: Boolean = true, log: String = log(COMMAND),
        body: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("omp", OmpLongApproval.screen(width))
        try {
            f.foreground(true)
            f.status(status)
            f.logRead = { log }
            f.vm.transcriptPane = "p1"
            @Suppress("UNCHECKED_CAST")
            (AppViewModel::class.java.getDeclaredField("transcriptItems\$delegate").apply { isAccessible = true }.get(f.vm)
                as androidx.compose.runtime.MutableState<Any?>).value =
                if (chatLog) listOf(ToolItem("c1", "c1", "bash", "bash", "execute", input(COMMAND), null, null, null, ToolState.RUNNING)) else emptyList<ToolItem>()
            // The spinner and the running times move between any two looks at the pane, until an answer closes the box.
            var tick = 0
            var open = true
            f.onPaneGet = { if (open) f.frame = OmpLongApproval.screen(width, ++tick) }
            f.beforeCheck = { if (open) f.frame = OmpLongApproval.screen(width, ++tick) }
            f.afterKeys = { open = false; OmpLongApproval.running(width, tick) }
            repeat(3) { f.readSelectedPane() }
            f.sent.clear()
            f.body()
        } finally {
            f.vm.questionsFeed.hide()
            f.vm.viewModelScope.cancel()
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.chatCard(): Prompt = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "omp"))
    private fun SuccessiveCardAnswerTest.Fixture.tap(p: Prompt, label: String, target: AppViewModel.CardTarget?): List<String> {
        val said = mutableListOf<String>()
        vm.answerChoice("p1", p, p.choices.single { it.label == label }, target = checkNotNull(target), feedback = { said += it })
        // A standing permission asks first, on every agent.
        vm.approveAllPending?.let { vm.confirmApproveAll() }
        drainWithTime { !vm.answerInFlight("p1") }
        return said
    }
    /** Waiting on you, reading the pane itself and not the card that the chat kept. */
    private fun SuccessiveCardAnswerTest.Fixture.openWaiting() {
        vm.screen = Screen.Questions
        vm.questionsFeed.reread("fixture|p1")
        runBlocking { vm.questionsFeed.refreshNow() }
    }
    private val answers = listOf("Approve" to "enter", "Approve bash for this session" to "down enter", "Deny" to "down down enter")

    @Test fun eachAnswerGoesFromTheChatWithTheFirstTap() {
        for (width in OmpLongApproval.WIDTHS) for ((label, keys) in answers) on(width) {
            val p = chatCard()
            assertEquals("$width", COMMAND, p.parts!!.command)
            assertEquals("$width $label", emptyList<String>(), tap(p, label, vm.cardTarget("p1")))
            assertEquals("$width $label", listOf(keys), sent)
        }
    }

    @Test fun theChatShowsItWhileHerdrSaysWorking() = on(status = Status.WORKING) {
        assertEquals(emptyList<String>(), tap(chatCard(), "Approve", vm.cardTarget("p1")))
        assertEquals(listOf("enter"), sent)
    }

    @Test fun aCommandKnownOnlyInPartCanBeAnswered() {
        for ((label, keys) in answers) on(chatLog = false, log = noLog) {
            val p = chatCard()
            assertEquals(OMP_PART_NOTE, p.parts!!.blocks.last().text)
            assertEquals(label, emptyList<String>(), tap(p, label, vm.cardTarget("p1")))
            assertEquals(label, listOf(keys), sent)
        }
    }

    /** The log catches up between the card and the tap: the box is still the one on the card. */
    @Test fun aLogThatArrivesLaterDoesNotStopTheTap() = on(chatLog = false) {
        val p = chatCard()
        assertEquals(OMP_PART_NOTE, p.parts!!.blocks.last().text)
        assertEquals(emptyList<String>(), tap(p, "Approve", vm.cardTarget("p1")))
        assertEquals(listOf("enter"), sent)
    }

    /** The card showed the whole command, and the log now has another one with the same start. */
    @Test fun anotherCommandWithTheSameStartIsNotApproved() = on(log = log("$COMMAND\nmake publish")) {
        tap(chatCard(), "Approve", vm.cardTarget("p1"))
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun anotherDialogAtTheLastMomentGetsNothing() {
        for (chatLog in listOf(true, false)) on(chatLog = chatLog) {
            beforeCheck = { frame = OmpLongApproval.screen(93, command = OmpLongApproval.OTHER) }
            tap(chatCard(), "Approve", vm.cardTarget("p1"))
            assertEquals(emptyList<String>(), sent)
        }
    }

    @Test fun waitingOnYouListsItAndSendsTheAnswer() {
        for (width in OmpLongApproval.WIDTHS) for (status in listOf(Status.NEEDS_YOU, Status.WORKING)) for (log in listOf(log(COMMAND), noLog))
            on(width, status, chatLog = false, log = log) {
                openWaiting()
                val name = "$width $status log=${log != noLog}"
                val e = vm.questionsFeed.entries.single()
                assertEquals(name, EntryState.READY, e.state)
                assertEquals(name, if (log == noLog) null else COMMAND, e.prompt!!.parts!!.command.takeIf { log != noLog })
                assertEquals(name, emptyList<String>(), tap(e.prompt!!, "Approve", e.target as AppViewModel.CardTarget))
                assertEquals(name, listOf("enter"), sent)
            }
    }

    /** Waiting on you reads the log once for a card, however often it looks at the screen. */
    @Test fun waitingOnYouReadsTheLogOnce() = on(chatLog = false) {
        var reads = 0
        logRead = { reads++; log(COMMAND) }
        openWaiting()
        assertEquals(EntryState.READY, vm.questionsFeed.entries.single().state)
        assertEquals(1, reads)
    }

    @Test fun theTypedRowDeniesWithTheWords() = on {
        val p = chatCard()
        var delivered = false
        vm.answerTyped(checkNotNull(vm.cardTarget("p1")), p, p.choices.single { it.keys == OMP_STEER }, "Use the short checks") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(delivered)
        assertEquals(listOf("text:Use the short checks", "enter"), sent)
    }

    @Test fun theRunningToolAloneIsNoCard() = on {
        onPaneGet = null
        frame = OmpLongApproval.running(93)
        repeat(3) { readSelectedPane() }
        assertEquals(emptyList<Any>(), vm.cardParse("p1", vm.paneText)?.choices.orEmpty())
    }

    @Test fun waitingKeepsTheWholeCommandButATapStillNeedsTheLiveLog() = on(chatLog = false) {
        openWaiting()
        val full = vm.questionsFeed.entries.single()
        logRead = { noLog }
        openWaiting()
        val again = vm.questionsFeed.entries.single()
        assertEquals(full.generation, again.generation)
        assertEquals(COMMAND, again.prompt!!.parts!!.command)
        tap(again.prompt!!, "Approve", again.target as AppViewModel.CardTarget)
        assertTrue(sent.isEmpty())
        logRead = { log(COMMAND) }
        openWaiting()
        assertEquals(EntryState.READY, vm.questionsFeed.entries.single().state)
    }

    @Test fun aRecentAnswerDoesNotReopenWhenTheLogIsLate() = on {
        val whole = chatCard()
        tap(whole, "Approve", vm.cardTarget("p1"))
        assertEquals(listOf("enter"), sent)
        frame = OmpLongApproval.screen(93)
        logRead = { noLog }
        openWaiting()
        assertFalse(vm.questionsFeed.entries.any { it.state == EntryState.READY })
    }

    @Test fun aRepeatedCommandWithAnotherCallIdDoesNotTakeTheOldTap() = on {
        logRead = { log(COMMAND).replace("c1", "c2") }
        tap(chatCard(), "Approve", vm.cardTarget("p1"))
        assertTrue(sent.isEmpty())
    }
}
