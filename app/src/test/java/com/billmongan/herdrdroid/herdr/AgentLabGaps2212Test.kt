package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Failing-first regression suite backed directly by the real agent-lab captures for every
 * remaining open gap assigned to the multiq lane (Claude 2.1.332 & Codex 0.172.0).
 */
class AgentLabGaps2212Test {
    private fun labCapture(name: String): String =
        checkNotNull(javaClass.getResource("/agentlab2212/$name")) { name }.readText()

    @Test fun claudeMultiSelect60x21IsAnswerableWithSubmitAction() {
        val raw = labCapture("claude-multiselect-60x21.visible.ansi")
        val styled = sanitizeStyledLivePaneText(raw)
        val card = checkNotNull(detectPrompt(styled, blocked = true, agent = "claude", version = "2.1.332")).forCard()
        assertFalse(card.terminalReview)
        assertTrue(card.multi)
        assertEquals("Which checks should the lab run?", card.question)
        assertEquals(
            listOf(
                "[ ] Render",
                "[ ] Answer",
                "[ ] Warnings",
                "[ ] Cleanup",
                "[ ] Type something",
                "Chat about this",
            ),
            card.choices.map { it.label },
        )
        val submit = checkNotNull(card.claudeCheckboxAction)
        assertEquals("Submit", submit.label)
        assertEquals(listOf("space"), menuKeys(card, card.choices[0]))
        assertEquals(listOf("down", "down", "down", "down", "down", "enter"), menuKeys(card, submit))
        val qr = questionRead(styled, card, "claude", "2.1.332", blocked = true)
        assertTrue(qr.topped && qr.complete && !qr.refused)
    }

    @Test fun claudeLongTall60x47IsAnswerableWithTopOffNote() {
        val raw = labCapture("claude-long-tall-60x47.visible.ansi")
        val styled = sanitizeStyledLivePaneText(raw)
        val card = checkNotNull(detectPrompt(styled, blocked = true, agent = "claude", version = "2.1.332")).forCard()
        assertFalse(card.terminalReview)
        assertFalse(card.topOffScreen)
        assertEquals(6, card.choices.size)
        assertEquals(
            listOf("Single column", "Two columns", "Stacked cards", "Plain text", "Type something.", "Chat about this"),
            card.choices.map { it.label },
        )
        assertEquals(listOf("down", "down", "enter"), menuKeys(card, card.choices[2]))
        assertTrue(card.shownParts().blocks.any { "12 lines above" in it.text })
        val qr = questionRead(styled, card, "claude", "2.1.332", blocked = true)
        assertTrue(qr.topped && qr.complete && !qr.refused)
    }

    @Test fun claudeLong4qStep4Submit60x21IsAnswerable() {
        val raw = labCapture("claude-long-4q-step4-60x21.visible.ansi")
        val styled = sanitizeStyledLivePaneText(raw)
        val card = checkNotNull(detectPrompt(styled, blocked = true, agent = "claude", version = "2.1.332")).forCard()
        assertFalse(card.terminalReview)
        assertFalse(card.topOffScreen)
        assertEquals(listOf("Submit answers", "Cancel"), card.choices.map { it.label })
        assertEquals("1", card.selected)
        assertEquals(listOf("enter"), menuKeys(card, card.choices[0]))
        assertEquals(listOf("down", "enter"), menuKeys(card, card.choices[1]))
        val qr = questionRead(styled, card, "claude", "2.1.332", blocked = true)
        assertTrue(qr.topped && qr.complete && !qr.refused)
    }

