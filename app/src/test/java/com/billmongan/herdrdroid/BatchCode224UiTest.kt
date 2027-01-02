package com.billmongan.herdrdroid

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.billmongan.herdrdroid.ui.PaneAskCards
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ui.ApprovalForm
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w420dp-h1100dp")
class BatchCode224UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun firstMarkKeepsBothTargetsStill() {
        val rig = AskRig(BatchCode224Test.Tool())
        try {
            rig.a.ask("Q-1")
            rig.read()
            rule.setContent { ApprovalForm(rig.vm, "list", rig.vm.waiting.open(), 900.dp) }
            fun bounds() = listOf("ask-approve", "ask-deny").map { rule.onNodeWithTag(it).getUnclippedBoundsInRoot() }
            val before = bounds()
            rule.onNodeWithTag("ask-deny").performClick()
            rule.onNodeWithTag("send-marked").assertExists()
            assertEquals(before, bounds())
        } finally { rig.close() }
    }

    @Test fun codePageUpdatesTheListAndKeepsMaskedDigits() {
        val rig = AskRig(BatchCode224Test.Tool())
        try {
            rig.a.ask("Q-1")
            rig.a.ask("Q-2")
            rig.read()
            rig.send(rig.row("Q-1") to true, rig.row("Q-2") to true)
            rule.setContent { ApprovalForm(rig.vm, "list", rig.vm.waiting.open(), 900.dp) }
            rule.onNodeWithText("Approve 2, deny 0").assertExists()
            rule.onNodeWithTag("code-field").performTextInput("123")
            rule.runOnIdle {
                rig.a.items.remove("Q-1")
                rig.read()
            }
            rule.onNodeWithText("Approve 1, deny 0").assertExists()
            rule.onNodeWithText("Approve: Makes Q-1.").assertDoesNotExist()
            rule.onNodeWithText("Approve: Makes Q-2.").assertExists()
            rule.onAllNodesWithText("withdrawn", substring = true).onFirst().assertExists()
            val field = rule.onNodeWithTag("code-field").fetchSemanticsNode()
            assertEquals("•••", field.config[SemanticsProperties.EditableText].text)
        } finally { rig.close() }
    }

    @Test fun confirmationNamesTheChoiceAndMasksInput() {
        val rig = AskRig(BatchCode224Test.Tool())
        try {
            rig.a.ask("Q-1")
            rig.read()
            rule.setContent { ApprovalForm(rig.vm, "list", rig.vm.waiting.open(), 900.dp) }
            rule.onNodeWithTag("ask-approve").performClick()
            rule.onNodeWithTag("send-marked").performClick()
            rule.onNodeWithText("Approve 1, deny 0").assertExists()
            rule.onNodeWithText("Approve: Makes Q-1.").assertExists()
            rule.onNodeWithTag("code-field").assertIsFocused().performTextInput("123")
            val field = rule.onNodeWithTag("code-field").fetchSemanticsNode()
            assertEquals("•••", field.config[SemanticsProperties.EditableText].text)
            assertEquals(3, field.config[SemanticsProperties.Text].count { it.text == "•" })
        } finally { rig.close() }
    }

    @Test fun anotherChatCanFindOrCancelTheFrozenBatch() {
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
            batch.type(rig.a.server.id, "123")
            batch.leave(first)
            vm.screen = Screen.Agent("p2")
            batch.enter(other)
            val next = rig.row("Q-2")
            rule.setContent { ApprovalForm(vm, other, if (batch.frozen) emptyList() else listOf(next), 900.dp) }
            rule.onNodeWithTag("ask-approve").assertDoesNotExist()
            rule.onNodeWithText("A batch waits for your code in worker.").assertIsDisplayed()
            rule.onNodeWithText("Open batch").performClick()
            rule.runOnIdle {
                assertEquals(Screen.Agent("p1"), vm.screen)
                assertEquals("Q-1", batch.pending.single().row.item.id)
                assertEquals("", batch.digits(rig.a.server.id))
                vm.screen = Screen.Agent("p2")
            }
            rule.onNodeWithText("Do not send").performClick()
            rule.onNodeWithTag("ask-approve").assertIsEnabled().performClick()
            rule.runOnIdle {
                assertEquals(emptyList<Any>(), batch.pending)
                assertEquals(listOf(next), batch.markedIn(listOf(next)))
                assertEquals(0, rig.a.answers.size + rig.a.decided.size)
            }
        } finally { rig.close() }
    }

    @Test fun aBatchFromTheListCanBeReopenedFromChat() {
        val rig = AskRig(BatchCode224Test.Tool())
        try {
            val vm = rig.vm
            val batch = vm.waiting.batch
            rig.a.ask("Q-1", tab = "other")
            rig.read()
            rig.send(rig.row("Q-1") to true, place = "list")
            batch.leave("list")
            vm.screen = Screen.Agent("p1")
            rule.setContent { AppScreens(vm) }
            rule.onNodeWithText("A batch waits for your code in Waiting on you.").assertIsDisplayed()
            rule.onNodeWithText("Open batch").performClick()
            rule.onNodeWithTag("code-field").assertIsDisplayed().performTextInput("123")
            rule.runOnIdle {
                assertEquals(Screen.Questions, vm.screen)
                assertEquals("Q-1", batch.pendingAt("list").single().row.item.id)
                assertEquals("123", batch.digits(rig.a.server.id))
            }
            rule.onNodeWithTag("code-back").performClick()
            rule.runOnIdle {
                assertEquals("", batch.digits(rig.a.server.id))
                assertEquals(0, rig.a.answers.size + rig.a.decided.size)
            }
        } finally { rig.close() }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h480dp")
    fun bottomChatLayoutKeepsTargetsStillWithASimulatedKeyboardInset() {
        val rig = AskRig(BatchCode224Test.Tool())
        try {
            val vm = rig.vm
            vm.screen = Screen.Agent("p1")
            rig.a.ask("Q-1")
            rig.read()
            rule.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    val keyboard = if (vm.waiting.batch.pending.isEmpty()) 0.dp else 330.dp
                    Column(Modifier.size(320.dp, 480.dp).windowInsetsPadding(WindowInsets(bottom = keyboard)),
                        verticalArrangement = Arrangement.Bottom) {
                        PaneAskCards(vm, "p1", rig.a.pane(), questionOpen = false)
                    }
                }
            }
            val approve = rule.onNodeWithTag("ask-approve")
            approve.performScrollTo()
            rule.mainClock.advanceTimeBy(600)
            fun bounds() = listOf("ask-approve", "ask-deny").map { rule.onNodeWithTag(it).getUnclippedBoundsInRoot() }
            val before = bounds()
            approve.performClick()
            assertEquals(before, bounds())
            rule.onNodeWithTag("send-marked").assertIsDisplayed().performClick()
            rule.onNode(hasScrollAction() and hasAnyDescendant(hasTestTag("code-field"))).assertIsDisplayed()
            rule.onNodeWithTag("code-field").performScrollTo().assertIsDisplayed()
            rule.onNodeWithTag("code-back").performScrollTo().assertIsDisplayed()
        } finally { rig.close() }
    }
}
