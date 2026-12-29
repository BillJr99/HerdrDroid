package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.holdReset
import com.billmongan.herdrdroid.herdr.shownPaneQuota
import com.billmongan.herdrdroid.quota.parseQuotaReport
import com.billmongan.herdrdroid.store.Server
import java.time.Instant
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.8 (hd238-agy-5h-quota): Usage screen and AgentQuota row against the 4-window Antigravity report.
 * Proves all 4 windows and their resets render on UsageScreen, and a full Gemini 5-hour window holds
 * only a Gemini pane (never marking a Claude Opus pane as "At limit" or "Held").
 */
@RunWith(AndroidJUnit4::class)
class AgyFiveHourQuota238UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "hd238-agy", name = "Usage Box", host = "127.0.0.1", port = 1, user = "fix", herdrPath = "/fixture/herdr")
    private val agyPane = Pane("w2:p7", "w2:t4", "w2", "agy", Status.IDLE, "agy", "/fixture", scrollOffset = 0, terminalId = "t4")

    @After fun tearDown() { vm.clearForTest() }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        val f = vm.javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (f.get(vm) as MutableState<Any?>).value = value
    }

    private fun fixtureReading(now: Instant): Pair<com.billmongan.herdrdroid.herdr.QuotaReading, List<Instant>> {
        val obs = now.minusSeconds(60)
        val g5 = now.plusSeconds(40 * 60)
        val gW = now.plusSeconds(3 * 86_400)
        val c5 = now.plusSeconds(4 * 3600)
        val cW = now.plusSeconds(5 * 86_400)
        val json = """{"observed_at":${obs.epochSecond},"providers":{"gemini":{"observed_at":${obs.epochSecond},"source":"agy-usage-cli","windows":[
            {"scope":"gemini-shared","duration_seconds":604800,"used_percent":49.5,"reset_at":${gW.epochSecond},"reset_label":null},
            {"scope":"gemini-shared","duration_seconds":18000,"used_percent":100.0,"reset_at":${g5.epochSecond},"reset_label":null},
            {"scope":"claude-gpt-shared","duration_seconds":604800,"used_percent":50.0,"reset_at":${cW.epochSecond},"reset_label":null},
            {"scope":"claude-gpt-shared","duration_seconds":18000,"used_percent":12.0,"reset_at":${c5.epochSecond},"reset_label":null}
        ]}}}"""
        return parseQuotaReport(json).readings.getValue("agy") to listOf(gW, g5, cW, c5)
    }

    @Test fun unusedClaudeFiveHourShowsPaceWithoutClaimingAReset() {
        val reading = fixtureReading(Instant.now()).first
        val items = reading.items.map {
            if (it.group == "claude-gpt-shared" && it.durationSeconds == 18000L)
                it.copy(usedPercent = 0.0, resets = null) else it
        }
        state("current", server)
        state("link", Link.CONNECTED)
        state("panes", listOf(agyPane))
        state("models", mapOf(agyPane.id to "Claude Sonnet 5.5"))
        state("quotas", mapOf("agy" to reading.copy(items = items)))
        rule.setContent { UsageScreen(vm) }
        rule.onNodeWithText("Claude and GPT 5-hour").assertExists()
        rule.onNodeWithText("Five-hour pace if started now").assertExists()
    }

    @Test fun usageScreenShowsBothGroupsBothWindowsResetsAndGeminiHold() {
        val now = Instant.now()
        val (reading, resets) = fixtureReading(now)
        state("current", server)
        state("link", Link.CONNECTED)
        state("panes", listOf(agyPane))
        state("models", mapOf(agyPane.id to "Gemini Neon · high"))
        state("quotas", mapOf("agy" to reading))

        rule.setContent { UsageScreen(vm) }
        rule.onNodeWithText("Gemini weekly").assertExists()
        rule.onNodeWithText("Gemini 5-hour").assertExists()
        rule.onNodeWithText("Claude and GPT weekly").assertExists()
        rule.onNodeWithText("Claude and GPT 5-hour").assertExists()
        rule.onNodeWithText("100% used").assertExists()
        rule.onNodeWithText("12% used").assertExists()
        rule.onNodeWithText("Resets ${holdReset(resets[1].toString(), java.time.ZonedDateTime.now(), false)}").assertExists()
        rule.onNodeWithText("Resets ${holdReset(resets[3].toString(), java.time.ZonedDateTime.now(), false)}").assertExists()
        rule.onNodeWithText("Held until ${holdReset(resets[1].toString(), java.time.ZonedDateTime.now(), false)}").assertExists()
    }

    @Test fun claudePaneRowIsNeitherHeldNorAtLimitWhenOnlyGeminiFiveHourIsFull() {
        val now = Instant.now()
        val (reading, _) = fixtureReading(now)
        val figure = shownPaneQuota(reading, agyPane, "Claude Opus 5.5 · medium")

        rule.setContent {
            Column {
                AgentQuota(figure, reading, model = "Claude Opus 5.5 · medium", hold = null, agent = "agy")
            }
        }
        rule.onNodeWithText("week").assertExists()
        rule.onNodeWithText("50%").assertExists()
        rule.onNodeWithText("100%").assertDoesNotExist()
        rule.onNodeWithText("At limit", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Held", substring = true).assertDoesNotExist()
    }
}
