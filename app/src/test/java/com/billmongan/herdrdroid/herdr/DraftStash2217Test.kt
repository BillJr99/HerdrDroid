package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.17 (card hd2217-send-guard, the user 2026-12-10: "never type over a draft"). A message held because
 * a draft sits in the pane's box is sent around it once the draft has been unchanged for
 * [DraftStash.STABLE_MS]: the text is saved, the box cleared with the agent's own clear keys, the
 * message sent, and the draft typed back and read back. A draft still changing, a box that reads as
 * someone else's text, or a restore that reads different is never typed over.
 *
 * The decisions run on a fake clock and a fake key sink; the real per-agent captures prove the box
 * readers find the draft the stash then clears and restores.
 */
class DraftStash2217Test {
    /** Every agent the feature handles, with the draft text a real probe typed ("alpha beta gamma"). */
    private val agents = listOf(
        "claude", "codex", "opencode", "vibe", "copilot", "pi", "grok", "agy", "kiro", "omp", "muse", "freehand", "junie",
    )

    /** Real captures: each agent's box holding a draft. */
    private val captures = mapOf(
        "claude" to "/captures/claude-2214-composer/ordinary-after-cancel.txt",
        "codex" to "/screens/codex/live-2026-11-26-busy/draft.ansi",
        "opencode" to "/screens/opencode/live-2026-11-25-probe/oc-draft.ansi",
        "vibe" to "/screens/vibe/live-2026-11-25-probe/vibe-draft.ansi",
        "copilot" to "/screens/copilot/live-2026-11-25-probe/copilot-draft.ansi",
        "pi" to "/screens/pi/live-2026-11-25-probe/pi-draft.ansi",
        "grok" to "/screens/grok/captured-1.0.92-picker-draft/privacy-settled-draft.txt",
        "agy" to "/screens/agy/live-2026-11-25-probe/agy-draft.ansi",
        "kiro" to "/screens/kiro/live-2026-11-25-probe/kiro-draft.ansi",
        "omp" to "/screens/omp/live-2026-11-25-probe/omp-draft.ansi",
        "junie" to "/screens/junie/captured-2.2.17/fixture-idle.txt",
        "freehand" to "/screens/freehand/captured-2.2.17/fixture-idle.txt",
        "muse" to "/screens/muse/live-2026-11-25-probe/muse-draft.ansi",
    )

