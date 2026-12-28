package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.AgentUseSummary
import com.billmongan.herdrdroid.herdr.ContextPart
import com.billmongan.herdrdroid.herdr.ContextParts
import com.billmongan.herdrdroid.herdr.KindDollars
import com.billmongan.herdrdroid.herdr.UseDollars
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.5: the agent token line on the card and the Usage screen. */
@RunWith(AndroidJUnit4::class)
class AgentUseViewsTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun dollars(total: Double, estimated: Boolean, known: Boolean = true) =
        UseDollars(total, KindDollars(0.0, 0.0, 0.0, 0.0), estimated, known, missing = !known, unpriced = if (known) emptyList() else listOf("m"))

    @Test fun a_first_read_shows_the_numbers_so_far() {
        rule.setContent { AgentUseLine(AgentUseSummary(10, 20, null, counting = true, read = true)) }
        rule.onNodeWithText("so far · still counting", substring = true).assertIsDisplayed()
    }

    @Test fun a_free_route_shows_zero_dollars() {
        rule.setContent { AgentUseLine(AgentUseSummary(10, 20, dollars(0.0, estimated = false), counting = false, read = true)) }
        rule.onNodeWithText(" · $0", substring = true).assertIsDisplayed()
    }

    @Test fun an_estimated_figure_says_so() {
        rule.setContent { AgentUseLine(AgentUseSummary(10, 20, dollars(1.5, estimated = true), counting = false, read = true)) }
        rule.onNodeWithText(" · $1.50 estimated", substring = true).assertIsDisplayed()
    }

    /** 2.3.6 (the user: "one column is smushed on the right"): the price shares the line's full width, on a narrow card too. */
    @Test fun a_long_count_never_squeezes_the_price() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f)) {
                Box(Modifier.width(280.dp)) {
                    AgentUseLine(AgentUseSummary(1_234_567_890, 9_876_543_210, dollars(12_345.67, estimated = true), counting = false, read = true))
                }
            }
        }
        val line = rule.onNode(hasText("Tokens today", substring = true) and hasText("estimated", substring = true))
        line.assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        line.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertTrue("${layout.lineCount} lines", layout.lineCount <= 3)
        val text = layout.layoutInput.text.text
        for (n in 1 until layout.lineCount) {
            val at = layout.getLineStart(n)
            assertTrue("line $n starts inside a word", text[at - 1].isWhitespace())
        }
    }

    @Test fun an_unread_agent_shows_nothing() {
        rule.setContent { AgentUseLine(AgentUseSummary(0, 0, null, counting = false, read = false)) }
        rule.onNodeWithText("Tokens today", substring = true).assertDoesNotExist()
    }

    /** hd238 B: an agent whose log has no numbers says exactly that, never a figure. */
    @Test fun an_agent_without_numbers_says_so() {
        rule.setContent { ContextPartsSheet(ContextParts("junie", null, emptyList())) {} }
        rule.onNodeWithText(ContextParts.NO_NUMBERS).assertIsDisplayed()
    }

    /** hd238 B: numbers from the log, characters as a share and an estimated token figure, plus the rest. */
    @Test fun the_sheet_shows_shares_estimates_and_the_rest() {
        val parts = ContextParts(
            "claude", 100L, listOf(
                ContextPart("/work/a.kt", 80),
                ContextPart("Your messages", 40),
                ContextPart("Pictures", 0, count = 2),
            ),
        )
        rule.setContent { ContextPartsSheet(parts) {} }
        rule.onNodeWithText("Last request: 100 tokens").assertIsDisplayed()
        rule.onNodeWithText("80 characters · about 20 tokens estimated · 66%", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Instructions, tools and the rest", substring = true).assertIsDisplayed()
        rule.onNodeWithText("about 70 tokens estimated", substring = true).assertIsDisplayed()
        rule.onNodeWithText("2 pictures").assertIsDisplayed()
    }

    /** hd238 B: the sheet comes only from its tap, never from a cached answer. */
    @Test fun theSheetNeedsTheTapNotJustACachedAnswer() {
        val parts = ContextParts("claude", 100L, listOf(ContextPart("Your messages", 8)))
        assertTrue(shouldShowPartsSheet(useOpen = true, parts = parts))
        assertFalse(shouldShowPartsSheet(useOpen = false, parts = parts))
        assertFalse(shouldShowPartsSheet(useOpen = true, parts = null))
    }

    /** hd238 B: estimates above the total say so instead of showing a negative rest. */
    @Test fun estimatesAboveTheLastRequestSaySo() {
        val parts = ContextParts("pi", 10L, listOf(ContextPart("Your messages", 8_000)))
        rule.setContent { ContextPartsSheet(parts) {} }
        rule.onNodeWithText("The parts are estimates and add up to more than the last request.").assertIsDisplayed()
        rule.onNodeWithText("Instructions, tools and the rest", substring = true).assertDoesNotExist()
    }

    /** hd238 B: the sheet still reads at the largest font in a narrow pane. */
    @Test fun the_sheet_fits_a_big_font_in_a_narrow_pane() {
        val parts = ContextParts(
            "codex", 4_000L, listOf(
                ContextPart("/work/" + "deep/".repeat(20) + "file.kt", 900),
                ContextPart("Agent's messages", 300),
            ), cut = true,
        )
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                Box(Modifier.width(300.dp)) { ContextPartsSheet(parts) {} }
            }
        }
        rule.onNodeWithText("Last request: 4000 tokens").assertIsDisplayed()
        rule.onNodeWithText("Stopped at 60 MB or 3 s; the oldest lines were left out.", substring = true).assertIsDisplayed()
        assertTrue("the sheet must scroll when the rows are taller than the dialog",
            rule.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty())
    }
}
