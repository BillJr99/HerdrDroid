package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.20: an open menu keeps the items it opened with, each in its place; one that no longer applies is grey. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class StableMenus2220Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val fired = mutableListOf<String>()
    private var sends by mutableStateOf(false)
    private var edits by mutableStateOf(true)
    private var sendLabel by mutableStateOf("Send immediately")
    private var working by mutableStateOf(true)
    private var steers by mutableStateOf(true)

    private fun item(label: String): SemanticsNodeInteraction = rule.onNode(hasText(label) and hasAnyAncestor(isPopup()))
    private fun SemanticsNodeInteraction.place(): Offset = fetchSemanticsNode().positionOnScreen
    private fun changed(change: () -> Unit) { rule.runOnIdle(change); rule.waitForIdle() }

    private fun openRowMenu() {
        rule.setContent {
            PendingMessageRow(title = "Queued", text = "a queued hello", onRemove = { fired += "remove" }, sendLabel = "Send immediately",
                onSend = {}, forceSendMenu = true, menuSendLabel = sendLabel, onMenuSend = if (sends) ({ fired += "send" }) else null,
                onEdit = if (edits) ({ fired += "edit" }) else null)
        }
        rule.onNodeWithText("a queued hello").performTouchInput { longClick() }
    }

    @Test fun aSendThatBecomesPossibleDoesNotMoveTheOpenRowMenu() {
        openRowMenu()
        val before = listOf("Edit", "Copy", "Share", "Remove").map { item(it).place() }
        changed { sends = true }
        item("Send immediately").assertDoesNotExist()
        assertEquals(before, listOf("Edit", "Copy", "Share", "Remove").map { item(it).place() })
    }

    @Test fun itemsThatNoLongerApplyStayGreyInTheOpenRowMenu() {
        sends = true
        openRowMenu()
        val all = listOf("Send immediately", "Edit", "Copy", "Share", "Remove")
        val before = all.map { item(it).place() }
        changed { sends = false; edits = false }
        assertEquals(before, all.map { item(it).place() })
        for (gone in listOf("Send immediately", "Edit")) {
            item(gone).assertIsNotEnabled()
            item(gone).performTouchInput { down(center); up() }
        }
        rule.runOnIdle { assertEquals(emptyList<String>(), fired.toList()) }
        item("Remove").performClick()
        rule.runOnIdle { assertEquals(listOf("remove"), fired.toList()) }
    }

    @Test fun theSendItemDoesNotTurnIntoAnotherActionWhileTheRowMenuIsOpen() {
        sends = true
        openRowMenu()
        changed { sendLabel = "Resend" }
        item("Resend").assertDoesNotExist()
        item("Send immediately").assertIsNotEnabled()
    }

    private fun openSendMenu() {
        rule.setContent {
            ChatComposer(value = "a draft", onValueChange = {}, placeholder = "Message", canSend = true, onSend = { fired += "queue" },
                working = working, onStop = { fired += "stop" }, onSteer = if (steers) ({ fired += "steer" }) else null, compact = true)
        }
        rule.onNodeWithContentDescription("Send options").performClick()
    }

    @Test fun stopKeepsItsPlaceWhenSteerNoLongerApplies() {
        openSendMenu()
        val stop = item("Stop").place()
        changed { steers = false }
        assertEquals(stop, item("Stop").place())
        item("Steer (send immediately)").assertIsNotEnabled()
        item("Stop").assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(listOf("stop"), fired.toList()) }
    }

    @Test fun theSendMenuDoesNotOpenAgainByItselfAtTheNextTurn() {
        openSendMenu()
        changed { working = false }
        item("Stop").assertDoesNotExist()
        changed { working = true }
        item("Stop").assertDoesNotExist()
        rule.onNodeWithContentDescription("Send options").performClick()
        item("Stop").assertExists()
    }

    /** 2.2.32: the button sends now, and Queue is a menu item that stays in place, grey, once it no longer applies. */
    @Test fun queueIsInTheMenuWhenTheButtonSendsNow() {
        rule.setContent {
            ChatComposer(value = "a draft", onValueChange = {}, placeholder = "Message", canSend = true, onSend = { fired += "steer" },
                working = working, onStop = { fired += "stop" }, onQueue = if (steers) ({ fired += "queue" }) else null, compact = true)
        }
        val button = rule.onNodeWithText("Send")
        assertEquals("Send immediately", button.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].label)
        button.performClick()
        rule.onNodeWithContentDescription("Send options").performClick()
        item("Steer (send immediately)").assertDoesNotExist()
        item("Queue (send when ready)").performClick()
        rule.runOnIdle { assertEquals(listOf("steer", "queue"), fired.toList()) }
        rule.onNodeWithContentDescription("Send options").performClick()
        val stop = item("Stop").place()
        changed { steers = false }
        assertEquals(stop, item("Stop").place())
        item("Queue (send when ready)").assertIsNotEnabled()
    }
}
