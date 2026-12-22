package com.billmongan.herdrdroid

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.CardInput
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.inputLineOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.2.33: small gaps left in 2.2.32's held messages and answers. */
@RunWith(AndroidJUnit4::class)
class HeldLows2233Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val rig = ControlRig(vm)

    @After fun close() = rig.close()

    private val pane = Pane("w1:p1", "w1:t1", "w1", "claude", Status.IDLE, "", "/fixture", terminalId = "t1")
    private fun attempt(p: Prompt) = AnswerAttempt().apply { of = HeldAnswer("s", pane, p, AnswerAct.Pick(Choice("x", "1", false)), "x") }

    @Test fun oneArrowIsTheWholeAnswerOnClaudesModelListOnly() {
        for (key in listOf("left", "right")) {
            assertTrue(key, attempt(Prompt("Model", emptyList(), claudeModelControl = true)).also { it.writing(CardInput.Keys(listOf(key))) }.committed)
            assertFalse(key, attempt(Prompt("Other", emptyList())).also { it.writing(CardInput.Keys(listOf(key))) }.committed)
        }
    }

    @Test fun aMuseQuestionIsAMenu() = assertTrue(isMenu(Prompt("Which one?", emptyList(), museAsk = true)))

    private fun message(at: Long, id: Long = 1, text: String = "hello") =
        AppViewModel.PendingSend(id, pane.id, text, at, 0, serverId = "s", recipient = pane, waiting = true)

    @Test fun onlyACommandThatOpensASessionExcusesAnotherSessionAndOnlyTheFirst() {
        val now = System.currentTimeMillis()
        val second = pane.copy(terminalId = "t2")
        val third = pane.copy(terminalId = "t3")
        assertFalse(vm.sessionReplaced(message(now), pane))
        assertTrue(vm.sessionReplaced(message(now), second))
        vm.noteOwnCommand("s", pane, "/compact")
        vm.noteOwnCommand("s", pane, "/usr/bin/sample is a path")
        assertTrue(vm.sessionReplaced(message(now), second))
        vm.noteOwnCommand("s", pane, "/clear", row = 7)
        assertTrue("the command's own row", vm.sessionReplaced(message(now, id = 7, text = "/clear"), second))
        assertFalse(vm.sessionReplaced(message(now), second))
        assertTrue("a later session", vm.sessionReplaced(message(now), third))
        assertTrue("long after it", vm.sessionReplaced(message(now + 600_000), second))
    }

    /** Antigravity writes the new mode into its empty box, in grey; typed text is not grey. */
    @Test fun antigravitysModeNoteIsAnEmptyBox() {
        for (m in listOf("plan", "accept-edits", "auto")) assertEquals(m, "", inputLineOf(agyFrame(m), "agy"))
        val typed = agyFrame("plan").replace("\u001B[90m", "\u001B[39m")
        assertTrue(inputLineOf(typed, "agy").orEmpty().startsWith("Plan mode"))
    }

    /** 2.2.32's "Send again" that waits: the agent's log can show the first copy meanwhile. */
    @Test fun aSecondCopyThatWaitsIsMarkedSoTheLogCanEndIt() {
        rig.open("claude", Status.IDLE, claudeFrame("⏵⏵ auto mode on", working = false))
        val shown = checkNotNull(vm.pane(pane.id))
        rig.state("screen", Screen.Agent(pane.id))
        rig.state("pendingSends", listOf(AppViewModel.PendingSend(5, pane.id, "hello", System.currentTimeMillis(), 0, undelivered = true,
            held = MAY_HAVE_SENT, serverId = rig.server.id, recipient = shown)))
        rig.state("link", Link.RECONNECTING)
        vm.askPendingResend(5)
        vm.confirmResend()
        rig.idle()
        val row = vm.pendingSends.single()
        assertTrue("$row", row.waiting && row.again)
    }
}