    @Test fun realClaude21332ArrowScan60x21And134x47NeverSticksOnChatOrWrapsBlindly() = runBlocking {
        val frameNames = listOf(
            "frame-000-start.visible.ansi",
            "frame-001-down.visible.ansi",
            "frame-002-down.visible.ansi",
            "frame-003-down.visible.ansi",
            "frame-004-down.visible.ansi",
            "frame-005-down.visible.ansi",
        )
        val frames60x21 = frameNames.map { labCapture("arrow60x21/$it") }
        val frames134x47 = frameNames.map { labCapture("arrow134x47/$it") }

        suspend fun runRealReplay(frames: List<String>, startPos: Int, forceWrapAtTop: Boolean = false): TallAskScanResult {
            var pos = startPos
            return scanTallClaudeAsk(
                initialRaw = frames[pos],
                blocked = true,
                version = "2.1.332",
                readFrame = { TallAskScanFrame(frames[pos], occupantOk = true, scrollOffset = 0) },
                sendArrow = { arrow, _ ->
                    pos = when (arrow) {
                        ScanArrow.UP -> when {
                            pos == 0 -> 4 // Claude 2.1.332 wraps 1 -> 5 skipping 6 ("Chat about this")
                            forceWrapAtTop && pos == 1 -> 4 // force reaching wrap path cleanly
                            else -> pos - 1
                        }
                        ScanArrow.DOWN -> if (pos < 5) pos + 1 else pos // stops at 6, never wraps
                    }
                    true
                },
                pause = {},
            )
        }

        // 134x47 has full dialog already visible -> eligible=false / no scroll needed
        val full134 = detectPrompt(sanitizeStyledLivePaneText(frames134x47[0]), blocked = true, agent = "claude")!!.forCard()
        assertFalse(full134.terminalReview)
        assertEquals(6, full134.choices.size)

        // 60x21 fixed viewport starting on off-top row 1: 1 down -> 2, 1 up -> restored cleanly as no-scroll
        val startRow1 = runRealReplay(frames60x21, startPos = 0)
        assertNull(startRow1.verifiedText)
        assertTrue(startRow1.record.restoredVerified)
        assertEquals("no-scroll", startRow1.record.outcome)
        assertEquals("1", startRow1.record.finalFocus)
        assertEquals(listOf("down", "up"), startRow1.record.steps)

        // 60x21 starting on row 2: 1 up -> stops at off-top row 1 without wrapping, 1 down -> row 2
        val startRow2 = runRealReplay(frames60x21, startPos = 1)
        assertNull(startRow2.verifiedText)
        assertTrue(startRow2.record.restoredVerified)
        assertEquals("no-scroll", startRow2.record.outcome)
        assertEquals("2", startRow2.record.finalFocus)
        assertEquals(listOf("up", "down"), startRow2.record.steps)
        assertEquals(stripAnsi(frames60x21[1]), stripAnsi(startRow2.restoredLiveRaw))

        // 60x21 starting on row 6 ("Chat about this"): walks 6 -> 1 without wrapping, restores 1 -> 6
        val startRow6 = runRealReplay(frames60x21, startPos = 5)
        assertNull(startRow6.verifiedText)
        assertTrue(startRow6.record.restoredVerified)
        assertEquals("no-scroll", startRow6.record.outcome)
        assertEquals("6", startRow6.record.finalFocus)
        assertEquals(listOf("up", "up", "up", "up", "up", "down", "down", "down", "down", "down"), startRow6.record.steps)

        // Forced wrap on row 1 -> 5 restores back to row 2 via 3x UP (never pressing Down past row 6)
        val forcedWrap = runRealReplay(frames60x21, startPos = 1, forceWrapAtTop = true)
        assertNull(forcedWrap.verifiedText)
        assertTrue(forcedWrap.record.restoredVerified)
        assertEquals("wrapped", forcedWrap.record.outcome)
        assertEquals("2", forcedWrap.record.finalFocus)
        assertEquals(listOf("up", "up", "up", "up"), forcedWrap.record.steps)
    }

    @Test fun codexNoneOfTheAboveMoveKeysSendsTabBeforeText() {
        val raw = labCapture("codex-rui-none-60x47.visible.txt")
        val card = checkNotNull(detectPrompt(raw, blocked = true, agent = "codex")).forCard()
        assertFalse(card.terminalReview)
        val none = card.choices.single { it.label == "None of the above" }
        assertTrue(isTypedAnswerChoice(none.label))
        assertEquals(listOf("down", "down", "tab"), moveKeys(card, none))
    }

    @Test fun codexLongRequestUserInput60x21ReturnsReviewCardInsteadOfNoCard() {
        val raw = labCapture("codex-long-rui-60x21.visible.txt")
        val card = checkNotNull(detectPrompt(raw, blocked = true, agent = "codex")).forCard()
        assertTrue(card.terminalReview)
        assertTrue(card.topOffScreen)
        assertTrue(card.codexQuestion)
        assertTrue(card.choices.isEmpty())
        assertTrue(card.question.contains("Start of the long lab question"))
    }

    @Test fun codexWarningFooterCaptured134x47And60x21CountAndSummary() {
        for (file in listOf("codex-warn-sandbox-134x47.visible.txt", "codex-warn-sandbox-60x21.visible.txt")) {
            val raw = labCapture(file)
            assertEquals(1, paneWarningCount("codex", raw))
        }
        assertEquals("Codex reported 1 warning.", codexFooterWarningText(1))
    }
}
