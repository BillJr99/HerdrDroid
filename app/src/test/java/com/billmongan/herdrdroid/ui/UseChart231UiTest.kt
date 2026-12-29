package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.PlotPoint
import com.billmongan.herdrdroid.herdr.resetLabel
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.1: a usage chart marks now and the next reset, and says the reset. */
@RunWith(AndroidJUnit4::class)
class UseChart231UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val zone = ZoneId.systemDefault()
    private val now = LocalDateTime.of(2026, 6, 8, 12, 0).atZone(zone).toInstant().toEpochMilli()
    private val hour = 3_600_000L
    private val points = listOf(PlotPoint(now - 48 * hour, 10.0), PlotPoint(now - hour, 40.0))

    private fun show(reset: Long?, start: Long?) =
        rule.setContent { UseChart(points, reset = reset, start = start, now = now) }

    @Test fun firstReadingAlreadyHasAPaceLine() {
        rule.setContent {
            UseChart(listOf(PlotPoint(now, 35.0)), reset = now + 3 * hour, start = now - 2 * hour, now = now)
        }
        rule.onNodeWithText("Pro rata now 40% · dotted line").assertIsDisplayed()
    }

    @Test fun aKnownResetIsOnTheChartAndInItsDescription() {
        val reset = now + 72 * hour
        show(reset, reset - 168 * hour)
        val said = resetLabel(reset, now, zone, false)
        rule.onNodeWithText(said).assertIsDisplayed()
        rule.onNodeWithText("now").assertIsDisplayed()
        rule.onNodeWithContentDescription("Chart of use up to the next reset. $said.").assertExists()
    }

    @Test fun anUnknownResetLeavesTheChartEndingNow() {
        show(null, null)
        rule.onNodeWithText("now").assertIsDisplayed()
        rule.onNodeWithText("Resets", substring = true).assertDoesNotExist()
        rule.onNodeWithContentDescription("Chart of use over the last week").assertExists()
    }

    @Test fun halfwayThroughTheWindowShowsHalfTheBudget() {
        show(now + 72 * hour, now - 72 * hour)
        rule.onNodeWithText("Pro rata now 50%", substring = true).assertIsDisplayed()
    }

    @Test fun aResetAloneDoesNotMakeTheFirstReadingTheStart() {
        show(now + hour, null)
        rule.onNodeWithText("Pro rata", substring = true).assertDoesNotExist()
    }

    @Test fun anExpiredWindowHasNoPaceGuide() {
        show(now - hour, now - 72 * hour)
        rule.onNodeWithText("Pro rata", substring = true).assertDoesNotExist()
    }

    @Test fun absoluteTokenCountsHaveNoPaceGuide() {
        rule.setContent { UseChart(points, ofLimit = false, start = now - hour, reset = now + hour, now = now) }
        rule.onNodeWithText("Pro rata", substring = true).assertDoesNotExist()
    }

    @Test fun guideLinesAreLabelled() {
        show(null, null)
        // 6/6 at noon to 6/8 at noon: lines every six hours, the midnights named by their day.
        rule.onNodeWithText("Sun").assertIsDisplayed()
    }
}
