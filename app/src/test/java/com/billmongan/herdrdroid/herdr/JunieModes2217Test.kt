package com.billmongan.herdrdroid.herdr

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.ui.ModeDialog
import org.junit.Rule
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

    @Test fun footerTracksTheProjectDirectoryAndJunieAliases() {
        for (folder in listOf("~ sample project", "/tmp/demo")) {
            val footer = screen("working-thinking").replace("~ junie", folder)
            for (name in listOf("junie", "junie-cli", "jetbrains-junie", "junie_cli")) {
                assertEquals("auto", PaneControls.approvals(name)?.read(footer))
                assertEquals("default", PaneControls.modes(name)?.read(footer))
                assertEquals(3.0, footerContext(name, footer, 42)?.percent)
            }
        }
        assertNull(PaneControls.approvals("junie")?.read("quoted text ⚑ Brave auto ctrl + b   ⌘ Junie Lite"))
    }

    @Test fun braveOnWithWrappedGaugeKeepsTheEnabledApprovalState() {
        val wrapped = screen("brave-on").replace("ctrl + b", "alt + b")
        for (name in listOf("junie", "junie-cli", "jetbrains-junie", "junie_cli")) {
            val brave = checkNotNull(PaneControls.approvals(name))
            assertEquals("on", brave.read(wrapped))
            assertEquals("on", brave.read(wrapped.substringBefore('\n')))
            assertEquals("default", PaneControls.modes(name)?.read(wrapped))
            assertEquals(13.0, footerContext(name, wrapped, 42)?.percent)
            assertEquals("Junie Lite JetBrains AI", footerModel(name, wrapped))
        }
    }

    @Test fun wrappedGaugeMustImmediatelyFollowTheFooterAtTheBottom() {
        val footer = screen("brave-on").substringBefore('\n')
        val gauge = "13% context used"
        for (text in listOf(gauge, "~ demo ⌘ Model\n$gauge", "$footer\n\n$gauge",
                "$footer\nother output\n$gauge", "$footer\n$gauge\nother output")) {
            assertNull(footerContext("junie", text, 42))
            assertNull(PaneControls.approvals("junie")?.read(text))
            assertNull(PaneControls.modes("junie")?.read(text))
        }
    }

    /** 2.2.33: the footer names the key, and before 26.12.2 Brave had only on and off. */
    @Test fun braveUsesTheKeyItsFooterNames() {
        val brave = checkNotNull(PaneControls.approvals("junie"))
        val new = screen("brave-on").replace("ctrl + b", "alt + b")
        val old = new.replace("alt + b", "ctrl + b")
        assertEquals("on", brave.read(new))
        assertEquals("alt+b", brave.keyOn?.invoke(new) ?: brave.key)
        assertEquals("auto", brave.read(old))
        assertEquals("ctrl+b", brave.keyOn?.invoke(old))
    }

    @Test fun planAndBraveUseSeparateKeysAndUnknownStateCannotToggle() {
        val plan = checkNotNull(PaneControls.modes("junie"))
        val brave = checkNotNull(PaneControls.approvals("junie"))
        val idle = screen("idle")
        assertEquals("shift+tab", plan.key)
        assertEquals("alt+b", brave.key)
        assertEquals("auto", brave.read(idle))
        assertEquals("default", plan.read(idle))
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

@org.junit.runner.RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
@org.robolectric.annotation.Config(qualifiers = "w420dp-h1200dp")
class JunieBraveDialog2217Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun enablingBraveWaitsForConfirmation() {
        val picked = mutableListOf<String>()
        val spec = checkNotNull(PaneControls.approvals("junie"))
        rule.setContent { ModeDialog("Junie", spec, "off", onPick = { picked += it }, onDismiss = {}) }
        rule.onNodeWithText("Brave auto (approves every tool)").performClick()
        rule.runOnIdle { assertTrue(picked.isEmpty()) }
        rule.onNodeWithText("Turn it on").performClick()
        rule.runOnIdle { assertEquals(listOf("auto"), picked) }
        assertTrue(spec.how.contains("each time"))
    }
}
