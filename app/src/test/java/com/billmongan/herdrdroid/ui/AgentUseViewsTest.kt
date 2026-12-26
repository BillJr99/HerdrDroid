package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.AgentUseSummary
import com.billmongan.herdrdroid.herdr.KindDollars
import com.billmongan.herdrdroid.herdr.UseDollars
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
        rule.onNodeWithText(" · $0").assertIsDisplayed()
    }

    @Test fun an_estimated_figure_says_so() {
        rule.setContent { AgentUseLine(AgentUseSummary(10, 20, dollars(1.5, estimated = true), counting = false, read = true)) }
        rule.onNodeWithText(" · $1.50 estimated").assertIsDisplayed()
    }

    @Test fun an_unread_agent_shows_nothing() {
        rule.setContent { AgentUseLine(AgentUseSummary(0, 0, null, counting = false, read = false)) }
        rule.onNodeWithText("Tokens today", substring = true).assertDoesNotExist()
    }
}
