package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.TypedFallback
import com.billmongan.herdrdroid.herdr.detectJunieTrust
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.isTypedAnswerChoice
import com.billmongan.herdrdroid.herdr.menuKeys
import com.billmongan.herdrdroid.notify.alertPlan
import com.billmongan.herdrdroid.ui.keysLabel
import com.billmongan.herdrdroid.ui.offersUnboundTypedAnswer
import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.17 (card hd2217-safe-answers): answers to a detected prompt go only as keys matching a
 * detected option ([menuKeys]), never free text into a dialog. Free text is allowed only on a
 * prompt whose detector marks a text field (a typed-answer row, a harness's own answer box, or
 * a zero-choice composer). The unbound raw-text-plus-Enter fallback is refused on every choice
 * prompt, whatever the harness, and the card says it with a "Send: ..." preview of the keys.
 */
class SafeAnswers2217Test {

    private fun screen(h: String, n: String) =
        checkNotNull(javaClass.getResource("/captures/hd2215/$h/$n.txt")) { "$h/$n" }.readText().trimEnd()

    private fun card(h: String, n: String): Prompt =
        checkNotNull(detectPrompt(screen(h, n), blocked = true, agent = h)) { "$h/$n did not parse" }

    private fun plain(): Prompt = Prompt(
        question = "Which one?",
        choices = listOf(Choice("Yes", "1", pressEnter = false), Choice("No", "2", pressEnter = false)),
    )

    private fun syntheticScreen(): String =
        "Some earlier output\n\nDo you want to proceed?\n ❯ 1. Yes\n   2. No"

    // --- Free text rejected on choice prompts (the generic guard) -----------------------------

    @Test fun freeTextRejectedOnEveryChoicePrompt() {
        for (h in listOf("claude", "codex", "grok", "copilot", "omp", "Oh My Pi", "opencode", "agy", "Antigravity", "junie", "hermes", "vibe", "muse", "unknown")) {
            assertNull("free text into a choice prompt must be refused for $h", TypedFallback.freeTextPlan(h, plain(), "hello there"))
        }
    }

    @Test fun freeTextRejectedForJunieTrustIncident() {
        val p = checkNotNull(
            detectJunieTrust(
                checkNotNull(javaClass.getResource("/captures/hd2217-junie/fixture-trust.txt")).readText()
            )
        )
        assertEquals(3, p.choices.size)
        assertNull(TypedFallback.freeTextPlan("junie", p, "uTrust it"))
        assertNull(TypedFallback.freeTextPlan("junie", p, "trust this project"))
    }

    @Test fun freeTextRejectedOnClaudeAskWithoutTypedRow() {
        val p = card("claude", "20-reask-1")
        assertTrue(p.choices.any { isTypedAnswerChoice(it.label) })
        assertNull(TypedFallback.freeTextPlan("claude", p, "green please"))
        // Synthetic Claude choice prompt with no typed row at all (the failing VM fixture shape).
        val q = checkNotNull(detectPrompt(syntheticScreen(), blocked = true, agent = "claude"))
        assertFalse(q.choices.any { isTypedAnswerChoice(it.label) })
        assertNull(TypedFallback.freeTextPlan("claude", q, "hello there"))
    }

    @Test fun freeTextRejectedOnCodexQuestionWithTypedRow() {
        val p = card("codex", "32-narrow-question")
        assertTrue("Codex's notes row is the harness's own typed path", p.choices.any { isTypedAnswerChoice(it.label) })
        assertNull(TypedFallback.freeTextPlan("codex", p, "red"))
    }

    @Test fun freeTextRejectedOnOpenCodeQuestionWithTypedRow() {
        val p = card("opencode", "30-narrow-question")
        assertTrue("OpenCode's last row is its own answer field", p.openCodeCustom != null || p.choices.any { isTypedAnswerChoice(it.label) })
        assertNull(TypedFallback.freeTextPlan("opencode", p, "red"))
    }

    @Test fun freeTextRejectedOnOmpAsk() {
        val p = card("omp", "30-narrow-question")
        assertTrue(p.choices.any { isTypedAnswerChoice(it.label) })
        assertNull(TypedFallback.freeTextPlan("omp", p, "red"))
    }

    @Test fun freeTextRejectedOnAgyWriteIn() {
        val p = card("agy", "31-narrow-writein")
        // The open Write-in box is detected as a review with no choices (AgyApproval assembles
        // the picker from its captured options as detail). TypedFallback is not the gate on that
        // shape: answerTyped's agy Write-in pre-pass refuses unbound text there because the text
        // would land in the dialog's own box as raw keys. The picker card is what the guard
        // names: a choice prompt, so free text gets no plan there either.
        assertTrue(p.terminalReview)
        assertTrue(p.choices.isEmpty())
        val picker = card("agy", "30-narrow-question")
        assertEquals(listOf("Red", "Green", "Blue", "Write-in..."), picker.choices.map { it.label })
        assertNull(TypedFallback.freeTextPlan("agy", picker, "red"))
    }

