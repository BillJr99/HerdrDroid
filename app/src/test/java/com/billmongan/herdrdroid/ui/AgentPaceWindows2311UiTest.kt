package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneQuotaHold
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.footerModel
import com.billmongan.herdrdroid.herdr.shownPaneQuota
import com.billmongan.herdrdroid.quota.parseQuotaReport
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Each active quota window has its own visible percentage, pace and accessible elapsed time. */
@RunWith(AndroidJUnit4::class)
class AgentPaceWindows2311UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val pane = Pane("w2:p7", "w2:t4", "w2", "agy", Status.IDLE, "agy", "/fixture", scrollOffset = 0, terminalId = "t4")

    private fun paceReading(
        now: Instant,
        geminiFiveHour: Pair<Double, Long>, geminiWeek: Pair<Double, Long>,
        claudeFiveHour: Pair<Double, Long>, claudeWeek: Pair<Double, Long>,
    ): QuotaReading {
        val obs = now.minusSeconds(60).epochSecond
        fun window(scope: String, seconds: Long, used: Double, reset: Long) =
            """{"scope":"$scope","duration_seconds":$seconds,"used_percent":$used,"reset_at":$reset,"reset_label":null}"""
        val json = """{"observed_at":$obs,"providers":{"gemini":{"observed_at":$obs,"source":"agy-usage-cli","windows":[
            ${window("gemini-shared", 604800, geminiWeek.first, geminiWeek.second)},
            ${window("gemini-shared", 18000, geminiFiveHour.first, geminiFiveHour.second)},
            ${window("claude-gpt-shared", 604800, claudeWeek.first, claudeWeek.second)},
            ${window("claude-gpt-shared", 18000, claudeFiveHour.first, claudeFiveHour.second)}
        ]}}}"""
        return parseQuotaReport(json).readings.getValue("agy")
    }

    private fun show(reading: QuotaReading, model: String?) {
        val figure = shownPaneQuota(reading, pane, model)
        rule.setContent { AgentQuota(figure, reading, model = model, hold = null, agent = "agy") }
    }

    @Test fun museNativeWindowShowsItsOwnPaceBesideTheWeek() {
        val now = Instant.now().epochSecond
        val json = """{"observed_at":$now,"providers":{"muse":{"windows":[
            {"scope":"all","period":"native window","used_percent":80,"reset_at":${now + 7200}},
            {"scope":"all","period":"weekly","used_percent":20,"reset_at":${now + 302400}}
        ]}}}"""
        val reading = parseQuotaReport(json).readings.getValue("muse")
        val figure = shownPaneQuota(reading, pane.copy(agent = "muse"))
        rule.setContent { AgentQuota(figure, reading, model = null, hold = null, agent = "muse") }
        rule.onNodeWithContentDescription("Ahead of pace (5h), 80% used, 60% elapsed").assertExists()
        rule.onNodeWithContentDescription("Behind pace (week), 20% used, 50% elapsed").assertExists()
        rule.onNodeWithText("Pace unavailable").assertDoesNotExist()
    }

    @Test fun unusedMuseWindowsPreviewIndependentlyWithoutAnAgyGroup() {
        val now = Instant.now().epochSecond
        val json = """{"observed_at":$now,"providers":{"muse":{"windows":[
            {"scope":"all","period":"native window","used_percent":0},
            {"scope":"all","period":"weekly","used_percent":0}
        ]}}}"""
        val reading = parseQuotaReport(json).readings.getValue("muse")
        val figure = shownPaneQuota(reading, pane.copy(agent = "muse"), null)
        rule.setContent { AgentQuota(figure, reading, model = null, hold = null, agent = "muse") }
        rule.onNodeWithContentDescription("If started now (5h), 0% used").assertExists()
        rule.onNodeWithContentDescription("If started now (week), 0% used").assertExists()
    }

    @Test fun unusedClaudeFiveHourShowsPreviewBesideRealWeeklyPace() {
        val now = Instant.now()
        val reading = paceReading(now,
            geminiFiveHour = 85.0 to now.plusSeconds(3600).epochSecond,
            geminiWeek = 30.0 to now.plusSeconds(423360).epochSecond,
            claudeFiveHour = 0.0 to 0L,
            claudeWeek = 10.0 to now.plusSeconds(302400).epochSecond)
        show(reading, "GPT-6")
        rule.onNodeWithContentDescription("If started now (5h), 0% used").assertExists()
        rule.onNodeWithContentDescription("Behind pace (week), 10% used, 50% elapsed").assertExists()
        rule.onNodeWithText("85%").assertDoesNotExist()
    }

    @Test fun missingClaudeResetsKeepBothBarsWithoutBorrowingGeminiPace() {
        val now = Instant.now()
        val reading = paceReading(now,
            geminiFiveHour = 85.0 to now.plusSeconds(3600).epochSecond,
            geminiWeek = 30.0 to now.plusSeconds(423360).epochSecond,
            claudeFiveHour = 20.0 to now.plusSeconds(3600).epochSecond,
            claudeWeek = 10.0 to now.plusSeconds(423360).epochSecond)
        show(reading.copy(items = reading.items.map {
            if (it.group == "claude-gpt-shared") it.copy(resets = null) else it
        }), "GPT-6")
        rule.onNodeWithContentDescription("Reset unknown (5h), 20% used").assertExists()
        rule.onNodeWithContentDescription("Reset unknown (week), 10% used").assertExists()
        rule.onNodeWithText("85%").assertDoesNotExist()
    }

    @Test fun fiveHourRowShowsBarElapsedAndDirection() {
        val now = Instant.now()
        val reading = paceReading(now,
            geminiFiveHour = 85.0 to now.plusSeconds(3600).epochSecond,
            geminiWeek = 30.0 to now.plusSeconds(423360).epochSecond,
            claudeFiveHour = 20.0 to now.plusSeconds(3600).epochSecond,
            claudeWeek = 10.0 to now.plusSeconds(423360).epochSecond)
        show(reading, "Gemini Neon · high")
        rule.onNodeWithTag("agent-pace-bar-5h").assertIsDisplayed()
        rule.onNodeWithTag("agent-pace-bar-week").assertIsDisplayed()
        rule.onNodeWithText("85%").assertIsDisplayed()
        rule.onNodeWithText("30%").assertIsDisplayed()
        rule.onNodeWithText("Ahead of pace").assertIsDisplayed()
        rule.onNodeWithText("5h", substring = false).assertExists()
        rule.onNodeWithContentDescription("Ahead of pace (5h)", substring = true).assertExists()
        rule.onNodeWithContentDescription("85% used", substring = true).assertExists()
        rule.onNodeWithContentDescription("80% elapsed", substring = true).assertExists()
    }

    @Test fun weekRowShowsBarElapsedAndDirection() {
        val now = Instant.now()
        val reading = paceReading(now,
            geminiFiveHour = 30.0 to now.plusSeconds(1800).epochSecond,
            geminiWeek = 85.0 to now.plusSeconds(544320).epochSecond,
            claudeFiveHour = 20.0 to now.plusSeconds(3600).epochSecond,
            claudeWeek = 10.0 to now.plusSeconds(423360).epochSecond)
        show(reading, "Gemini Neon · high")
        rule.onNodeWithText("week", substring = false).assertExists()
        rule.onNodeWithContentDescription("Ahead of pace (week)", substring = true).assertExists()
        rule.onNodeWithContentDescription("85% used", substring = true).assertExists()
        rule.onNodeWithContentDescription("10% elapsed", substring = true).assertExists()
    }

    @Test fun agyShowsOnlyTheActiveModelGroup() {
        val now = Instant.now()
        val reading = paceReading(now,
            geminiFiveHour = 20.0 to now.plusSeconds(3600).epochSecond,
            geminiWeek = 10.0 to now.plusSeconds(544320).epochSecond,
            claudeFiveHour = 100.0 to now.plusSeconds(3600).epochSecond,
            claudeWeek = 50.0 to now.plusSeconds(423360).epochSecond)
        show(reading, "Gemini Neon · high")
        // The full Claude/GPT 5-hour window must not pace, hold or figure a Gemini pane.
        rule.onNodeWithContentDescription("On pace (week)", substring = true).assertExists()
        rule.onNodeWithText("week", substring = false).assertExists()
        rule.onNodeWithContentDescription("10% used", substring = true).assertExists()
        rule.onNodeWithContentDescription("10% elapsed", substring = true).assertExists()
        rule.onNodeWithText("At limit", substring = true).assertDoesNotExist()
        rule.onNodeWithText("100%", substring = true).assertDoesNotExist()
    }

    @Test fun missingModelStaysSilentOnGroupedAgy() {
        val now = Instant.now()
        val reading = paceReading(now,
            geminiFiveHour = 85.0 to now.plusSeconds(3600).epochSecond,
            geminiWeek = 30.0 to now.plusSeconds(423360).epochSecond,
            claudeFiveHour = 20.0 to now.plusSeconds(3600).epochSecond,
            claudeWeek = 10.0 to now.plusSeconds(423360).epochSecond)
        show(reading, null)
        rule.onNodeWithText("Quota depends on the model", substring = true).assertDoesNotExist()
        rule.onNodeWithText("5h", substring = false).assertDoesNotExist()
        rule.onNodeWithText("week", substring = false).assertDoesNotExist()
        rule.onNodeWithText("Above pace", substring = true).assertDoesNotExist()
        rule.onNodeWithText("On pace", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Behind pace", substring = true).assertDoesNotExist()
    }

    @Test fun switchingModelsSwitchesThePaceGroup() {
        val now = Instant.now()
        val reading = paceReading(now,
            geminiFiveHour = 85.0 to now.plusSeconds(3600).epochSecond,
            geminiWeek = 30.0 to now.plusSeconds(423360).epochSecond,
            claudeFiveHour = 30.0 to now.plusSeconds(1800).epochSecond,
            claudeWeek = 85.0 to now.plusSeconds(544320).epochSecond)
        val model = mutableStateOf(footerModel("agy", "? for shortcuts       accept-edits · Gemini Neon · medium"))
        val figure = { shownPaneQuota(reading, pane, model.value) }
        rule.setContent { AgentQuota(figure(), reading, model = model.value, hold = null, agent = "agy") }
        rule.onNodeWithContentDescription("Ahead of pace (5h)", substring = true).assertExists()
        rule.onNodeWithContentDescription("85% used", substring = true).assertExists()
        rule.onNodeWithContentDescription("80% elapsed", substring = true).assertExists()
        rule.runOnIdle { model.value = footerModel("agy", "esc to cancel       plan · Claude Opus 5.5 · medium") }
        rule.onNodeWithContentDescription("Ahead of pace (week)", substring = true).assertExists()
        rule.onNodeWithContentDescription("10% elapsed", substring = true).assertExists()
        rule.onNodeWithContentDescription("Ahead of pace (5h)", substring = true).assertDoesNotExist()
    }

    @Test fun claudeGroupIgnoresAFulGeminiWindow() {
        val now = Instant.now()
        val reading = paceReading(now,
            geminiFiveHour = 100.0 to now.plusSeconds(3600).epochSecond,
            geminiWeek = 50.0 to now.plusSeconds(423360).epochSecond,
            claudeFiveHour = 20.0 to now.plusSeconds(3600).epochSecond,
            claudeWeek = 10.0 to now.plusSeconds(544320).epochSecond)
        show(reading, "Claude Opus 5.5 · medium")
        rule.onNodeWithContentDescription("On pace (week)", substring = true).assertExists()
        rule.onNodeWithText("week", substring = false).assertExists()
        rule.onNodeWithContentDescription("10% used", substring = true).assertExists()
        rule.onNodeWithContentDescription("10% elapsed", substring = true).assertExists()
        rule.onNodeWithText("At limit", substring = true).assertDoesNotExist()
        rule.onNodeWithText("100%", substring = true).assertDoesNotExist()
    }

    @Test fun heldPaneOnANoPlanRouteShowsOnlyTheHold() {
        val now = Instant.now()
        rule.setContent {
            AgentQuota(figure = null, reading = null, model = null,
                hold = PaneQuotaHold(until = null, observed = now), agent = "pi")
        }
        rule.onNodeWithText("Held").assertExists()
        rule.onNodeWithText("No plan quota").assertDoesNotExist()
        rule.onNodeWithText("Quota unknown").assertDoesNotExist()
        rule.onNodeWithText("No quota to read").assertDoesNotExist()
    }
}
