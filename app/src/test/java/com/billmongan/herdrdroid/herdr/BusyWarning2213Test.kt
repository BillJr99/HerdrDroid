package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.13 (the user: tapping codex's warning chip said "The pane is busy. Try again when it is idle."). The codex captures
 * in the test resources: on an idle screen nothing reads as busy; a working one is [PaneWarningResult.Busy] (read
 * again when idle), never a refusal, and no key goes to a working pane.
 */
class BusyWarning2213Test {
    private fun res(path: String) = checkNotNull(javaClass.getResource(path)).readText()
    private val idle = listOf(
        "/screens/codex/live-2026-11-30-empty/empty.ansi",
        "/screens/codex/live-2026-11-20-composer/empty.ansi",
        "/screens/codex/live-2026-11-26-busy/empty.ansi",
    )
    private val working = listOf(
        "/screens/codex/derived-0.172.0-queued-input/visible.txt",
        "/screens/codex/derived-2.2.8-queued-inputs/queued-inputs.txt",
    )
    private val pane = Pane("pane", "tab", "workspace", "codex", Status.IDLE, "Agent", "/project",
        scrollOffset = 0, terminalId = "terminal", sessionId = "session")

    @Test fun idleCodexCapturesAreNotBusy() {
        for (p in idle) {
            assertFalse(p, hasCodexInputActivity(res(p)))
            assertFalse(p, codexWarningPaneBusy(res(p)))
        }
    }

    @Test fun workingCodexCapturesAreBusy() {
        for (p in working) assertTrue(p, codexWarningPaneBusy(res(p)))
    }

    /** The idle capture with a warning footer reads its count (the chip) and is not busy. */
    @Test fun anIdleCaptureWithAWarningFooterShowsItsCount() {
        val screen = res("/screens/codex/live-2026-11-26-busy/empty.ansi")
        assertEquals(3, paneWarningCount("codex", screen))
        assertFalse(codexWarningPaneBusy(screen))
    }

    @Test fun aWorkingPaneIsBusyNotRefusedAndGetsNoKey() = runBlocking {
        val keys = mutableListOf<String>()
        val footer = "\n  ← for agents · ? for shortcuts                           ⚠ 1 warning · f2 to view"
        for ((status, screen) in listOf(Status.WORKING to "›$footer",
                Status.IDLE to res("/screens/codex/derived-2.2.8-queued-inputs/queued-inputs.txt").trimEnd() + footer)) {
            val frame = WarningPaneFrame(pane.copy(status = status), "same", screen)
            val result = readCodexWarningPages(pane, { true }, { frame }, { _, key -> keys += key; true }, {})
            assertEquals(PaneWarningResult.Busy, result)
        }
        assertTrue(keys.isEmpty())
    }
}
