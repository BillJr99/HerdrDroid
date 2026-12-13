package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.TYPED_ANSWER_LABEL
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.shownChoices
import com.billmongan.herdrdroid.herdr.typedChatPair
import com.billmongan.herdrdroid.notify.alertPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.15 (PR #31 re-review 3): on a Copilot ask_user dialog an option the model wrote, "Chat about this", is an
 * ordinary option. It is never paired with Copilot's own Other row and dropped from the card or the alert (the
 * 2.1.4 merge is for dialogs that draw that native pair: Claude's AskUserQuestion, Oh My Pi's ask).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h1200dp")
class CopilotChatAboutThis2215UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun screen(h: String, n: String) =
        checkNotNull(javaClass.getResource("/captures/hd2215-keys/$h/$n.ansi")) { "$h/$n" }.readText().trimEnd()

    /** The real capture 02-question with the model's third option written as "Chat about this". */
    private fun copilotWithChatOption(): Prompt {
        val raw = screen("copilot", "02-question")
        val edited = raw.replace("   Blue", "   Chat about this")
        assertTrue(edited != raw)
        val p = checkNotNull(detectPrompt(edited, blocked = true, agent = "copilot"))
        assertTrue(p.copilotAsk)
        assertEquals(listOf("Red", "Green", "Chat about this", "Other (type your answer)"), p.choices.map { it.label })
        return p
    }

    @Test fun copilotModelWrittenChatAboutThisIsShownAndTappedOnTheCard() {
        val p = copilotWithChatOption()
        assertNull("no native pair on Copilot", typedChatPair(p.choices, p.copilotAsk))
        assertEquals(p.choices, shownChoices(p.choices, p.copilotAsk))
        // Without the Copilot rule the 2.1.4 merge would have dropped it (the finding).
        assertNotNull(typedChatPair(p.choices))
        val tapped = mutableListOf<String>()
        val typed = mutableListOf<String>()
        rule.setContent {
            PromptCard(p, "Copilot", onChoice = { tapped += it.label }, onKey = {}, onTypeAnswer = {},
                onTypedChoice = { typed += it.label })
        }
        rule.onNodeWithText("Chat about this", substring = true).assertExists()
        rule.onNodeWithText("Other (type your answer)", substring = true).assertExists()
        rule.onNodeWithText(TYPED_ANSWER_LABEL).assertDoesNotExist()
        rule.onNodeWithText("Chat about this", substring = true).performClick()
        rule.onNodeWithText("Other (type your answer)", substring = true).performClick()
        rule.runOnIdle {
            assertEquals("an ordinary option, tapped", listOf("Chat about this"), tapped)
            assertEquals("Copilot's own Other opens the answer field", listOf("Other (type your answer)"), typed)
        }
    }

    @Test fun copilotModelWrittenChatAboutThisKeepsItsAlertButton() {
        val p = copilotWithChatOption()
        val plan = alertPlan(p)
        val labels = plan.buttons.mapNotNull { it.choice?.label } + plan.inApp
        assertTrue(labels.toString(), labels.any { it.contains("Chat about this") })
        assertTrue(plan.buttons.none { it.typed })
    }
}
