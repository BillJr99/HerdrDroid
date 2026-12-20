package com.billmongan.herdrdroid.quota

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.ui.QuotaHoldsSection
import java.util.Locale
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2.19 (reviews of the quota holds list): a saved report that failed, or is too old to describe now, says so
 * with its age and never shows its figures as current holds; the percent has the same format on every phone.
 */
@RunWith(AndroidJUnit4::class)
class QuotaReportAge2219UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val sample = checkNotNull(javaClass.getResource("/quota/sample-report.json")).readText()
    private val sampleAt = 1796915208351L
    private val minute = 60_000L

    private fun show(json: String, now: Long) {
        val report = parseQuotaReport(json)
        rule.setContent { QuotaHoldsSection(report, now) }
    }

    private fun shows(text: String) = rule.onNodeWithText(text).assertExists()

    /** The figures stay readable, but no row says whether the pane is held. */
    private fun noCurrentHolds() {
        shows("97.3%")
        rule.onAllNodesWithText("yes").assertCountEquals(0)
        rule.onAllNodesWithText("no").assertCountEquals(0)
    }

    @Test fun aFreshReportShowsCurrentHoldsAndNoNote() {
        show(sample, sampleAt + 110 * minute)
        rule.onAllNodesWithText("yes").assertCountEquals(3)
        rule.onAllNodesWithText("no").assertCountEquals(5)
        rule.onAllNodesWithText("quota report", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("Quota check", substring = true).assertCountEquals(0)
    }

    // The report's own check runs every hour, but it reads some providers only once a day.
    @Test fun aProviderReadLongBeforeTheReportShowsItsOwnAge() {
        show(sample, sampleAt + 10 * minute)
        // 2.2.20: Antigravity's hold is its group with room (Claude and GPT, 1.71), not Gemini (59.8).
        shows("1.7% · 6h ago")
        shows("30% · 20h ago")
        shows("100% · 10h ago")
        // Read with the report, or with no time of their own: no age is made up for them.
        shows("97.3%")
        shows("83%")
        rule.onAllNodesWithText("ago", substring = true).assertCountEquals(3)
    }

    @Test fun anOldReportSaysItsAgeInsteadOfCurrentHolds() {
        show(sample, sampleAt + 190 * minute)
        shows("Old quota report · 3h ago")
        noCurrentHolds()
    }

    @Test fun aFailedReportSaysSoInsteadOfCurrentHolds() {
        show(sample.replace("\"error\": null", "\"error\": \"collect failed\""), sampleAt + 10 * minute)
        shows("Quota check failed · 10m ago")
        noCurrentHolds()
    }

    @Test fun aFailedReportWithNoFiguresIsStillShown() {
        val failed = """{"observed_at":1796915208,"error":"collect failed","providers":{}}"""
        assertTrue(parseQuotaReport(failed).shown)
        assertFalse(parseQuotaReport("""{"observed_at":1796915208,"error":null,"providers":{}}""").shown)
        show(failed, sampleAt + 10 * minute)
        shows("Quota check failed · 10m ago")
    }

    @Test fun aReportWithNoUsableTimeIsNotCurrent() {
        show(sample.replace("\"observed_at\": 1796915208.350942", "\"observed_at\": null"), sampleAt)
        shows("Quota report of unknown age")
        noCurrentHolds()
    }

    @Test fun aReportFromTheFutureIsNotCurrent() {
        show(sample, sampleAt - 10 * minute)
        shows("Quota report of unknown age")
        noCurrentHolds()
    }

    @Test fun thePercentHasTheSameFormatInEveryLocale() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            show(sample, sampleAt)
            shows("97.3%")
        } finally {
            Locale.setDefault(before)
        }
    }
}
