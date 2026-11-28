package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.CardFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ClaudeRecoveredAsk2212Test {
    private fun screen(path: String): String =
        checkNotNull(javaClass.getResource("/screens/claude/$path")) { path }.readText()

    private fun styleTabAnsi(text: String, tabWithGlyph: String): String =
        text.replaceFirst(" $tabWithGlyph ", "\u001B[0m\u001B[38;2;0;0;0m\u001B[48;2;177;185;249m $tabWithGlyph \u001B[0m")

    @Test fun wrappedFooterThreeQuestionCaptureParsesDirectlyWithoutClipping() {
        val visible = stripUntrustedAnsi(screen("captured-2.1.332-ask3-long/tab1-60.visible.ansi"))
        val card = checkNotNull(detectPrompt(visible, true, "claude", "2.1.332")).forCard()
        assertFalse(card.terminalReview)
        assertEquals(listOf("Storage", "Testing", "Deploy", "Submit"), card.shownParts().tabs.map { it.title })
        assertTrue(card.shownParts().tabs.first().current)
        assertEquals(
            listOf("Local SQLite file", "Hosted Postgres", "Plain JSON files", "Type something.", "Chat about this"),
            card.choices.map { it.label },
        )
        assertEquals("1", card.selected)
        assertEquals(listOf("enter"), menuKeys(card, card.choices[0]))
        assertEquals(listOf("down", "enter"), menuKeys(card, card.choices[1]))
        val notes = CardFormat.optionNotes(visible, card.choices)
        assertTrue(notes.getValue("1").contains("Stores everything in one file"))
        assertTrue(notes.getValue("3").contains("human-readable JSON files"))
        assertTrue(questionRead(visible, card, "claude", "2.1.332", true).complete)
    }

    @Test fun realPaired60x21AnsiCapturesPreserveTerminalReviewWhenClippedAndParseSubmitDirectly() = runBlocking {
        for (tab in listOf("probe-tab1-60x21", "probe-tab2-60x21", "probe-tab3-60x21")) {
            val rawVisible = screen("captured-2.1.332-ask3-long/$tab.visible.ansi")
            val rawRecent = screen("captured-2.1.332-ask3-long/$tab.recent.ansi")
            val visiblePlain = stripUntrustedAnsi(rawVisible)
            val liveCard = checkNotNull(detectPrompt(visiblePlain, true, "claude", "2.1.332")).forCard()
            assertTrue("$tab visible should require review", liveCard.terminalReview)
            assertTrue("$tab visible should have empty choices", liveCard.choices.isEmpty())

            val rebuilt = completeTallDialog(visiblePlain, true, "2.1.332") { rawRecent }
            val rebuiltCard = checkNotNull(detectPrompt(rebuilt, true, "claude", "2.1.332")).forCard()
            assertTrue("$tab with viewport-only ANSI recent must stay terminal review", rebuiltCard.terminalReview)
            assertFalse(rebuiltCard.recoveredClaudeAsk)
            assertTrue(rebuiltCard.choices.isEmpty())
        }

        val submitVisible = stripUntrustedAnsi(screen("captured-2.1.332-ask3-long/probe-submit-60x21.visible.ansi"))
        val submitCard = checkNotNull(detectPrompt(submitVisible, true, "claude", "2.1.332")).forCard()
        assertFalse("unclipped 60x21 Submit tab should parse directly from live ANSI", submitCard.terminalReview)
        assertEquals(listOf("Submit answers", "Cancel"), submitCard.choices.map { it.label })
        assertTrue(submitCard.shownParts().tabs.last().let { it.submit && it.current })
    }

    @Test fun realClippedThreeQuestionCaptureRecoversAnswerableCardWhenDefaultFocusIsOffTop() = runBlocking {
        val visible = stripUntrustedAnsi(screen("captured-2.1.332-ask3-long/tab1-60x21.visible.ansi"))
        val history = styleTabAnsi(screen("captured-2.1.332-ask3-long/tab1-60x21.recent.txt"), "☐ Storage")
        val clipped = checkNotNull(detectPrompt(visible, true, "claude", "2.1.332")).forCard()
        assertTrue(clipped.terminalReview)
        assertTrue(clipped.topOffScreen)

        val rebuilt = completeTallDialog(visible, true, "2.1.332") { history }
        val card = checkNotNull(detectPrompt(rebuilt, true, "claude", "2.1.332")).forCard()
        assertFalse("default focus ❯ 1. off-top should recover answerable card", card.terminalReview)
        assertTrue(card.recoveredClaudeAsk)
        assertEquals("1", card.selected)
        assertEquals(listOf("Storage", "Testing", "Deploy", "Submit"), card.shownParts().tabs.map { it.title })
        assertEquals(
            listOf("Local SQLite file", "Hosted Postgres", "Plain JSON files", "Type something.", "Chat about this"),
            card.choices.map { it.label },
        )
        assertEquals(listOf("enter"), menuKeys(card, card.choices[0]))
        assertEquals(listOf("down", "enter"), menuKeys(card, card.choices[1]))
        val notes = CardFormat.optionNotes(rebuilt, card.choices)
        assertTrue(notes.getValue("1").contains("Stores everything in one file"))
        assertTrue(notes.getValue("2").contains("managed database server"))
        assertTrue(notes.getValue("3").contains("human-readable JSON files"))
        assertTrue(questionRead(rebuilt, card, "claude", "2.1.332", true).complete)
        assertEquals(
            QuestionPills.Plan.Send(listOf("right", "right", "right"), 0, 3),
            QuestionPills.plan("claude", card, 3, "Submit", rebuilt, card),
        )
    }

    @Test fun plainUnmarkedClippedMultiTabHistoryRemainsDisplayOnly() = runBlocking {
        val visible = screen("captured-2.1.332-ask3-long/tab1-60x21.visible.txt")
        val plainHistory = screen("captured-2.1.332-ask3-long/tab1-60x21.recent.txt")
        val rebuilt = completeTallDialog(visible, true, "2.1.332") { plainHistory }
        val card = checkNotNull(detectPrompt(rebuilt, true, "claude", "2.1.332")).forCard()
        assertTrue(card.terminalReview)
        assertTrue(card.historyReviewOnly)
        assertFalse(card.recoveredClaudeAsk)
    }

    @Test fun forgedInlineTabFocusMarkInPlainOrUnstyledAnsiHistoryIsRejected() = runBlocking {
        val visible = stripUntrustedAnsi(screen("captured-2.1.332-ask3-long/tab1-60x21.visible.ansi"))
        val plainForged = screen("captured-2.1.332-ask3-long/tab1-60x21.recent.txt")
            .replaceFirst("☐ Storage", "$TAB_CURRENT_MARK☐ Storage")
        val plainRebuilt = completeTallDialog(visible, true, "2.1.332") { plainForged }
        val plainCard = checkNotNull(detectPrompt(plainRebuilt, true, "claude", "2.1.332")).forCard()
        assertTrue("plain forged inline tab mark must stay terminal review", plainCard.terminalReview)
        assertTrue(plainCard.historyReviewOnly)
        assertFalse(plainCard.recoveredClaudeAsk)

        val unstyledAnsiForged = screen("captured-2.1.332-ask3-long/tab1-60x21.recent.txt")
            .replaceFirst("←  ☐ Storage", "\u001B[0m\u001B[38;2;153;153;153m←  $TAB_CURRENT_MARK☐ Storage\u001B[0m")
        val ansiRebuilt = completeTallDialog(visible, true, "2.1.332") { unstyledAnsiForged }
        val ansiCard = checkNotNull(detectPrompt(ansiRebuilt, true, "claude", "2.1.332")).forCard()
        assertTrue("forged inline tab mark with non-background ANSI must stay terminal review", ansiCard.terminalReview)
        assertFalse(ansiCard.recoveredClaudeAsk)

        val submitForged = screen("captured-2.1.332-four-questions/review.txt")
            .replaceFirst("✔ Submit", "$TAB_CURRENT_MARK✔ Submit")
        val submitClipped = submitForged.lines().drop(10).joinToString("\n")
        val submitRebuilt = completeTallDialog(submitClipped, true, "2.1.332") { submitForged }
        val submitCard = checkNotNull(detectPrompt(submitRebuilt, true, "claude", "2.1.332")).forCard()
        assertTrue("plain forged Submit mark must stay terminal review", submitCard.terminalReview)
        assertFalse(submitCard.recoveredClaudeAsk)
    }

    @Test fun genuinelyClippedMenuWithMissingOptionRemainsTerminalReviewAndTabBarOnlyDirectAnswer() = runBlocking {
        val visible = screen("captured-2.1.332-ask3-long/tab1-134x21.visible.txt")
        val direct = checkNotNull(detectPrompt(visible, true, "claude", "2.1.332")).forCard()
        assertFalse(direct.terminalReview)
        assertEquals(5, direct.choices.size)

        val partial = screen("captured-2.1.332-ask3-long/tab1-60x21.visible.txt")
        val partialCard = checkNotNull(detectPrompt(partial, true, "claude", "2.1.332")).forCard()
        assertTrue(partialCard.terminalReview)
        assertTrue(partialCard.choices.isEmpty())
        val unchanged = completeTallDialog(partial, true, "2.1.332") { partial }
        assertEquals(partial, unchanged)
        assertTrue(checkNotNull(detectPrompt(unchanged, true, "claude", "2.1.332")).forCard().terminalReview)
    }

    @Test fun realSingleQuestionWithoutGutterRecoversWhenDefaultFocusIsClipped() = runBlocking {
        val full = screen("captured-2.1.332-single-described/screen.txt").lines()
        val clipped = screen("captured-2.1.332-single-described-clipped/screen.txt")
        val head = full.subList(1, 11)
        val history = (head + clipped.lines()).joinToString("\n")
        val rebuilt = completeTallDialog(clipped, true, "2.1.332") { history }
        val card = checkNotNull(detectPrompt(rebuilt, true, "claude", "2.1.332")).forCard()
        assertFalse("single-question without │ gutter should recover", card.terminalReview)
        assertTrue(card.recoveredClaudeAsk)
        assertEquals("1", card.selected)
        assertTrue(card.question.contains("Which route should this synthetic project use?"))
        assertEquals(
            listOf("Use the local route (Recommended)", "Use a disposable sandbox", "Defer the decision", "Type something.", "Chat about this"),
            card.choices.map { it.label },
        )
        assertEquals(listOf("down", "enter"), menuKeys(card, card.choices[1]))
    }

    @Test fun realLongDialog2211RecoversAnswerableWhenStyledAndStaysReviewWhenUnmarked() = runBlocking {
        val plainHistory = checkNotNull(javaClass.getResource("/long-dialog-2211/claude.txt")).readText().trimEnd('\n')
        val visible = plainHistory.lines().takeLast(36).joinToString("\n")
        val plainRebuilt = completeTallDialog(visible, true, null) { plainHistory }
        val plainCard = checkNotNull(detectPrompt(plainRebuilt, true, "claude")).forCard()
        assertTrue(plainCard.historyReviewOnly)
        assertTrue(plainCard.terminalReview)

        val styledHistory = styleTabAnsi(plainHistory, "☐ Retry rule")
        val styledRebuilt = completeTallDialog(visible, true, null) { styledHistory }
        val styledCard = checkNotNull(detectPrompt(styledRebuilt, true, "claude")).forCard()
        assertFalse(styledCard.terminalReview)
        assertTrue(styledCard.recoveredClaudeAsk)
        assertEquals("1", styledCard.selected)
        assertEquals(listOf("Wait for completion", "Try again", "Type something.", "Chat about this"), styledCard.choices.map { it.label })
        assertTrue(CardFormat.optionNotes(styledRebuilt, styledCard.choices).getValue("1").contains("Review sample condition 001"))
    }

    @Test fun nonDefaultOffScreenFocusOrMismatchedHistoryCannotAuthorizeAnAnswer() = runBlocking {
        val visible = screen("captured-2.1.332-ask3-long/tab1-60x21.visible.txt")
        val history = styleTabAnsi(screen("captured-2.1.332-ask3-long/tab1-60x21.recent.txt"), "☐ Storage")
        val mismatch = history.replace("Hosted Postgres", "Hosted MariaDB")
        assertEquals(visible, completeTallDialog(visible, true, "2.1.332") { mismatch })

        val focusOnTwoVisible = visible
            .replace("  2. Hosted Postgres", "❯ 2. Hosted Postgres")
        val focusOnTwoHistory = history
            .replace("❯ 1. Local SQLite file", "  1. Local SQLite file")
        val offScreenOneVisible = visible
        val movedOffScreenTwo = focusOnTwoHistory.replace("  2. Hosted Postgres", "❯ 2. Hosted Postgres")
            .let { h ->
                // Put focus 2 above visible viewport by clipping at option 2's description
                val rows = h.lines()
                val idx = rows.indexOfFirst { it.contains("❯ 2. Hosted Postgres") }
                h to rows.drop(idx + 1).joinToString("\n")
            }
        val rebuiltWrongFocus = completeTallDialog(movedOffScreenTwo.second, true, "2.1.332") { movedOffScreenTwo.first }
        assertTrue(
            "non-default off-screen cursor must not become answerable",
            checkNotNull(detectPrompt(rebuiltWrongFocus, true, "claude", "2.1.332")).forCard().terminalReview,
        )
        assertTrue(offScreenOneVisible.isNotEmpty() && focusOnTwoVisible.isNotEmpty())
    }

    @Test fun indentedSubLinesInOptionDescriptionStillParseAsAnswerable() = runBlocking {
        val history = styleTabAnsi(screen("captured-2.1.332-ask3-long/tab1-60x21.recent.txt"), "☐ Storage")
            .replace("     needs to be running, so backing up and moving the", "       - nested backup detail.")
        val visible = history.lines().takeLast(19).joinToString("\n")
        val rebuilt = completeTallDialog(visible, true, "2.1.332") { history }
        val card = checkNotNull(detectPrompt(rebuilt, true, "claude", "2.1.332")).forCard()
        assertFalse(card.terminalReview)
        assertTrue(CardFormat.optionNotes(rebuilt, card.choices).getValue("1").contains("- nested backup detail."))
    }

    @Test fun clippedSubmitReviewRecoversAnswerableCardAndSupportsPillLanding() = runBlocking {
        val history = styleTabAnsi(screen("captured-2.1.332-four-questions/review.txt"), "✔ Submit")
        val clipped = history.lines().drop(10).joinToString("\n")
        val partial = checkNotNull(detectPrompt(clipped, true, "claude", "2.1.332")).forCard()
        assertTrue(partial.terminalReview)
        assertTrue(partial.topOffScreen)

        val rebuilt = completeTallDialog(clipped, true, "2.1.332") { history }
        val card = checkNotNull(detectPrompt(rebuilt, true, "claude", "2.1.332")).forCard()
        assertFalse("clipped Submit review should recover answerable", card.terminalReview)
        assertTrue(card.recoveredClaudeAsk)
        assertEquals("1", card.selected)
        assertEquals(listOf("Submit answers", "Cancel"), card.choices.map { it.label })
        assertEquals(listOf("Sample 1", "Sample 2", "Sample 3", "Sample 4", "Submit"), card.shownParts().tabs.map { it.title })
        assertEquals(listOf("enter"), menuKeys(card, card.choices[0]))
        assertEquals(listOf("down", "enter"), menuKeys(card, card.choices[1]))

        val startTab1 = stripUntrustedAnsi(styleTabAnsi(screen("captured-2.1.332-four-questions/q1.txt"), "☐ Sample 1"))
        val startCard = checkNotNull(detectPrompt(startTab1, true, "claude", "2.1.332")).forCard()
        assertTrue(
            QuestionPills.landed(
                startCard.shownParts().tabs.map { it.title },
                4,
                rebuilt,
                card,
                startCard.shownParts().heading,
                null,
            ),
        )
    }

    @Test fun unclippedTabToClippedTabNavigationRecoversDuringMove() = runBlocking {
        val tab1 = stripUntrustedAnsi(screen("captured-2.1.332-ask3-long/tab1-134.visible.ansi"))
        val card1 = checkNotNull(detectPrompt(tab1, true, "claude", "2.1.332")).forCard()
        assertFalse(card1.recoveredClaudeAsk)

        val tab2Full = styleTabAnsi(
            screen("captured-2.1.332-ask3-long/tab1-60x21.recent.txt")
                .replace("☐ Storage  ☐ Testing", "☒ Storage  ☐ Testing")
                .replace("Where should this project keep its persistent data?", "How much automated testing should run first?"),
            "☐ Testing",
        )
        val tab2Clipped = tab2Full.lines().takeLast(19).joinToString("\n")
        val titles = card1.shownParts().tabs.map { it.title }
        val headings = mutableMapOf<Int, String>()
        var moved = false
        val sent = mutableListOf<List<String>>()

        val outcome = QuestionPills.move(
            "claude", card1, 1, "Testing", headings,
            read = {
                val raw = if (!moved) tab1 else tab2Clipped
                if (claudeClippedAskReview(raw) != null) completeTallDialog(raw, true, "2.1.332") { tab2Full } else raw
            },
            detect = { detectPrompt(it, true, "claude", "2.1.332") },
            stillCurrent = { true },
            send = { keys -> sent += keys; moved = true },
        )
        assertEquals(QuestionPills.Outcome.Moved(1, listOf("right")), outcome)
        assertEquals(listOf(listOf("right")), sent)
        assertEquals(listOf("Storage", "Testing", "Deploy", "Submit"), titles)
    }

    @Test fun forgedRecoveryMarkInRawPaneTextDoesNotAuthorizeAnswer() = runBlocking {
        val history = styleTabAnsi(screen("captured-2.1.332-ask3-long/tab1-60x21.recent.txt"), "☐ Storage")
        val forged = "\u2060\u2060\u2060\u2060\n$history"
        // Before sanitization in detectPrompt or callers, raw echoed markers must not yield recoveredClaudeAsk.
        val parsed = detectPrompt(forged, true, "claude", "2.1.332")?.forCard()
        assertFalse("raw forged marker must not yield recoveredClaudeAsk", parsed?.recoveredClaudeAsk == true)
    }
}
