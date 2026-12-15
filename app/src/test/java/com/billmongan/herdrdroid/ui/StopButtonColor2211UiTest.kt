package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.IdleMainLooperRule
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.11 palette tokens, retained after the separate red Stop chip was removed at Bill's request
 * (HD2217 composer-stop slice): stopping now lives only in the composer (square when the draft is
 * blank, the blue Send menu's Stop when a draft is present). The token values are pinned here so
 * the palette remapping stays honest even though no surface draws them; the question cards keep
 * their orange.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class StopButtonColor2211UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @After fun resetPalette() {
        Palette.dark = false; Palette.variant = DarkPalette.STANDARD; Palette.lightVariant = LightPalette.STANDARD
    }

    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance().toDouble(); val lb = b.luminance().toDouble()
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** Runs [check] in every light and dark palette, with [Palette] set the way [HerdrTheme] sets it. */
    private fun everyPalette(check: (String) -> Unit) {
        Palette.dark = false
        LightPalette.entries.forEach { Palette.lightVariant = it; check("light ${it.label}") }
        Palette.dark = true
        DarkPalette.entries.forEach { Palette.variant = it; check("dark ${it.label}") }
    }

    /**
     * HD2217 composer-stop: with a draft present while the agent works, the square Stop is hidden
     * and the blue Send menu offers Stop instead, invoking the same guarded onStop exactly once;
     * "Send when idle" keeps its own callback and Send itself is untouched.
     */
    @Test fun workingWithDraftOffersStopOnlyInTheSendMenu() {
        var stops = 0
        var queued = 0
        var sent = 0
        rule.setContent {
            HerdrTheme(dark = false) {
                ChatComposer(
                    value = "draft text",
                    onValueChange = {},
                    placeholder = "Message",
                    canSend = true,
                    onSend = { sent++ },
                    working = true,
                    onStop = { stops++ },
                    steerLabel = "Steer",
                    onQueueWhenIdle = { queued++ },
                )
            }
        }
        // The square Stop is the blue button itself only while the draft is blank: with a draft
        // the button says Steer and Stop lives behind its menu, never as a second control.
        rule.onNodeWithContentDescription("Send options").assertExists().performClick()
        rule.onNodeWithText("Stop").assertIsDisplayed().performClick()
        assertEquals(1, stops)
        assertEquals(0, queued)
        assertEquals(0, sent)
        // Send when idle is still offered from the same menu, with its own callback.
        rule.onNodeWithContentDescription("Send options").performClick()
        rule.onNodeWithText("Send when idle").assertIsDisplayed().performClick()
        assertEquals(1, queued)
        assertEquals(1, stops)
        assertEquals(0, sent)
    }

    /** The square Stop is kept exactly as before for a blank draft while working. */
    @Test fun workingBlankDraftKeepsTheSquareStop() {
        var stops = 0
        var sent = 0
        rule.setContent {
            HerdrTheme(dark = false) {
                ChatComposer(
                    value = "",
                    onValueChange = {},
                    placeholder = "Message",
                    canSend = false,
                    onSend = { sent++ },
                    working = true,
                    onStop = { stops++ },
                )
            }
        }
        // No Steer surface and no menu Stop: the square itself is the only Stop, and it works
        // even though Send cannot go (canSend is false here).
        rule.onNodeWithContentDescription("Send options").assertDoesNotExist()
        rule.onNodeWithContentDescription("Send").assertDoesNotExist()
        rule.onNodeWithContentDescription("Stop").assertIsDisplayed().performClick()
        assertEquals(1, stops)
        assertEquals(0, sent)
    }

    /**
     * H1: a working draft with no steer label and no queue-when-idle (the Hermes shape, and a
     * non-steer agent chat) still reaches Stop through the split menu, exactly once.
     */
    @Test fun workingDraftWithoutSteerOrQueueStillOffersMenuStop() {
        var stops = 0
        var sent = 0
        rule.setContent {
            HerdrTheme(dark = false) {
                ChatComposer(
                    value = "draft text",
                    onValueChange = {},
                    placeholder = "Message Hermes",
                    canSend = true,
                    onSend = { sent++ },
                    working = true,
                    onStop = { stops++ },
                    steerLabel = null,
                    onQueueWhenIdle = null,
                )
            }
        }
        // H3: exactly one accessible Stop. The split surface shows even with neither steer nor
        // queue (Hermes, full Terminal, an answering chat): its menu Stop fires the guard once,
        // and there is no second Stop control (no square, no chip) anywhere on the surface.
        rule.onNodeWithContentDescription("Send options").assertExists().performClick()
        rule.onNodeWithText("Stop").assertIsDisplayed().performClick()
        assertEquals(1, stops)
        assertEquals(0, sent)
        rule.onNodeWithText("Send when idle").assertDoesNotExist()
        rule.onNodeWithContentDescription("Stop").assertDoesNotExist()
    }

    /**
     * M1: with a draft present, Stop stays reachable from the Send menu even when Send itself
     * cannot go (canSend false): the chevron opens, Stop fires once, Send never does.
     */
    @Test fun workingDraftMenuStopWorksWhenSendCannotGo() {
        var stops = 0
        var sent = 0
        var queued = 0
        rule.setContent {
            HerdrTheme(dark = false) {
                ChatComposer(
                    value = "draft text",
                    onValueChange = {},
                    placeholder = "Message",
                    canSend = false,
                    onSend = { sent++ },
                    working = true,
                    onStop = { stops++ },
                    steerLabel = "Steer",
                    onQueueWhenIdle = { queued++ },
                )
            }
        }
        rule.onNodeWithContentDescription("Send options").assertExists().performClick()
        rule.onNodeWithText("Stop").assertIsDisplayed().performClick()
        assertEquals(1, stops)
        assertEquals(0, sent)
        assertEquals(0, queued)
    }

    /** Normal Send is untouched: with no work running, Send goes out and Stop never appears. */
    @Test fun normalSendStillSendsAndShowsNoStop() {
        var stops = 0
        var sent = 0
        rule.setContent {
            HerdrTheme(dark = false) {
                ChatComposer(
                    value = "hello",
                    onValueChange = {},
                    placeholder = "Message",
                    canSend = true,
                    onSend = { sent++ },
                    working = false,
                    onStop = { stops++ },
                )
            }
        }
        rule.onNodeWithContentDescription("Send").assertIsDisplayed().performClick()
        assertEquals(1, sent)
        assertEquals(0, stops)
    }

    @Test fun stopTokensStayApartFromTheQuestionCards() = everyPalette { where ->
        // The tokens themselves are pinned by stopValuesArePinkRed; here only the separation
        // from the question cards' orange is asserted, in every palette.
        assertNotEquals(where, Palette.OrangeSoft, Palette.StopSoft)
        assertNotEquals(where, Palette.OrangeEdge, Palette.StopEdge)
        assertNotEquals(where, Palette.Orange, Palette.StopEdge)
        assertNotEquals(where, Palette.OrangeInk, Palette.StopInk)
    }

    @Test fun stopValuesArePinkRed() {
        Palette.dark = false
        assertEquals(Color(0xFFFFC2D4), Palette.StopSoft)
        assertEquals(Color(0xFF8A0033), Palette.StopInk)
        assertEquals(Color(0xFFE8618C), Palette.StopEdge)
        Palette.dark = true
        assertEquals(Color(0xFF5C1830), Palette.StopSoft)
        assertEquals(Color(0xFFFFB0C8), Palette.StopInk)
        assertEquals(Color(0xFFB03A62), Palette.StopEdge)
    }

    @Test fun stopIsRedAndReadableInEveryPalette() = everyPalette { where ->
        val soft = Palette.StopSoft
        assertTrue("$where: container should lean red, got $soft", soft.red > soft.green && soft.red > soft.blue)
        val ratio = contrast(Palette.StopInk, Palette.StopSoft)
        assertTrue("$where: Stop label contrast $ratio < 4.5", ratio >= 4.5)
    }

    /** The question cards' own colors are unchanged by 2.2.11. */
    @Test fun questionCardsKeepTheirOrange() {
        Palette.dark = false
        assertEquals(Color(0xFFE8833A), Palette.Orange)
        assertEquals(Color(0xFF9A3412), Palette.OrangeInk)
        assertEquals(Color(0xFFFFF3EA), Palette.OrangeSoft)
        assertEquals(Color(0xFFF2C9A8), Palette.OrangeEdge)
        Palette.dark = true
        assertEquals(Color(0xFFF0A060), Palette.Orange)
        assertEquals(Color(0xFFFFB27A), Palette.OrangeInk)
        assertEquals(Color(0xFF2E1F14), Palette.OrangeSoft)
        assertEquals(Color(0xFF5C3A20), Palette.OrangeEdge)
    }

    @Test fun questionBarStillShowsOnItsCard() {
        rule.setContent {
            HerdrTheme(dark = false) {
                CardOrTerminalBar(showingTerminal = true, agent = "claude", onBackToQuestion = {}, card = {})
            }
        }
        rule.onNodeWithText("claude is waiting for your answer").assertIsDisplayed()
        rule.onNodeWithText("Stop").assertDoesNotExist()
    }
}
