package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/** 2.2.17: the per-agent "Send as subagent" wrapper. */
class SubagentTemplatesTest {
    private val withMechanism = listOf("claude", "codex", "grok", "muse", "vibe", "omp")
    private val fallback = listOf("pi", "opencode", "agy", "kiro", "hermes", "copilot", "opencode-academic", "unknown", null)

    private fun lines(s: String) = s.split("\n")

    @Test fun everyAgentWithAMechanismNamesItInTheFirstSentenceAndKeepsTheMessageVerbatim() {
        val msg = "Fix the parser.\n\n  Keep   spacing: \"quotes\" and \$vars and 'ticks'"
        val sentences = withMechanism.associateWith { SubagentTemplates.wrap(it, msg, "K7Q2M9XA") }
        withMechanism.forEach { a ->
            val t = sentences.getValue(a)
            assertTrue(a, t.contains(" ${SubagentTemplates.DELEGATE_TAIL}\n"))
            assertTrue(a, t.contains(SubagentTemplates.REPLY_LINE))
            assertTrue(a, t.endsWith("---- TASK BEGINS (id K7Q2M9XA) ----\n$msg\n---- TASK ENDS (id K7Q2M9XA) ----"))
            assertFalse(a, t.contains(SubagentTemplates.FALLBACK))
            assertTrue(a, SubagentTemplates.hasMechanism(a))
        }
        assertTrue(sentences.getValue("claude").startsWith("Run this task in one fresh-context subagent using the Agent tool"))
        assertTrue(sentences.getValue("codex").startsWith("Run this task in one new subagent using your multi-agent tools"))
        assertTrue(sentences.getValue("grok").startsWith("Run this task in one fresh subagent using the task tool."))
        assertTrue(sentences.getValue("muse").startsWith("Run this task in one fresh subagent. Do not"))
        assertTrue(sentences.getValue("vibe").startsWith("Run this task in one fresh subagent using your task tool."))
        assertTrue(sentences.getValue("omp").startsWith("Run this task with one call of your task tool"))
        assertEquals("each agent has its own wording", withMechanism.size, sentences.values.map { lines(it).first() }.toSet().size)
    }

    @Test fun anAgentWithNoVerifiedMechanismGetsTheFallbackThatAlsoWorksWithoutSubagents() {
        fallback.forEach { a ->
            val t = SubagentTemplates.wrap(a, "Count the files.", "AAAAAAAA")
            assertEquals(a.toString(), "${SubagentTemplates.FALLBACK}\n${SubagentTemplates.REPLY_LINE}\n---- TASK BEGINS (id AAAAAAAA) ----\nCount the files.\n---- TASK ENDS (id AAAAAAAA) ----", t)
            assertFalse(a.toString(), SubagentTemplates.hasMechanism(a))
        }
        assertTrue(SubagentTemplates.FALLBACK.contains("If you cannot, do the task yourself now with a fresh mind"))
        assertTrue(SubagentTemplates.REPLY_LINE.contains("exactly one line"))
    }

    @Test fun theIdIsEightCharactersAndRedrawnWhenItIsInTheMessage() {
        val t = SubagentTemplates.token("hello")
        assertEquals(8, t.length)
        assertTrue(t.all { it.isLetterOrDigit() })
        val draws = ArrayDeque(listOf("COLLIDES", "COLLIDES", "FRESH123"))
        assertEquals("FRESH123", SubagentTemplates.token("my COLLIDES text") { draws.removeFirst() })

        var collisions = 60
        assertEquals("FRESH123", SubagentTemplates.token("my COLLIDES text") {
            if (collisions-- > 0) "COLLIDES" else "FRESH123"
        })
        val wrapped = SubagentTemplates.wrap("claude", "10 KB " + "x".repeat(10_000))
        assertEquals(2, Regex("id [A-Z0-9]{8}\\)").findAll(wrapped).count())
        assertTrue(wrapped.contains("x".repeat(10_000)))
    }

    @Test fun aBlankMessageOrACommandCannotBeSent() {
        assertNotNull(SubagentTemplates.blockedReason(""))
        assertNotNull(SubagentTemplates.blockedReason("  \n "))
        assertNotNull(SubagentTemplates.blockedReason("/model"))
        assertNotNull(SubagentTemplates.blockedReason("  !ls"))
        assertNull(SubagentTemplates.blockedReason("do a thing / with slash"))
    }

    @Test fun pendingOrInsertedAttachmentCannotBeSent() {
        assertNotNull(SubagentTemplates.blockedReason("summarize it", hasPendingAttachment = true))
        val attached = "Attached file: /home/fixture/.herdrdroid/inbox/a.txt "
        assertTrue(SubagentTemplates.hasAttachmentText(attached))
        assertNotNull(SubagentTemplates.blockedReason(attached))
        val withText = "see /home/fixture/.herdrdroid/inbox/a.txt"
        assertTrue(SubagentTemplates.hasAttachmentText(withText))
        assertNotNull(SubagentTemplates.blockedReason(withText))
    }

    @Test fun plainShellPaneCannotSendAsSubagent() {
        assertNotNull(SubagentTemplates.blockedReason("echo hi", isAgentPane = false))
    }
}
