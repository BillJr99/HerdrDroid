package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.15 (the user, 2026-12-04: "Herdrdroid is doing a terrible job letting me hit question card buttons ... please fix
 * for all agents"): the regressions [CardMatrix2215] found, each pinned on its captured screen.
 */
class CardButtons2215Test {
    private fun card(id: String): Prompt = runBlocking {
        val src = CardMatrix2215.sources().single { it.id == id }
        checkNotNull(CardMatrix2215.card(src)) { "no card for $id" }
    }

    /** A permission dialog that highlights a standing permission does not draw it as the blue (primary) button. */
    @Test fun theBlueButtonNeverGrantsAStandingPermission() {
        for ((id, highlighted) in listOf(
            "screens/hermes/derived-2.2.8-question/approval-selected-always" to "Add to permanent allowlist",
            "screens/hermes/derived-2.2.8-question/approval-selected-session" to "Allow for this session",
            "captures/hd2215/opencode/35-right" to "Always allow",
            "claudecorpus/trust-folder/focus-yes-134" to "Yes, I trust this folder",
        )) {
            val p = card(id)
            val rows = shownChoices(p.answerRows(), p.copilotAsk)
            assertEquals(id, highlighted, rows.firstOrNull { it.keys == p.selected }?.label)
            val blue = cardPrimaryChoice(p)
            assertTrue("$id: blue is ${blue?.label}", blue == null || !grantsStandingPermission(blue.label))
        }
    }

    /** A question's highlighted option stays blue, even when its words say "always" (it is not a permission). */
    @Test fun aQuestionsHighlightedOptionStaysBlue() {
        for (id in listOf("captures/hd2215-tall/hermes/tall-134x47", "captures/hd2215-tall/copilot/tall-134x47", "captures/hd2215-tall/agy/tall-134x47")) {
            val p = card(id)
            val blue = cardPrimaryChoice(p)
            assertNotNull(id, blue)
            assertEquals(id, p.selected, blue!!.keys)
        }
    }

    /**
     * Copilot's Other box or Grok's write-in open: the other rows are drawn disabled with the reason and the answer
     * path refuses them with the same reason (before 2.2.15 they looked live and a tap said only "Not sent").
     */
    @Test fun optionRowsWaitWhileTheTypedBoxIsOpen() {
        for (id in listOf("captures/hd2214-keys/copilot/03-on-other", "captures/hd2214-keys/grok/03-pressed-z")) {
            val p = card(id)
            val rows = shownChoices(p.answerRows(), p.copilotAsk)
            val waiting = rows.filter { cardChoiceBlockedReason(p, it) == TYPED_BOX_OPEN_REASON }
            assertTrue("$id: ${rows.map { it.label }}", waiting.isNotEmpty())
            assertTrue(id, waiting.none { isCardTypedRow(p, it) || isCopilotOtherRow(p, it) })
            assertNull(id, cardPrimaryChoice(p)?.takeIf { it in waiting })
        }
    }

    /** Vibe 3.2.1's trust dialog ignores Esc (live probe): "Don't trust" goes as Right and Enter, never Esc. */
    @Test fun vibeTrustRefusalIsArrowsAndEnter() = runBlocking {
        for (id in listOf("captures/hd2215-cards/vibe/trust-134x47", "captures/hd2215-cards/vibe/trust-44x22", "screens/vibe/derived-1.4.9/0801-trust-this-folder")) {
            val p = card(id)
            assertFalse(id, p.escRejects)
            val keys = p.choices.map { menuKeys(p, it) }
            assertTrue("$id: $keys", keys.none { it == listOf("esc") })
            val rows = CardMatrix2215.rows(CardMatrix2215.sources().single { it.id == id })
            assertTrue(rows.joinToString("\n") { it.tsv() }, rows.all { it.status != "GAP" })
        }
    }

    /** Kiro V3 at 44 columns wraps its rule options; each is still one option, and each button reaches its row. */
    @Test fun kiroWrappedOptionsStayWhole() = runBlocking {
        val id = "captures/hd2215-cards/kiro/approval-echo-44x22"
        val p = card(id)
        assertEquals(listOf("Allow once", "Deny once", "Create allow rule to approve future similar actions",
            "Create deny rule to block future similar actions"), p.choices.map { it.label })
        val rows = CardMatrix2215.rows(CardMatrix2215.sources().single { it.id == id })
        assertTrue(rows.joinToString("\n") { it.tsv() }, rows.all { it.status == "OK" })
    }

    /**
     * Final review of 2.2.15 (agy finding 5): two numbered columns in ordinary output ("1. Install    2. Configure")
     * are not buttons for any agent but Vibe, whose trust dialog is the only one drawn so with its hint scrolled off.
     */
    @Test fun numberedColumnsInOrdinaryOutputAreNoCard() {
        val out = "Here is the plan for the setup:\n\n  1. Install packages    2. Configure the service\n"
        assertNull(detectButtonRow(out))
        for (agent in listOf("claude", "codex", "grok", "hermes", "kiro", null))
            for (blocked in listOf(false, true))
                assertTrue("$agent blocked=$blocked", detectPrompt(out, blocked = blocked, agent = agent)?.horizontal != true)
        // Vibe's own dialog at a small size (hint scrolled off) is still its card.
        val vibe = checkNotNull(javaClass.getResource("/captures/hd2215-cards/vibe/trust-44x22.recent.txt")).readText()
        assertEquals(listOf("Trust folder", "Don't trust"), detectPrompt(vibe, blocked = true, agent = "vibe")?.choices?.map { it.label })
    }
}
