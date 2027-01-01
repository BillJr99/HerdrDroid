package com.billmongan.herdrdroid.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.IdleMainLooperRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** hd-advice-full-text-0101: a long recommendation is cut until it is tapped, the tap opens the whole reason, and the
 * opened reason stays open across a rotation. A reason past six lines scrolls in its own box, not the card's. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w420dp-h1000dp")
class AdviceFullText0101UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idle = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun lines(tag: String = "ask-recommend"): Int {
        val got = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        rule.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(got)
        return got.single().lineCount
    }

    private fun label(): String? =
        rule.onNodeWithTag("ask-recommend").fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.label

    /** True when some ancestor of the reason scrolls: the opened box takes the card's scroll upon itself. */
    private fun scrollsInside(): Boolean {
        var at: SemanticsNode? = rule.onNodeWithTag("ask-recommend").fetchSemanticsNode()
        while (at != null) {
            if (at.config.getOrNull(SemanticsActions.ScrollBy) != null) return true
            at = at.parent
        }
        return false
    }

    @Test fun collapsedReasonOverflowsThenTheTapOpensItForGood() {
        val rig = AskRig()
        try {
            rig.a.ask("Q-1", summary = "Makes Q-1.")
            rig.a.suggest("Q-1", answer = "no", reason = "It deletes a file. ".repeat(20))
            rig.read()
            val restore = StateRestorationTester(rule)
            restore.setContent { ApprovalForm(rig.vm, "list", rig.vm.waiting.open(), 900.dp) }
            rule.waitForIdle()
            // Measured overflow first: two lines are not enough for this reason.
            val got = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            rule.onNodeWithTag("ask-recommend").fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(got)
            assertTrue("the closed reason is cut, lines=${got.single().lineCount}", got.single().hasVisualOverflow)
            assertEquals("Show the whole reason", label())

            rule.onNodeWithTag("ask-recommend").performClick()
            rule.waitForIdle()
            assertTrue("opened reason has more than two lines", lines() > 2)
            assertEquals("Show less", label())

            restore.emulateSavedInstanceStateRestore()
            rule.waitForIdle()
            assertTrue("rotation keeps the opened reason", lines() > 2)
            assertEquals("Show less", label())
        } finally { rig.close() }
    }

    @Test @Config(sdk = [34], qualifiers = "w320dp-h640dp-land-xhdpi")
    fun sixHundredCharactersScrollInTheirOwnBoxAtLargeText() {
        val rig = AskRig()
        try {
            val reason = "Keep the build green and read the plan. ".repeat(15)
            rig.a.ask("Q-1", summary = "Makes Q-1.")
            rig.a.suggest("Q-1", answer = "yes", reason = reason)
            rig.read()
            val restore = StateRestorationTester(rule)
            restore.setContent {
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(androidx.compose.ui.platform.LocalDensity.current.density, 2f),
                ) {
                    androidx.compose.foundation.layout.Box(Modifier.width(320.dp).height(640.dp)) {
                        ApprovalForm(rig.vm, "list", rig.vm.waiting.open(), 900.dp)
                    }
                }
            }
            rule.waitForIdle()
            rule.onNodeWithTag("ask-recommend").performScrollTo().performClick()
            rule.waitForIdle()
            assertEquals("opened, label was ${label()}", "Show less", label())
            // The whole reason is in the text a screen reader reads.
            val text = rule.onNodeWithTag("ask-recommend").fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text
            assertTrue("whole reason read out", text.contains(reason.take(40)) && text.endsWith("”"))
            // It scrolls in its own box, and the answers are still there.
            assertTrue("a scroll box of its own", scrollsInside())
            rule.onNodeWithTag("ask-approve").assertExists()
            rule.onNodeWithTag("ask-deny").assertExists()
            assertTrue("more than six lines, lines=${lines()} label=${label()}", lines() > 6)
            restore.emulateSavedInstanceStateRestore()
            rule.waitForIdle()
            assertTrue("rotation keeps the long reason open", lines() > 6)
        } finally { rig.close() }
    }
}
