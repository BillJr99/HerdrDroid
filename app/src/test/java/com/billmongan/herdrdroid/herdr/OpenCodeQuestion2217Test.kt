package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/** 2.2.17: an OpenCode two-question dialog beside a sidebar still becomes a card. */
class OpenCodeQuestion2217Test {
    private fun resource(name: String) =
        checkNotNull(javaClass.getResource("/captures/hd2217/opencode/$name")).readText()

    private fun normalizedText(p: Prompt): String =
        (p.question + " " + (p.parts?.blocks?.joinToString(" ") { it.text } ?: "")).replace(Regex("\\s+"), " ")

    @Test fun twoQuestionFrameWithSidebarYieldsBothQuestions() {
        val live = resource("40-two-questions-live.txt")
        val p = detectOpenCodeQuestion(live, live)
        assertNotNull("a two-question dialog beside a sidebar must be detected", p)
        val text = normalizedText(p!!)
        assertTrue("first question missing: $text", text.contains("The gate is failing with `PRECHECK FAIL 0df30b7f50fe`"))
        assertTrue("first question tail missing: $text", text.contains("Should it fail, pass, or retry?"))
        assertTrue(
            "second question missing: $text",
            text.contains("Should the precheck be run with a longer timeout to allow it to complete successfully?"),
        )
        assertFalse("sidebar tokens leaked into card: $text", text.contains("88,269 tokens"))
        assertFalse("sidebar usage leaked into card: $text", text.contains("69% used"))
        assertFalse("footer sidebar leaked into card: $text", text.contains("• filesystem"))
    }

    @Test fun twoQuestionFrameWithoutSidebarStillWorks() {
        val live = resource("40-two-questions-live.txt")
        val noSidebar = live.lines().joinToString("\n") { line ->
            line.substringBefore("Context")
                .replace("S4 SSTV decoder upstream sync", "")
                .replace("88,269 tokens", "")
                .replace("69% used", "")
                .replace("• filesystem", "")
                .trimEnd()
        }
        val p = detectOpenCodeQuestion(noSidebar, noSidebar)
        assertNotNull("the same two-question dialog without a sidebar must still be detected", p)
        val text = normalizedText(p!!)
        assertTrue("first question missing: $text", text.contains("The gate is failing with `PRECHECK FAIL 0df30b7f50fe`"))
        assertTrue(
            "second question missing: $text",
            text.contains("Should the precheck be run with a longer timeout to allow it to complete successfully?"),
        )
    }

    @Test fun singleQuestionWithSidebarAndRepeatedContextLabelKeepsExactOptions() {
        val labelRow = "  ┃  Show Context".padEnd(84) + "Context"
        val opt1 = "  ┃  1. Retry".padEnd(84) + "88,269 tokens"
        val opt2 = "  ┃  2. Increase timeout".padEnd(84) + "69% used"
        val footer = "  ┃  ↑↓ select  enter submit  esc dismiss".padEnd(84) + "• filesystem"
        val screen = listOf(
            "  Earlier transcript row ending in Context",
            "  ┃",
            "  ┃  # Questions",
            "  ┃",
            labelRow,
            "  ┃",
            opt1,
            opt2,
            "  ┃",
            footer,
        ).joinToString("\n")
        val p = detectOpenCodeQuestion(screen, screen)
        assertNotNull("repeated Context label must not defeat sidebar stripping", p)
        p!!
        assertNotNull("single-question live card must carry openCodeQuestionFrame", p.openCodeQuestionFrame)
        assertEquals(listOf("Retry", "Increase timeout"), p.choices.map(Choice::label))
        assertEquals(listOf("1", "2"), p.choices.map(Choice::keys))
    }

    @Test fun staleOpenCodeCaptureFromReleaseBaseProducesNoQuestion() {
        val stale = checkNotNull(javaClass.getResource("/captures/hd2217-stale/opencode-a.txt")).readText()
        assertNull("stale OpenCode screen must not trigger a question card", detectOpenCodeQuestion(stale, stale))
    }
}
