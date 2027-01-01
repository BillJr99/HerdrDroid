package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ui.PaneAskCards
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
            // A question opens over the chat: the card that was on screen stays placed.
            question = true
            rig.idle()
            rule.onNodeWithTag("ask-approve").assertExists()
            restore.emulateSavedInstanceStateRestore()
            rule.onNodeWithTag("ask-approve").assertExists()
        } finally { rig.close() }
    }
}