    private fun screen(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()

    /** Claude's real empty composer with the probe draft on its row (the same derivation the lost-Enter tests use). */
    private fun claudeDraft() = screen("/captures/claude-2214-composer/ordinary-after-cancel.txt").trimEnd()
        .lines().joinToString("\n") { if (it == "❯") "❯ alpha beta gamma" else it }

    private class FakePort(var text: String?) : DraftStash.Port {
        val keys = mutableListOf<String>()
        val typed = mutableListOf<String>()
        var saved: String? = null
        var failType = false
        var afterType: String? = null

        override suspend fun keys(keys: List<String>): Boolean {
            this.keys += keys
            for (key in keys) {
                when (key) {
                    "backspace" -> text = text?.dropLast(1)
                    "ctrl+u" -> text = ""
                }
            }
            return true
        }

        override suspend fun type(text: String): Boolean {
            if (failType) return false
            typed += text
            this.text = afterType ?: text.removeSurrounding("\u001B[200~", "\u001B[201~")
            return true
        }

        override suspend fun text(): String? = text
        override suspend fun pause(ms: Long) {}
        override suspend fun save(text: String): String? {
            saved = text
            return "stash-key"
        }
    }

    @Test fun aStableDraftIsClearedSentAndTypedBackForEveryAgent() = runBlocking {
        for (agent in agents) {
            val draft = ComposerDraft("alpha beta gamma", bounded = true)
            val port = FakePort(draft.text)
            var sent = 0
            val outcome = DraftStash.stashAround(agent, draft, DraftStash.STABLE_MS, port) { sent++ }
            assertTrue("$agent: outcome $outcome", outcome is DraftStash.Outcome.Sent)
            assertTrue("$agent: restored", (outcome as DraftStash.Outcome.Sent).restored)
            assertEquals("$agent: saved first", draft.text, port.saved)
            assertEquals("$agent: sent once", 1, sent)
            assertEquals("$agent: box empty then draft back", draft.text, port.text)
            assertEquals("$agent: typed back exactly", listOf(draft.text), port.typed)
            assertTrue("$agent: cleared the box", port.keys.any { it == "backspace" || it == "ctrl+u" })
        }
    }

    @Test fun stabilityStartsWithTheFirstReadAndResetsOnChangeOrReconnect() {
        val watch = DraftStash.Observation()
        val connection = Any()
        assertEquals(0L, watch.observe("alpha", connection, 500_000L))
        assertEquals(20_000L, watch.observe("alpha", connection, 520_000L))
        assertEquals(0L, watch.observe("alpha\nbeta", connection, 520_001L))
        assertEquals(0L, watch.observe("alpha\nbeta", Any(), 550_001L))
        watch.observe(null, connection, 580_000L)
        assertEquals(0L, watch.observe("alpha", connection, 610_000L))
    }

    @Test fun lineClearNeverTouchesMultipleRows() = runBlocking {
        for (agent in listOf("omp", "copilot")) {
            val draft = ComposerDraft("alpha\nbeta", true)
            val port = FakePort(draft.text)
            val result = DraftStash.stashAround(agent, draft, DraftStash.STABLE_MS, port) { error("sent") }
            assertEquals(DraftStash.Outcome.Failed(null), result)
            assertNull(port.saved)
            assertTrue(port.keys.isEmpty())
        }
    }

    @Test fun ompAndCopilotAreClearedWithTheAgentOwnLineKeys() = runBlocking {
        for (agent in listOf("omp", "copilot")) {
            val port = FakePort("alpha beta gamma")
            val outcome = DraftStash.stashAround(agent, ComposerDraft("alpha beta gamma", true), DraftStash.STABLE_MS, port) {}
            assertTrue("$agent: $outcome", outcome is DraftStash.Outcome.Sent)
            assertEquals("$agent: ctrl+e then ctrl+u", LINE_CLEAR_KEYS, port.keys)
        }
    }

    @Test fun aMultiLineDraftGoesBackAsOneBracketedPasteAndReadsByteEqual() = runBlocking {
        val draft = ComposerDraft("alpha beta\ngamma", bounded = true)
        val port = FakePort(draft.text)
        val outcome = DraftStash.stashAround("claude", draft, DraftStash.STABLE_MS, port) {}
        assertTrue("$outcome", outcome is DraftStash.Outcome.Sent)
        assertEquals("one bracketed paste", listOf("\u001B[200~alpha beta\ngamma\u001B[201~"), port.typed)
        assertEquals("byte equal, newlines intact", draft.text, port.text)
    }

    @Test fun vibeTypesItsMultiLineDraftBackAsRawNewlines() = runBlocking {
        val draft = ComposerDraft("alpha beta\ngamma", bounded = true)
        val port = FakePort(draft.text)
        val outcome = DraftStash.stashAround("vibe", draft, DraftStash.STABLE_MS, port) {}
        assertTrue("$outcome", outcome is DraftStash.Outcome.Sent)
        assertEquals("raw newlines, no bracket", listOf("alpha beta\ngamma"), port.typed)
        assertEquals(draft.text, port.text)
    }

    @Test fun aDraftChangedInsideTheWindowIsLeftAloneAndStaysQueued() = runBlocking {
        val port = FakePort("alpha beta gamma")
        var sent = 0
        val outcome = DraftStash.stashAround("claude", ComposerDraft("alpha beta gamma", true), DraftStash.STABLE_MS - 1, port) { sent++ }
        assertEquals(DraftStash.Outcome.NotStable, outcome)
        assertTrue("no keys", port.keys.isEmpty())
        assertTrue("nothing typed", port.typed.isEmpty())
        assertNull("nothing saved", port.saved)
        assertEquals("nothing sent", 0, sent)
        assertEquals("draft untouched", "alpha beta gamma", port.text)
    }

    @Test fun uncertainDeliveryRestoresTheDraftAndCannotRearm() = runBlocking {
        val port = FakePort("alpha beta gamma")
        val failure = DeliveryUncertain("no receipt")
        val cleared = mutableListOf<String>()
        val result = runCatching {
            DraftStash.stashAround("claude", ComposerDraft("alpha beta gamma", true), DraftStash.STABLE_MS, port,
                onRestored = { cleared += it }) {
                throw failure
            }
        }
        assertEquals("alpha beta gamma", port.text)
        assertEquals(listOf("stash-key"), cleared)
        assertEquals("propagate to held-send uncertainty handling", failure, result.exceptionOrNull())
    }

    @Test fun aSendThatFailsRestoresTheDraftAndLeavesTheMessageQueued() = runBlocking {
        val port = FakePort("alpha beta gamma")
        val outcome = DraftStash.stashAround("claude", ComposerDraft("alpha beta gamma", true), DraftStash.STABLE_MS, port) {
            throw IllegalStateException("the pane closed")
        }
        assertTrue("$outcome", outcome is DraftStash.Outcome.Sent)
        val sent = outcome as DraftStash.Outcome.Sent
        assertFalse("nothing went", sent.sent)
        assertTrue("the draft went back", sent.restored)
        assertEquals("alpha beta gamma", port.text)
    }

    @Test fun aRestoreThatReadsDifferentIsReportedAndTheSavedCopyKept() = runBlocking {
        val port = FakePort("alpha beta gamma")
        port.afterType = "alpha beta"
        val outcome = DraftStash.stashAround("claude", ComposerDraft("alpha beta gamma", true), DraftStash.STABLE_MS, port) {}
        assertTrue("$outcome", outcome is DraftStash.Outcome.Sent)
        val sent = outcome as DraftStash.Outcome.Sent
        assertFalse("restore reported as failed", sent.restored)
        assertEquals("saved copy kept", "alpha beta gamma", port.saved)
        assertEquals("saved key returned", "stash-key", sent.saved)
        assertEquals("the box holds what the computer shows", "alpha beta", port.text)
    }

    @Test fun aFailedRestoreWriteIsReportedAndTheSavedCopyKept() = runBlocking {
        val port = FakePort("alpha beta gamma")
        port.failType = true
        val outcome = DraftStash.stashAround("claude", ComposerDraft("alpha beta gamma", true), DraftStash.STABLE_MS, port) {}
        assertTrue("$outcome", outcome is DraftStash.Outcome.Sent)
        assertFalse((outcome as DraftStash.Outcome.Sent).restored)
        assertEquals("alpha beta gamma", port.saved)
    }

    @Test fun ghostTextAndAnEmptyBoxAreNotStashed() = runBlocking {
        for (draft in listOf(null, ComposerDraft("", true), ComposerDraft("   ", true))) {
            val port = FakePort("")
            var sent = 0
            val outcome = DraftStash.stashAround("grok", draft, DraftStash.STABLE_MS, port) { sent++ }
            assertEquals("ghost is no draft: $draft", DraftStash.Outcome.NoDraft, outcome)
            assertTrue(port.keys.isEmpty())
            assertEquals(0, sent)
            assertNull(port.saved)
        }
    }

    @Test fun aBoxThatChangesWhileClearingIsLeftForTheComputer() = runBlocking {
        val port = FakePort("alpha beta gamma")
        // The user types over the draft before the clear lands: the box reads as a different text.
        val changing = object : DraftStash.Port by port {
            private var reads = 0
            override suspend fun text(): String? {
                reads++
                return if (reads == 1) "alpha beta gamma" else "alpha beta gamma, edited"
            }
        }
        var sent = 0
        val outcome = DraftStash.stashAround("claude", ComposerDraft("alpha beta gamma", true), DraftStash.STABLE_MS, changing) { sent++ }
        assertTrue("$outcome", outcome is DraftStash.Outcome.Failed)
        assertEquals("saved copy kept", "alpha beta gamma", port.saved)
        assertEquals("nothing sent", 0, sent)
    }

    @Test fun aDraftOverTheCeilingOrWithNoSafePasteIsNeverStashed() = runBlocking {
        val huge = FakePort("x".repeat(DraftStash.MAX_CHARS + 1))
        assertEquals(
            DraftStash.Outcome.Failed(null),
            DraftStash.stashAround("claude", ComposerDraft("x".repeat(DraftStash.MAX_CHARS + 1), true), DraftStash.STABLE_MS, huge) {},
        )
        val multi = FakePort("alpha\nbeta")
        assertEquals(
            DraftStash.Outcome.Failed(null),
            DraftStash.stashAround("gemini", ComposerDraft("alpha\nbeta", true), DraftStash.STABLE_MS, multi) {},
        )
        assertTrue(multi.keys.isEmpty())
    }

    @Test fun theRealCapturesReadAsADraftAndStashBackByteEqual() = runBlocking {
        assertEquals(agents.toSet(), captures.keys)
        for ((agent, path) in captures) {
            val frame = when (agent) {
                "claude" -> claudeDraft()
                "freehand" -> screen(path).replace("Ask anything · / commands · @ files", "alpha beta gamma")
                "junie" -> screen(path).replace("What can I do?", "alpha beta gamma")
                else -> screen(path)
            }
            val draft = checkNotNull(paneDraftOf(frame, agent)) { "$agent: the capture reads as a draft" }
            val text = draft.text
            if (agent == "junie" || agent == "freehand") assertEquals(agent, "alpha beta gamma", text)
            assertTrue("$agent: bounded", draft.bounded)
            val port = FakePort(text)
            val outcome = DraftStash.stashAround(agent, draft, DraftStash.STABLE_MS, port) {}
            assertTrue("$agent: $outcome", outcome is DraftStash.Outcome.Sent)
            assertTrue("$agent: restored", (outcome as DraftStash.Outcome.Sent).restored)
            assertEquals("$agent: byte equal", text, port.text)
        }
    }
}
