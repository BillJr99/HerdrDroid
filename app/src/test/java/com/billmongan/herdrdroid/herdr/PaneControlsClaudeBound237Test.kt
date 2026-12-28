package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.herdr.PaneControls.ModeSwitcher
import com.billmongan.herdrdroid.herdr.PaneControls.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * security-23af964f12 @434: a Claude switch may cross Bypass, but when its press budget runs out
 * while stopped on Bypass it must go back to where it started rather than leave the pane on a mode
 * the user did not pick.
 */
class PaneControlsClaudeBound237Test {
    @Test fun theBoundOnBypassGoesBackToTheStart() {
        val spec = PaneControls.modes("claude")!!
        val sw = ModeSwitcher(spec, "plan", "auto")
        val steps = mutableListOf(sw.next("plan"))
        var guard = 0
        while (steps.last() is Step.Press && guard++ < 20) steps += sw.next("bypass")
        // One more press past the bound starts the way back; the next read shows the start again.
        steps += sw.next("bypass")
        steps += sw.next("plan")
        val stop = steps.last() as Step.Stop
        assertEquals("the switch was left on Bypass", "plan", stop.mode)
        assertTrue("the reason names the approve-all mode: ${stop.why}", stop.why.contains("approves every tool"))
    }
}
