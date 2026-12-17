package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.HistoryPage
import com.billmongan.herdrdroid.herdr.TerminalScrollback
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.19: the Terminal view shows the history it read above the live tail, and loads more on request. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TerminalScrollback2219UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val client = Herdr(HerdrSsh("127.0.0.1", 1, "fake", Credentials(null, null), null, { null }), "herdr")

    private fun history(total: Int, first: Int, end: Int, viewport: Int = 28) = AppViewModel.TerminalHistory(
        "p1", client, "p1",
        TerminalScrollback().withPage(HistoryPage(total, viewport, 93, first, end, (first until end).map { "line ${it + 1}" },
            before = if (first > 0) "line $first" else null, after = null))!!,
    )

    private val tail = (4801..5000).joinToString("\n") { "line $it" }

    @Test fun historyShowsAboveTheTailAndTheTopButtonLoadsOlderLines() {
        var older = 0
        rule.setContent {
            HerdrTheme(dark = false) {
                TerminalView(tail, null, 12f, history = history(5000, 4300, 5000), onOlder = { older++ }, onNewer = {})
            }
        }
        rule.onNodeWithText("line 4301", substring = true).assertExists()
        rule.onNodeWithText("4300 earlier lines in herdr", substring = true).assertExists()
        rule.onNodeWithText("Load earlier lines").performClick()
        assertEquals(1, older)
    }

    @Test fun aGapBetweenHistoryAndTailOffersTheNewerLines() {
        var newer = 0
        val later = (5201..5400).joinToString("\n") { "line $it" }
        rule.setContent {
            HerdrTheme(dark = false) {
                // In the scrolling column the Terminal view sits in: the button is under 500 rows of history.
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TerminalView(later, null, 12f, history = history(5000, 4300, 5000), onOlder = {}, onNewer = { newer++ })
                }
            }
        }
        rule.onNodeWithText("Load newer lines", substring = true).performScrollTo().performClick()
        assertEquals(1, newer)
    }

    @Test fun theStartOfHistoryAndTheAlternateScreenSaySo() {
        rule.setContent {
            HerdrTheme(dark = false) {
                TerminalView(tail, null, 12f, history = history(5000, 0, 5000), onOlder = {}, onNewer = {})
            }
        }
        rule.onNodeWithText("Start of this pane's history (herdr keeps 5000 lines)").assertExists()
    }

    @Test fun anAlternateScreenProgramPointsToTheChat() {
        rule.setContent {
            HerdrTheme(dark = false) {
                TerminalView("line 1", null, 12f, history = history(28, 0, 28), onOlder = {}, onNewer = {})
            }
        }
        rule.onNodeWithText("alternate screen", substring = true).assertExists()
    }
}
