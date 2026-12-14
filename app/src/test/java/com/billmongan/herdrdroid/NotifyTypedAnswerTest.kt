package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.notify.alertPlan
import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.17 (card hd2217-question-free-text; card hd2217-safe-answers): the notification's Reply button.
 * A choice prompt gets no fallback Reply: free text into a dialog is refused, and its options are
 * the buttons. A prompt with its own typed row keeps that row and gains no second one; a prompt
 * with no options keeps its Reply button (the ordinary composer path).
 */
class NotifyTypedAnswerTest {

    private fun screen(h: String, n: String) =
        checkNotNull(javaClass.getResource("/captures/hd2215/$h/$n.txt")) { "$h/$n" }.readText().trimEnd()

    private fun card(h: String, n: String): Prompt =
        checkNotNull(detectPrompt(screen(h, n), blocked = true, agent = h)) { "$h/$n did not parse" }

    private fun oneChoice(): Prompt = Prompt(
        question = "Which color?",
        choices = listOf(Choice("Red", "1", pressEnter = false)),
    )

    @Test fun typedFallbackAgentGetsAReplyButton() {
        // 2.2.17 safe-answers: a choice prompt gets no fallback Reply on any harness.
        val plan = alertPlan(oneChoice(), "claude")
        assertNull("claude choice prompts get no fallback Reply button", plan.buttons.find { it.reply })
        // A prompt with no options keeps its Reply button (the ordinary composer path).
        val noOptions = alertPlan(Prompt(question = "Type your answer", choices = emptyList()), "claude")
        val reply = noOptions.buttons.find { it.reply }
        assertNotNull("a prompt with no options keeps its Reply button", reply)
        assertEquals("Reply", reply!!.title)
    }

    @Test fun unprovenHarnessesGetNoFallbackReplyButton() {
        for (agent in listOf("codex", "omp", "agy", "opencode", "pi", "vibe")) {
            val plan = alertPlan(oneChoice(), agent)
            assertNull("unproven harness $agent must not offer fallback Reply", plan.buttons.find { it.reply })
        }
    }

    @Test fun hermesGetsNoReplyButton() {
        val plan = alertPlan(oneChoice(), "hermes")
        assertNull("Hermes has no typed path, so the alert offers no Reply", plan.buttons.find { it.reply })
    }

    @Test fun aPromptWithItsOwnTypedRowKeepsThatRowAndGainsNoFallbackReply() {
        val plan = alertPlan(
            Prompt(
                question = "Which color do you choose?",
                choices = listOf(
                    Choice("Red", "1", pressEnter = false),
                    Choice("Type something.", "4", pressEnter = false),
                    Choice("Chat about this", "5", pressEnter = false),
                ),
            ),
            "claude",
        )
        assertTrue("the merged typed row is still offered", plan.buttons.any { it.typed })
        assertNull("the fallback Reply is not added beside the harness's own typed row", plan.buttons.find { it.reply })
    }
}
