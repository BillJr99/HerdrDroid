package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * hd2311-send: the agent chat Send label stays text at every width and letter
 * size, with the drop-down arrow on its right. The split surface used to show
 * an arrow-up icon instead of the label for a plain draft, and the options
 * arrow sat on the label's left; both now follow the brief. Every send mode
 * and action is preserved: plain Send, the Stop square, the split menu with
 * Steer, Queue and Stop items, and the explicit label button.
 *
 * Drives the real `ChatComposer` with synthetic drafts (no view model, no
 * network). The narrow-width case pins the composer to 280 dp at double
 * letters; the arrow-right check compares the label's and the arrow's
 * left-to-right centers, so it holds at any size.
 *
 * Wiring: none beyond the file. Runs in the plain unit-test task with the
 * other composer tests; needs no TOUR host, no emulator and no CI change.
 * `ChatSend2217Test.sendViaComposer` is updated in this patch because it
 * clicked the old icon-only affordance by content description.
 *
 * Limits: written read-only against 195888770; never executed here, so the
 * greens are inferred, not observed.
 */
@RunWith(AndroidJUnit4::class)
class SendLabel2311UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun composer(
        value: String,
        working: Boolean = false,
        onStop: (() -> Unit)? = null,
        steerLabel: String? = null,
        onSteer: (() -> Unit)? = null,
        onQueue: (() -> Unit)? = null,
        sendLabel: String? = null,
        onSend: () -> Unit = {},
    ) {
        rule.setContent {
            ChatComposer(
                value = value,
                onValueChange = {},
                placeholder = "Message test",
                canSend = value.isNotBlank(),
                onSend = onSend,
                working = working,
                onStop = onStop,
                steerLabel = steerLabel,
                onSteer = onSteer,
                onQueue = onQueue,
                sendLabel = sendLabel,
            )
        }
        rule.waitForIdle()
    }

    @Test fun splitSurfaceShowsLabelWithOptionsArrowOnItsRight() {
        var steered = false
        var sent = false
        composer("hello", working = true, onStop = {}, steerLabel = "Steer",
            onSteer = { steered = true }, onQueue = {}, onSend = { sent = true })
        rule.onNodeWithText("Steer").assertExists()
        rule.onNodeWithContentDescription("Send options").assertExists()
        val label = rule.onNodeWithText("Steer").fetchSemanticsNode().boundsInRoot
        val arrow = rule.onNodeWithContentDescription("Send options").fetchSemanticsNode().boundsInRoot
        assertTrue("options arrow sits right of the Send label", arrow.center.x > label.center.x)
        rule.onNodeWithContentDescription("Send options").performClick()
        rule.onNodeWithText("Steer (send immediately)").assertExists()
        rule.onNodeWithText("Queue (send when ready)").assertExists()
        rule.onNodeWithText("Stop").assertExists()
        rule.onNodeWithText("Steer (send immediately)").performClick()
        assertTrue("menu Steer steers", steered)
        assertTrue("menu Steer does not send", !sent)
    }

    @Test fun plainDraftShowsSendTextInsteadOfAnIcon() {
        var sent = false
        composer("hello", onSend = { sent = true })
        rule.onNodeWithText("Send").assertExists()
        rule.onNodeWithContentDescription("Send options").assertDoesNotExist()
        rule.onNodeWithText("Send").performClick()
        assertTrue("Send sends", sent)
    }

    @Test fun sendLabelStaysVisibleAtNarrowWidthAndLargeFont() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Box(Modifier.width(280.dp)) {
                    ChatComposer(
                        value = "hello",
                        onValueChange = {},
                        placeholder = "Message test",
                        canSend = true,
                        onSend = {},
                        working = true,
                        onStop = {},
                        steerLabel = "Steer",
                        onSteer = {},
                        onQueue = {},
                    )
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Steer").assertIsDisplayed()
        val label = rule.onNodeWithText("Steer").fetchSemanticsNode().boundsInRoot
        val arrow = rule.onNodeWithContentDescription("Send options").fetchSemanticsNode().boundsInRoot
        assertTrue("options arrow sits right of the Send label", arrow.center.x > label.center.x)
    }

    @Test fun stopModeKeepsSquareStopButton() {
        var stopped = false
        composer("", working = true, onStop = { stopped = true })
        rule.onNodeWithContentDescription("Stop").assertExists()
        rule.onNodeWithText("Send").assertDoesNotExist()
        rule.onNodeWithContentDescription("Send options").assertDoesNotExist()
        rule.onNodeWithContentDescription("Stop").performClick()
        assertTrue("Stop stops", stopped)
    }

    @Test fun explicitLabelKeepsItsOwnButton() {
        var sent = false
        composer("! ls", sendLabel = "Execute", onSend = { sent = true })
        rule.onNodeWithText("Execute").assertExists()
        rule.onNodeWithContentDescription("Send options").assertDoesNotExist()
        rule.onNodeWithText("Execute").performClick()
        assertTrue("Execute sends", sent)
    }
}