    @Test fun typedRowPromptsKeepNoUnboundCardOffer() {
        // offersUnboundTypedAnswer is the helper gate (its exclusions unchanged); the card
        // combines it with choices.isEmpty(), so a detected choice prompt shows no unbound
        // field even though the helper alone still answers true for Claude's reask card.
        val p = card("claude", "20-reask-1")
        assertFalse(offersUnboundTypedAnswer(p) && p.choices.isEmpty())
    }

    // --- Option keys accepted (the keys path is unchanged) ------------------------------------

    @Test fun optionKeysAcceptedForEveryFixturePrompt() {
        for ((h, n) in listOf(
            "claude" to "20-reask-1",
            "codex" to "32-narrow-question",
            "opencode" to "30-narrow-question",
            "omp" to "30-narrow-question",
            // Agy's open Write-in box parses as a choice-less review (see freeTextRejectedOnAgyWriteIn),
            // so its picker capture stands in for the options that answer by keys.
            "agy" to "30-narrow-question",
        )) {
            val p = card(h, n)
            val keysReady = p.choices.filterNot { isTypedAnswerChoice(it.label) }
            assertTrue("$h/$n has real options", keysReady.isNotEmpty())
            // Omp's Ask takes its keys only through the focused-Other rule, so menuKeys is null
            // there by design; every other fixture's non-typed options answer by keys.
            if (h != "omp") assertTrue("$h/$n options answer by keys", keysReady.all { menuKeys(p, it) != null })
        }
    }

    @Test fun junieTrustOptionsAnswerByArrowsAndEnter() {
        val p = checkNotNull(
            detectJunieTrust(
                checkNotNull(javaClass.getResource("/captures/hd2217-junie/fixture-trust.txt")).readText()
            )
        )
        val second = p.choices[1]
        assertEquals(listOf("down", "enter"), menuKeys(p, second))
        assertEquals("Send: Down, Enter -> ${second.label}", TypedFallback.unboundTypedPreview(p, second))
    }

    @Test fun syntheticQuestionApprovalStillAnswersByKeys() {
        val p = Prompt(
            "Run npm test?",
            listOf(Choice("Yes", "1", pressEnter = false), Choice("Yes, for this session", "2", pressEnter = false), Choice("No", "3", pressEnter = false)),
            selected = "1",
        )
        assertEquals(listOf("down", "down", "enter"), menuKeys(p, p.choices[2]))
        assertEquals("Send: Down, Down, Enter -> No", TypedFallback.unboundTypedPreview(p, p.choices[2]))
        assertNull(TypedFallback.freeTextPlan("claude", p, "yes"))
    }

    // --- Zero-choice prompts keep the composer path --------------------------------------------

    @Test fun zeroChoicePromptKeepsTheComposerPath() {
        val p = Prompt("Type your answer", emptyList())
        assertEquals("hello there", TypedFallback.freeTextPlan("claude", p, "hello there"))
        assertEquals("hello there", TypedFallback.freeTextPlan("codex", p, "hello there"))
        assertTrue(offersUnboundTypedAnswer(p))
    }

    // --- Notification: no fallback Reply on choice prompts --------------------------------------

    @Test fun alertPlanHasNoFallbackReplyForClaude() {
        val plan = alertPlan(plain(), "claude")
        assertNull("Claude choice prompts get no fallback Reply button", plan.buttons.find { it.reply })
        // Zero-choice prompts keep their Reply button (the ordinary composer path).
        val empty = alertPlan(Prompt("Type your answer", emptyList()), "claude")
        assertNotNull(empty.buttons.find { it.reply })
    }

    // --- The "Send: ..." preview -----------------------------------------------------------------

    @Test fun previewNamesTheKeysAndTheOption() {
        val p = Prompt(
            "Proceed?",
            listOf(Choice("Yes, proceed", "1", pressEnter = false), Choice("No", "2", pressEnter = false)),
            selected = "1",
        )
        val yes = p.choices[0]
        val no = p.choices[1]
        assertEquals("Send: Enter -> Yes, proceed", TypedFallback.unboundTypedPreview(p, yes))
        assertEquals("Send: Down, Enter -> No", TypedFallback.unboundTypedPreview(p, no))
        // No keys reach this option: the preview says so rather than inventing a send.
        val unreachable = Prompt(
            "Proceed?",
            listOf(Choice("Yes, proceed", "1", pressEnter = false), Choice("No", "2", pressEnter = false)),
        )
        assertEquals("Choose this option on the card", TypedFallback.unboundTypedPreview(unreachable, yes))
        assertEquals("Choose this option on the card", TypedFallback.unboundTypedPreview(unreachable, no))
    }

    @Test fun previewCapitalizesEnterAndArrows() {
        val c = Choice("Yes", "1", pressEnter = true)
        assertEquals("Send: ↓ Enter -> Yes", keysLabel(listOf("down", "enter"), c))
        assertEquals("Send: Esc -> Yes", keysLabel(listOf("esc"), c))
        assertEquals("Send: 1 + Enter -> Yes", keysLabel(null, c))
    }
}
