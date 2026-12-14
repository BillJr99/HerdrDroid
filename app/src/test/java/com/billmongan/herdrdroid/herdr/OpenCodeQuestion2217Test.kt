package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/** 2.2.17: an OpenCode two-question dialog beside a sidebar still becomes a card. */
class OpenCodeQuestion2217Test {
    private fun resource(name: String) =
        checkNotNull(javaClass.getResource("/captures/hd2217/opencode/$name")).readText()

    @Test fun twoQuestionFrameWithSidebarYieldsBothQuestionsAndOptions() {
        val p = detectOpenCodeQuestion(resource("40-two-questions-live.txt"), resource("40-two-questions-live.txt"))
        assertNotNull("a live question dialog beside a sidebar must be detected", p)
        p!!
        assertNotNull("a live card, not a review-only card", p.openCodeQuestionFrame)
        assertEquals(
            "The gate is failing with `PRECHECK FAIL 0df30b7f50fe` — the precheck script is timing out. " +
                "What is the correct behavior when a precheck times out? Should it fail, pass, or retry?",
            p.question.replace(Regex("\\s+"), " ").trim(),
        )
        assertEquals(listOf("Retry", "Increase timeout"), p.choices.map(Choice::label))
        assertEquals(listOf("1", "2"), p.choices.map(Choice::keys))
    }

    @Test fun twoQuestionFrameWithoutSidebarStillWorks() {
        val live = resource("40-two-questions-live.txt")
        val noSidebar = live.lines().joinToString("\n") { it.substringBefore("Context").trimEnd() }
            .replace("88,269 tokens", "").replace("69% used", "")
        val p = detectOpenCodeQuestion(noSidebar, noSidebar)
        assertNotNull("the same dialog without a sidebar must still be detected", p)
        assertEquals(listOf("Retry", "Increase timeout"), p!!.choices.map(Choice::label))
        assertTrue(p.question.contains("The gate is failing with `PRECHECK FAIL"))
    }
}
