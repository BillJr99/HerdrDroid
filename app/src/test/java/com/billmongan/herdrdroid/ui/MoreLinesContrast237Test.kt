package com.billmongan.herdrdroid.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

import org.robolectric.annotation.Config

/**
 * 2.3.7 (the user: "the 'About N more lines' line is too quiet"): the expander now uses the link color,
 * Palette.Blue semibold like "Show all N lines". The chat shows it on the page background for an agent's
 * message and inside the own-message bubble, so the color has to keep WCAG AA (4.5:1) there in every
 * palette, light and dark.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class MoreLinesContrast237Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @After fun resetPalette() {
        Palette.dark = false; Palette.variant = DarkPalette.STANDARD; Palette.lightVariant = LightPalette.STANDARD
    }

    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance().toDouble(); val lb = b.luminance().toDouble()
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun assertSurfaces(theme: String) {
        listOf("the page" to Palette.Ground, "a card" to Palette.Card, "the own-message bubble" to Palette.Bubble)
            .forEach { (where, bg) ->
                val ratio = contrast(Palette.Blue, bg)
                assertTrue("$theme: the more-lines text on $where is $ratio:1", ratio >= 4.5)
            }
    }

    @Test fun moreLinesReadsOnEveryBubbleInBothThemes() {
        for (light in LightPalette.entries) {
            Palette.dark = false; Palette.lightVariant = light; Palette.variant = DarkPalette.STANDARD
            assertSurfaces("light ${light.label}")
        }
        for (dark in DarkPalette.entries) {
            Palette.dark = true; Palette.variant = dark; Palette.lightVariant = LightPalette.STANDARD
            assertSurfaces("dark ${dark.label}")
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun moreLinesIsPaintedInTheLinkColor() {
        Palette.dark = false; Palette.lightVariant = LightPalette.STANDARD; Palette.variant = DarkPalette.STANDARD
        rule.setContent { MoreLines(3) { } }
        rule.waitForIdle()
        rule.onNodeWithTag("message-more").assertIsDisplayed()
        val pixels = rule.onNodeWithTag("message-more").captureToImage().asAndroidBitmap()
        var exact = 0
        for (x in 0 until pixels.width) for (y in 0 until pixels.height) {
            if (pixels.getPixel(x, y) == Palette.Blue.toArgb()) exact++
        }
        assertTrue("the more-lines text is painted in Palette.Blue, $exact exact pixels", exact > 0)
    }
}
