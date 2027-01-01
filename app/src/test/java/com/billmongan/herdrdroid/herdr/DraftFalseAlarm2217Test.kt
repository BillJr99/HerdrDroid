package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.OmpBoxRig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.17 (hd2217-draft-false-alarm, the user 2026-12-14: "when panes get drafts in them that look unsent
 * like freehand and omp check if it is a false alarm"): a pane whose input box is empty must not be
 * shown as holding a draft. Freehand's idle placeholder and Oh My Pi's shake/context hint are the
 * agent's own empty-box text, not typing. A real typed line in the same box still is a draft.
 */
class DraftFalseAlarm2217Test {
    private fun res(name: String) =
        checkNotNull(javaClass.getResource("/captures/hd2217-draft/$name")) { name }.readText()

    @Test fun freehandPlaceholderIsNotADraft() {
        for (name in listOf("freehand-visible.txt", "freehand-ansi.txt")) {
            for (agent in listOf("freehand", "freehand-ai")) {
                val screen = res(name)
                assertNull("$name/$agent: freehand's placeholder must not be a draft", paneDraftOf(screen, agent))
                assertTrue("$name/$agent: freehand's box must read empty", paneBoxEmpty(screen, agent, display = true))
            }
        }
    }

    @Test fun ompShakeHintIsNotADraft() {
        for (name in listOf("omp-visible.txt", "omp-ansi.txt")) {
            val screen = res(name)
            assertNull("$name: omp's shake hint must not be a draft", paneDraftOf(screen, "omp"))
            assertTrue("$name: omp's box must read empty", paneBoxEmpty(screen, "omp", display = true))
        }
    }

    @Test fun ompStatusInTypingColourIsHiddenOnlyForDisplay() {
        val band = " π > ◑ longcat__LongCat-2.5 > 📁 ~/agents/omp ▶──28%────1M ×6─"
        val hint = "🫨 Shake ❄ <64k"
        val screen = "$band\n\u001b[38;2;136;247;102m╰─ \u001b[0m\u001b[38;2;229;229;231m$hint\u001b[0m"
        assertNull(paneDraftOf(screen, "omp"))
        assertTrue(paneBoxEmpty(screen, "omp", display = true))
        assertTrue(AgentComposers.omp(screen) == hint)
        assertTrue(!paneBoxEmpty(screen, "omp"))
        for (meter in listOf("🫨 Shake ❄ <128k", "⚡ Switch mode 🔥 1,024 K", "🫠 Pause 🫧 10%", "💡 Tip 🧊 42%")) {
            val variant = screen.replace(hint, meter)
            assertNull(meter, paneDraftOf(variant, "omp"))
            assertTrue(meter, AgentComposers.omp(variant) == meter)
            assertTrue(meter, !paneBoxEmpty(variant, "omp"))
        }
        val typed = screen.replace(hint, "$hint please check")
        assertTrue(paneDraftOf(typed, "omp")?.text == "$hint please check")
        assertTrue(paneDraftOf("$screen\n   second line", "omp")?.text == "$hint\nsecond line")
    }

    @Test fun ompStatusUsesTheWholeRowAndKeepsWritesConservative() {
        for (name in listOf("omp-visible.txt", "omp-ansi.txt")) {
            fun box(text: String) = res(name).replace("🫨 Shake ❄ <64k", text)
            for (status in listOf("🫨 Shake ❄️ ≥128K", "⚡ Switch mode 🔥 1.5M", "💡 Tip 🧊 42%")) {
                assertNull(status, paneDraftOf(box(status), "omp"))
                assertTrue(status, !paneBoxEmpty(box(status), "omp"))
            }
            for (draft in listOf("🫨 Shake this up", "🫨 Shake ❄ <64k please", "⚡ Switch mode", "look 🔥 42%")) {
                assertTrue(draft, paneDraftOf(box(draft), "omp")?.text == draft)
                assertTrue(draft, !paneBoxEmpty(box(draft), "omp"))
            }
        }
    }

    @Test fun piWorkingBoxIsNotADraft() {
        for (name in listOf("pi-visible.txt", "pi-ansi.txt")) {
            assertNull("$name: pi's working box must not be a draft", paneDraftOf(res(name), "pi"))
        }
        // The styled read the app uses positively finds the box empty (the cursor cell at column 0).
        // A plain read cannot show the cursor, so it leaves the box unknown rather than a draft.
        assertTrue("pi-ansi: pi's working box must read empty", paneBoxEmpty(res("pi-ansi.txt"), "pi", display = true))
    }

    @Test fun aRealTypedDraftIsStillFound() {
        val freehand = res("freehand-visible.txt").replace("› Ask anything · / commands · @ files", "› fix the build")
        assertTrue(paneDraftOf(freehand, "freehand")?.text == "fix the build")
        val omp = res("omp-visible.txt").replace("╰─ 🫨 Shake ❄ <64k", "╰─ fix the build")
        assertTrue(paneDraftOf(omp, "omp")?.text == "fix the build")
        val pi = res("pi-ansi.txt").replace("\u001B[0m\u001B[7m \u001B[0m", "\u001B[0m fix the build\u001B[0m")
        assertTrue(paneDraftOf(pi, "pi")?.text == "fix the build")
    }

    // ---- hd-kiro-draft-copy-0101 part 3: omp 19.6.1 draws its hint meter in its accent colour ----

    private val ompBand = " π > ◑ sample-model > 📁 ~/work ▶──28%────1M ×6─"
    private const val ompMeter = "🫨 Shake ❄ <64k"
    private const val ompAccent = "\u001B[1m\u001B[38;2;0;180;255m"
    private const val ompMuted = "\u001B[38;2;141;148;163m"
    private const val ompTyped = "\u001B[38;2;229;229;231m"
    private const val ompOff = "\u001B[0m"

    /** omp's band over a "╰─" gutter row; [body] is the styled text that follows the gutter. */
    private fun ompRow(body: String) = "\u001B[0m\u001B[38;2;119;245;108m╰─ \u001B[0m$body"

    private fun ompScreen(row: String, vararg more: String) = (listOf(ompBand, row) + more).joinToString("\n")

    @Test fun ompAccentMeterBeforeAllGreyTextIsNoDraft() {
        val suggestion = "Finish the m16-aprs-mail review: write the file, line 1 SHIP or FIX, send the lane event"
        val s = ompScreen(ompRow("$ompAccent$ompMeter$ompOff $ompOff$ompMuted$suggestion$ompOff"))
        assertNull("the accent meter is omp's hint and the grey text is its suggestion", paneDraftOf(s, "omp"))
        assertTrue("a styled read finds the box empty", paneBoxEmpty(s, "omp", display = true))
        // A plain read cannot tell a theme's grey from typing, so it keeps the text and holds writes.
        assertTrue("a plain read cannot tell, so it keeps the text", !paneBoxEmpty(s, "omp"))
        assertEquals("$ompMeter $suggestion", AgentComposers.omp(s))
    }

    @Test fun ompGreySuggestionAloneIsNoDraft() {
        val s = ompScreen(ompRow("$ompOff$ompMuted" + "Finish the m16-aprs-mail review now" + ompOff))
        assertNull(paneDraftOf(s, "omp"))
        assertTrue(paneBoxEmpty(s, "omp", display = true))
        assertTrue(!paneBoxEmpty(s, "omp"))
    }

    @Test fun ompTextAfterTheMeterLeavesTheMeterOutOfTheDraft() {
        val typed = "please check the m16-aprs-mail branch"
        val s = ompScreen(ompRow("$ompAccent$ompMeter$ompOff $ompOff$ompTyped$typed$ompOff"))
        assertEquals(typed, paneDraftOf(s, "omp")?.text)
        assertTrue(!paneBoxEmpty(s, "omp"))
    }

    @Test fun ompMixedColoursKeepOnlyTheTypedPartAndDropTheTrailingGrey() {
        val s = ompScreen(ompRow("$ompAccent$ompMeter$ompOff $ompOff$ompTyped" + "fix" + "$ompOff$ompMuted the build$ompOff"))
        assertEquals("fix", paneDraftOf(s, "omp")?.text)
    }

    @Test fun ompSuggestionWrappedOverTwoRowsIsNoDraft() {
        val s = ompScreen(
            ompRow("$ompAccent$ompMeter$ompOff $ompOff$ompMuted" + "Finish the m16-aprs-mail review:" + ompOff),
            "   $ompOff$ompMuted write the file next$ompOff"
        )
        assertNull(paneDraftOf(s, "omp"))
        assertTrue(paneBoxEmpty(s, "omp", display = true))
    }

    @Test fun ompSuggestionCutByANarrowPaneIsNoDraft() {
        for (cut in listOf("Finish the m16-aprs-mail rev…", "Finish the m16-aprs-mail rev...")) {
            val s = ompScreen(ompRow("$ompAccent$ompMeter$ompOff $ompOff$ompMuted$cut$ompOff"))
            assertNull(cut, paneDraftOf(s, "omp"))
            assertTrue(cut, paneBoxEmpty(s, "omp", display = true))
        }
    }

    @Test fun ompUnstyledTypedTextIsStillADraft() {
        val s = ompScreen("╰─ fix the m16-aprs-mail review")
        assertEquals("fix the m16-aprs-mail review", paneDraftOf(s, "omp")?.text)
    }

    private suspend fun OmpBoxRig.sendHere(message: String): LocalPromptSend.Result {
        val port = object : LocalPromptSend.Port {
            override suspend fun pane(id: String) = client.relayPane(id, connection!!)
            override suspend fun viewport(id: String) = client.readStyledViewport(id, connection!!)
            override suspend fun settled(fresh: Pane, viewport: String, allowed: () -> Boolean) =
                client.withoutProvenSuggestion(fresh, viewport, connection, allowed)
            override fun blocked(fresh: Pane, viewport: String) = PaneControls.writeBlock(fresh.agent, viewport) != null
            override suspend fun send(fresh: Pane, text: String, permit: WritePermit) = client.sendPermitted(fresh, text, connection!!, permit)
        }
        return LocalPromptSend(PaneDispatch(), WriteGate()).send("lab", Occupant.of(pane()), message, { true }, port)
    }

    private suspend fun OmpBoxRig.relay(message: String): RelayResult {
        val port = client.relayPort(ByteArray(0))
        val relay = PromptRelay(PaneDispatch(), { port }) { _, _ -> true }
        return relay.send(checkNotNull(relay.bind("lab", pane())), message) { true }
    }

    @Test fun `a message to omp with the meter and its suggestion on the line goes out as the message alone`() = runBlocking {
        val message = "please run the m16-aprs-mail review"
        for (relayed in listOf(false, true)) OmpBoxRig().use { rig ->
            rig.set("meter", ompMeter)
            assertNull("the card must not claim a draft here", paneDraftOf(rig.screen(), "omp"))
            if (relayed) assertEquals(RelayResult.SENT, rig.relay(message))
            else assertEquals(LocalPromptSend.Outcome.SENT, rig.sendHere(message).outcome)
            assertEquals(listOf(message), rig.submitted)
            assertEquals(listOf("z", "backspace", "ctrl+u"), rig.writes)
        }
    }

    private class HintPort : DraftStash.Port {
        val keys = mutableListOf<String>()
        val typed = mutableListOf<String>()
        var saved: String? = null
        override suspend fun keys(keys: List<String>): Boolean { this.keys += keys; return true }
        override suspend fun type(text: String): Boolean { typed += text; return true }
        override suspend fun text(): String? = ""
        override suspend fun pause(ms: Long) {}
        override suspend fun save(text: String): String? { saved = text; return "hint-key" }
    }

    @Test fun ompAndKiroHintLinesAreNeverSavedRestoredOrSent() = runBlocking {
        val kiroLine = "Kiro is working · 3m 42s · Type to steer · Ctrl+S to queue"
        // Kiro draws its own working line in its placeholder grey, as the app reads it with styles.
        val kiroGrey = "\u001B[38;2;158;158;158m"
        val kiroScreen = "\u001B[0m${"─".repeat(40)}\n\u001B[0m›  $kiroGrey$kiroLine\u001B[0m\n\u001B[0m${"─".repeat(40)}\n"
        val ompScreen = ompScreen(
            ompRow("$ompAccent$ompMeter$ompOff $ompOff$ompMuted" + "Finish the m16-aprs-mail review" + ompOff)
        )
        for ((agent, screen) in listOf("omp" to ompScreen, "kiro" to kiroScreen)) {
            val draft = paneDraftOf(screen, agent)
            assertNull("$agent: its own hint line reads as no draft", draft)
            val port = HintPort()
            var sent = 0
            assertEquals(
                "$agent: nothing to stash",
                DraftStash.Outcome.NoDraft,
                DraftStash.stashAround(agent, draft, DraftStash.STABLE_MS, port) { sent++ }
            )
            assertEquals("$agent: nothing sent", 0, sent)
            assertTrue("$agent: no key reached the pane", port.keys.isEmpty())
            assertTrue("$agent: nothing typed back", port.typed.isEmpty())
            assertNull("$agent: nothing saved", port.saved)
        }
    }
}
