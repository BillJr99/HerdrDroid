package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.notify.alertPlan
import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.17 (card hd2217-question-free-text): the notification's Reply button. A harness with no typed row
 * of its own gets one when [com.billmongan.herdrdroid.herdr.TypedFallback] has a proven path for it; Hermes
 * has none, and a harness that already shows its own typed row keeps that row and gains no second one.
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
        val plan = alertPlan(oneChoice(), "claude")
        val reply = plan.buttons.find { it.reply }
        assertNotNull("claude has a proven typed fallback, so the alert offers Reply", reply)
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
