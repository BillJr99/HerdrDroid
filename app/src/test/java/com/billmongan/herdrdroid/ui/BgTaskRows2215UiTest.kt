package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.parseWork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 2.2.15 (the user, 2026-12-04): background task rows show their whole command on one line (a long press shows all of
 * it), say how a finished task ended, and open its output on a tap. Agents that only report a count of subagents
 * get a row that opens the "transcript not available" note. Rows from the sanitized /bg-tasks-2215/work.json.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w392dp-h760dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BgTaskRows2215UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val work = parseWork(checkNotNull(javaClass.getResource("/bg-tasks-2215/work.json")).readText())

    private fun SemanticsNodeInteraction.lines(): Int {
        val out = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(out)
        return out.first().lineCount
    }

    @Test fun taskRowsShowCommandAndEndAndOpenOnTap() {
        val opened = mutableListOf<String>()
        rule.setContent {
            MaterialTheme {
                Column { work.tasks.forEach { t -> TaskRow(t) { opened += t.id } } }
            }
        }
        rule.onNodeWithText("Run Foo tests").assertIsDisplayed()
        rule.onNodeWithText("$ ./gradlew --no-daemon testDebugUnitTest --tests 'com.example.FooTest' 2>&1 | tail -50").assertExists()
        rule.onNodeWithText("Background task · finished · exit 0 · output 3 KB").assertIsDisplayed()
        rule.onNodeWithText("Background task · failed · exit 7 · output 0 KB").assertIsDisplayed()
        rule.onNodeWithText("Background task · running · output 1 KB").assertIsDisplayed()
        rule.onNodeWithTag("bg-task-b2secret9").performClick()
        rule.runOnIdle { assertEquals(listOf("b2secret9"), opened) }
    }

    @Test fun longCommandIsOneLineUntilLongPressed() {
        val long = work.tasks.first { it.id == "b1abc2def" }.let { it.copy(command = it.command + " && echo " + "word ".repeat(60)) }
        var taps = 0
        rule.setContent { MaterialTheme { TaskRow(long) { taps++ } } }
        val cmd = rule.onNodeWithText("$ " + long.command, useUnmergedTree = true)
        assertEquals(1, cmd.lines())
        rule.onNodeWithTag("bg-task-b1abc2def").performTouchInput { longClick() }
        rule.waitForIdle()
        assertTrue("expanded to several lines", rule.onNodeWithText("$ " + long.command, useUnmergedTree = true).lines() > 1)
        rule.runOnIdle { assertEquals(0, taps) }
    }

    @Test fun reportedSubagentsRowOpens() {
        var taps = 0
        rule.setContent { MaterialTheme { ReportedSubagentsRow(2, "Antigravity") { taps++ } } }
        rule.onNodeWithText("2 subagents running").assertIsDisplayed()
        rule.onNodeWithText("Reported by Antigravity in its footer · transcript not available").assertIsDisplayed()
        rule.onNodeWithText("2 subagents running").performClick()
        rule.runOnIdle { assertEquals(1, taps) }
    }
}
