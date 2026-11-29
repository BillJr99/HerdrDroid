package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.QUESTION_RESCAN_FAILED
import com.billmongan.herdrdroid.QUESTION_RESCAN_OK
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.sanitizeStyledLivePaneText
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.QuestionSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class ClaudeTallAskScanUi2212Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun reviewPromptFromQ3LongDesc(): Prompt {
        val raw = checkNotNull(javaClass.getResource("/claudecorpus/q3-longdesc/t3-60x21.visible.ansi"))
            .readText()
        val prompt = detectPrompt(sanitizeStyledLivePaneText(raw), blocked = true, agent = "claude")!!.forCard()
        assertTrue(prompt.terminalReview)
        assertTrue(prompt.topOffScreen)
        assertTrue(prompt.choices.isEmpty())
        return prompt
    }

    @Test fun promptCardShowsScanButtonOnRealQ3LongDescReviewCardAndDisablesWhileSendingOrScanning() {
        val prompt = reviewPromptFromQ3LongDesc()
        var sending by mutableStateOf(false)
        var scanning by mutableStateOf(false)
        var clicks = 0

        rule.setContent {
            PromptCard(
                p = prompt,
                agent = "Claude",
                sending = sending,
                scanningTallAsk = scanning,
                onScanTallAsk = { clicks++ },
                onChoice = {},
                onKey = {},
                onTypeAnswer = {},
            )
        }

        rule.onNodeWithTag("card-scan-tall").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithText("Read the whole question").assertIsDisplayed()
        rule.onNodeWithTag("card-scan-tall").performClick()
        rule.runOnIdle { assertEquals(1, clicks) }

        sending = true
        rule.waitForIdle()
        rule.onNodeWithTag("card-scan-tall").assertIsNotEnabled()

        sending = false
        scanning = true
        rule.waitForIdle()
        rule.onNodeWithTag("card-scan-tall").assertIsNotEnabled()
        rule.onNodeWithText("Reading the whole question…").assertIsDisplayed()
    }

    @Test fun questionsListShowsScanButtonOnRealQ3LongDescReviewEntryAndDisablesWhileBusy() {
        val prompt = reviewPromptFromQ3LongDesc()
        val pane = Pane("p1", "tab-p1", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = "claude", terminalId = "t1")
        val entry = QuestionEntry(
            source = QuestionSource("laptop", "Laptop", current = true, pane = pane),
            state = EntryState.READY,
            since = 9_900_000L,
            prompt = prompt,
            target = null,
        )
        var sending by mutableStateOf(false)
        var scanning by mutableStateOf(false)
        var clicks = 0

        rule.setContent {
            Column {
                QuestionsList(
                    entries = listOf(entry),
                    now = 10_000_000L,
                    sending = { sending },
                    scanningTallAsk = { scanning },
                    onScanTallAsk = { clicks++ },
                    onOpen = {},
                    onPress = { _, _ -> },
                    onChoice = { _, _, _ -> },
                    onKey = { _, _, _ -> },
                    onType = { _, _, _ -> },
                )
            }
        }

        rule.onNodeWithTag("card-scan-tall").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithText("Read the whole question").assertIsDisplayed()
        rule.onNodeWithTag("card-scan-tall").performClick()
        rule.runOnIdle { assertEquals(1, clicks) }

        sending = true
        rule.waitForIdle()
        rule.onNodeWithTag("card-scan-tall").assertIsNotEnabled()

        sending = false
        scanning = true
        rule.waitForIdle()
        rule.onNodeWithTag("card-scan-tall").assertIsNotEnabled()
        rule.onNodeWithText("Reading the whole question…").assertIsDisplayed()
    }

    @Test fun normalClaudeAndNonClaudeCardsShowRescanButtonDisableWhileBusyAndShowResultNote() {
        val claudePrompt = Prompt(
            "Run build check?",
            listOf(Choice("Yes", "1", false), Choice("No", "2", false)),
            selected = "1",
        )
        val codexPrompt = Prompt(
            "Choose an option.",
            listOf(Choice("Option 1", "1", false), Choice("Option 2", "2", false)),
            selected = "2",
        )
        var useCodex by mutableStateOf(false)
        var sending by mutableStateOf(false)
        var scanning by mutableStateOf(false)
        var scanNote by mutableStateOf<String?>(null)
        var clicks = 0

        rule.setContent {
            Column {
                PromptCard(
                    p = if (useCodex) codexPrompt else claudePrompt,
                    agent = if (useCodex) "Codex" else "Claude",
                    sending = sending,
                    scanningTallAsk = scanning,
                    scanNote = scanNote,
                    onScanTallAsk = { clicks++ },
                    onChoice = {},
                    onKey = {},
                    onTypeAnswer = {},
                )
            }
        }

        // Answerable Claude card shows rescan button, disables while busy, and displays short result.
        rule.onNodeWithTag("card-scan-tall").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithTag("card-scan-tall").performClick()
        rule.runOnIdle { assertEquals(1, clicks) }
        scanning = true
        rule.waitForIdle()
        rule.onNodeWithTag("card-scan-tall").assertIsNotEnabled()
        scanning = false
        scanNote = QUESTION_RESCAN_OK
        rule.waitForIdle()
        rule.onNodeWithTag("card-scan-note").assertIsDisplayed()
        rule.onNodeWithText(QUESTION_RESCAN_OK).assertIsDisplayed()

        // Non-Claude (Codex) answerable card also shows rescan button, disables while sending, and displays failure note.
        useCodex = true
        scanNote = QUESTION_RESCAN_FAILED
        rule.waitForIdle()
        rule.onNodeWithTag("card-scan-tall").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithTag("card-scan-note").assertIsDisplayed()
        rule.onNodeWithText(QUESTION_RESCAN_FAILED).assertIsDisplayed()
        sending = true
        rule.waitForIdle()
        rule.onNodeWithTag("card-scan-tall").assertIsNotEnabled()
    }

    @Test fun questionsListNonClaudeCardShowsRescanButtonAndShortNote() {
        val codexPrompt = Prompt(
            "Choose an option.",
            listOf(Choice("Option 1", "1", false), Choice("Option 2", "2", false)),
            selected = "1",
        )
        val codexPane = Pane("p2", "tab-p2", "w1", "codex", Status.NEEDS_YOU, "", "/work", tabLabel = "codex", terminalId = "t2")
        var note by mutableStateOf<String?>(null)
        var scanning by mutableStateOf(false)
        var clicks = 0

        rule.setContent {
            val entry = QuestionEntry(
                source = QuestionSource("laptop", "Laptop", current = true, pane = codexPane),
                state = EntryState.READY,
                since = 9_900_000L,
                prompt = codexPrompt,
                note = note,
                target = Any(),
            )
            Column {
                QuestionsList(
                    entries = listOf(entry),
                    now = 10_000_000L,
                    sending = { false },
                    scanningTallAsk = { scanning },
                    onScanTallAsk = { clicks++ },
                    onOpen = {},
                    onPress = { _, _ -> },
                    onChoice = { _, _, _ -> },
                    onKey = { _, _, _ -> },
                    onType = { _, _, _ -> },
                )
            }
        }

        rule.onNodeWithTag("card-scan-tall").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithTag("card-scan-tall").performClick()
        rule.runOnIdle { assertEquals(1, clicks) }

        scanning = true
        rule.waitForIdle()
        rule.onNodeWithTag("card-scan-tall").assertIsNotEnabled()

        scanning = false
        note = QUESTION_RESCAN_OK
        rule.waitForIdle()
        rule.onNodeWithTag("question-note").assertIsDisplayed()
        rule.onNodeWithText(QUESTION_RESCAN_OK).assertIsDisplayed()
    }
}
