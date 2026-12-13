package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/** 2.2.17: an OpenCode question dialog beside a sidebar still becomes a card. */
class OpenCodeQuestion2217Test {
    // A live question dialog frame; the sidebar column sits right of every row.
    private fun frameWithSidebar(): String {
        val sidebar = listOf(
            " " .repeat(60) + "Context",
            " " .repeat(60) + "88,269 tokens",
            " " .repeat(60) + "69% used",
            " " .repeat(60) + "",
            " " .repeat(60) + "MCP",
            " " .repeat(60) + "• demo",
        )
        val rows = listOf(
            "┃",
            "┃  # Questions",
            "┃",
            "┃  The gate is failing with a timeout. What should happen?",
            "┃",
            "┃  1. Retry",
            "┃  2. Increase timeout",
            "┃",
            "┃  enter submit  esc dismiss",
        )
        return rows.mapIndexed { i, r -> r.padEnd(60) + (sidebar.getOrElse(i % sidebar.size) { "" }) }.joinToString("\n")
    }

    @Test fun questionWithSidebarIsDetected() {
        val p = detectOpenCodeQuestion(frameWithSidebar(), frameWithSidebar())
        assertNotNull("question beside a sidebar must be detected", p)
        p!!
        assertEquals("The gate is failing with a timeout. What should happen?", p.question.replace(Regex("\\s+"), " ").trim())
        assertEquals(listOf("1. Retry", "2. Increase timeout"), p.parts?.blocks?.map { it.text }?.filter { it.startsWith("1.") || it.startsWith("2.") } ?: p.choices.map(Choice::label))
    }
}
