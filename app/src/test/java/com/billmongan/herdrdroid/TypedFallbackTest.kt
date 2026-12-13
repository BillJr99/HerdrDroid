package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.TypedFallback
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.detectPrompt
import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.17 (card hd2217-question-free-text): red-first tests for TypedFallback helper
 * that provides fallback text plan for harnesses without built-in typed rows.
 */
class TypedFallbackTest {
    
    private fun screen(h: String, n: String) =
        checkNotNull(javaClass.getResource("/captures/hd2215/$h/$n.txt")) { "$h/$n" }.readText().trimEnd()
    
    private fun card(h: String, n: String): Prompt =
        checkNotNull(detectPrompt(screen(h, n), blocked = true, agent = h)) { "$h/$n did not parse" }
    
    private fun Prompt.choice(label: String) = choices.single { it.label.startsWith(label) }
    
    @Test fun claudeHasTypedFallback() {
        val p = card("claude", "20-reask-1")
        val text = TypedFallback.freeTextPlan("claude", p, "hello there")
        assertNotNull(text)
        assertEquals("hello there", text)
    }
    
    @Test fun codexHasTypedFallback() {
        // Note: Using existing opencode capture as codex capture not available
        val p = card("opencode", "30-narrow-question")
        val text = TypedFallback.freeTextPlan("codex", p, "custom answer")
        assertNotNull(text)
        assertEquals("custom answer", text)
    }
    
    @Test fun grokHasTypedFallback() {
        // Note: Using existing opencode capture as grok capture not available in hd2215
        val p = card("opencode", "30-narrow-question")
        val text = TypedFallback.freeTextPlan("grok", p, "custom answer")
        assertNotNull(text)
        assertEquals("custom answer", text)
    }
    
    @Test fun copilotHasTypedFallback() {
        // Note: Using existing opencode capture as copilot capture not available in hd2215
        val p = card("opencode", "30-narrow-question")
        val text = TypedFallback.freeTextPlan("copilot", p, "tiger")
        assertNotNull(text)
        assertEquals("tiger", text)
    }
    
    @Test fun ompHasTypedFallback() {
        // Note: Using existing opencode capture as omp capture not available
        val p = card("opencode", "30-narrow-question")
        val text = TypedFallback.freeTextPlan("omp", p, "custom color")
        assertNotNull(text)
        assertEquals("custom color", text)
    }
    
    @Test fun opencodeHasTypedFallback() {
        val p = card("opencode", "30-narrow-question")
        val text = TypedFallback.freeTextPlan("opencode", p, "a very large striped jungle cat from far away India")
        assertNotNull(text)
        assertEquals("a very large striped jungle cat from far away India", text)
    }
    
    @Test fun agyHasTypedFallback() {
        // Note: Using existing opencode capture as agy capture not available in hd2215
        val p = card("opencode", "30-narrow-question")
        val text = TypedFallback.freeTextPlan("agy", p, "custom answer")
        assertNotNull(text)
        assertEquals("custom answer", text)
    }
    
    @Test fun hermesReturnsNullForTypedFallback() {
        // Hermes doesn't have a proven typed path in captures
        val p = card("hermes", "20-approval-try")
        val text = TypedFallback.freeTextPlan("hermes", p, "any text")
        assertNull(text)
    }
    
    @Test fun unknownAgentReturnsNullForTypedFallback() {
        val p = card("claude", "20-reask-1")
        val text = TypedFallback.freeTextPlan("unknown", p, "any text")
        assertNull(text)
    }
    
    @Test fun textWithSpacesQuotesAndNewlinesIsSentAsOneAnswer() {
        val p = card("claude", "20-reask-1")
        val text = "Hello \"world\"\nwith newlines"
        val result = TypedFallback.freeTextPlan("claude", p, text)
        assertNotNull(result)
        assertEquals(text, result)
    }

    /**
     * 2.2.17 cheap review: Oh My Pi's approval box refuses unbound text ([AppViewModel.answerTyped]), so
     * the capability must not claim a plan for it; otherwise the card shows a button that cannot send.
     */
    @Test fun ompApprovalHasNoTypedFallback() {
        val p = Prompt("Allow the tool?", listOf(Choice("Allow once", "1", pressEnter = false), Choice("Deny", "2", pressEnter = false)), ompApproval = true)
        assertNull(TypedFallback.freeTextPlan("omp", p, "no thanks"))
    }

    /** 2.2.17 cheap review: a production label ("Oh My Pi", "Antigravity") still names its stable agent id. */
    @Test fun productionLabelsResolveToTheirStableId() {
        val p = card("claude", "20-reask-1")
        assertNotNull(TypedFallback.freeTextPlan("Antigravity", p, "hello"))
        assertNotNull(TypedFallback.freeTextPlan("Oh My Pi", p, "hello"))
    }
}
