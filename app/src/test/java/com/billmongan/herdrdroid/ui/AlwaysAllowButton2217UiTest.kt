package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.PolicyProposal
import com.billmongan.herdrdroid.questions.PolicyProposer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2.17 (hd2217-always-allow, L1): after a successful proposal send, AlwaysAllowButton latches
 * disabled with "Sent to Telegram for approval" so a second tap cannot re-confirm or re-propose.
 * A failed send leaves the button enabled and clears the failure text on retry.
 */
@RunWith(AndroidJUnit4::class)
class AlwaysAllowButton2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val pane = Pane("p1", "t1", "w1", "omp", Status.NEEDS_YOU, "", "/work", tabLabel = "omp")
    private val prompt = Prompt(
        question = "Allow git status?",
        choices = listOf(Choice("Allow", "1", pressEnter = true), Choice("Deny", "2", pressEnter = true)),
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.COMMAND, "git status -s"))),
        approvalIdentity = "git status -s",
    )

    @Test fun afterSuccessfulSendButtonLatchesDisabledAndDoesNotReopenConfirm() {
        var calls = 0
        val proposer = object : PolicyProposer {
            override suspend fun propose(p: PolicyProposal): Result<Unit> {
                calls++
                return Result.success(Unit)
            }
        }
        rule.setContent {
            HerdrTheme(dark = false) {
                AlwaysAllowButton(proposer, prompt, pane, card = "sample-card")
            }
        }
        rule.onNodeWithTag("always-allow-button").assertIsEnabled().performClick()
        rule.onNodeWithTag("always-allow-confirm").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertEquals(1, calls)
        rule.onNodeWithTag("always-allow-sent").assertIsDisplayed()
        rule.onNodeWithTag("always-allow-button").assertIsNotEnabled()
        rule.onNodeWithTag("always-allow-confirm").assertDoesNotExist()
    }

    @Test fun afterFailedSendButtonStaysEnabledAndRetryClearsFailure() {
        var calls = 0
        val proposer = object : PolicyProposer {
            override suspend fun propose(p: PolicyProposal): Result<Unit> {
                calls++
                return if (calls == 1) Result.failure(IllegalStateException("denied")) else Result.success(Unit)
            }
        }
        rule.setContent {
            HerdrTheme(dark = false) {
                AlwaysAllowButton(proposer, prompt, pane, card = "sample-card")
            }
        }
        rule.onNodeWithTag("always-allow-button").performClick()
        rule.onNodeWithTag("always-allow-confirm").performClick()
        rule.waitForIdle()
        assertEquals(1, calls)
        rule.onNodeWithTag("always-allow-failed").assertIsDisplayed()
        rule.onNodeWithTag("always-allow-button").assertIsEnabled().performClick()
        rule.onNodeWithTag("always-allow-confirm").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertEquals(2, calls)
        rule.onNodeWithTag("always-allow-failed").assertDoesNotExist()
        rule.onNodeWithTag("always-allow-sent").assertIsDisplayed()
        rule.onNodeWithTag("always-allow-button").assertIsNotEnabled()
    }

    @Test fun switchingToANewProposalResetsLatchedSentState() {
        val currentPrompt = androidx.compose.runtime.mutableStateOf(prompt)
        val proposer = object : PolicyProposer {
            override suspend fun propose(p: PolicyProposal): Result<Unit> = Result.success(Unit)
        }
        rule.setContent {
            HerdrTheme(dark = false) {
                AlwaysAllowButton(proposer, currentPrompt.value, pane, card = "sample-card")
            }
        }
        rule.onNodeWithTag("always-allow-button").performClick()
        rule.onNodeWithTag("always-allow-confirm").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("always-allow-button").assertIsNotEnabled()

        rule.runOnIdle {
            currentPrompt.value = prompt.copy(
                parts = QuestionParts(emptyList(), listOf(QBlock(QKind.COMMAND, "git diff --stat"))),
                approvalIdentity = "git diff --stat",
            )
        }
        rule.onNodeWithTag("always-allow-sent").assertDoesNotExist()
        rule.onNodeWithTag("always-allow-button").assertIsEnabled()
    }
}
