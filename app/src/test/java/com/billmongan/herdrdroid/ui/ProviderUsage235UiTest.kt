package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.providerusage.ProviderCard
import com.billmongan.herdrdroid.providerusage.ProviderLine
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.5: a provider card folds to one line, opens on a tap, and holds up at a large font. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h640dp")
class ProviderUsage235UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val card = ProviderCard(
        providerId = "claude",
        name = "Claude",
        lines = listOf(
            ProviderLine("Used (weekly)", "Shared pool · weekly", "10%", null, estimated = false, age = null, reset = "in 3 days"),
            ProviderLine("Limit", "Account", null, "needs a permission", estimated = false, age = null, reset = null),
        ),
        overlapNote = false,
        serverLabel = "Desk",
    )

    @Test
    fun foldedToSummaryThenExpandedAtLargeFont() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                ProviderCardView(card)
            }
        }
        rule.onNodeWithText("Claude").assertIsDisplayed()
        rule.onNodeWithText("10% +1 more").assertIsDisplayed()
        rule.onNodeWithContentDescription("Expand Claude").performClick()
        rule.onNodeWithText("Used (weekly)").assertIsDisplayed()
        rule.onNodeWithText("10%").assertIsDisplayed()
        rule.onNodeWithText("Not available · needs a permission").assertIsDisplayed()
        rule.onNodeWithText("From Desk").assertIsDisplayed()
    }

    @Test
    fun overlapNoteIsVisibleWhenRowsShareAGroup() {
        val overlap = card.copy(overlapNote = true)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                ProviderCardView(overlap)
            }
        }
        rule.onNodeWithContentDescription("Expand Claude").performClick()
        rule.onNodeWithText(OVERLAP_NOTE).assertIsDisplayed()
    }
}
