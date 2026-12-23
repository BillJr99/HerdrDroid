package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 2.2.33: an empty Claude box in the layout of a long session, with invented text: a sent message above it on a grey
 * ground (it starts with the box's own sign), queued messages, a spinner, the box between two coloured rules, the mode
 * line and the list of background agents. Nothing there is typed text.
 */
class ClaudeEmptyBox2233Test {
    private val esc = "\u001B["
    private val rule = "${esc}38;2;136;136;136m" + "\u2500".repeat(90) + "${esc}0m"
    private val sent = "${esc}38;2;168;168;168m${esc}48;2;50;50;50m\u276F an earlier message that was sent${esc}0m"
    private val spinner = "${esc}38;2;215;119;87m\u273B Working\u2026 (2m 1s)${esc}0m"
    private fun box(inside: String) = "${esc}38;2;168;168;168m\u276F\u00A0${esc}0m$inside"
    private val hint = "${esc}2mPress up to edit queued messages${esc}0m"
    private val mode = "  \u23F5\u23F5 auto mode on \u00B7 11 background tasks \u00B7 esc to interrupt \u00B7 \u2193 to manage"
    private fun agents(n: Int) = listOf("  \u25CF main") +
        (1..n).map { "  \u25EF general-purpose  invented task $it        ${it}m 5s" }

    private fun screen(inside: String = "", list: Int = 8) = (listOf(sent, "", "  A reply of some length.", "", spinner, "",
        " ".repeat(50) + "Update installed \u00B7 /restart to apply", rule, box(inside), rule, mode, "") + agents(list)).joinToString("\n")

    private fun typed(s: String) = paneDraftOf(s, "claude")?.text

    @Test fun anEmptyBoxWithAgentsListedUnderItHasNoDraft() {
        for (n in 1..8) for (inside in listOf("", hint)) {
            val s = screen(inside, n)
            assertNull("$n agents", typed(s))
            assertEquals("$n agents", "", inputLineOf(s, "claude").orEmpty())
        }
    }

    @Test fun aDimSuggestionIsNotTyping() {
        val s = screen("${esc}2mrun the tests again${esc}0m")
        assertNull(typed(s))
        assertEquals("", inputLineOf(s, "claude").orEmpty())
    }
}
