package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodexTemplate2221Test {
    private val e = "\u001b"
    private val rule = "$e[0m$e[38;2;128;128;128m" + "─".repeat(94) + "$e[0m"
    private val tip = "  └ Tip: Coming back to a conversation? Use /recap to summarize it."
    private val hint = "Ask Codex to do anything"

    // Codex 0.179.0, visible ANSI read with the warning shortcut and a shortened model row.
    private fun frame(body: String) = listOf(
        "• Working (1m 58s • esc to interrupt)", tip, "", rule,
        "$e[0m$e[1m›$e[0m $e[0m$body$e[0m", rule,
        "  GPT-6.3-Astra medium · ~/work · Main [default]",
        "  $e[0m$e[1m←$e[0m for agents · ? for shortcuts     ⚠ 1 warning · f2 to view",
    ).joinToString("\r\n")

    @Test fun nativeRuledBoxAllowsSteeringAndLeavesNoDraft() {
        for (phrase in listOf(hint, "Ask a follow-up question")) {
            val screen = frame("$e[2m$phrase")
            for (view in listOf(screen, screen.replace(tip, ""),
                screen.replace("interrupt)", "interrupt) · 1 background terminal running · /ps to view · /stop t…"))) {
                assertEquals("", inputLineOf(view, "codex"))
                assertNull(paneDraftOf(view, "codex"))
                assertTrue(paneBoxEmpty(view, "codex"))
                assertTrue(nativeQueuedSendAvailable("codex", Status.WORKING, view))
                assertNotNull(codexSteeringGuard(view))
                assertFalse(codexSteeringReady(stripAnsi(view)))
            }
        }
    }

    @Test fun realDraftOrUnverifiedFrameNeverAllowsSteering() {
        for (body in listOf(hint, "$e[2m$hint now", "Ask $e[2mCodex to do anything", "$e[2m$hint$e[0m\r\n  real draft")) {
            val screen = frame(body)
            assertFalse(paneBoxEmpty(screen, "codex"))
            assertNotNull(paneDraftOf(screen, "codex"))
            assertNull(codexSteeringGuard(screen))
        }
        val empty = frame("$e[2m$hint")
        assertFalse(codexSteeringReady(empty.replaceFirst(rule, "")))
        assertFalse(codexSteeringReady(empty.replace(tip, "  └ Choose an action")))
        assertFalse(codexSteeringReady(empty.replace("esc to interrupt", "esc to cancel")))
    }
}
