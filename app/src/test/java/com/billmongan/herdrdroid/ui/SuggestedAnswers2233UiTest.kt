package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.hermes.GatewayPrompt
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 2.2.33: suggested answers as they are drawn and tapped. The pictures land in build/reports/tests/queue-cards. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w400dp-h900dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SuggestedAnswers2233UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private var dark by mutableStateOf(false)
    private var scale by mutableStateOf(1f)
    private var wide by mutableStateOf(360)

    private fun chat(test: AskRig.() -> Unit) {
        val rig = AskRig()
        try { rig.vm.screen = Screen.Agent("p1"); rig.test() } finally { rule.runOnUiThread { rig.close() }; rig.a.home.deleteRecursively() }
    }
    private fun AskRig.look() { rule.runOnUiThread { read(); idle() }; rest() }
    private fun AskRig.show() {
        // Not look(): waiting for Compose before there is anything on the screen only spins for two seconds.
        rule.runOnUiThread { read(); idle() }
        rule.setContent {
            HerdrTheme(dark = dark) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Box(Modifier.width(wide.dp).height(720.dp).background(Palette.Ground).testTag("phone")) {
                        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Bottom) { PaneAskCards(vm, "p1", a.pane(), questionOpen = false) }
                    }
                }
            }
        }
        rest()
    }
    private fun rest() { rule.mainClock.advanceTimeBy(600); rule.waitForIdle() }
    private fun tap(tag: String) {
        try { rule.onNodeWithTag(tag).performScrollTo() } catch (_: AssertionError) { }
        rest(); rule.onNodeWithTag(tag).performClick(); rest()
    }
    private fun part(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true)
    private fun pictures(name: String) {
        for ((d, s, w) in listOf(Triple(false, 1f, 360), Triple(false, 2f, 320), Triple(true, 1f, 360))) {
            rule.runOnIdle { dark = d; scale = s; wide = w }
            rest()
            rule.onNodeWithTag("phone").captureRoboImage("build/reports/tests/queue-cards/$name${if (d) "-dark" else ""}${if (s > 1f) "-large" else ""}.png",
                roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
        }
        rule.runOnIdle { dark = false; scale = 1f; wide = 360 }
        rest()
    }

    @Test fun everySuggestedAnswerIsOnItsCardWithItsCommandAndSendsNothingByItself() = chat {
        val command = (1..7).joinToString("\n") { "echo line $it" }
        a.ask("Q-1", command = command, summary = "Prints seven lines.", age = 90); a.ask("Q-2", summary = "Makes a second file.")
        a.suggest("Q-1", reason = "It only prints."); a.suggest("Q-2", "no", reason = "It is not needed.")
        show()
        rule.onNodeWithText("Recommended: Approve. Suggested by \u201Chelper\u201D: \u201CIt only prints.\u201D").assertExists()
        rule.onNodeWithText("Recommended: Deny. Suggested by \u201Chelper\u201D: \u201CIt is not needed.\u201D").assertExists()
        rule.onAllNodesWithTag("ask-suggest-note").assertCountEquals(2)
        rule.onAllNodesWithTag("ask-command")[0].assertTextEquals(command)
        val lines = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        rule.onAllNodesWithTag("ask-command")[0].fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(lines)
        assertEquals("all of it, not its first lines", false, lines.single().hasVisualOverflow)
        rule.onAllNodesWithTag("ask-where").assertCountEquals(2)[0].assertTextEquals("Folder /work/demo · Computer builder")
        // 2.3.5: what a recommended answer does stays on it, and the tick is for what you chose.
        rule.onAllNodesWithText("Nothing is sent yet. Tap to send", useUnmergedTree = true).assertCountEquals(0)
        rule.onAllNodesWithText("It may run this once", useUnmergedTree = true).assertCountEquals(2)
        rule.onAllNodesWithText("It is not run", useUnmergedTree = true).assertCountEquals(2)
        rule.onAllNodesWithText("✓", useUnmergedTree = true).assertCountEquals(0)
        assertEquals("nothing went out by itself", 0, a.decided.size)
        rule.onNodeWithTag("code-field").assertDoesNotExist()
        pictures("suggested-review")
        // The last card's marked answer.
        rule.onAllNodesWithTag("ask-deny")[1].performScrollTo(); rest()
        rule.onAllNodesWithTag("ask-deny")[1].performClick(); rest()
        assertEquals("only what was tapped", listOf("Q-2" to "deny"), a.decided.map { it[0] to it[1] })
    }

    @Test fun theSuggestedChoiceIsMarkedAndCanBeChanged() = chat {
        a.ask("Q-1"); a.suggest("Q-1")
        show()
        // One request shows its question, with the suggested choice marked.
        rule.onNodeWithTag("ask-approve").assertIsNotSelected()
        part("ask-suggested").assertTextEquals("Suggested by \u201Chelper\u201D")
        pictures("suggested-page")
        tap("ask-deny")
        assertEquals(listOf("Q-1" to "deny"), a.decided.map { it[0] to it[1] })
    }

    @Test fun aYesFromTheAgentThatAsksSaysSo() = chat {
        a.ask("Q-1"); show()
        for (name in listOf("worker", "Claude", "tab")) {
            a.suggest("Q-1", by = name); look()
            part("ask-suggested").assertTextEquals("Suggested by the agent that asks")
        }
    }

    @Test fun approveOnALongCommandIsNotMarkedAndOneTapStillSends() = chat {
        a.ask("Q-1", command = (1..40).joinToString("\n") { "echo line $it" }); a.suggest("Q-1")
        show()
        rule.onNodeWithTag("ask-approve").assertIsNotSelected()
        part("ask-suggested").assertTextEquals("Suggested by \u201Chelper\u201D")
        pictures("suggested-long")
        tap("ask-approve")
        assertEquals(listOf("Q-1" to "approve"), a.decided.map { it[0] to it[1] })
    }

    /** The page stays under the finger, and the marked choice shows on it. */
    @Test fun aSuggestionThatArrivesLaterDoesNotTurnThePage() = chat {
        a.ask("Q-1"); show()
        rule.onNodeWithTag("ask-approve").assertIsNotSelected()
        a.suggest("Q-1"); look()
        part("ask-suggested").assertTextEquals("Suggested by \u201Chelper\u201D")
    }

    @Test fun oddTextInTheFileIsWrittenOutCutAndNamed() = chat {
        a.ask("Q-1", age = 90); a.ask("Q-2")
        a.suggest("Q-1", by = "help\u202Eer", reason = "See https://example.com \u0007" + "long ".repeat(100))
        a.suggest("Q-2", by = "h\u0435lper", reason = "It is fine.")
        show()
        val text = rule.onAllNodesWithTag("ask-recommend", useUnmergedTree = true)[0].fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single()
        assertEquals("written out", true, text.text.startsWith("Recommended: Approve. Suggested by \u201Chelp\u2039U+202E\u203Aer\u201D: \u201CSee https://example.com \u2039U+0007\u203Along long"))
        assertEquals("the whole reason, not cut", true, text.text.endsWith("long\u201D"))
        assertEquals("no cut marker", false, text.text.contains("\u2026"))
        assertEquals("no link", 0, text.getLinkAnnotations(0, text.length).size)
        rule.onAllNodesWithTag("ask-suggested", useUnmergedTree = true)[1].assertTextEquals("Suggested by \u201Ch\u0435lper\u201D")
        rule.onAllNodesWithTag("ask-suggest-odd").assertCountEquals(2)
        for (at in 0..1) rule.onAllNodesWithTag("ask-approve")[at].assertIsNotSelected()
    }

    @Test fun hermesMarksItsOwnRecommendedChoiceAndSendsItOnlyOnATap() {
        val answers = mutableListOf<String>()
        rule.setContent {
            ExternalHermesClarify(title = "Which checks?", description = null, choices = listOf("Style", "Links (Recommended)"), multiSelect = true, enabled = true, status = null) { answers += it }
        }
        rule.onNodeWithText("Links (Recommended)").assertIsOn(); rule.onNodeWithText("Style").assertIsOff()
        rule.runOnIdle { assertEquals(emptyList<String>(), answers) }
        rule.onNodeWithText("Links (Recommended)").performClick().assertIsOff()
        rule.onNodeWithText("Style").performClick()
        rule.onNodeWithText("Answer").performClick()
        rule.runOnIdle { assertEquals(listOf("[\"Style\"]"), answers) }
    }

    @Test fun hermesMarksNothingWhenTwoChoicesAreRecommended() {
        rule.setContent {
            ExternalHermesClarify(title = "Which check?", description = null, choices = listOf("Style (recommended)", "Links (Recommended)"), multiSelect = false, enabled = true, status = null) { }
        }
        rule.onNodeWithText("Links (Recommended)").assertIsNotSelected()
        rule.onNodeWithText("Answer").assertIsNotEnabled()
    }

    @Test fun aMessagingQuestionMarksItsRecommendedChoiceToo() {
        val answers = mutableListOf<String?>()
        val p = GatewayPrompt("s1", "telegram", "q1", "clarify", 1, choices = listOf("Red", "Green (Recommended)"), question = "Which colours?", multiSelect = true, digest = "d")
        rule.setContent { HermesGatewayCard(p, sending = false) { _, a, _ -> answers += a } }
        rest()
        rule.runOnIdle { assertEquals(0, answers.size) }
        rule.onNodeWithText("Answer").assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(true, answers.single()!!.let { "Green" in it && "Red" !in it }) }
    }
}
