package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

// Synthetic screen in the format rendered by Hermes UI-TUI ClarifyPrompt and StatusRule.
internal val hermesClarify = """
     ask 1 question
     ▸ Which database should the fixture use?
       ▸ 1. SQLite
         2. Postgres
         3. Other (type your answer)
     0/1 answered · ↑/↓ select · Enter confirm and continue · Tab/Shift+Tab switch
     question · Esc/Ctrl+C cancel

     ─ working │ fixture │ 1K/100K ─────
""".trimIndent()

class HermesClarifyTest {
    @Test fun nativeSingleChoiceUsesOnlyTheExactDigitEvenWhenFocusMoves() {
        val shown = checkNotNull(detectPrompt(hermesClarify, false, "hermes"))
        assertEquals("Which database should the fixture use?", shown.question)
        assertEquals(listOf("SQLite", "Postgres"), shown.choices.map { it.label })
        val redrawn = hermesClarify.replace("▸ 1. SQLite", "  1. SQLite").replace("  2. Postgres", "▸ 2. Postgres")
        val fresh = checkNotNull(detectPrompt(redrawn, false, "hermes"))
        assertTrue(cardAnswerStillFits(shown, fresh))
        // 2.2.15 (the user: "arrows to the option, then Enter"): from the fresh read's own highlight, already on 2.
        assertEquals(listOf("enter"), menuKeys(fresh, shown.choices[1]))
        assertEquals(listOf("up", "enter"), menuKeys(fresh, shown.choices[0]))
        assertNull(com.billmongan.herdrdroid.voice.voiceCardKeys(fresh, shown.choices[1]))
    }

    @Test fun compactClassicSingleChoiceIsActionable() {
        val card = compactClassicCard("clarify-single-first")
        assertEquals("Which branch should the demo build use?", card.question)
        assertEquals("1", card.selected)
        assertEquals(listOf("enter"), menuKeys(card, card.choices.first()))
    }

    @Test fun compactClassicKeepsRecommendationSeparateFromHighlightedChoice() {
        val card = compactClassicCard("clarify-single-second") {
            it.replace("1. main", "1. main (Recommended)")
        }
        assertEquals("main (Recommended)", card.choices.first().label)
        assertEquals("2", card.selected)
        assertEquals(listOf("up", "enter"), menuKeys(card, card.choices.first()))
    }

    @Test fun compactClassicKeepsTheEntireWrappedQuestion() {
        val card = compactClassicCard("clarify-long-question")
        assertEquals(
            "Before I publish the demo notes, which of the two prepared summaries should go at the top of the page that readers see first?",
            card.question,
        )
        assertEquals(listOf("The short summary", "The detailed summary", "Other"), card.choices.map { it.label })
    }

    @Test fun wrappedInkQuestionIsActionableAndMarksThePaneWaiting() {
        val text = hermesClarify.replace("Which database should the fixture use?", "Which database should the\nfixture use?")
        val card = checkNotNull(detectPrompt(text, false, "hermes"))
        assertFalse(card.terminalReview)
        assertEquals("Which database should the fixture use?", card.question)
        assertEquals(listOf("down", "enter"), menuKeys(card, card.choices[1]))
        val pane = Pane("p1", "t1", "w1", "hermes", Status.WORKING, "", "/fixture")
        assertEquals(Status.NEEDS_YOU, markHermesScreen(pane, text).status)

        val numberedWrap = text.replace("fixture use?", "1. fixture use?")
        val wrapped = checkNotNull(detectPrompt(numberedWrap, false, "hermes"))
        assertEquals("Which database should the 1. fixture use?", wrapped.question)
        assertFalse(wrapped.terminalReview)
    }

