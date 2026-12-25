package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.providerusage.ProviderCard
import com.billmongan.herdrdroid.providerusage.ProviderLine
import com.billmongan.herdrdroid.providerusage.SourcedUsage
import com.billmongan.herdrdroid.providerusage.parseProviderUsage
import com.billmongan.herdrdroid.providerusage.providerSections
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.5: a provider card folds to one line, opens on a tap, holds up at a large font and at 320 and 411 dp. */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalRoborazziApi::class)
@Config(qualifiers = "w320dp-h640dp")
class ProviderUsage235UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val sample: String =
        checkNotNull(javaClass.getResource("/provider-usage/sample.json")).readText()

    private val card = ProviderCard(
        providerId = "claude",
        name = "Claude",
        lines = listOf(
            ProviderLine("Used (weekly)", "Shared pool", "10%", null, estimated = false, age = null, reset = "resets in 3d", metric = "used_percent"),
            ProviderLine("Limit", "Account", null, "this provider has no way to read it", estimated = false, age = null, reset = null, metric = "limit"),
        ),
        overlapNote = false,
        serverLabel = "Desk",
        hasFigure = true,
    )

    @Test
    fun foldedToSummaryThenExpandedAtLargeFont() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                HerdrTheme(dark = false) { ProviderCardView(card) }
            }
        }
        rule.onNodeWithText("Claude").assertIsDisplayed()
        rule.onNodeWithText("Used (weekly) 10%").assertIsDisplayed()
        rule.onNodeWithContentDescription("Expand Claude").performClick()
        rule.onNodeWithText("Used (weekly)").assertIsDisplayed()
        rule.onNodeWithText("10%").assertIsDisplayed()
        rule.onNodeWithText("Not available · this provider has no way to read it").assertIsDisplayed()
        rule.onNodeWithText("From Desk").assertIsDisplayed()
    }

    @Test
    fun overlapNoteIsVisibleWhenRowsShareAGroup() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                HerdrTheme(dark = false) { ProviderCardView(card.copy(overlapNote = true)) }
            }
        }
        rule.onNodeWithContentDescription("Expand Claude").performClick()
        rule.onNodeWithText(OVERLAP_NOTE).assertIsDisplayed()
    }

    @Test
    fun unavailableProvidersFoldToOneCountedLine() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                HerdrTheme(dark = false) {
                    UnavailableProvidersView(listOf(card.copy(providerId = "xiaomi_mimo", name = "Xiaomi MiMo")))
                }
            }
        }
        rule.onNodeWithText("Not available").assertIsDisplayed()
        rule.onNodeWithText("1").assertIsDisplayed()
        rule.onNodeWithContentDescription("Expand not available").performClick()
        rule.onNodeWithText("1 shown").assertIsDisplayed()
    }

    /** Pictures at the two widths Bill reads, with the real fixture and a large font. */
    @Test
    fun picturesAt320And411DpWithTheNewSample() {
        val sections = providerSections(
            listOf(SourcedUsage("s1", "Desk", parseProviderUsage(sample, allowSynthetic = true))),
            System.currentTimeMillis(),
        )
        for (width in listOf(320, 411)) {
            rule.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    HerdrTheme(dark = false) {
                        Box(
                            Modifier.width(width.dp).height(1200.dp).background(Palette.Ground).testTag("phone"),
                        ) {
                            Column(
                                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                sections.forEach { section ->
                                    Text(section.group.title, color = Palette.Ink, fontWeight = FontWeight.SemiBold)
                                    section.cards.take(4).forEach { ProviderCardView(it) }
                                    if (section.unavailable.isNotEmpty()) {
                                        UnavailableProvidersView(section.unavailable.take(2))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            rule.waitForIdle()
            rule.onNodeWithTag("phone").captureRoboImage(
                "build/reports/tests/provider-usage/cards-$width.png",
                roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record),
            )
            // The first card of the first group is on screen and its summary is whole.
            val first = sections.first().cards.first()
            rule.onNodeWithText(first.name).assertIsDisplayed()
        }
    }
}
