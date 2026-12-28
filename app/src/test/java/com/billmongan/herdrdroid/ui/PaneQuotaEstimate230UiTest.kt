package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneQuotaReading
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Status
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.0: an estimated quota figure is marked on screen and spoken, while a real one is not. */
@RunWith(AndroidJUnit4::class)
class PaneQuotaEstimate230UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun show(estimated: Boolean) {
        rule.setContent {
            PaneQuotaText(PaneQuotaReading(55.0, Instant.now(), window = "week", estimated = estimated))
        }
    }

    @Test fun estimatedFigureSaysSoAndIsSpoken() {
        show(true)
        rule.onNodeWithText("Quota week 55% (estimated)").assertExists()
        rule.onNodeWithContentDescription("Quota week 55% (estimated), estimated").assertExists()
    }

    @Test fun statusComparesTheRealPercentOfTheShownWindow() {
        val now = Instant.parse("2026-12-28T00:00:00Z")
        val reading = QuotaReading(now.toEpochMilli(), listOf(QuotaItem("Claude weekly", 80.0, null)))
        val figure = PaneQuotaReading(99.0, now, window = "week", estimated = true, realPercent = 80.0)
        assertEquals("80% used", quotaStatus(figure, reading, null, now, agent = "claude"))
        val weekly = reading.copy(items = listOf(QuotaItem("Claude weekly", 80.0, "2027-01-01T00:00:00Z")))
        assertEquals("Above pace (week)", quotaStatus(figure, weekly, null, now, agent = "claude"))
    }

    @Test fun realFigureStaysPlain() {
        show(false)
        rule.onNodeWithText("Quota week 55%").assertExists()
        rule.onNodeWithText("Quota week 55% (estimated)").assertDoesNotExist()
    }
}
