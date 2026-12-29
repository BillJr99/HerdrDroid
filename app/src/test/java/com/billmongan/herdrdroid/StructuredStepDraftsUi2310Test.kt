package com.billmongan.herdrdroid

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.StructuredStepIdentity
import com.billmongan.herdrdroid.ui.StructuredStepDraftList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.10: later steps show local draft choices; only a live drafted step offers the explicit send. */
@RunWith(AndroidJUnit4::class)
class StructuredStepDraftsUi2310Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun identity(step: Int) = StructuredStepIdentity("fixture", "p1", "session-1", "call-1", step)

    private fun row(step: Int, live: Boolean, draft: StructuredStepDraft? = null) = StructuredStepDraftRow(
        identity(step), "Same?", listOf(Choice("A", "1", pressEnter = false), Choice("B", "2", pressEnter = false)), draft, live,
    )

    @Test fun futureStepTapOnlySavesALocalDraft() {
        var saved: Pair<StructuredStepDraftRow, Choice>? = null
        var sent: StructuredStepDraftRow? = null
        val future = row(1, live = false)
        rule.setContent {
            StructuredStepDraftList(listOf(future), onSave = { r, c -> saved = r to c }, onSend = { sent = it })
        }
        rule.onNodeWithText("Later in this question").assertIsDisplayed()
        rule.onNodeWithTag("draft-step-1-A").performClick()
        assertEquals(future, saved?.first)
        assertEquals("A", saved?.second?.label)
        assertNull("a future step has no send action", sent)
        assertEquals(0, rule.onAllNodesWithTag("send-step-draft-1").fetchSemanticsNodes().size)
    }

    @Test fun aHeldPressCannotDraftTheStepThatMovesUnderIt() {
        val rows = mutableStateOf(listOf(row(1, false), row(2, false)))
        val saved = mutableListOf<Int>()
        rule.setContent {
            StructuredStepDraftList(rows.value, onSave = { r, _ -> saved += r.identity.step },
                onSend = { error("A future step cannot send") })
        }
        rule.onNodeWithTag("draft-step-1-A").performTouchInput { down(center) }
        rule.runOnIdle { rows.value = rows.value.reversed() }
        rule.waitForIdle()
        val moved = rule.onNodeWithTag("draft-step-2-A")
        moved.performTouchInput { up() }
        rule.waitForIdle()
        assertFalse(2 in saved)
        saved.clear()
        moved.performClick()
        rule.runOnIdle { assertEquals(listOf(2), saved) }
    }

    @Test fun liveDraftedStepOffersTheExplicitSend() {
        var sent: StructuredStepDraftRow? = null
        val live = row(0, live = true, StructuredStepDraft(identity(0), Choice("A", "1", pressEnter = false)))
        rule.setContent {
            StructuredStepDraftList(listOf(live), onSave = { _, _ -> }, onSend = { sent = it })
        }
        rule.onNodeWithText("This step is on screen now.").assertIsDisplayed()
        rule.onNodeWithTag("send-step-draft-0").performClick()
        assertEquals(live, sent)
        assertEquals(0, rule.onAllNodesWithTag("draft-step-0-A").fetchSemanticsNodes().size)
    }
}
