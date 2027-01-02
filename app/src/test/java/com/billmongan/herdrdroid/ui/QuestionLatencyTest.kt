package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.*
import com.billmongan.herdrdroid.questions.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuestionLatencyTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun chatSingle() = measure(false, "single")
    @Test fun chatCheckbox() = measure(false, "checkbox")
    @Test fun chatTyped() = measure(false, "typed")
    @Test fun waitingSingle() = measure(true, "single")
    @Test fun waitingCheckbox() = measure(true, "checkbox")
    @Test fun waitingTyped() = measure(true, "typed")

    @Test fun chatSingleSlow() = measure(false, "single", 1500)
    @Test fun chatCheckboxSlow() = measure(false, "checkbox", 1500)
    @Test fun chatTypedSlow() = measure(false, "typed", 1500)
    @Test fun waitingSingleSlow() = measure(true, "single", 1500)
    @Test fun waitingCheckboxSlow() = measure(true, "checkbox", 1500)
    @Test fun waitingTypedSlow() = measure(true, "typed", 1500)

    @Test fun busyHalfSecond() = measure(false, "checkbox", 500)
    @Test fun busyTwoSeconds() = measure(true, "checkbox", 2000)
    @Test fun busyFiveSeconds() = measure(false, "checkbox", 5000)
    @Test fun timeout() = measure(true, "checkbox", Long.MAX_VALUE)

    private fun measure(waiting: Boolean, kind: String, roundTrip: Long = 300) {
        val pane = Pane("p", "t", "w", "claude", Status.NEEDS_YOU, "", "/")
        val source = QuestionSource("s", "Fixture", true, pane)
        fun card(at: Int): Prompt {
            val tabs = listOf("Size", "Color", "Review").mapIndexed { i, title -> QTab(title, false, i == at, i == 2) }
            val title = if (at == 0) "Choose a size" else "Choose a color"
            val options = if (at == 1) listOf("Red", "Blue") else when (kind) {
                "checkbox" -> listOf("[x] Small", "[ ] Large")
                "typed" -> listOf("Small", "Large", "Type something.")
                else -> listOf("Small", "Large")
            }
            return Prompt(title, options.mapIndexed { i, label -> Choice(label, (i+1).toString(), false) },
                claudeAsk = true, parts = QuestionParts(tabs, listOf(QBlock(QKind.HEADING, title))), multi = at == 0 && kind == "checkbox")
        }
        val steps = (0..1).map { i ->
            val c = card(i)
            StructuredStep(if (i == 0) "Size" else "Color", c.question, c.choices.take(2).map { StructuredOption(it.label.substringAfter("] ")) }, c.multi)
        }
        val ask = StructuredQuestion("call", steps[0].question, steps[0].options, steps[0].multi, true, steps)

        val visits = mutableListOf<Int>()
        var replied = false
        rule.setContent {
            var remote by remember { mutableStateOf(card(0)) }
            val scope = rememberCoroutineScope()
            val step: (Int, QTab) -> Unit = { i, _ ->
                visits.add(i)
                scope.launch {
                    delay(roundTrip)
                    replied = true
                    remote = card(i)
                }
            }
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (waiting) QuestionEntryCard(QuestionEntry(source, EntryState.READY, 0, remote, Any()), 0, false,
                    carried = null, onOpen = {}, onPress = {}, onChoice = { _, _ -> }, onKey = { _, _ -> },
                    onType = { _, _ -> }, onStep = step, logged = ask)
                else QuestionNavigation(null, "s", pane, remote, false, step, null, ask) { step ->
                    PromptQuestion(remote, "Claude", onStep = step)
                    PromptCard(remote, "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {}, onStep = step)
                }
            }
        }
        rule.onNodeWithTag("card-step-next").performScrollTo()
        rule.mainClock.autoAdvance = false
        val tap = rule.mainClock.currentTime
        rule.onNodeWithTag("card-step-next").performClick()
        repeat(120) {
            rule.mainClock.advanceTimeByFrame()
            if (rule.onAllNodesWithText("Choose a color", substring = true).fetchSemanticsNodes().isNotEmpty()) {
                val elapsed = rule.mainClock.currentTime - tap
                println("LATENCY rtt=$roundTrip waiting=$waiting kind=$kind ms=$elapsed")
                check(visits == listOf(1)) { "Expected one step to question two, got $visits" }
                check(!replied) { "Navigation waited for the remote question" }
                check(elapsed < 100) { "LATENCY rtt=$roundTrip waiting=$waiting kind=$kind ms=$elapsed" }
                return
            }
        }
        error("Second question missing")
    }
}
