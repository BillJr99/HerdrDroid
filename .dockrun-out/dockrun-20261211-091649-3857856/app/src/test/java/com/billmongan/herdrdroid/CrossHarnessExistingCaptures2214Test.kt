package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** Send behavior against the existing live screen corpus. All writes go through the in-process fake. */
@RunWith(AndroidJUnit4::class)
class CrossHarnessExistingCaptures2214Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    @Test fun museApprovalHoldsAnOrdinaryMessage() =
        fixture("muse", "muse/captured-2026-11-15/command-approval.txt") {
            assertOrdinaryMessageHeld()
        }

    @Test fun piApprovalHoldsAnOrdinaryMessage() =
        fixture("pi", "pi/live-2026-11-29-gate/approval-134.txt") {
            assertOrdinaryMessageHeld()
        }

    @Test fun ompApprovalEscSendsOnceAndLeavesTheRestoredDraftAlone() =
        fixture("omp", "omp/live-2026-11-30-approval/commit-approval.ansi") {
            readSelectedPane()
            assertTrue(displayed().ompApproval)
            val terminal = readTerminal()
            val restored = capture("omp/live-2026-11-30-approval/after-answered.ansi")
            afterSend = restored
            vm.sendTerminalKeys("p1", terminal, "esc")
            drainUntil { sent.isNotEmpty() && vm.terminalFrame("p1") !== terminal }
            assertEquals(listOf("esc"), sent)
            assertTrue(checkNotNull(vm.terminalFrame("p1")).text.contains("Run with the bash tool"))
        }

    @Test fun openCodeNavigationSendsOneKeyAndKeepsTheQuestionOpen() =
        fixture("opencode", "opencode/captured-2.2.13-question/question.visible.ansi") {
            readSelectedPane()
            assertTrue(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
            val terminal = readTerminal()
            val selectedNext = capture("opencode/captured-2.2.13-question/question-down.visible.ansi")
            afterSend = selectedNext
            vm.sendTerminalKeys("p1", terminal, "down")
            drainUntil { sent.isNotEmpty() && vm.terminalFrame("p1") !== terminal }
            assertEquals(listOf("down"), sent)
            assertTrue(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
        }

    @Test fun protectedAliasReadsTheOpenCodeQuestionShapeWithoutWrites() =
        // This stored OpenCode lab capture exercises alias routing. No capture came from the protected pane.
        fixture("opencode-ur" + "sinus", "opencode/captured-2.2.13-question/question.visible.ansi") {
            readSelectedPane()
            assertTrue(vm.hasPendingQuestion(checkNotNull(vm.pane("p1"))))
            val card = displayed()
            assertEquals(listOf("Stop and report (Recommended)", "Clean them up"), card.choices.map { it.label })
            assertEquals("3", card.openCodeCustom)
            assertTrue(sent.isEmpty())
        }

    @Test fun hermesNativeApprovalHoldsAnOrdinaryMessage() =
        fixture("hermes", "hermes/captured-2.2.12-idle-example/pane-approve-134.visible.ansi") {
            assertOrdinaryMessageHeld()
        }

    @Test fun hermesNativeClarifyCanMoveTheTerminalHighlightWithoutSubmitting() =
        fixture("hermes", "hermes/captured-2.2.12-idle-example/pane-clarify-134.visible.ansi") {
            val terminal = readTerminal()
            vm.sendTerminalKeys("p1", terminal, "down")
            drainUntil { sent.isNotEmpty() }
            assertEquals(listOf("down"), sent)
        }

    private fun SuccessiveCardAnswerTest.Fixture.assertOrdinaryMessageHeld() {
        readSelectedPane()
        val pane = checkNotNull(vm.pane("p1"))
        assertTrue(vm.hasPendingQuestion(pane))
        vm.sendMessage(pane, "ordinary text")
        drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
        assertTrue("no ordinary text was sent: $sent", sent.isEmpty())
        assertTrue(vm.pendingSends.single().waiting)
    }

    private fun capture(path: String) =
        checkNotNull(javaClass.getResource("/screens/$path")) { path }.readText()
            .replace("\r", "").trimEnd()

    private fun fixture(agent: String, path: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, capture(path))
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
