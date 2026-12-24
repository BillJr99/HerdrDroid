package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.OmpBoxRig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.3.0 (the user: "Phantom draft reported in omp"): Oh My Pi's own suggestion in an empty box held every message as a
 * draft. A send now proves it by typing one character ([SUGGESTION_PROBE], run for real here against [OmpBoxRig]):
 * the suggestion goes, typed text stays. A draft in the very same colour is still held, and stays as it was.
 */
class OmpSuggestionProbe230Test {
    private val message = "please run the sample"

    private suspend fun OmpBoxRig.settle(allowed: () -> Boolean = { true }): String =
        screen().let { client.withoutProvenSuggestion(pane(), it, connection, allowed) }

    private suspend fun OmpBoxRig.sendHere(): LocalPromptSend.Result {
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

    private suspend fun OmpBoxRig.relay(): RelayResult {
        val port = client.relayPort(ByteArray(0))
        val relay = PromptRelay(PaneDispatch(), { port }) { _, _ -> true }
        return relay.send(checkNotNull(relay.bind("lab", pane())), message) { true }
    }

    @Test fun `a message goes to a box that shows only the suggestion, on both send paths`() = runBlocking {
        for (relayed in listOf(false, true)) OmpBoxRig().use { rig ->
            assertEquals("held by every guard without the proof", OmpBoxRig.SUGGESTION, inputLineOf(rig.screen(), "omp", menuWrite = true))
            if (relayed) assertEquals(RelayResult.SENT, rig.relay()) else assertEquals(LocalPromptSend.Outcome.SENT, rig.sendHere().outcome)
            assertEquals("exactly the message", listOf(message), rig.submitted)
            assertEquals(listOf("z", "backspace", "ctrl+u"), rig.writes)
        }
    }

    @Test fun `a real draft in the suggestion's colour is held and unchanged, on both send paths`() = runBlocking {
        val draft = "fix the lazy cache in the sample"
        for (relayed in listOf(false, true)) OmpBoxRig(typed = draft, grey = true).use { rig ->
            assertNull("the colour alone reads as a suggestion", paneDraftOf(rig.screen(), "omp"))
            if (relayed) assertEquals(RelayResult.DRAFT, rig.relay()) else assertEquals(LocalPromptSend.Stop.BLOCKED, rig.sendHere().stop)
            assertEquals(draft, rig.typed)
            assertTrue(rig.submitted.isEmpty())
            assertEquals("a character the draft does not have, and its one Backspace", listOf("q", "backspace"), rig.writes)
        }
    }

    @Test fun `the same held draft is not probed again on every retry`() = runBlocking {
        OmpBoxRig(typed = "a draft", grey = true).use { rig ->
            repeat(3) { assertEquals(rig.screen(), rig.settle()) }
            assertEquals(1, rig.probes)
            rig.set("typed", "")
            assertEquals("the box holds other text now", "", inputLineOf(rig.settle(), "omp", menuWrite = true))
        }
    }

    @Test fun `a draft in the normal colour or a mixed one is never probed`() = runBlocking {
        OmpBoxRig(typed = "a draft").use { rig ->
            assertEquals(LocalPromptSend.Stop.BLOCKED, rig.sendHere().stop)
            val mixed = rig.screen().replace("a draft", "a draft\u001B[38;2;141;148;163m and more")
            assertEquals(mixed, rig.client.withoutProvenSuggestion(rig.pane(), mixed, rig.connection) { true })
            assertTrue(rig.writes.isEmpty())
        }
    }

    @Test fun `a screen that can't be read for a moment leaves no character behind`() = runBlocking {
        OmpBoxRig(typed = "a draft", grey = true).use { rig ->
            rig.set("blank", "3")
            assertEquals(LocalPromptSend.Stop.BLOCKED, rig.sendHere().stop)
            assertEquals("a draft", rig.typed)
        }
    }

    @Test fun `a character that is never seen is deleted all the same, and the pane is left alone`() = runBlocking {
        OmpBoxRig().use { rig ->
            rig.set("blank", "1000")
            val before = rig.screen()
            rig.client.withoutProvenSuggestion(rig.pane(), before, rig.connection) { true }.let { assertEquals(before, it) }
            assertEquals(listOf("z", "backspace"), rig.writes)
            assertEquals("", rig.typed)
            assertNotNull("no read proved the box clean", rig.client.probeLetters.note("w1:p1", OmpBoxRig.SUGGESTION))
            rig.set("blank", "0")
            assertEquals("held, not probed", before, rig.settle())
            assertEquals(1, rig.probes)
        }
    }

    @Test fun `a completion list the character opened does not keep the character`() = runBlocking {
        OmpBoxRig().use { rig ->
            rig.set("list", "1")
            val before = rig.screen()
            assertEquals("the character was never read, so nothing is proven", before, rig.settle())
            assertEquals(listOf("z", "backspace"), rig.writes)
            assertEquals("", rig.typed)
            assertNull("the box was read clean", rig.client.probeLetters.note("w1:p1", OmpBoxRig.SUGGESTION))
        }
    }

    @Test fun `a send that failed after the character went in is taken back`() = runBlocking {
        OmpBoxRig(typed = "a draft", grey = true).use { rig ->
            rig.set("send", "lost")
            assertEquals(rig.screen(), rig.settle())
            assertEquals(listOf("z", "backspace"), rig.writes)
            assertEquals("a draft", rig.typed)
        }
    }

    @Test fun `a refused send into a box with text gets no Backspace, which would eat that text`() = runBlocking {
        OmpBoxRig(typed = "a draft", grey = true).use { rig ->
            rig.set("send", "refused")
            assertEquals(rig.screen(), rig.settle())
            assertEquals(listOf("z"), rig.writes)
            assertEquals("a draft", rig.typed)
            assertNull(rig.client.probeLetters.note("w1:p1", "a draft"))
        }
    }

    @Test fun `a character that could not be deleted is said to be there`() = runBlocking {
        OmpBoxRig().use { rig ->
            rig.set("stuck", "1")
            rig.settle()
            assertEquals("z", rig.typed)
            assertTrue(checkNotNull(rig.client.probeLetters.note("w1:p1", "z")).contains("\"z\""))
        }
    }

    @Test fun `another terminal that came into the pane during the checks gets nothing`() = runBlocking {
        OmpBoxRig().use { rig ->
            rig.set("swap", "4") // two reads here, the probe's first look, and its last one
            assertEquals(rig.screen(), rig.settle())
            assertEquals(1, rig.probes)
            assertTrue(rig.writes.isEmpty())
        }
    }

    @Test fun `nothing is typed while a question is open, someone types, or the send was cancelled`() = runBlocking {
        OmpBoxRig().use { rig ->
            rig.set("status", "blocked")
            assertEquals(rig.screen(), rig.settle())
            assertEquals("not even asked of the computer", 0, rig.probes)
            rig.set("status", "idle")
            val asking = checkNotNull(javaClass.getResource("/screens/omp/live-2026-11-28-approval/lab-bash-approval.ansi")).readText()
            assertNotNull(detectPrompt(stripAnsi(asking), true, "omp"))
            assertEquals(asking, rig.client.withoutProvenSuggestion(rig.pane(), asking, rig.connection) { true })
            assertEquals(rig.screen(), rig.settle { false })
            assertEquals(0, rig.probes)
            rig.set("moving", "1")
            val moving = rig.screen()
            assertEquals(moving, rig.client.withoutProvenSuggestion(rig.pane(), moving, rig.connection) { true })
            assertTrue(rig.writes.isEmpty())
        }
    }

    @Test fun `another agent in the pane gets nothing`() = runBlocking {
        OmpBoxRig().use { rig ->
            val s = rig.screen()
            assertEquals(s, rig.client.withoutProvenSuggestion(rig.pane().copy(terminalId = "t0"), s, rig.connection) { true })
            assertEquals(s, rig.client.withoutProvenSuggestion(rig.pane().copy(agent = "pi"), s, rig.connection) { true })
            assertTrue(rig.writes.isEmpty())
        }
    }

    private fun box(text: String) = " π > ⬢ sample-model > ~/work ▶────\n╰─ \u001B[38;2;229;229;231m$text\u001B[0m"

    @Test fun `only the character alone, and then the suggestion or nothing, is proof`() {
        val old = "run it again"
        assertEquals(ProbeVerdict.SUGGESTION, judgeProbe(old, 'z', box("z"), box(old)))
        assertEquals(ProbeVerdict.SUGGESTION, judgeProbe(old, 'z', box("z"), box("")))
        for (seen in listOf("run it againz", "zrun it again", "run zit again", "z more", old))
            assertEquals(seen, ProbeVerdict.HELD, judgeProbe(old, 'z', box(seen), box(old)))
        assertEquals("someone typed meanwhile", ProbeVerdict.HELD, judgeProbe(old, 'z', box("z"), box("hello")))
        assertEquals(ProbeVerdict.HELD, judgeProbe(old, 'z', "no box here", box(old)))
        assertEquals(ProbeVerdict.UNSURE, judgeProbe(old, 'z', null, null))
        assertEquals(ProbeVerdict.UNSURE, judgeProbe(old, 'z', box("z"), null))
        assertEquals('z', probeChar("a text"))
        assertEquals('q', probeChar("a lazy text"))
        assertNull(probeChar("zqxjkvwZQXJKVW"))
    }

    @Test fun `a suggestion over two rows is taken out whole`() {
        val muted = "\u001B[38;2;141;148;163m"
        val s = " π > ⬢ sample-model > ~/work ▶────\r\n$muted╰─ run the first sample\u001B[0m\r\n   ${muted}and then the second\u001B[0m\r\n"
        assertEquals("run the first sample\nand then the second", AgentComposers.maybeSuggestion(s, "omp"))
        assertEquals("", inputLineOf(AgentComposers.withoutSuggestion(s), "omp", menuWrite = true))
    }
}
