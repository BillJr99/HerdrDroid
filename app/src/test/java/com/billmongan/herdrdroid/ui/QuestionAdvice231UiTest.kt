package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.ProseWait
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionAdvice
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.QuestionSource
import com.billmongan.herdrdroid.questions.AdviceQuestion
import com.billmongan.herdrdroid.questions.readQuestionHints
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h720dp")
class QuestionAdvice231UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val pane = Pane("p1", "t1", "w1", "claude", Status.NEEDS_YOU, "", "/work")
    private val prompt = Prompt("Which color?", listOf(Choice("Red (Recommended)", "1", false), Choice("Blue", "2", false)), selected = "1")
    private val prose = checkNotNull(TextQuestion.of("Should I plant the beans now?")).copy(recommended = "Yes")
    private val advice = mutableStateOf<QuestionAdvice?>(null)
    private val source = QuestionAdviceSource({ advice.value }, { advice.value })
    private val reason = "The soil is too cold."

    private fun show(card: @Composable () -> Unit) = rule.setContent {
        CompositionLocalProvider(LocalQuestionAdvice provides source, content = card)
    }

    /** The same line the phone reads from a coordinator file, with no connection to a server. */
    private fun hint(choices: List<String>, why: String): QuestionAdvice {
        val q = AdviceQuestion("a".repeat(32), "b".repeat(64), pane, "Choose", choices, "")
        val line = "coordinator/${q.id} " + JSONObject().put("v", 1).put("id", q.id).put("digest", q.digest)
            .put("answer", choices.singleOrNull() ?: JSONArray(choices)).put("reason", why).put("by", "lead")
        return readQuestionHints(line, listOf(q), "lead").getValue(q)
    }

    private fun answer(choice: String, agent: String, why: String) {
        rule.runOnIdle { advice.value = hint(listOf(choice), why) }
        val first = rule.onNodeWithText("Coordinator recommends: $choice").assertIsDisplayed()
        rule.onNodeWithText(why).assertIsDisplayed()
        val second = rule.onNodeWithText("Agent recommends: $agent").assertIsDisplayed()
        assertTrue(first.getUnclippedBoundsInRoot().top < second.getUnclippedBoundsInRoot().top)
        rule.onNodeWithContentDescription("Coordinator recommends $choice").assertIsDisplayed()
    }

    @Test fun chatKeepsTheHighlightedRowAndPositionsWhenAdviceArrives() {
        show { PromptCard(prompt, "Agent", onChoice = { error("Sent") }, onKey = { error("Sent") }, onTypeAnswer = {}) }
        val blue = rule.onNodeWithText("Blue")
        val before = blue.getUnclippedBoundsInRoot()
        answer("Blue", "Red", "Better contrast.")
        assertEquals(before, blue.getUnclippedBoundsInRoot())
        rule.onNodeWithTag("choice-label-focused", useUnmergedTree = true).assertTextContains("Red", substring = true)
    }

    @Test fun sharedRecommendationHasOneLabelAndPreservesTheFocusedChoice() {
        show { HerdrTheme(dark = true) {
            PromptCard(prompt, "Agent", onChoice = { error("Sent") }, onKey = { error("Sent") }, onTypeAnswer = {})
        } }
        val focused = rule.onNodeWithTag("choice-label-focused", useUnmergedTree = true)
        val before = focused.getUnclippedBoundsInRoot()
        rule.onNodeWithText("(Recommended)", useUnmergedTree = true).assertExists()
        rule.runOnIdle { advice.value = hint(listOf("Red (Recommended)"), "It matches.") }
        assertEquals(before, focused.getUnclippedBoundsInRoot())
        rule.onNodeWithText("(Recommended)", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("Coordinator recommends", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("Coordinator recommends Red").assertIsDisplayed()
        rule.onNodeWithText("Agent recommends: Red").assertDoesNotExist()
        rule.onNodeWithText("It matches.").assertExists()
    }

    @Test fun adviceOnTheFourthStepLeavesTheNativeTicksAlone() {
        fun step(file: String): Prompt {
            val screen = requireNotNull(javaClass.getResource("/screens/claude/captured-2.1.332-four-questions/$file.txt")).readText()
            return requireNotNull(detectPrompt(screen, true, "claude"))
        }
        val fourth = step("q4-toggled")
        val current = mutableStateOf(fourth)
        val steps = QuestionAdviceSource({ if (it == fourth) advice.value else null }, { null })
        rule.setContent {
            CompositionLocalProvider(LocalQuestionAdvice provides steps) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PromptCard(current.value, "Claude", onChoice = { error("Sent") }, onKey = { error("Sent") }, onTypeAnswer = {})
                }
            }
        }
        val checked = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Checked")
        rule.onAllNodes(checked).assertCountEquals(1)
        rule.runOnIdle { advice.value = hint(listOf("Option 4.1", "Option 4.3"), "Both are available.") }
        rule.onNodeWithContentDescription("Coordinator recommends Option 4.1").assertExists()
        rule.onNodeWithContentDescription("Coordinator recommends Option 4.3").assertExists()
        rule.onAllNodes(checked).assertCountEquals(1)
        rule.runOnIdle { current.value = step("q1") }
        rule.onNodeWithText("Both are available.").assertDoesNotExist()
    }

    @Test fun proseInChatKeepsTheDraftAndButtons() {
        show { TextQuestionCard(prose, onSend = { error("Sent") }, onDismiss = {}) }
        val draft = rule.onNodeWithTag("text-question-text")
        draft.performTextInput("Only after the frost")
        val no = rule.onNodeWithTag("text-question-choice-1")
        val before = no.getUnclippedBoundsInRoot()
        answer("No", "Yes", reason)
        assertEquals(before, no.getUnclippedBoundsInRoot())
        draft.assertTextContains("Only after the frost")
    }

    @Test fun proseDoesNotRepeatTheAgentsMarkWhenBothRecommendYes() {
        show { TextQuestionCard(prose, onSend = { error("Sent") }, onDismiss = {}) }
        rule.runOnIdle { advice.value = hint(listOf("Yes"), "The ground is warm.") }
        rule.onNodeWithContentDescription("Coordinator recommends Yes").assertIsDisplayed()
        rule.onNodeWithText("(Recommended)", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("Agent recommends: Yes").assertDoesNotExist()
        rule.onNodeWithText("The ground is warm.").assertExists()
    }

    @Test fun oneFreeTextReplyCannotMarkBothQuestionsOrSendThem() {
        val several = prose.copy(questions = listOf("Should I plant the beans now?", "Should I water them?"), choices = emptyList(), recommended = null)
        show { TextQuestionCard(several, onSend = { error("Sent") }, onDismiss = {}) }
        rule.runOnIdle { advice.value = hint(listOf("Yes"), "The soil is warm.") }
        rule.onNodeWithContentDescription("Coordinator recommends Yes").assertDoesNotExist()
        rule.onNodeWithText("Coordinator recommends: Yes").assertExists()
        rule.onNodeWithTag("send-recommended").assertDoesNotExist()
    }

    @Composable
    private fun waiting(entries: List<QuestionEntry> = emptyList(), questions: List<ProseWait> = emptyList()) {
        QuestionsList(entries, 100_000L, sending = { false }, onOpen = {}, onPress = { _, _ -> },
            onChoice = { _, _, _ -> error("Sent") }, onKey = { _, _, _ -> error("Sent") }, onType = { _, _, _ -> },
            prose = questions, onProseSend = { _, _ -> error("Sent") })
    }

    @Test fun waitingShowsAdviceForTheMenu() {
        val entry = QuestionEntry(QuestionSource("desk", "Desk", true, pane), EntryState.READY, 90_000L, prompt = prompt, target = Any())
        show { waiting(entries = listOf(entry)) }
        answer("Blue", "Red", "Better contrast.")
    }

    @Test fun waitingDefersNewAdviceWhileAFingerIsDown() {
        val wait = ProseWait("desk", "Desk", pane.copy(status = Status.DONE), prose, "m", 90_000L)
        show { waiting(questions = listOf(wait)) }
        val no = rule.onNodeWithTag("text-question-choice-1")
        no.performTouchInput { down(center) }
        rule.runOnIdle { advice.value = QuestionAdvice(listOf("No"), reason) }
        rule.onNodeWithText(reason).assertDoesNotExist()
        no.performTouchInput { cancel() }
        rule.onNodeWithText(reason).assertIsDisplayed()
    }

    @Test fun waitingShowsAdviceForProse() {
        val wait = ProseWait("desk", "Desk", pane.copy(status = Status.DONE), prose, "m", 90_000L)
        show { waiting(questions = listOf(wait)) }
        answer("No", "Yes", reason)
    }

    @Test fun openMusePermissionShowsALateRecommendationWithoutSending() {
        val abort = "Abort the entire command (esc)"
        val stage = checkNotNull(detectPrompt("""
            |◇ Calling tools (21s · esc to interrupt)
            |
            |${"─".repeat(100)}
            |Would you like to run the following command?
            |
            |  $ git status && git log
            |  Stage 1/2
            |  Current argv: ["git","status"]
            |  Reviewer: Read the working tree status.
            |
            |⟩ 1. Allow this stage once (y)
            |  2. $abort
            |Change approval defaults in /permissions
            |${"─".repeat(100)}
            |  muse-spark-1.3 · medium · [home] · Launch overrides
        """.trimMargin(), true, "muse"))
        var reads = 0
        val live = QuestionAdviceSource({ advice.value }, { null }, refreshPermission = {
            if (++reads == 2) advice.value = QuestionAdvice(listOf(abort), reason)
        })
        rule.setContent {
            CompositionLocalProvider(LocalQuestionAdvice provides live) {
                PromptCard(stage, "Muse", onChoice = { error("Sent") }, onKey = { error("Sent") }, onTypeAnswer = {})
            }
        }
        rule.mainClock.advanceTimeBy(2_500)
        rule.onNodeWithTag("permission-recommendation").assertTextContains("Coordinator recommends $abort")
        rule.onNodeWithContentDescription("Coordinator recommends $abort").assertExists()
        rule.mainClock.advanceTimeBy(2_500)
        assertEquals(2, reads)
    }

    /** hd-waiting-speed-1231: the agent's own "(Recommended)" mark is shown at once, before any advice arrives. */
    @Test fun theAgentsOwnMarkShowsAtOnceBeforeAnyAdviceArrives() {
        val sent = mutableListOf<Choice>()
        show { PromptCard(prompt, "Agent", onChoice = { sent += it }, onKey = { error("key") }, onTypeAnswer = {}) }
        rule.onNodeWithText("Agent recommends: Red").assertIsDisplayed()
        rule.mainClock.advanceTimeBy(600)
        assertTrue(sent.isEmpty())
        rule.onNodeWithTag("send-recommended").assertTextContains("Send recommended: Red").performClick()
        rule.runOnIdle { assertEquals(listOf(prompt.choices.first()), sent) }
        rule.runOnIdle { advice.value = hint(listOf("Blue"), reason) }
        rule.mainClock.advanceTimeBy(600)
        rule.onNodeWithTag("send-recommended").assertTextContains("Send recommended: Blue").performClick()
        rule.runOnIdle { assertEquals(prompt.choices, sent) }
    }

    @Test fun theAgentsMarkNeedsOneTrustedChoice() {
        assertEquals(null, recommendedOption(prompt.copy(selected = "2"), null))
        assertEquals(null, recommendedOption(prompt.copy(selectedAssumed = true), null))
        assertEquals(null, recommendedOption(prompt.copy(choices = prompt.choices.map { it.copy(label = it.label + " (Recommended)") }), null))
        assertEquals(null, recommendedOption(prompt, QuestionAdvice(listOf("Unknown"), reason)))
        assertEquals(null, recommendedOption(prompt.copy(clipped = true), null))
    }

    @Test fun aMarkedChoiceInAMessageUsesTheSamePickAsItsButton() {
        val marked = prose.copy(choices = listOf(TextQuestion.Choice("Red (Recommended)", "1"), TextQuestion.Choice("Blue", "2")), recommended = null)
        val sent = mutableListOf<String>()
        show { TextQuestionCard(marked, onSend = { error("free text") }, onDismiss = {}, onPick = { sent += it.send }) }
        rule.mainClock.advanceTimeBy(600)
        rule.onNodeWithTag("send-recommended").assertTextContains("Send recommended: Red").performClick()
        rule.runOnIdle { assertEquals(listOf("1"), sent) }
    }

    @Test fun theCardSaysThatAdviceIsAwaitedAndTheAdviceReplacesIt() {
        val waiting = "Waiting for the coordinator's advice."
        val noted = QuestionAdviceSource({ advice.value }, { advice.value }, { waiting }, { waiting })
        rule.setContent {
            CompositionLocalProvider(LocalQuestionAdvice provides noted) {
                PromptCard(prompt, "Agent", onChoice = { error("Sent") }, onKey = { error("Sent") }, onTypeAnswer = {})
            }
        }
        val blue = rule.onNodeWithText("Blue")
        val before = blue.getUnclippedBoundsInRoot()
        rule.onNodeWithText(waiting).assertExists()
        rule.runOnIdle { advice.value = QuestionAdvice(listOf("Blue"), reason) }
        rule.onNodeWithText(waiting).assertDoesNotExist()
        rule.onNodeWithText("Coordinator recommends: Blue").assertExists()
        assertEquals(before, blue.getUnclippedBoundsInRoot())
    }

    @Test fun permissionChecksSlowDownAndStopAfterTenMinutes() {
        val card = Prompt("Permission required", listOf(Choice("Allow once", "1", false), Choice("Reject", "2", false)),
            approvalIdentity = "echo sample", openCodePermission = true)
        var reads = 0
        val live = QuestionAdviceSource({ null }, { null }, refreshPermission = { reads++ })
        rule.mainClock.autoAdvance = false
        try {
            rule.setContent { live.menu(card) }
            rule.mainClock.advanceTimeBy(120_500)
            val early = reads
            rule.mainClock.advanceTimeBy(480_000)
            val total = reads
            rule.mainClock.advanceTimeBy(60_000)
            assertEquals(listOf(61, 92, 92), listOf(early, total, reads))
        } finally {
            rule.mainClock.autoAdvance = true
        }
    }

    @Test fun stoppedPermissionRequestsSkipExtraReads() {
        val card = Prompt("Permission required", listOf(Choice("Allow once", "1", false), Choice("Reject", "2", false)),
            approvalIdentity = "echo sample", openCodePermission = true)
        val note = mutableStateOf(com.billmongan.herdrdroid.questions.NO_COORDINATOR)
        var reads = 0
        val live = QuestionAdviceSource({ null }, { null }, { note.value }, refreshPermission = { reads++ })
        rule.setContent { live.menu(card) }
        rule.mainClock.advanceTimeBy(2_500)
        note.value = com.billmongan.herdrdroid.questions.ADVICE_CHAT_ONLY
        rule.mainClock.advanceTimeBy(2_500)
        note.value = "The recommendation belongs to another permission request."
        rule.mainClock.advanceTimeBy(2_500)
        assertEquals(0, reads)
    }

    @Test fun permissionSavedAfterAMinuteShowsWithinThreeSeconds() {
        val card = Prompt("Permission required", listOf(Choice("Allow once", "1", false), Choice("Reject", "2", false)),
            approvalIdentity = "echo sample", openCodePermission = true)
        val q = com.billmongan.herdrdroid.questions.adviceForPrompt("server", pane.copy(agent = "opencode", terminalId = "term"),
            card, instance = "feed:1000:1").single()
        var saved = ""
        val live = QuestionAdviceSource({ advice.value }, { null }, refreshPermission = {
            advice.value = readQuestionHints(saved, listOf(q), "lead")[q]
        })
        rule.mainClock.autoAdvance = false
        try {
            rule.setContent {
                live.menu(card)?.let { androidx.compose.material3.Text(it.reason) }
            }
            rule.mainClock.advanceTimeBy(65_100)
            val start = rule.mainClock.currentTime
            saved = "coordinator/${q.id} 66100 " + JSONObject().put("v", 1).put("id", q.id)
                .put("digest", q.digest).put("pane", q.pane.id).put("question", q.question)
                .put("answer", "Allow once").put("reason", reason).put("by", "lead")
            rule.mainClock.advanceTimeUntil(2_950) { advice.value != null }
            rule.mainClock.advanceTimeBy(64)
            rule.onNodeWithText(reason).assertIsDisplayed()
            val elapsed = rule.mainClock.currentTime - start
            println("Permission file to visible advice in Compose: $elapsed ms")
            assertTrue(elapsed < 3_000)
        } finally {
            rule.mainClock.autoAdvance = true
        }
    }
}
