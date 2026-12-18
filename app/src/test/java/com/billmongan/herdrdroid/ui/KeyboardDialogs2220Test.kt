package com.billmongan.herdrdroid.ui

import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.RelayResult
import com.billmongan.herdrdroid.herdr.SecretTarget
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * 2.2.20 (Bill, 2026-12-18: "I have to hide my keyboard to scroll the secret window"): a dialog is given only the room
 * above the keyboard, and what does not fit there scrolls between its title and its buttons. Robolectric has no
 * keyboard, so one half checks what the app asks Android for, and the other half gives the dialog a window as high as
 * the room a keyboard leaves on a 320 x 640 dp phone.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h360dp")
class KeyboardDialogs2220Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun secret() = rule.setContent {
        val target = SecretTarget("s1", "p1", "Lab", "Claude")
        SendSecretDialog(listOf(target), target, { _, _, _ -> true }, { _, _, _ -> true }, {})
    }

    private fun relay() = rule.setContent {
        PromptRelayDialog("codex", checking = false, available = false, onDismiss = {}, onSend = { RelayResult.SENT }, onSent = {})
    }

    private fun asksForTheRoomAboveTheKeyboard() = rule.runOnIdle {
        val mode = checkNotNull(ShadowDialog.getLatestDialog().window).attributes.softInputMode
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE, mode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST)
    }

    @Test fun theSecretDialogIsGivenTheRoomAboveTheKeyboard() { secret(); asksForTheRoomAboveTheKeyboard() }

    @Test fun anyOtherDialogIsToo() { relay(); asksForTheRoomAboveTheKeyboard() }

    private fun everythingInTheSecretDialogIsInReach() {
        secret()
        rule.onNode(hasSetTextAction() and hasText("Label (optional)")).performScrollTo().performClick().performTextInput("note")
        rule.onNode(hasSetTextAction() and hasText("note")).assertIsDisplayed()
        for (last in listOf("Saved in ~/", "Send it to", "Session: ")) rule.onNodeWithText(last, substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Save on server").assertIsDisplayed()
        rule.onNodeWithText("Cancel").assertIsDisplayed()
    }

    @Test fun theSecretDialogScrollsBetweenItsTitleAndButtons() = everythingInTheSecretDialogIsInReach()

    @Test fun theSecretDialogScrollsWithLargeText() {
        RuntimeEnvironment.setFontScale(1.3f)
        everythingInTheSecretDialogIsInReach()
    }

    @Test fun theSecretDialogScrollsWithTheLargestText() {
        RuntimeEnvironment.setFontScale(2f)
        everythingInTheSecretDialogIsInReach()
    }

    @Test fun theRelayDialogScrollsToItsMessage() {
        RuntimeEnvironment.setFontScale(2f)
        relay()
        rule.onNodeWithText("Destination unavailable", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Send prompt").assertIsDisplayed()
        rule.onNodeWithText("Cancel").assertIsDisplayed()
    }
}
