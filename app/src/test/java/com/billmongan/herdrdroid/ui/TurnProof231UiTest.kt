package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.TurnProofs
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.HerdrError
import com.billmongan.herdrdroid.herdr.TestRun
import com.billmongan.herdrdroid.herdr.Turn
import com.billmongan.herdrdroid.herdr.TurnCommit
import com.billmongan.herdrdroid.herdr.TurnGit
import com.billmongan.herdrdroid.transcript.ActivityRow
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ThinkItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.1: the line under a finished turn, opened and closed, and its switch in Settings. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class TurnProof231UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val turn = Turn("a", 1, null, true, listOf(TestRun("pytest -q", true, passed = 5)))

    @Test fun theLineOpensToWhatIsKnown() {
        var open by mutableStateOf(false)
        val git = TurnGit("/work", listOf(TurnCommit("abc123456", "Add it", false)), remote = "known", files = 2)
        rule.setContent { TurnProofView(turn, TurnProofs.Reading(Result.success(git), 0), open, { open = !open }, {}) }
        rule.onNodeWithTag("turn-proof").assertTextContains("Tests: 5 passed · 1 commit, not pushed · 2 files not committed")
        rule.onNodeWithTag("turn-proof-open").assertDoesNotExist()
        rule.onNodeWithTag("turn-proof").performClick()
        rule.onNodeWithText("pytest -q").assertIsDisplayed()
        rule.onNodeWithText("abc123456 Add it (not pushed, as far as this folder knows)").assertIsDisplayed()
        rule.onNodeWithText("2 files not committed now.").assertIsDisplayed()
    }

    @Test fun whatIsNotKnownSaysSo() {
        var reading by mutableStateOf<TurnProofs.Reading?>(null)
        rule.setContent { TurnProofView(turn.copy(started = null, tests = emptyList()), reading, true, {}, {}) }
        rule.onNodeWithTag("turn-proof").assertTextContains("No test run seen")
        rule.onNodeWithText("Reading Git…").assertIsDisplayed()
        rule.runOnIdle { reading = TurnProofs.Reading(Result.failure(HerdrError("Git is not on this server.", 0)), 0) }
        rule.onNodeWithText("Not known. Git is not on this server.").assertIsDisplayed()
        rule.runOnIdle { reading = TurnProofs.Reading(Result.success(TurnGit("/work", null)), 0) }
        rule.onNodeWithText("Not known. The app has no time for the start of this turn.").assertIsDisplayed()
        rule.onNodeWithText("Not known for an earlier turn.", substring = true).assertIsDisplayed()
    }

    @Test fun aTurnStandsUnderTheRowItEndsIn() {
        val other = turn.copy(end = "z")
        val rows = listOf(ActivityRow("act:y", listOf(ThinkItem("y", "", null), ThinkItem("z", "", null))), OneRow(TextItem("a", "")), OneRow(TextItem("b", "")))
        assertEquals(mapOf("act:y" to other, "a" to turn), turnsByRow(rows, listOf(turn, other)))
    }

    @Test fun theSwitchIsKept() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        app.getSharedPreferences("turn-proof", 0).edit().clear().commit()
        val vm = rule.runOnUiThread { AppViewModel(app) }
        rule.setContent { TurnProofSetting(vm) }
        rule.onNodeWithTag("turn-proof-switch").assertIsOn().performClick()
        rule.onNodeWithTag("turn-proof-switch").assertIsOff()
        assertFalse(TurnProofs(app.getSharedPreferences("turn-proof", 0)).on)
        rule.onNodeWithTag("turn-proof-switch").performClick()
        assertTrue(vm.turnProofs.on)
        rule.runOnUiThread { vm.clearForTest() }
    }
}
