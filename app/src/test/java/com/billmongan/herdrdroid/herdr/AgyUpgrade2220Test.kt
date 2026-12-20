package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Synthetic quota screens. Check key plans only, without sending input. */
class AgyUpgrade2220Test {
    private fun card(rows: String) = checkNotNull(detectPrompt(
        "$rows\n\n↑/↓ Navigate · enter Select · esc Cancel", true, "agy"
    )).forCard()

    @Test fun descriptionsAndLinksDoNotMoveTheHighlight() {
        val p = card("""
            You've reached your quota limit.

              Upgrade your plan
              Get higher rate limits and faster
              quota refreshes
              https://example.org/plans
            > Switch model
              Continue with another available
              model (/model)
              Wait until quota resets
        """.trimIndent())
        assertEquals(3, p.choices.size)
        assertEquals(listOf(
            "Upgrade your plan Get higher rate limits and faster quota refreshes https://example.org/plans",
            "Switch model Continue with another available model (/model)",
            "Wait until quota resets",
        ), p.choices.map { it.label })
        assertFalse(p.choices.any { it.label.startsWith("https:") })
        assertEquals("2", p.selected)
        assertEquals(listOf(listOf("up", "enter"), listOf("enter"), listOf("down", "enter")),
            p.choices.map { menuKeys(p, it) })
    }

    @Test fun aWrappedLastChoiceKeepsItsDescription() {
        val p = card("""
            Upgrade to keep going

            > Use AI credits
              Use existing AI credits when plan quota runs out
              Wait until quota resets
                Try again later
        """.trimIndent())
        assertEquals(listOf("Use AI credits Use existing AI credits when plan quota runs out",
            "Wait until quota resets Try again later"), p.choices.map { it.label })
        assertEquals(listOf("down", "enter"), menuKeys(p, p.choices.last()))
    }

    @Test fun separatedOptionsStillCountOnceWhenFocusIsLast() {
        val p = card("""
            Model quota exhausted

              Upgrade to keep going
              Upgrade to a Google AI plan for higher usage limits.

              Add AI credits
              https://example.org/credits

            > Wait until quota resets
        """.trimIndent())
        assertEquals(3, p.choices.size)
        assertEquals("3", p.selected)
        assertEquals(listOf("up", "up", "enter"), menuKeys(p, p.choices.first()))
        assertEquals("Add AI credits https://example.org/credits", p.choices[1].label)
    }

    @Test fun titleCanWrapAndAnUnrecognizedHighlightCannotSend() {
        val p = card("Model quota exhausted\n\n  Upgrade your\n  plan\n> Wait until\n  quota resets")
        assertEquals(listOf("Upgrade your plan", "Wait until quota resets"), p.choices.map { it.label })
        assertEquals("2", p.selected)
        val unknown = card("Model quota exhausted\n\n  Upgrade your plan\n> https://example.org\n  Switch model")
        assertEquals(true, unknown.terminalReview)
        assertEquals(0, unknown.choices.size)
    }

    @Test fun actionWordsInDescriptionsDoNotAddArrowSteps() {
        val p = card("Model quota exhausted\n  Upgrade your plan\n  Switch model to continue without upgrading\n> Wait until quota resets")
        assertEquals(listOf("Upgrade your plan Switch model to continue without upgrading",
            "Wait until quota resets"), p.choices.map { it.label })
        assertEquals("2", p.selected)
        assertEquals(listOf(listOf("up", "enter"), listOf("enter")), p.choices.map { menuKeys(p, it) })
    }

    @Test fun wrappedActionPrefixWithExtraWordsIsNotATitle() {
        val p = card("Model quota exhausted\n> Upgrade your\n  plan\n  Wait until\n  quota resets to try again\n  Switch\n  model")
        assertEquals(listOf("Upgrade your plan Wait until quota resets to try again", "Switch model"),
            p.choices.map { it.label })
        assertEquals("1", p.selected)
        assertEquals(listOf(listOf("enter"), listOf("down", "enter")), p.choices.map { menuKeys(p, it) })
    }

    @Test fun ambiguousHighlightRequiresTerminalReview() {
        val p = card("Model quota exhausted\n  Upgrade your plan\n> Switch model to continue without upgrading\n  Wait until quota resets")
        assertEquals(true, p.terminalReview)
        assertEquals(0, p.choices.size)
    }

    @Test fun normalModelNamesStaySeparate() {
        val p = card("Select model\n\n  alpha\n> beta\n  gamma")
        assertEquals(listOf("alpha", "beta", "gamma"), p.choices.map { it.label })
        assertEquals("2", p.selected)
    }
}
