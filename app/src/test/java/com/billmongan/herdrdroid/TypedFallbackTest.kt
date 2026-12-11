package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.TypedFallback
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.detectPrompt
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * 2.2.17 (card hd2217-question-free-text): red-first tests for TypedFallback helper
 * that provides key sequences for harnesses without built-in typed rows.
 */
class TypedFallbackTest {
    
    private fun screen(h: String, n: String) =
        checkNotNull(javaClass.getResource("/captures/hd2215/$h/$n.txt")) { "$h/$n" }.readText().trimEnd()
    
    private fun card(h: String, n: String): Prompt =
        checkNotNull(detectPrompt(screen(h, n), blocked = true, agent = h)) { "$h/$n did not parse" }
    
    private fun Prompt.choice(label: String) = choices.single { it.label.startsWith(label) }
    
    @Test fun claudeHasTypedFallback() {
        val p = card("claude", "20-reask-1")
        val keys = TypedFallback.freeTextPlan("claude", p, "hello there")
        assertNotNull(keys)
        assertEquals(listOf("down", "down", "down", "enter", "hello there", "enter"), keys)
    }
    
    @Test fun codexHasTypedFallback() {
        val p = card("codex", "32-narrow-question")
        val keys = TypedFallback.freeTextPlan("codex", p, "custom answer")
        assertNotNull(keys)
        assertEquals(listOf("down", "down", "down", "down", "tab", "custom answer", "enter"), keys)
    }
    
    @Test fun grokHasTypedFallback() {
        val p = card("grok", "02-question") // Using grok capture from FreeText2215Test
        val keys = TypedFallback.freeTextPlan("grok", p, "custom answer")
        assertNotNull(keys)
        assertEquals(listOf("z", "custom answer", "enter"), keys)
    }
    
    @Test fun copilotHasTypedFallback() {
        val p = card("copilot", "07-q2") // Using copilot capture from FreeText2215Test
        val keys = TypedFallback.freeTextPlan("copilot", p, "tiger")
        assertNotNull(keys)
        assertEquals(listOf("down", "down", "down", "enter", "tiger", "enter"), keys)
    }
    
    @Test fun ompHasTypedFallback() {
        val p = card("omp", "30-narrow-question")
        val keys = TypedFallback.freeTextPlan("omp", p, "custom color")
        assertNotNull(keys)
        assertEquals(listOf("down", "down", "down", "down", "enter", "custom color", "enter"), keys)
    }
    
    @Test fun opencodeHasTypedFallback() {
        val p = card("opencode", "31-narrow-question")
        val keys = TypedFallback.freeTextPlan("opencode", p, "a very large striped jungle cat from far away India")
        assertNotNull(keys)
        // Should select the 4th choice (index 3)
        assertEquals(listOf("down", "down", "down", "enter", "a very large striped jungle cat from far away India", "enter"), keys)
    }
    
    @Test fun agyHasTypedFallback() {
        val p = card("agy", "30-narrow-question")
        val keys = TypedFallback.freeTextPlan("agy", p, "custom answer")
        assertNotNull(keys)
        assertEquals(listOf("down", "down", "down", "down", "enter", "custom answer", "enter"), keys)
    }
    
    @Test fun hermesReturnsNullForTypedFallback() {
        // Hermes doesn't have a proven typed path in captures
        val p = card("hermes", "20-approval-try")
        val keys = TypedFallback.freeTextPlan("hermes", p, "any text")
        assertNull(keys)
    }
    
    @Test fun unknownAgentReturnsNullForTypedFallback() {
        val p = card("claude", "20-reask-1")
        val keys = TypedFallback.freeTextPlan("unknown", p, "any text")
        assertNull(keys)
    }
    
    @Test fun textWithSpacesQuotesAndNewlinesIsSentAsOneAnswer() {
        val p = card("claude", "20-reask-1")
        val text = "Hello \"world\"\nwith newlines"
        val keys = TypedFallback.freeTextPlan("claude", p, text)
        assertNotNull(keys)
        assertEquals(listOf("down", "down", "down", "enter", text, "enter"), keys)
    }
}