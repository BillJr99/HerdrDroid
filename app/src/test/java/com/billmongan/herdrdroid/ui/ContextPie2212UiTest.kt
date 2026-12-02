package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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

    @Test fun showsOnlyThePieUntilTappedAndKeepsADescription() {
        rule.setContent { ContextPie(42.0) }
        rule.onNodeWithTag("context-pie")
            .assertIsDisplayed()
            .assertContentDescriptionContains("42 percent", substring = true)
        rule.onNodeWithText("context 42%").assertDoesNotExist()
        rule.onNodeWithTag("context-pie").performClick()
        rule.onNodeWithText("context 42%").assertIsDisplayed()
    }

    @Test fun descriptionNamesTheWindowWhenKnown() {
        rule.setContent { ContextPie(23.0, window = 1_000_000L) }
        rule.onNodeWithTag("context-pie").assertContentDescriptionContains("of 1M", substring = true)
    }

    @Test fun highReadingsMentionTheHandoff() {
        rule.setContent { ContextPie(78.0) }
        rule.onNodeWithTag("context-pie").assertContentDescriptionContains("handoff", substring = true)
    }
}
