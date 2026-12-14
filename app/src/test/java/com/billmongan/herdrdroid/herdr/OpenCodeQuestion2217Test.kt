package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/** 2.2.17: an OpenCode two-question dialog beside a sidebar still becomes a card. */
class OpenCodeQuestion2217Test {
    private fun resource(name: String) =
        checkNotNull(javaClass.getResource("/captures/hd2217/opencode/$name")).readText()

    @Test fun twoQuestionFrameWithSidebarYieldsBothQuestionsAndOptions() {
        val p = detectOpenCodeQuestion(resource("40-two-questions-live.txt"), resource("40-two-questions-live.txt"))
        assertNotNull("a two-question dialog beside a sidebar must be detected", p)
        p!!
        val text = (p.question + " " + (p.parts?.blocks?.joinToString(" ") { it.text } ?: "")).replace(Regex("\\s+"), " ")
        assertTrue("first question text must survive whole: $text", text.contains("The gate is failing with `PRECHECK FAIL"))
        assertTrue("second question text must survive whole: $text", text.contains("Should the precheck be run with a longer timeout to allow it to complete successfully?"))
        assertTrue("first answer must survive: $text", text.contains("Retry"))
        assertTrue("second answer must survive: $text", text.contains("Increase timeout"))
    }

    @Test fun twoQuestionFrameWithoutSidebarStillWorks() {
        val live = resource("40-two-questions-live.txt")
        val noSidebar = live.lines().joinToString("\n") { it.substringBefore("Context").trimEnd() }
            .replace("88,269 tokens", "").replace("69% used", "")
        val p = detectOpenCodeQuestion(noSidebar, noSidebar)
        assertNotNull("the same dialog without a sidebar must still be detected", p)
        val text = (p!!.question + " " + (p.parts?.blocks?.joinToString(" ") { it.text } ?: "")).replace(Regex("\\s+"), " ")
        assertTrue("first question text must survive whole: $text", text.contains("The gate is failing with `PRECHECK FAIL"))
        assertTrue("second answer must survive: $text", text.contains("Increase timeout"))
    }
}
