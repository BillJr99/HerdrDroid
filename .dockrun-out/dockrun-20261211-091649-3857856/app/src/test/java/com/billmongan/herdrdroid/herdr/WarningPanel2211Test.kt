package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WarningPanel2211Test {
    private val pane = Pane("pane", "tab", "workspace", "codex", Status.IDLE, "Agent", "/project",
        scrollOffset = 0, terminalId = "terminal", sessionId = "session")
    private val initial = """
        ›
          GPT default · /project
          ← for agents · ? for shortcuts                           ⚠ 1 warning · f2 to view
    """.trimIndent()

    // Shape from OpenAI Codex rust-v0.172.0's warnings_page renderer snapshot.
    private fun panel(number: Int, count: Int, details: String, padding: String = "\n\n") =
        "Earlier transcript\n\n  Warnings · $number of $count · Warning\n\n  $details" +
            padding + "  k keep & next · esc dismiss & close · ⌃o copy · ←/→ warning"

    private class Transport(vararg val frames: WarningPaneFrame) {
        var next = 0
        var refused = false
        val keys = mutableListOf<String>()

        suspend fun fetch(pane: Pane, allowed: () -> Boolean = { true }): PaneWarningResult =
            readCodexWarningPages(pane, allowed, { frames.getOrNull(next++) }, { _, key ->
                if (!refused) keys.add(key)
                !refused
            }, {})
    }

    private fun frame(text: String = initial, current: Pane = pane, occupant: String = "same") =
        WarningPaneFrame(current, occupant, text)

    @Test fun opensReadsKeepsAndVerifiesRestoredScreen() = runBlocking {
        val details = "Could not save a diagnostic.\n  More detail."
        val transport = Transport(frame(), frame(), frame(panel(1, 1, details)), frame())
        assertEquals(PaneWarningResult.Ready(listOf("Could not save a diagnostic.\nMore detail.")), transport.fetch(pane))
        assertEquals(listOf("f2", "k"), transport.keys)
    }

    @Test fun readsDiagnosticWhenTextFillsTheWarningPanel() = runBlocking {
        // Simulated diagnostic using the v0.174.0 viewer snapshot shape, with no padding above the controls.
        val details = "Codex couldn't save diagnostic logs to its local database."
        val view = """
            Earlier transcript

              Warnings · 1 of 1 · Warning

              $details
              Run `codex doctor` for diagnostics.
              k keep & next · esc dismiss & close · ⌃o copy
        """.trimIndent()
        val transport = Transport(frame(), frame(view), frame())
        assertEquals(PaneWarningResult.Ready(listOf("$details\nRun `codex doctor` for diagnostics.")), transport.fetch(pane))
        assertEquals(listOf("f2", "k"), transport.keys)
    }

    @Test fun recognizesCompleteWrappedDiagnosticButRefusesUnknownUnpaddedText() = runBlocking {
        val diagnostic = "Codex couldn't save diagnostic logs\n  to its local database. Use /feedback with logs included\n" +
            "  before closing Codex, or run `codex doctor` for diagnostics."
        val complete = panel(1, 1, diagnostic, padding = "\n").substringBefore(" · ⌃o copy")
        val clipped = complete.replace(" for diagnostics.", "")
        assertEquals(false, codexWarningPage(complete)?.clipped)
        assertEquals(true, codexWarningPage(clipped)?.clipped)
        val transport = Transport(frame(), frame(clipped), frame())
        assertTrue(transport.fetch(pane) is PaneWarningResult.Unavailable)
        assertEquals(listOf("f2", "k"), transport.keys)
    }

    @Test fun multiPageViewerKeepsEveryWarningAndClosesAtTheEnd() = runBlocking {
        val transport = Transport(frame(initial.replace("1 warning", "2 warnings")),
            frame(panel(1, 2, "First diagnostic")), frame(panel(2, 2, "Second diagnostic")),
            frame(initial.replace("1 warning", "2 warnings")))
        assertEquals(PaneWarningResult.Ready(listOf("First diagnostic", "Second diagnostic")), transport.fetch(pane))
        assertEquals(listOf("f2", "k", "k"), transport.keys)
    }

    @Test fun busyDraftAndOpenQuestionNeverSendKeys() = runBlocking {
        val question = initial.replace("›", "Press enter to confirm or esc to cancel\n›")
        for (unsafe in listOf(frame(current = pane.copy(status = Status.WORKING)),
                frame(initial.replace("›", "› unfinished draft")), frame(question))) {
            val transport = Transport(unsafe)
            // 2.2.13: a working pane is Busy (read again when idle), a draft or question Unavailable; never a key.
            val result = transport.fetch(pane)
            assertTrue("$result", result is PaneWarningResult.Unavailable || result == PaneWarningResult.Busy)
            assertTrue(transport.keys.isEmpty())
        }
    }

    @Test fun replacementOrUnprovenPanelNeverReceivesCloseKey() = runBlocking {
        val view = panel(1, 1, "Diagnostic")
        val changed = listOf(frame(view, occupant = "different"),
            frame(view, current = pane.copy(terminalId = "replacement")),
            frame(view.replace("k keep & next", "enter select")))
        for (unsafe in changed) {
            val transport = Transport(frame(), unsafe)
            assertTrue(transport.fetch(pane) is PaneWarningResult.Unavailable)
            assertEquals(listOf("f2"), transport.keys)
        }
    }

    @Test fun invalidVisitOrHostGuardRefusalNeverSendsAKey() = runBlocking {
        val transport = Transport(frame())
        assertTrue(transport.fetch(pane) { false } is PaneWarningResult.Unavailable)
        transport.refused = true
        assertTrue(transport.fetch(pane) is PaneWarningResult.Unavailable)
        assertTrue(transport.keys.isEmpty())
    }

    @Test fun missingScreenBeforeOpenShowsReasonWithoutSendingKeys() = runBlocking {
        val transport = Transport()
        assertEquals(
            PaneWarningResult.Unavailable("The pane screen could not be verified."),
            transport.fetch(pane),
        )
        assertTrue(transport.keys.isEmpty())
    }

    @Test fun missingScreenAfterOpenShowsReasonWithoutSendingAnotherKey() = runBlocking {
        val transport = Transport(frame())
        assertEquals(
            PaneWarningResult.Unavailable("The warning panel could not be verified. Open Terminal to check it."),
            transport.fetch(pane),
        )
        assertEquals(listOf("f2"), transport.keys)
    }

    @Test fun clippedBodyClosesButDoesNotReturnPartialWarningAsComplete() = runBlocking {
        val clipped = panel(1, 1, "Truncated diagnostic", padding = "\n") + " · ↓ scroll"
        val transport = Transport(frame(), frame(clipped), frame())
        assertEquals(
            PaneWarningResult.Unavailable("A warning is longer than the visible panel. Open in terminal to read."),
            transport.fetch(pane),
        )
        assertEquals(listOf("f2", "k"), transport.keys)
        assertNull(codexWarningPage(clipped.replace("1 of 1", "2 of 1")))
    }

    @Test fun styledWarningFooterRequiresMatchingCountGrammarOnTheLastRow() {
        val styled = initial.replace("⚠ 1 warning", "\u001b[33m⚠ 1 warning\u001b[0m")
        assertEquals(1, paneWarningCount("codex", styled))
        assertEquals(12, paneWarningCount("codex", styled.replace("1 warning", "12 warnings")))
        for (wrong in listOf("1 warnings", "12 warning", "0 warnings", "2147483648 warnings")) {
            assertNull(wrong, paneWarningCount("codex", styled.replace("1 warning", wrong)))
        }
        assertNull(paneWarningCount("codex", styled + "\nTranscript below the footer"))
    }

    @Test fun paddedStyledBodyPreservesParagraphsWithMinimalControls() {
        val body = "\u001b[33mFirst diagnostic.\u001b[0m\n\n    Indented detail."
        val view = panel(1, 1, body).substringBefore(" · ⌃o copy")
            .replace("k keep & next", "\u001b[1mk keep & next\u001b[0m")
        assertEquals(
            CodexWarningPage(1, 1, "First diagnostic.\n\n  Indented detail.", clipped = false),
            codexWarningPage(view),
        )
        assertNull(codexWarningPage(view.replace("Warning\n\n", "Warning\n")))
        assertNull(codexWarningPage(view + "\nUnrelated bottom row"))
    }

    @Test fun explicitScrollOverridesRecognizedDiagnosticText() {
        val known = "Codex couldn't save diagnostic logs to its local database. Run `codex doctor` for diagnostics."
        val view = panel(1, 1, known, padding = "\n") + " · ↑/↓ scroll"
        assertEquals(CodexWarningPage(1, 1, known, clipped = true), codexWarningPage(view))
    }

    @Test fun rejectsPartialWarningEvenWhenFollowingPageAndRestoreAreValid() = runBlocking {
        val footer = initial.replace("1 warning", "2 warnings")
        val clipped = panel(1, 2, "Part of a diagnostic", padding = "\n").substringBefore(" · ⌃o copy")
        val complete = panel(2, 2, "Complete diagnostic")
        val restored = footer.replace("⚠", "\u001b[33m⚠\u001b[0m")
        val transport = Transport(frame(footer), frame(clipped), frame(complete), frame(restored))
        assertEquals(
            PaneWarningResult.Unavailable("A warning is longer than the visible panel. Open in terminal to read."),
            transport.fetch(pane),
        )
        assertEquals(listOf("f2", "k", "k"), transport.keys)
        assertEquals(4, transport.next)
    }

    @Test fun validDiagnosticDoesNotReturnUntilOriginalScreenIsRestored() = runBlocking {
        val view = panel(1, 1, "Complete diagnostic")
        val changed = initial.replace("/project", "/different")
        val transport = Transport(frame(), frame(view), frame(changed))
        assertEquals(
            PaneWarningResult.Unavailable("Could not verify that the pane returned to its original screen."),
            transport.fetch(pane),
        )
        assertEquals(listOf("f2", "k"), transport.keys)
    }
}
