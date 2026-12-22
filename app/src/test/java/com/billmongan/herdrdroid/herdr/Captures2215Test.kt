package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.15 (the user: "everything goes into 2.2.15"): the gap-fill captures (captures/hd2215, real styled reads,
 * names and paths replaced): OpenCode's native permission buttons, Hermes's three-row Dangerous Command
 * with its ticking counter, and narrow (about 53 column) question dialogs for codex, agy, opencode and omp.
 */
class Captures2215Test {
    private fun screen(h: String, n: String) =
        checkNotNull(javaClass.getResource("/captures/hd2215/$h/$n.ansi")) { "$h/$n" }.readText()

    private fun card(h: String, n: String, styled: String = screen(h, n)) =
        checkNotNull(detectPrompt(styled, blocked = true, agent = h)) { "$h/$n did not parse" }.forCard()

    private fun Prompt.choice(label: String) = choices.single { it.label.startsWith(label) }

    // (a) OpenCode "△ Permission required": Allow once / Always allow / Reject on one row, the focus drawn only
    // as a background colour; right/left move it and Enter confirms (screens 34 to 37);
    // Reject is still the dialog's Esc.

    @Test fun openCodePermissionButtonsParseWithTheColourFocus() {
        for ((n, focus) in listOf("34-approval-sudo" to "1", "35-right" to "2", "36-right2" to "3")) {
            val p = card("opencode", n)
            assertFalse(n, p.terminalReview)
            assertTrue(n, p.openCodePermission)
            assertTrue(n, p.horizontal)
            assertEquals(n, listOf("Allow once", "Always allow", "Reject"), p.choices.map { it.label })
            assertEquals(n, focus, p.selected)
        }
    }

    @Test fun openCodePermissionChoicesSendArrowsThenOneEnter() {
        val p = card("opencode", "34-approval-sudo")
        assertEquals(listOf("enter"), menuKeys(p, p.choice("Allow once")))
        assertEquals(listOf("right", "enter"), menuKeys(p, p.choice("Always allow")))
        // Reject stays Esc wherever the focus is (2.1.2, and nativeOpenCodeRejectDoesNotConfirmTheHighlightedApproval):
        // a lost arrow can never turn it into Enter on Allow once. Capture 37 shows right right enter rejects too.
        assertEquals(listOf("esc"), menuKeys(p, p.choice("Reject")))
        // From the Reject focus (36) back to Allow once.
        val q = card("opencode", "36-right2")
        assertEquals(listOf("left", "left", "enter"), menuKeys(q, q.choice("Allow once")))
    }

    @Test fun openCodeAlwaysAllowAsksForConfirmationWithItsKeys() {
        val p = card("opencode", "34-approval-sudo")
        val always = p.choice("Always allow")
        assertTrue(approvesFromNowOn(always))
        val ask = checkNotNull(approveAllAsk(p, always))
        assertEquals("Always allow", ask.label)
        assertEquals(listOf("right", "enter"), ask.keys)
        assertNull(ask.reason)
        assertNull(approveAllAsk(p, p.choice("Allow once")))
    }

    @Test fun openCodePermissionAfterRejectIsGone() {
        assertNull(detectPrompt(screen("opencode", "37-reject-confirm"), blocked = false, agent = "opencode"))
    }

    // (b) Hermes "⚠️ Dangerous Command": 1 Allow once, 2 Deny, 3 Show full command; its "(86335s)" counter ticks.

    @Test fun hermesDangerousCommandParsesItsThreeRows() {
        val p = card("hermes", "20-approval-try")
        assertFalse(p.terminalReview)
        assertEquals(listOf("Allow once", "Deny", "Show full command"), p.choices.map { it.label.removePrefix("❯ ").trim() })
        assertEquals("1", p.selected)
        val deny = menuKeys(p, p.choice("Deny"))
        assertTrue("$deny", deny == listOf("down", "enter") || deny == listOf("2"))
        assertEquals("3", card("hermes", "21-on-show-full").selected)
    }

    @Test fun hermesCountdownDoesNotChangeTheCard() {
        val raw = screen("hermes", "20-approval-try")
        val later = raw.replace(Regex("""\((\d+)s\)""")) { m -> "(${m.groupValues[1].toLong() - 7}s)" }
        assertTrue("the capture has a counter", later != raw)
        assertEquals(cardScreenDigest(raw, "hermes"), cardScreenDigest(later, "hermes"))
        assertEquals(card("hermes", "20-approval-try"), card("hermes", "x", later))
    }

    @Test fun hermesShowFullCommandRedrawsWithTwoRowsAndThenTheDenialEndsIt() {
        val p = card("hermes", "22-full-command")
        assertEquals(listOf("Allow once", "Deny"), p.choices.map { it.label.removePrefix("❯ ").trim() })
        assertEquals("2", p.selected)
        assertNull(detectPrompt(screen("hermes", "23-after-deny"), blocked = false, agent = "hermes"))
    }

    // (d) Narrow (about 53 column) captures.

    @Test fun codexNarrowQuestionKeepsItsFourOptions() {
        val p = card("codex", "32-narrow-question")
        assertTrue(p.codexQuestion)
        assertEquals("Which color would you like?", p.question.trim())
        assertEquals(4, p.choices.size)
        listOf("Red", "Green", "Blue", "None of the above").forEachIndexed { i, l -> assertTrue(p.choices[i].label, p.choices[i].label.startsWith(l)) }
    }

    @Test fun agyNarrowQuestionParsesAndTheAnswerEndsIt() {
        val p = card("agy", "30-narrow-question")
        assertEquals(listOf("Red", "Green", "Blue", "Write-in..."), p.choices.map { it.label })
        assertEquals("1", p.selected)
        assertNull(detectPrompt(screen("agy", "32-narrow-after"), blocked = false, agent = "agy"))
    }

    @Test fun openCodeNarrowQuestionParsesAndTheAnswerEndsIt() {
        val p = card("opencode", "30-narrow-question")
        assertEquals(listOf("Red", "Green", "Blue"), p.choices.take(3).map { it.label })
        assertNull(detectPrompt(screen("opencode", "32-narrow-after"), blocked = false, agent = "opencode"))
    }

    @Test fun ompNarrowAskParsesWithTheFirstOptionPreselected() {
        val p = card("omp", "30-narrow-question")
        assertNotNull(p.ompAsk)
        assertEquals("1", p.selected)
        val other = p.choice("Other")
        assertTrue(OmpAsk.isEmptyOther(other.label))
        assertEquals(listOf("down", "down", "down"), moveKeys(p, other))
        // The typed text read back on the Other row (31): the field holds exactly the text.
        assertEquals("Other: tiger", card("omp", "31-direct-text-no-space").choices[3].label.replace(Regex("""\s+"""), " "))
    }
}
