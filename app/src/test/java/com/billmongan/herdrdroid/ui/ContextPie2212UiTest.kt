package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContextPie2212UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun showsTheCaptionAndPercentWithADescription() {
        rule.setContent { ContextPie(42.0) }
        rule.onNodeWithText("context 42%").assertIsDisplayed()
        rule.onNodeWithText("context 42%", useUnmergedTree = false)
            .assertContentDescriptionContains("42 percent", substring = true)
    }

    @Test fun descriptionNamesTheWindowWhenKnown() {
        rule.setContent { ContextPie(23.0, window = 1_000_000L) }
        rule.onNodeWithText("context 23%").assertContentDescriptionContains("of 1M", substring = true)
    }

    @Test fun highReadingsMentionTheHandoff() {
        rule.setContent { ContextPie(78.0) }
        rule.onNodeWithText("context 78%").assertContentDescriptionContains("handoff", substring = true)
    }
}