    @Test fun answeredClarifyLogDoesNotOfferAnAnswer() {
        val text = """
            ? Clarify: Which fixture should run? → Smoke (Recommended)
            ❓ Clarify Which fixture should run?  12.0s
            📖 Read fixture.txt  0.2s
        """.trimIndent()
        assertNull(detectPrompt(text, false, "hermes"))
        assertTrue(detectPrompt(text, true, "hermes")?.choices.orEmpty().isEmpty())
        val pane = Pane("p1", "t1", "w1", "hermes", Status.WORKING, "", "/fixture")
        assertEquals(Status.WORKING, markHermesScreen(pane, text).status)
    }

    private fun compactClassicCard(name: String, transform: (String) -> String = { it }): Prompt {
        val source = checkNotNull(javaClass.getResource("/screens/hermes/derived-2.2.8-question/$name.txt")).readText()
        val compact = transform(source.replace(Regex("""(?m)^\? ❯ *$"""), "?"))
        assertNotEquals(source, compact)
        val card = checkNotNull(detectPrompt(compact, true, "hermes")) { compact }
        assertTrue(card.hermesClarify)
        assertFalse(card.terminalReview)
        assertEquals(card, detectPrompt(compact, false, "hermes"))
        return card
    }

    @Test fun unsupportedOrAmbiguousLiveShapesAreTerminalOnly() {
        val variants = listOf(
            hermesClarify.replace("↑/↓ select", "Space toggle · ↑/↓ select")
                .replace("1. SQLite", "[ ] 1. SQLite").replace("2. Postgres", "[x] 2. Postgres"),
            hermesClarify.replace("ask 1 question", "ask 2 questions").replace("0/1", "0/2")
                .replace("confirm and continue", "lock answer").replace("0/2 answered", "· Another question?\n0/2 answered"),
            hermesClarify.substringBefore("  ▸ 1.") + "> draft\n0/1 answered · Enter confirm and continue · Esc back",
            hermesClarify.replace("▸ 1.", "  1."),
            hermesClarify.substringAfter("ask 1 question"),
        )
        variants.forEach { frame ->
            val card = checkNotNull(detectPrompt(frame, false, "hermes")) { frame }
            assertTrue(frame, card.terminalReview)
            assertTrue(card.choices.isEmpty())
        }
    }

    @Test fun statusRuleAfterClarifyDoesNotMaskANewerApproval() {
        val approval = checkNotNull(javaClass.getResource(
            "/screens/hermes/derived-1.4.9/1001-dangerous-command-approval.txt")).readText()
        val expected = checkNotNull(detectPrompt(approval, false, "hermes"))
        assertTrue(expected.choices.isNotEmpty())
        assertEquals(expected, detectPrompt("$hermesClarify\n\n$approval", false, "hermes"))
    }

    @Test fun ambiguousTextAfterStatusRuleKeepsClarifyTerminalOnly() {
        val card = checkNotNull(detectPrompt("$hermesClarify\nUnrecognized output", false, "hermes"))
        assertTrue(card.hermesClarify)
        assertTrue(card.terminalReview)
        assertTrue(card.choices.isEmpty())
    }

    @Test fun expiredClarifyIsNotALiveQuestionAndDoesNotMaskANewerApproval() {
        val expired = """
            (clarify timed out after 90s — continuing without an answer)
            ❓ Clarify("1 question")
            ask (1 questions)
              · Which database should the fixture use? (no answer)
              (timed out)
            ──────────
            ❯
            ──────────
            ☤ fixture · 1K/100K
        """.trimIndent()
        assertNull(detectPrompt(expired, false, "hermes"))
        assertNull(detectPrompt(expired, true, "hermes"))
        assertNull(detectPrompt("$hermesClarify\n$expired", true, "hermes"))
        val approval = checkNotNull(javaClass.getResource(
            "/screens/hermes/derived-1.4.9/1001-dangerous-command-approval.txt")).readText()
        val after = checkNotNull(detectPrompt("$hermesClarify\n$expired\n$approval", false, "hermes"))
        assertTrue(after.choices.isNotEmpty())
        assertTrue(after.question.contains("Dangerous Command"))
    }
}
