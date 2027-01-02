package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.*
import com.billmongan.herdrdroid.questions.*
import com.github.takahirom.roborazzi.*
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QuestionPlanSnapshotTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @OptIn(ExperimentalRoborazziApi::class)
    private fun snapshot(name: String) {
        val image = File("build/reports/questions/$name.png")
        rule.onRoot().captureRoboImage(filePath = image.path, roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
        assertTrue(image.length() > 0)
    }

    @Test fun oneQuestion() = show(1)
    @Test fun fourQuestionsAndReview() = show(4)

    private fun show(count: Int) {
        val pane = Pane("p", "t", "w", "claude", Status.NEEDS_YOU, "", "/")
        val source = QuestionSource("s", "Fixture", true, pane)
        val labels = listOf("First (Recommended)", "Second", "Third", "Fourth")
        val steps = (1..count).map { i -> StructuredStep("Part $i", "Choose a path for part $i",
            labels.map { StructuredOption(it, "Compare the available routes and check the travel time. ".repeat(3)) }) }
        val ask = StructuredQuestion("call", steps[0].question, steps[0].options, false, true, steps)
        val tabs = steps.mapIndexed { i, step -> QTab(step.header!!, false, i == 0) } + QTab("Submit", false, false, true)
        val live = Prompt(steps.first().question, labels.mapIndexed { i, label -> Choice(label, "${i+1}", false) },
            claudeAsk = true, parts = QuestionParts(tabs, emptyList()))
        fun reason(i: Int) = "Part $i " + "Travel time matters. ".repeat(20).take(389) + "End."
        val advice = QuestionAdviceSource({ p ->
            val i = steps.indexOfFirst { it.question == p.question }
            if (i < 0) null else QuestionAdvice(listOf(labels[(i+1)%4]), reason(i))
        }, { null })
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f), LocalQuestionAdvice provides advice) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    QuestionEntryCard(QuestionEntry(source, EntryState.READY, 0, live, Any()), 0, false,
                        carried = null, onOpen = {}, onPress = {}, onChoice = { _, _ -> }, onKey = { _, _ -> },
                        onType = { _, _ -> }, onStep = { _, _ -> }, logged = ask,
                        whole = LoggedQuestion("Part 1", steps.first().question, false, labels))
                }
            }
        }
        steps.forEachIndexed { i, step ->
            rule.onAllNodesWithText(step.question).assertCountEquals(1)
            rule.onNodeWithTag("whole-question").assertDoesNotExist()
            rule.onNodeWithText(step.question).performScrollTo().assertIsDisplayed()
            snapshot("ask-$count-step-$i")
            rule.onNodeWithText(reason(i)).performScrollTo().assertIsDisplayed()
            snapshot("ask-$count-reason-$i")
            rule.mainClock.advanceTimeBy(1000)
            rule.onNodeWithTag("send-recommended").performScrollTo().assertIsDisplayed().performClick()
        }
        rule.onNodeWithText("Review your answers").performScrollTo().assertIsDisplayed()
        snapshot("ask-$count-review")
        steps.indices.forEach { rule.onNodeWithText(labels[(it+1)%4]).assertExists() }
        rule.onNodeWithText("Submit answers").performScrollTo().assertIsDisplayed()
    }
}
