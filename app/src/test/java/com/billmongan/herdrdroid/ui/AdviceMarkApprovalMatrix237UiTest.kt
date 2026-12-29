package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.forPhone
import com.billmongan.herdrdroid.questions.AdviceQuestion
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.QuestionSource
import com.billmongan.herdrdroid.questions.readQuestionHints
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * hd238-advice-shown: the approval mark of every supported agent in Chat and in Waiting on you.
 *
 * The questions layer already proves each agent's approval dialog yields a hint
 * (AdviceApprovalsTable237Test.every agent approval capture is asked or names its drop and
 * noticesRoundTrip). This closes the render link per agent: the same detected approval prompt, with
 * a matching coordinator file, must show the "Coordinator recommends" mark on the chat card
 * (PromptCard) and on the Waiting list (QuestionsList). Fake advice only; nothing is sent.
 *
 * Run at 360dp for the same dialog idle reason as QuestionAdvice231UiTest.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h720dp")
class AdviceMarkApprovalMatrix237UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    /** The same twelve approval captures AdviceApprovalsTable237Test inventories. */
    private val approvals = linkedMapOf(
        "agy" to "screens/agy/sim/approval.ansi",
        "claude" to "screens/claude/sim/approval.ansi",
        "codex" to "screens/codex/sim/approval.ansi",
        "copilot" to "screens/copilot/sim/approval.ansi",
        "grok" to "screens/grok/sim/approval.ansi",
        "hermes" to "screens/hermes/sim/sim-approval.ansi",
        "junie" to "screens/junie/sim/approval.ansi",
        "kiro" to "screens/kiro/sim/approval.ansi",
        "omp" to "screens/omp/sim/approval.ansi",
        "opencode" to "screens/opencode/sim/permission.ansi",
        "pi" to "screens/pi/sim/approval.ansi",
        "vibe" to "screens/vibe/sim/approval.ansi",
    )

    @Test fun everyAgentApprovalMarkReachesChatAndWaiting() {
        val content = mutableStateOf<@Composable () -> Unit>({})
        rule.setContent { content.value.invoke() }
        val seen = mutableListOf<String>()
        for ((agent, path) in approvals) {
            val text = checkNotNull(javaClass.getResource("/$path")) { "missing $path" }.readText()
            val prompt = checkNotNull(detectPrompt(forPhone(text), true, agent)) { "no prompt for $agent" }
            val label = prompt.choices.first().label
            val pane = Pane("p1", "t1", "w1", agent, Status.NEEDS_YOU, "", "/work")
            val q = AdviceQuestion("a".repeat(32), "b".repeat(64), pane, "Choose", listOf(label), "")
            val file = "coordinator/${q.id} " + JSONObject().put("v", 1).put("id", q.id).put("digest", q.digest)
                .put("answer", label).put("reason", "Matrix.").put("by", "lead")
            val advice = checkNotNull(readQuestionHints(file, listOf(q), "lead")[q]) { "no advice for $agent" }
            val source = QuestionAdviceSource({ advice }, { null })

            content.value = {
                CompositionLocalProvider(LocalQuestionAdvice provides source) {
                    PromptCard(prompt, agent, onChoice = {}, onKey = {}, onTypeAnswer = {})
                }
            }
            rule.onNodeWithContentDescription("Coordinator recommends $label").assertExists()

            val entry = QuestionEntry(QuestionSource("desk", "Desk", true, pane), EntryState.READY, 90_000L,
                prompt = prompt, target = Any())
            content.value = {
                CompositionLocalProvider(LocalQuestionAdvice provides source) {
                    QuestionsList(listOf(entry), 100_000L, sending = { false }, onOpen = {},
                        onPress = { _, _ -> }, onChoice = { _, _, _ -> }, onKey = { _, _, _ -> },
                        onType = { _, _, _ -> })
                }
            }
            rule.onNodeWithContentDescription("Coordinator recommends $label").assertExists()
            seen += agent
        }
        assertTrue("agents covered: $seen", seen.size == approvals.size)
    }
}
