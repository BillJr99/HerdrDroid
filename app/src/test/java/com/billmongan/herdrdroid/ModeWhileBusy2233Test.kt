package com.billmongan.herdrdroid

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.PaneControls
import com.billmongan.herdrdroid.herdr.Status
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.2.33: a mode change goes to a working Claude, whatever stands under its mode row or waits in the app. All screens are invented. */
@RunWith(AndroidJUnit4::class)
class ModeWhileBusy2233Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val rig = ControlRig(vm)

    @After fun close() = rig.close()

    private val auto = claudeFrame("⏵⏵ auto mode on")
    private val manual = claudeFrame("⏸ manual mode on")
    private val edits = claudeFrame("⏵⏵ accept edits on")
    private val plan = claudeFrame("⏸ plan mode on")

    @Test fun theModeRowIsReadAboveAnyNumberOfHelperRows() {
        val spec = PaneControls.modes("claude")!!
        for (helpers in listOf(0, 1, 5, 6, 7, 12, 30)) {
            assertEquals("$helpers rows", "auto", spec.read(claudeFrame("⏵⏵ auto mode on", helpers = helpers)))
            assertEquals("$helpers rows", "plan", spec.read(claudeFrame("⏸ plan mode on", helpers = helpers)))
            assertEquals("$helpers rows", "default", spec.read(claudeFrame("⏸ manual mode on", helpers = helpers)))
        }
        // A helper named after a mode changes nothing.
        assertEquals("auto", spec.read(claudeFrame("⏵⏵ auto mode on", helpers = 3).replace("Sample task 2", "try plan mode on")))
    }

    @Test fun planIsReachedWhileClaudeWorks() {
        rig.open("claude", Status.WORKING, auto, cycle = listOf(manual, edits, plan, auto))
        vm.switchMode("w1:p1", "plan")
        rig.settle(60)
        assertEquals("${vm.error} ${vm.menuWaitWhy("w1:p1")}", 3, rig.keys())
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("Plan mode (confirmed on screen)"))
        assertNull(vm.error, vm.error)
        assertFalse(vm.menuActionWaiting("w1:p1"))
    }

    /** herdr's title mark says idle, the screen shows a turn: this ended in "the pane isn't idle at the bottom of its screen". */
    @Test fun aTurnOnlyTheScreenShowsDoesNotStopIt() {
        rig.open("claude", Status.WORKING, auto, cycle = listOf(manual, edits, plan, auto), background = true)
        vm.switchMode("w1:p1", "plan")
        rig.settle(60)
        assertEquals("${vm.error}", 3, rig.keys())
        assertNull(vm.error, vm.error)
    }

    @Test fun aScrolledTerminalDoesNotStopIt() {
        rig.open("claude", Status.IDLE, claudeFrame("⏵⏵ auto mode on", working = false),
            cycle = listOf("⏸ manual mode on", "⏵⏵ accept edits on", "⏸ plan mode on", "⏵⏵ auto mode on").map { claudeFrame(it, working = false) })
        rig.fake.scroll = 12
        vm.switchMode("w1:p1", "plan")
        rig.settle(60)
        assertEquals("${vm.error}", 3, rig.keys())
        assertNull(vm.error, vm.error)
    }

    @Test fun aQueuedMessageDoesNotStopIt() {
        rig.open("claude", Status.WORKING, auto, cycle = listOf(manual, edits, plan, auto))
        assertTrue(vm.enqueue("w1:p1", "after this turn"))
        vm.switchMode("w1:p1", "plan")
        rig.settle(60)
        assertEquals("${vm.error} ${vm.menuWaitWhy("w1:p1")}", 3, rig.keys())
        assertNull(vm.error, vm.error)
        assertEquals(listOf("after this turn"), vm.queued.map { it.text })
    }

    @Test fun aModeOutsideTheCycleGoesBackAndSaysSo() {
        rig.open("claude", Status.WORKING, auto, cycle = listOf(manual, edits, auto))
        vm.switchMode("w1:p1", "plan")
        rig.settle(80)
        assertEquals(3, rig.keys())
        assertTrue(vm.error.orEmpty(), vm.error.orEmpty().contains("isn't in this session's cycle"))
        assertEquals("auto", PaneControls.modes("claude")!!.read(rig.fake.screen))
    }

    @Test fun aQuestionHoldsItAndItGoesAfterTheAnswer() {
        vm.menuWaitPollMs = 300
        rig.open("claude", Status.NEEDS_YOU, auto, cycle = listOf(manual, edits, plan, auto))
        vm.switchMode("w1:p1", "plan")
        rig.settle(6)
        assertEquals(0, rig.keys())
        assertNull(vm.error, vm.error)
        assertTrue(vm.menuWaitWhy("w1:p1").orEmpty(), vm.menuWaitWhy("w1:p1").orEmpty().contains("waiting for an answer"))
        rig.status(Status.WORKING)
        rig.settle(60)
        assertEquals("${vm.error}", 3, rig.keys())
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("Plan mode"))
    }

    /** A redraw without a mode row is no answer: nothing is claimed and no alarm goes out. */
    @Test fun aHalfDrawnFooterAfterAKeyIsReadAgain() {
        rig.open("agy", Status.WORKING, agyFrame("accept-edits"), cycle = listOf("\n\n", agyFrame("plan")))
        rig.fake.redrawAfterReads = 2
        vm.switchMode("w1:p1", "plan")
        rig.settle(40)
        assertEquals("${vm.error}", 1, rig.keys())
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("Plan (confirmed on screen)"))
        assertNull(vm.error, vm.error)
    }
}
