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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * 2.2.20 (the user, 2026-12-18: "I have to hide my keyboard to scroll the secret window"): a dialog is given only the room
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

    // ---- On its side: the keyboard leaves about 160 to 200 dp -------------------------------------

    /** [field] is tapped and typed in, and what is typed can be read: at least a line of it is in view, with both buttons. */
    private fun typesInView(field: String, vararg buttons: String) {
        rule.onNode(hasSetTextAction() and hasText(field)).performScrollTo().performClick().performTextInput("note")
        rule.waitForIdle()
        val line = rule.onNode(hasSetTextAction() and hasText("note")).fetchSemanticsNode().boundsInRoot.height / rule.density.density
        assertTrue("$line dp of the field in view", line >= 24f)
        for (b in buttons) rule.onNodeWithText(b).assertIsDisplayed()
    }

    @Config(qualifiers = "w320dp-h160dp")
    @Test fun theSecretDialogCanBeTypedInOnAPhoneOnItsSide() { secret(); typesInView("Label (optional)", "Save on server", "Cancel") }

    @Config(qualifiers = "w320dp-h200dp")
    @Test fun theSecretDialogCanBeTypedInWithALittleMoreRoom() { secret(); typesInView("Label (optional)", "Save on server", "Cancel") }

    @Config(qualifiers = "w320dp-h160dp")
    @Test fun theRelayDialogCanBeTypedInOnAPhoneOnItsSide() { relay(); typesInView("Prompt", "Send prompt", "Cancel") }

    @Config(qualifiers = "w320dp-h200dp")
    @Test fun theRelayDialogCanBeTypedInWithALittleMoreRoom() { relay(); typesInView("Prompt", "Send prompt", "Cancel") }

    @Config(qualifiers = "w320dp-h160dp")
    @Test fun theLowDialogStillHasItsTitle() {
        relay()
        rule.onNodeWithText("Send prompt to codex").performScrollTo().assertIsDisplayed()
    }
}
