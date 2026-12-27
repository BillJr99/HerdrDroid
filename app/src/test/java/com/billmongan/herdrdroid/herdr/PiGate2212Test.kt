package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * 2.2.12 (the user: pi's question did not show in the chat or the terminal view; he answered it by hand):
 * pi's approval gate. The gate extensions ask through ctx.ui.confirm, which pi 1.6.0 draws with its
 * ExtensionSelectorComponent in place of the editor: a rule, the title and message, "→ Yes" over
 * "  No", the "↑↓ navigate  enter select  escape/ctrl+c cancel" hint, a rule, and then pi's own footer
 * (its folder row over its token row) under the dialog. herdr calls pi working the whole time (its
 * integration goes blocked only on a "herdr:blocked" event, which the gates never send), so the card
 * comes from the screen alone: [activePiQuestion].
 */
class PiGate2212Test {
    private val dir = "/screens/pi/live-2026-11-29-gate"
    private fun screen(name: String) = checkNotNull(javaClass.getResource("$dir/$name.txt")) { name }.readText()
    private fun names(): List<String> {
        val d = File(checkNotNull(javaClass.getResource(dir)).toURI())
        return d.listFiles()!!.filter { it.name.endsWith(".txt") }.map { it.name.removeSuffix(".txt") }.sorted()
    }
    private fun options(name: String): List<String> =
        checkNotNull(javaClass.getResource("$dir/$name.expect")).readText().lines()
            .first { it.startsWith("options: ") }.removePrefix("options: ").split(" | ")
    private fun focusedRow(text: String, options: List<String>): Int =
        options.indexOfFirst { o -> text.lines().any { it.trimEnd() == " → " + o.replace(" · ", "  ") } } + 1
    private fun flat(s: String) = s.replace(Regex("""\s+"""), " ").trim()
    private fun shown(p: Prompt): String = flat((listOf(p.question) + (p.parts?.blocks?.map { it.text } ?: emptyList())).joinToString(" "))

    @Test fun theLibraryHasTheLiveCaptureAndItsVariants() {
        val all = names()
        for (n in listOf("approval-134", "approval-134-focus-no", "approval-60-wrapped", "approval-60x21", "approval-60x21-long",
            "rm-gate-134", "rm-gate-60x21", "write-gate-60", "select-three-134",
            "lab-long-60x21", "lab-rm-134", "lab-write-60", "lab-approval-134-focus-no", "lab-approval-60x21")) assertTrue(n, n in all)
    }

    @Test fun everyGateIsALiveQuestionWhileHerdrSaysWorking() {
        for (n in names()) {
            val text = screen(n)
            val p = activePiQuestion(text, "1.6.0")
            assertNotNull("$n: pi's gate under its own footer is a live question", p)
            assertEquals(n, options(n), p!!.choices.map { it.label })
            assertEquals("$n: the focused row", focusedRow(text, options(n)).toString(), p.selected)
            assertFalse("$n: answered on the card, not only in Terminal", p.terminalReview)
        }
    }

    @Test fun theCardShowsTheWholeQuestionAndCommand() {
        fun check(n: String, vararg parts: String) {
            val p = checkNotNull(activePiQuestion(screen(n), null)) { n }
            for (want in parts) assertTrue("$n: \"$want\" in \"${shown(p)}\"", flat(want) in shown(p))
        }
        check("approval-134", "Run this shell command?", "gh/env classifier unavailable",
            """echo "README READY demo" > /tmp/scan.txt && ~/bin/demo-send.py lead --prompt-file /tmp/scan.txt""")
        check("approval-60-wrapped", "Run this shell command?", "--prompt-file /tmp/scan.txt")
        check("approval-60x21-long", "Run this shell command?", "for f in build/out/*.log;", "-d @/tmp/demo-errors.txt")
        check("rm-gate-134", "rm needs your OK", "rm -rf /tmp/demo-build/out")
        check("rm-gate-60x21", "rsync --delete needs your OK", "rsync -a --delete build/ /tmp/demo-mirror/")
        check("write-gate-60", "Write a file outside the workspace?", "/etc/demo.conf")
        // Real frames from the lab (pi 1.6.0 running the gate extensions).
        check("lab-long-60x21", "Run this shell command?", "for f in build/out/*.log;", "> /tmp/lab-long.txt")
        check("lab-rm-134", "rm needs your OK", "rm -rf /tmp/lab-pigate-none")
        check("lab-write-60", "Write a file outside the workspace?", "/etc/lab-demo.conf")
    }

    /** pi moves its focus with the arrows (j and k too) and takes Enter; digits and letters do nothing there. */
    @Test fun anAnswerMovesTheFocusWithTheArrowsThenPressesEnter() {
        val yes = checkNotNull(activePiQuestion(screen("approval-134"), null))
        assertEquals(listOf("enter"), menuKeys(yes, yes.choices[0]))
        assertEquals(listOf("down", "enter"), menuKeys(yes, yes.choices[1]))
        val no = checkNotNull(activePiQuestion(screen("approval-134-focus-no"), null))
        assertEquals(listOf("up", "enter"), menuKeys(no, no.choices[0]))
        assertEquals(listOf("enter"), menuKeys(no, no.choices[1]))
        val three = checkNotNull(activePiQuestion(screen("select-three-134"), null))
        assertEquals(listOf("down", "enter"), menuKeys(three, three.choices[2]))
        for (p in listOf(yes, no, three)) for (c in p.choices)
            assertTrue("never typed text: ${menuKeys(p, c)}", menuKeys(p, c)!!.all { it in setOf("up", "down", "enter") })
    }

    @Test fun aGateUnderNewerOutputIsNotLive() {
        val live = screen("approval-134").trimEnd().lines()
        val footer = live.takeLast(2)
        val body = live.dropLast(2)
        // Newer chat under the dialog's closing rule: the dialog is history.
        val newer = (body + listOf("", " Sent the reply; the README is ready.", "") + footer).joinToString("\n")
        assertNull(activePiQuestion(newer, null))
        // Text that is not pi's own footer under it.
        val other = (body + listOf(" some other output")).joinToString("\n")
        assertNull(activePiQuestion(other, null))
        // A hint row in old output with no dialog rule under it, above the editor. (2.2.32: straight over
        // pi's footer the same rows are a live dialog clipped at the bottom, seen on pi 1.10.0.)
        val editor = "\u2500".repeat(134)
        val noRule = (body.dropLast(1) + listOf("", editor, "", editor) + footer).joinToString("\n")
        assertNull(activePiQuestion(noRule, null))
    }

    @Test fun theOldFooterLastShapeStillReads() {
        val live = screen("approval-134").trimEnd().lines()
        val bare = live.dropLast(4).joinToString("\n") // ends at the hint row, as older captures did
        assertNotNull(activePiQuestion(bare, null))
    }

    // ---- review round 2 (pi 1.6.0 footer.js: cost, "(sub)", "xp", truncation) ----

    @Test fun aSubscriptionPaidOrTruncatedStatsRowIsStillPisFooter() {
        for (n in listOf("footer-sub-134", "footer-paid-134", "footer-unknown-ctx-134", "footer-truncated-60")) {
            val p = activePiQuestion(screen(n), "1.6.0")
            assertNotNull("$n: a live gate whatever pi's stats row holds", p)
            assertEquals(n, listOf("Yes", "No"), p!!.choices.map { it.label })
        }
    }

    @Test fun aFewExtraRowsUnderTheStatsRowKeepTheGateLive() {
        assertNotNull(activePiQuestion(screen("footer-extra-rows-134"), null))
        // A second rule under the footer rows is something else: not live.
        val withRule = screen("footer-extra-rows-134").trimEnd() + "\n" + "─".repeat(60) + "\n"
        assertNull(activePiQuestion(withRule, null))
        // Too many rows under the stats row is not a footer.
        val tooMany = screen("approval-134").trimEnd() + "\n a\n b\n c\n d\n e\n"
        assertNull(activePiQuestion(tooMany, null))
    }

    @Test fun theDescriptionIsSplitFromTheTitleByPisBlankRow() {
        val p = checkNotNull(activePiQuestion(screen("title-description-blank-134"), null))
        val blocks = p.parts!!.blocks
        assertEquals("Allow bash", blocks.first { it.kind == QKind.HEADING }.text)
        assertTrue(blocks.first { it.kind == QKind.COMMAND }.text.contains("it asks you first? (see the command below)"))
    }

    @Test fun anOptionLabelWithTwoSpacesStillFindsTheTitle() {
        val p = checkNotNull(activePiQuestion(screen("options-two-spaces-134"), null))
        assertTrue(shown(p), "Run this shell command?" in shown(p))
        assertTrue(shown(p), "demo-send.py" in shown(p))
        assertEquals("Run this shell command? (needs User: gh/env classifier unavailable, so this asks)",
            p.parts!!.blocks.first { it.kind == QKind.HEADING }.text)
    }

    /** 2.2.32: without the rule the read cannot prove where the dialog starts: the rows are shown, never answered. */
    @Test fun aTopRuleOffTheScreenIsShownButNotAnswerable() {
        val rows = screen("approval-134").lines()
        val yes = rows.indexOfFirst { it.contains("→ Yes") }
        val rule = (yes downTo 0).first { rows[it].startsWith("─") }
        val cut = rows.drop(rule + 1).joinToString("\n")
        val p = checkNotNull(activePiQuestion(cut, null))
        assertTrue(p.topOffScreen && p.terminalReview && p.choices.isEmpty())
        assertTrue(shown(p), "Run this shell command?" in shown(p))
        assertTrue(shown(p), "demo-send.py" in shown(p))
    }

    @Test fun aTrailingCountdownIsNotPartOfTheQuestion() {
        val p = checkNotNull(activePiQuestion(screen("title-countdown-134"), null))
        assertFalse(shown(p), "(28s)" in shown(p))
        assertEquals(shown(checkNotNull(activePiQuestion(screen("approval-134"), null))), shown(p))
    }
}
