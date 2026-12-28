package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * 2.2.15 (the user, 2026-12-04: "It said the message changed at the computer when trying to send vibe and I had to use
 * terminal view. That's a lie."). Two captures from a throwaway Mistral Vibe 3.2.1 pane, with the same long draft
 * typed into its box: [a] as typed, [b] after Vibe redrew (one column wider: its rules gain a "─" and the draft
 * wraps at other words, "citing file" / "and line" against "citing file and" / "line"). Nothing was typed between
 * them. Also the draft list status ([hasUnsentDraft]) on the same readers.
 */
class VibeDraftRewrap2215Test {
    private fun res(path: String) = checkNotNull(javaClass.getResource("/screens/$path")) { path }.readText()
    private val a = res("vibe/live-2026-12-04-2215/vibe-draft-rewrap-a.visible.ansi")
    private val b = res("vibe/live-2026-12-04-2215/vibe-draft-rewrap-b.visible.ansi")
    private val edited = b.replace("blocking findings", "blocking issues")
    private val footerMoved = a.replace(" 3% ", " 4% ")

    @Test fun aSecondPhoneCannotEnterWhileTheFirstHoldsTheLock() {
        val py = python()
        assumeTrue("needs python3", py != null)
        val dir = createTempDirectory("draft-lock").toFile()
        val lock = DRAFT_SEND_LOCK.replace("/tmp/", "./")
        fun run(command: String) = ProcessBuilder(py!!, "-c", lock, "fixture", command)
            .directory(dir).redirectErrorStream(true).start()
        val first = run("echo ready && read release")
        try {
            assertEquals("ready", first.inputStream.bufferedReader().readLine())
            assertEquals(3, run("exit 1").waitFor())
            first.outputStream.bufferedWriter().use { it.write("release\n") }
            assertEquals(0, first.waitFor())
            assertEquals(0, run("exit 0").waitFor())
        } finally {
            first.destroy()
            dir.deleteRecursively()
        }
    }

    @Test fun `the same Vibe draft wrapped two ways reads as two texts row by row, and as one by its words`() {
        val da = checkNotNull(paneDraftOf(a, "vibe")).text
        val db = checkNotNull(paneDraftOf(b, "vibe")).text
        // The false "the draft changed": the row-by-row texts differ.
        assertNotEquals(da, db)
        assertEquals(4, da.lines().size)
        assertTrue(da.lines()[0].endsWith("citing file"))
        assertTrue(db.lines()[0].endsWith("citing file and"))
        assertTrue(sameDraftText(da, db))
        assertTrue(sameDraftText(da, da.lines().joinToString("\n") { "$it   " } + "\n\n"))
        // A real change is still one.
        val de = checkNotNull(paneDraftOf(edited, "vibe")).text
        assertFalse(sameDraftText(da, de))
        assertEquals("word 60 on now reads \"issues, then go idle and wait for the\"", draftChangeNote(da, de))
        assertEquals("the input box is empty now", draftChangeNote(da, null))
        assertEquals("text was added at the end: \"and more\"", draftChangeNote(da, "$db and more"))
    }

    @Test fun `the box region is found on both screens and its words are the same`() {
        assertEquals(40..45, draftRegion(a, "vibe"))
        assertEquals(40..45, draftRegion(b, "vibe"))
        val argsA = draftRegionArgs(a, 40..45)
        assertEquals(argsA, draftRegionArgs(b, 40..45))
        assertEquals(argsA, draftRegionArgs(footerMoved, 40..45))
        assertNotEquals(argsA[0], draftRegionArgs(edited, 40..45)[0])
        // Pinned to what DRAFT_REGION_CHECK's own Python computes for screen a (run on the capture, 2026-12-04).
        assertEquals(
            listOf(
                "e76f56b1a709fc45899a6d32ef4ae2b9b242b97f8e6e1f640c27bd442a63b9ac",
                // 2.2.15 integration: drawn rules are compared by their box characters only ("r:", [ruleShape]).
                "r:d336901ae833bec67c86f26a92cf364c99b93c02416006a05682ba9f4eef5b0b",
                "r:d336901ae833bec67c86f26a92cf364c99b93c02416006a05682ba9f4eef5b0b",
                "40", "45", "47",
            ),
            argsA,
        )
    }

    @Test fun `no draft, no region`() {
        assertNull(draftRegion(res("vibe/live-2026-12-04-2215/vibe-idle-empty.ansi"), "vibe"))
    }

    /** Review r3: a short Vibe draft has blank rows under it inside the box; Codex's box has blank rows and a ticking edge. */
    @Test fun `blank rows inside the box and a ticking edge row still give a region the computer's check passes`() {
        val short = res("vibe/live-2026-12-04-2215/vibe-draft-short.ansi")
        assertEquals(34..38, draftRegion(short, "vibe"))
        val codex = res("codex/live-2026-11-26-busy/draft.ansi")
        val region = checkNotNull(draftRegion(codex, "codex"))
        assertEquals(22..27, region)
        val args = draftRegionArgs(codex, region)
        // Neither edge of Codex's box is a drawn rule ("Working (0s ...)" above, the model footer below): compared without digits.
        assertTrue(args.subList(1, 3).all { it.startsWith("d:") })
        assertFalse(draftRegionArgs(short, 34..38)[1].startsWith("d:"))
        val py = python()
        assumeTrue("needs python3", py != null)
        val dir = createTempDirectory("draft-region-codex").toFile()
        val herdr = File(dir, "herdr").apply { writeText(FAKE_HERDR); setExecutable(true) }
        fun run(screen: String): Int {
            val f = File(dir, "screen.ansi").apply { writeText(screen) }
            val p = ProcessBuilder(listOf(py!!, "-c", DRAFT_REGION_CHECK, herdr.path, "p1") + args)
                .redirectErrorStream(true).apply { environment()["FAKE_SCREEN"] = f.path }.start()
            p.inputStream.readBytes()
            return p.waitFor()
        }
        assertEquals(0, run(codex))
        assertEquals(0, run(codex.replace("(0s ", "(7s ")))
        assertEquals(CARD_CHANGED_EXIT, run(codex.replace("Follow-up fixture text", "Follow-up fixture texts")))
        // Review r4 negatives: a second line in the gap row under the draft, the draft moved up a row, another edge line.
        val rows = codex.split('\n').toMutableList()
        assertEquals(CARD_CHANGED_EXIT, run(rows.toMutableList().also { it[26] = "  second line" }.joinToString("\n")))
        assertEquals(CARD_CHANGED_EXIT, run((rows.subList(1, 26) + listOf("", "  more") + rows.subList(27, rows.size)).joinToString("\n")))
        assertEquals(CARD_CHANGED_EXIT, run(rows.toMutableList().also { it[22] = "Allow this command? (y/n)" }.joinToString("\n")))
        dir.deleteRecursively()
    }

    @Test fun `text in a blank row inside a short Vibe box refuses`() {
        val short = res("vibe/live-2026-12-04-2215/vibe-draft-short.ansi")
        val py = python()
        assumeTrue("needs python3", py != null)
        val dir = createTempDirectory("draft-region-short").toFile()
        val herdr = File(dir, "herdr").apply { writeText(FAKE_HERDR); setExecutable(true) }
        val args = draftRegionArgs(short, 34..38)
        fun run(screen: String): Int {
            val f = File(dir, "screen.ansi").apply { writeText(screen) }
            val p = ProcessBuilder(listOf(py!!, "-c", DRAFT_REGION_CHECK, herdr.path, "p1") + args)
                .redirectErrorStream(true).apply { environment()["FAKE_SCREEN"] = f.path }.start()
            p.inputStream.readBytes()
            return p.waitFor()
        }
        assertEquals(0, run(short))
        assertEquals(CARD_CHANGED_EXIT, run(short.split('\n').toMutableList().also { it[36] = "  delta" }.joinToString("\n")))
        dir.deleteRecursively()
    }

    /** Review r2 BLOCK 2: the same draft rows also in the transcript is two places, so no region (whole-screen check). */
    @Test fun `a draft whose rows also read elsewhere on screen gives no region`() {
        val rows = a.split('\n')
        val twice = (rows.subList(0, 10) + rows.subList(40, 46) + rows.subList(16, rows.size)).joinToString("\n")
        assertEquals(rows.size, twice.split('\n').size)
        assertEquals("the reader still sees the box's draft", paneDraftOf(a, "vibe")?.text, paneDraftOf(twice, "vibe")?.text)
        assertNull(draftRegion(twice, "vibe"))
    }

    /** A fake herdr: `pane get` answers with FAKE_STATUS and FAKE_SCROLL, `pane read` prints FAKE_SCREEN. */
    private val FAKE_HERDR = "#!/bin/sh\nif [ \"\$2\" = get ]; then printf '{\"result\":{\"pane\":{\"pane_id\":\"%s\",\"agent_status\":\"%s\",\"scroll\":{\"offset_from_bottom\":%s}}}}' \"\$3\" \"\${FAKE_STATUS:-idle}\" \"\${FAKE_SCROLL:-0}\"; else cat \"\$FAKE_SCREEN\"; fi\n"

    private fun python(): String? = listOf("/usr/bin/python3", "/usr/local/bin/python3").firstOrNull { File(it).canExecute() }

    /** The computer's check itself, where python3 is: a fake herdr prints the screen. */
    @Test fun `the computer's check passes a rewrapped box or a moved footer and refuses other words`() {
        val py = python()
        assumeTrue("needs python3", py != null)
        val dir = createTempDirectory("draft-region-2215").toFile()
        val herdr = File(dir, "herdr").apply { writeText(FAKE_HERDR); setExecutable(true) }
        val args = draftRegionArgs(a, 40..45)
        fun run(screen: String, status: String = "idle", scroll: Int = 0): Int {
            val f = File(dir, "screen.ansi").apply { writeText(screen) }
            val p = ProcessBuilder(listOf(py!!, "-c", DRAFT_REGION_CHECK, herdr.path, "p1") + args)
                .redirectErrorStream(true).apply {
                    environment()["FAKE_SCREEN"] = f.path; environment()["FAKE_STATUS"] = status; environment()["FAKE_SCROLL"] = "$scroll"
                }.start()
            p.inputStream.readBytes()
            return p.waitFor()
        }
        assertEquals(0, run(a))
        assertEquals(0, run(b))
        assertEquals(0, run(footerMoved))
        assertEquals(CARD_CHANGED_EXIT, run(edited))
        assertEquals(CARD_CHANGED_EXIT, run(res("vibe/live-2026-12-04-2215/vibe-idle-empty.ansi")))
        // Review r2 BLOCK 1: a scrolled pane, or one waiting on a question, gets no Enter even with the box unchanged.
        assertEquals(CARD_CHANGED_EXIT, run(a, scroll = 2))
        assertEquals(CARD_CHANGED_EXIT, run(a, status = "blocked"))
        assertEquals(0, run(a, status = "working"))
        // The rows are pinned: the same box two rows higher is not the box the app saw.
        val rows = a.split('\n')
        val shifted = (rows.subList(2, 46) + rows.subList(0, 2) + rows.subList(46, rows.size)).joinToString("\n")
        assertEquals(CARD_CHANGED_EXIT, run(shifted))
        dir.deleteRecursively()
    }

    /**
     * 2.2.15 integration (to-do d): Vibe writes its model name and mode into the box's top rule ("GLM 5.3 Flash (Mistral
     * Hosted)[high] · accept edits"). That text changing (a /model switch, the mode cycling) is not the box changing, so
     * Send draft goes; a box edge that is no longer a rule, or other words in the box, still refuses.
     */
    @Test fun `a model name changing in Vibe's top rule does not refuse Send draft`() {
        val renamed = a.replace("GLM 5.3 Flash (Mistral Hosted)[", "Devstral 2 XL (Mistral Hosted)[")
        assertNotEquals(a, renamed)
        assertEquals(40..45, draftRegion(renamed, "vibe"))
        assertEquals(draftRegionArgs(a, 40..45), draftRegionArgs(renamed, 40..45))
        assertEquals(ruleShape(a.split('\n')[40]), ruleShape(renamed.split('\n')[40]))
        val py = python()
        assumeTrue("needs python3", py != null)
        val dir = createTempDirectory("draft-region-rule").toFile()
        val herdr = File(dir, "herdr").apply { writeText(FAKE_HERDR); setExecutable(true) }
        val args = draftRegionArgs(a, 40..45)
        fun run(screen: String): Int {
            val f = File(dir, "screen.ansi").apply { writeText(screen) }
            val p = ProcessBuilder(listOf(py!!, "-c", DRAFT_REGION_CHECK, herdr.path, "p1") + args)
                .redirectErrorStream(true).apply { environment()["FAKE_SCREEN"] = f.path }.start()
            p.inputStream.readBytes()
            return p.waitFor()
        }
        assertEquals(0, run(renamed))
        // Still refused: other words in the box, or a top edge that is a plain line now (a dialog over the box).
        assertEquals(CARD_CHANGED_EXIT, run(renamed.replace("blocking findings", "blocking issues")))
        val rows = renamed.split('\n').toMutableList()
        assertEquals(CARD_CHANGED_EXIT, run(rows.also { it[40] = "Allow this command? (y/n)" }.joinToString("\n")))
        dir.deleteRecursively()
    }

    private val otherDrafts = listOf(
        "agy" to "agy/live-2026-11-25-probe/agy", "copilot" to "copilot/live-2026-11-25-probe/copilot",
        "kiro" to "kiro/live-2026-11-25-probe/kiro", "muse" to "muse/live-2026-11-25-probe/muse",
        "omp" to "omp/live-2026-11-25-probe/omp", "opencode" to "opencode/live-2026-11-25-probe/oc",
        "pi" to "pi/live-2026-11-25-probe/pi", "vibe" to "vibe/live-2026-11-25-probe/vibe",
    )

    /** Every other harness's draft capture: the box region, when found, holds the draft and passes the computer's check. */
    @Test fun `other harnesses' drafts give a region that holds the draft and passes the check on the same screen`() {
        val py = python()
        val checked = mutableListOf<String>()
        for ((agent, base) in otherDrafts) {
            val screen = res("$base-draft.ansi")
            val draft = paneDraftOf(screen, agent)?.text ?: continue
            val region = draftRegion(screen, agent) ?: continue
            val rows = screen.split('\n')
            assertTrue("$agent region in screen", region.first >= 0 && region.last < rows.size)
            val inner = regionWords(rows.subList(region.first + 1, region.last))
            assertTrue("$agent region holds the draft", inner.contains(regionWords(draft.lines())))
            // Exactly the draft's rows between the two edges.
            assertTrue("$agent rows", region.last - region.first - 1 >= draft.lines().map { it.trim() }.dropLastWhile { it.isEmpty() }.size)
            checked += agent
            if (py == null) continue
            val dir = createTempDirectory("draft-region-other").toFile()
            val herdr = File(dir, "herdr").apply { writeText(FAKE_HERDR); setExecutable(true) }
            val f = File(dir, "screen.ansi").apply { writeText(screen) }
            val p = ProcessBuilder(listOf(py, "-c", DRAFT_REGION_CHECK, herdr.path, "p1") + draftRegionArgs(screen, region))
                .redirectErrorStream(true).apply { environment()["FAKE_SCREEN"] = f.path }.start()
            p.inputStream.readBytes()
            assertEquals("$agent check on its own screen", 0, p.waitFor())
            dir.deleteRecursively()
        }
        // Harnesses without a region keep the whole-screen check; at least Vibe must have one.
        assertTrue("checked: $checked", "vibe" in checked)
    }

    @Test fun `every harness's typed draft shows Draft and its cleared box does not`() {
        for ((agent, base) in otherDrafts) {
            val draft = res("$base-draft.ansi")
            if (paneDraftOf(draft, agent) != null && '\u001B' in draft) assertTrue("$agent draft", hasUnsentDraft(draft, agent))
            assertFalse("$agent cleared", hasUnsentDraft(res("$base-draft-cleared.ansi"), agent))
        }
    }

    // ---- the list's Draft status ----------------------------------------------------------------

    @Test fun `a typed draft shows Draft, an empty box or a suggestion does not`() {
        assertTrue(hasUnsentDraft(a, "vibe"))
        assertTrue(hasUnsentDraft(res("vibe/live-2026-12-04-2215/vibe-draft-short.ansi"), "vibe"))
        for (agent in listOf("claude", "codex", "agy", "grok", "hermes", "copilot", "pi", "omp", "kiro", "vibe", "muse", "opencode"))
            assertFalse(agent, hasUnsentDraft(res("$agent/live-2026-11-30-empty/empty.ansi"), agent))
        // Oh My Pi's own suggestion in an empty box is not a draft.
        assertFalse(hasUnsentDraft(res("omp/live-2026-11-30-suggestion/suggestion.ansi"), "omp"))
        assertFalse(hasUnsentDraft(a, null))
        assertFalse(hasUnsentDraft("", "vibe"))
    }

    /** The list reads a 12-row tail (Herdr.previews), not the whole screen: the same answers there. */
    @Test fun `the 12-row tail the list reads gives the same Draft answers`() {
        fun tail(s: String) = s.split('\n').takeLast(12).joinToString("\n")
        assertTrue(hasUnsentDraft(tail(a), "vibe"))
        assertTrue(hasUnsentDraft(tail(b), "vibe"))
        for (agent in listOf("claude", "codex", "agy", "grok", "hermes", "copilot", "pi", "omp", "kiro", "vibe", "muse", "opencode"))
            assertFalse(agent, hasUnsentDraft(tail(res("$agent/live-2026-11-30-empty/empty.ansi")), agent))
        assertFalse(hasUnsentDraft(tail(res("omp/live-2026-11-30-suggestion/suggestion.ansi")), "omp"))
        // Plain text (no styles) never shows Draft: a faint suggestion can't be told from typed text there.
        assertFalse(hasUnsentDraft(a.replace(Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]"), ""), "vibe"))
    }

    @Test fun `draft panes exclude empty composers`() {
        val peeks = mapOf("p1" to Peek("", "", a), "p2" to Peek("", "", res("vibe/live-2026-12-04-2215/vibe-idle-empty.ansi")))
        assertEquals(setOf("p1"), draftPanes(peeks) { "vibe" })
    }
}
