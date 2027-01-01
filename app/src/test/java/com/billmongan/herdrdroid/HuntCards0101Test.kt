package com.billmongan.herdrdroid

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ui.ApprovalForm
import com.billmongan.herdrdroid.ui.PaneAskCards
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w420dp-h1000dp")
class HuntCards0101Test {
    @get:Rule(order = OUTERMOST_RULE) val idle = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private var question = false

    @Test fun rotationKeepsTheCardsPlacedUnderAQuestion() {
        val rig = AskRig()
        try {
            rig.a.ask("Q-1")
            rig.read()
            val restore = StateRestorationTester(rule)
            restore.setContent { PaneAskCards(rig.vm, "p1", rig.a.pane(), questionOpen = question) }
            rule.onNodeWithTag("ask-approve").assertExists()
            question = true
            rig.idle()
            rule.onNodeWithTag("ask-approve").assertExists()
            restore.emulateSavedInstanceStateRestore()
            rule.onNodeWithTag("ask-approve").assertExists()
        } finally { rig.close() }
    }

    @Test fun rotationKeepsTheWholeCommandOpen() {
        val rig = AskRig()
        try {
            val long = (1..20).joinToString("\n") { "echo $it" }
            rig.a.ask("Q-1", command = long, cut = true)
            rig.a.whole["Q-1"] = long
            rig.read()
            val restore = StateRestorationTester(rule)
            restore.setContent { ApprovalForm(rig.vm, "list", rig.vm.waiting.open(), 900.dp) }
            rule.onNodeWithTag("ask-show").performClick()
            fun lines(): Int {
                val got = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                rule.onNodeWithTag("ask-command").fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(got)
                return got.single().lineCount
            }
            assertEquals(20, lines())
            restore.emulateSavedInstanceStateRestore()
            assertEquals(20, lines())
        } finally { rig.close() }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h480dp")
    fun theOpenBatchRowFitsANarrowPhoneWithLargeText() {
        val rig = AskRig(BatchCode224Test.Tool())
        try {
            val vm = rig.vm
            val batch = vm.waiting.batch
            val first = "${rig.a.server.id}|p1"
            val other = "${rig.a.server.id}|p2"
            rig.a.ask("Q-1")
            rig.a.ask("Q-2", tab = "other")
            rig.read()
            rig.send(rig.row("Q-1") to true, place = first)
            batch.leave(first)
            vm.screen = Screen.Agent("p2")
            batch.enter(other)
            rule.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    Box(Modifier.size(320.dp, 480.dp)) { ApprovalForm(vm, other, emptyList(), 480.dp) }
                }
            }
            for (text in listOf("Open batch", "Do not send")) {
                val b = rule.onNodeWithText(text).getUnclippedBoundsInRoot()
                assertTrue("$text $b", b.left >= 0.dp && b.right <= 320.dp && b.bottom - b.top >= 40.dp)
            }
        } finally { rig.close() }
    }
}
