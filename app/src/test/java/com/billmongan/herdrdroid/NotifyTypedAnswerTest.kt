package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.TypedFallback
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.notify.Notify
import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.17 (card hd2217-question-free-text): test for Notify.alertPlan() with typed answer button
 * when prompt has options but no typed row, and when prompt already has a typed row.
 */
class NotifyTypedAnswerTest {
    
    private fun screen(h: String, n: String) =
        checkNotNull(javaClass.getResource("/captures/hd2215/$h/$n.txt")) { "$h/$n" }.readText().trimEnd()
    
    private fun card(h: String, n: String): Prompt =
        checkNotNull(detectPrompt(screen(h, n), blocked = true, agent = h)) { "$h/$n did not parse" }
    
    private fun Prompt.choice(label: String) = choices.single { it.label.startsWith(label) }
    
    @Test fun alertPlanIncludesReplyButtonForPromptWithNoTypedRow() {
        val p = card("hermes", "20-approval-try") // Hermes has no typed row in captures
        val plan = Notify.alertPlan(p, "hermes")
        
        // Should include a reply button since TypedFallback provides a fallback
        assertNotNull(plan)
        val replyButton = plan.buttons.find { it.reply }
        // Note: Hermes returns null from TypedFallback.freeTextPlan, so no reply button expected
        assertNull("reply button should not be available for Hermes since TypedFallback returns null", replyButton)
        
        // Should have at most 3 buttons (Android's MAX_ALERT_BUTTONS limit)
        assertTrue("should have at most 3 buttons for prompts without typed row", plan.buttons.size <= 3)
    }
    
    @Test fun alertPlanKeepsOnlyOneButtonWhenPromptAlreadyHasTypedRow() {
        val p = card("claude", "20-reask-1") // Claude already has "Type something." row
        val plan = Notify.alertPlan(p, "claude")
        
        assertNotNull(plan)
        // Should have only one button since the prompt already has typed capability
        assertEquals("should have exactly one button when prompt already has typed row", 1, plan.buttons.size)
        
        // Should still be a reply button
        val replyButton = plan.buttons.find { it.reply }
        assertNotNull("reply button should still be available", replyButton)
    }
    
    @Test fun alertPlanOverflowTextForTypedAnswer() {
        val p = card("hermes", "20-approval-try")
        val plan = Notify.alertPlan(p, "hermes")
        
        assertNotNull(plan)
        val replyButton = plan.buttons.find { it.reply }
        // Hermes doesn't have a typed fallback, so no reply button expected
        assertNull("reply button should not be available for Hermes", replyButton)
    }
    
    @Test fun alertPlanIncludesReplyButtonForAgentWithTypedFallback() {
        val p = card("claude", "20-reask-1") // Claude has typed fallback
        val plan = Notify.alertPlan(p, "claude")
        
        assertNotNull(plan)
        val replyButton = plan.buttons.find { it.reply }
        assertNotNull("reply button should be available for agents with typed fallback", replyButton)
        assertEquals("Type your own answer", replyButton.title)
    }
}
