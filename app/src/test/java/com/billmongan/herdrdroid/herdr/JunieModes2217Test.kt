package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

class JunieModes2217Test {
    private fun screen(name: String) =
        checkNotNull(javaClass.getResource("/captures/hd2217-junie/fixture-$name.txt")).readText()

    @Test fun readsOnlyAnExplicitContextGauge() {
        for (name in listOf("working-thinking", "task-result")) {
            assertEquals(3.0, footerContext("junie", screen(name), 42)?.percent)
        }
        assertNull(footerContext("junie", screen("idle"), 42))
        assertNull(footerContext("junie", "Someone said 92% context used", 42))
    }

    @Test fun planAndBraveUseSeparateKeysAndUnknownStateCannotToggle() {
        val plan = checkNotNull(PaneControls.modes("junie"))
        val brave = checkNotNull(PaneControls.approvals("junie"))
        val idle = screen("idle")
        assertEquals("shift+tab", plan.key)
        assertEquals("ctrl+b", brave.key)
        assertEquals("auto", brave.read(idle))
        assertEquals("default", plan.read(idle))
        // Synthetic, not captured. Only the auto footer has been observed.
        val off = idle.replace("Brave auto", "Brave off")
        assertEquals("off", brave.read(off))
        assertEquals("plan", plan.read(idle.replace("⚑ Brave auto", "⚑ Plan")))
        assertTrue(PaneControls.reachable(brave, "off").single { it.name == "auto" }.approvesAll)
        assertTrue(PaneControls.canSwitch(brave, "auto"))
        assertTrue(PaneControls.ModeSwitcher(brave, "auto", "off").unchanged("auto") is PaneControls.Step.Stop)
        assertFalse(PaneControls.canSwitch(brave, brave.read("Brave auto ctrl + b")))
        assertFalse(PaneControls.canSwitch(brave, brave.read(idle + "\nnew output")))
        assertFalse(Backgrounding.supported("junie"))
    }
}
